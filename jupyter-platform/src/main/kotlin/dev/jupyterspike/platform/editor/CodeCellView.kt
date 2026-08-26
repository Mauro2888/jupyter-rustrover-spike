package dev.jupyterspike.platform.editor

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import dev.jupyterspike.application.controller.MoveDirection
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CodeCell
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.net.URI
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.Timer
import javax.swing.event.HyperlinkEvent
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLDocument

/**
 * Wraps one real IntelliJ [Editor] for a [CodeCell]'s source -- not a
 * concrete EditorImpl (porting plan, PR 5: "Avoid coupling application code
 * to concrete EditorImpl"). The Document is a plain in-memory document, not
 * tied to any VirtualFile: this cell's content lives in the domain
 * [CodeCell], not on disk, until a save use case is wired (PR 6+).
 *
 * KNOWN SIMPLIFICATION: the file type is hardcoded to "py" -- this spike's
 * kernel is always python3 (see StartKernel/KernelSpec usage in the
 * ToolWindow), and per-cell/per-notebook language detection from
 * kernelspec/language_info metadata is future work, not needed until a
 * non-Python kernel shows up.
 *
 * [onRun]/[onSourceChanged] are plain callbacks, not a NotebookController
 * reference -- this view has zero knowledge of the controller
 * (jupyter-application), MVI intents, or the kernel. The wiring
 * (JupyterFileEditor) decides what "Run"/an edit means; this class only
 * reports that the button was clicked, or that the source settled after an
 * edit, for the same cellId it was built with.
 *
 * EDITING: the native Editor is created editable (`isViewer = false`) --
 * [onSourceChanged] fires [DEBOUNCE_MS] after the user stops typing, not on
 * every keystroke: JupyterFileEditor forwards it into
 * `NotebookIntent.UpdateSource`, and dispatching that on every keystroke
 * would mean re-diffing/re-marking-dirty the whole notebook state at
 * keystroke rate for no benefit (the value only ever needs to be current by
 * the time something reads it -- Save, or another cell's Run). Debounce
 * over flush-on-focus-loss because a user can trigger Run/Run All/Interrupt
 * via toolbar buttons without ever leaving the Editor's focus -- flushing
 * only on focus-loss would let a click on Run race ahead of the edit still
 * sitting in this cell's Editor.
 *
 * [setSource] is the other direction -- a programmatic overwrite (the
 * external-file-changed-on-disk reload, see JupyterFileEditor) that must
 * NOT loop back through [onSourceChanged]: it sets [suppressDocumentEvents]
 * before mutating the Document and clears it after, so this view's own
 * DocumentListener ignores the change it just caused itself. This is the
 * platform-layer half of the recursion guard; the other half is
 * NotebookController.handleUpdateSource's no-op-if-unchanged check.
 *
 * The output area below the editor is MINIMAL and EXPLICITLY TEMPORARY --
 * plain accumulated text for Stream/Result/Error, no formatting investment.
 * It exists only because PR 6's controller doesn't apply execution output
 * onto the domain Cell yet (that's a real streaming reducer, PR 8) and this
 * wiring still needs to show *something* happened. The porting plan's own
 * JCEF renderer (PR 7) replaces this outright, not incrementally.
 *
 * Must be created on Dispatchers.EDT (EditorFactory is UI-thread-only) and
 * disposed exactly once via [dispose] -- the owning [NotebookEditorPanel]
 * registers this with Disposer, never releases the editor itself.
 */
class CodeCellView(
    private val project: Project,
    cell: CodeCell,
    private val onRun: (CellId) -> Unit,
    private val onSourceChanged: (CellId, String) -> Unit = { _, _ -> },
    private val onDelete: (CellId) -> Unit = {},
    private val onMove: (CellId, MoveDirection) -> Unit = { _, _ -> },
    private val debounceMs: Int = DEBOUNCE_MS,
) : Disposable {

    val cellId: CellId = cell.id

    private val editor: Editor = EditorFactory.getInstance().let { factory ->
        val document = factory.createDocument(cell.source.text)
        val fileType = FileTypeManager.getInstance().getFileTypeByExtension(LANGUAGE_EXTENSION)
        factory.createEditor(document, project, fileType, /* isViewer = */ false)
    }

    // Set around setSource()'s own Document mutation so this listener
    // ignores the change it caused itself -- see the class doc comment.
    private var suppressDocumentEvents = false

    // Restarted (not accumulated) on every keystroke -- fires onSourceChanged
    // exactly once, [debounceMs] after the last edit, however many
    // keystrokes happened in between. isRepeats = false: this is a one-shot
    // "settled" signal, not a recurring poll.
    private val debounceTimer = Timer(debounceMs) { onSourceChanged(cellId, editor.document.text) }.apply {
        isRepeats = false
    }

    init {
        editor.document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (!suppressDocumentEvents) debounceTimer.restart()
            }
        })
    }

    private val statusLabel = JBLabel("")

    // JEditorPane(text/html) instead of a plain JTextArea so http/https URLs
    // in the output can be rendered as real clickable links -- see
    // appendOutput()/renderHtml(). Output text comes from the kernel/API
    // responses (Stream/Result/Error), which this plugin does not control,
    // so it is escaped before being placed in the HTML document and only
    // http/https URLs are ever turned into an <a href>; see
    // isAllowedLinkScheme() for the scheme allowlist enforced both at
    // linkify time and again here at click time.
    private val outputArea = JEditorPane("text/html", "").apply {
        isEditable = false
        border = JBUI.Borders.empty(4)
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
        addHyperlinkListener { event ->
            if (event.eventType == HyperlinkEvent.EventType.ACTIVATED) openLinkIfAllowed(event.description)
        }
    }

    /** Raw accumulated text, independent of HTML rendering -- what [outputText] reports. */
    private val rawOutput = StringBuilder()

    // Cell-level controls (roadmap (e1): "a defined place for controls" --
    // structural only, not the toolbar's look). Run lives here today; (c)'s
    // per-cell delete/move controls are the next thing that goes in this
    // panel, not a new one -- (e2) is what may later restyle it (icons vs
    // JButton text), that's separate from where it lives.
    private val cellToolbar = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
        // Explicit FlowLayout.LEFT -- manual verification (see the git log
        // for this change) found the default-constructed JPanel's FlowLayout
        // rendering Run at the far right of the cell, not next to the code
        // it runs, on a panel this wide.
        add(JButton("Run").apply { addActionListener { onRun(cellId) } })
        add(statusLabel)
        // Delete/Up/Down: functional only this PR (roadmap (c)) -- plain
        // JButton text, no icons/tooltips/disabled-at-boundary state, that's
        // (e2). NotebookController.handleMoveCell already no-ops a move past
        // either end of the list, so there's nothing incorrect about leaving
        // Up/Down always enabled here, just not polished.
        add(JButton("Delete").apply { addActionListener { onDelete(cellId) } })
        add(JButton("Up").apply { addActionListener { onMove(cellId, MoveDirection.UP) } })
        add(JButton("Down").apply { addActionListener { onMove(cellId, MoveDirection.DOWN) } })
    }

    val component: JComponent = JPanel(BorderLayout()).apply {
        add(cellToolbar, BorderLayout.NORTH)
        add(editor.component, BorderLayout.CENTER)
        add(
            JBScrollPane(outputArea).apply { preferredSize = Dimension(preferredSize.width, OUTPUT_HEIGHT) },
            BorderLayout.SOUTH,
        )
    }

    var isRunning: Boolean = false
        private set

    /** Must be called on Dispatchers.EDT -- touches Swing components. */
    fun setRunning(running: Boolean) {
        isRunning = running
        statusLabel.text = if (running) "running..." else ""
        editor.component.border = if (running) RUNNING_BORDER else null
    }

    /**
     * Programmatic overwrite of the cell's source -- the external-reload path
     * (see the class doc comment), never called for a normal user edit.
     * No-ops if [text] already matches the Document (both to avoid a
     * pointless write-action and, more importantly, so the recursion guard
     * doesn't even need to rely on [suppressDocumentEvents] for the common
     * "nothing actually changed" case). Must be called on Dispatchers.EDT.
     */
    fun setSource(text: String) {
        if (editor.document.text == text) return
        suppressDocumentEvents = true
        try {
            // A plain runWriteAction is not enough here -- verified the hard
            // way: DocumentImpl.insertString/setText both assert they're
            // running inside a command (DocumentImpl.assertInsideCommand),
            // and throw IncorrectOperationException otherwise. Only
            // WriteCommandAction opens that command; runWriteAction alone
            // just holds the write lock.
            WriteCommandAction.runWriteCommandAction(project) {
                editor.document.setText(text)
            }
        } finally {
            suppressDocumentEvents = false
        }
    }

    /** Test-only: the Editor's live text, without exposing the Editor itself. */
    internal val currentSource: String get() = editor.document.text

    /**
     * Test-only: simulates a real user keystroke -- one Document mutation,
     * one DocumentListener callback, one debounce-timer restart -- as
     * opposed to [setSource], which is a single programmatic overwrite that
     * deliberately does NOT go through the debounce/onSourceChanged path at
     * all. A test asserting "N keystrokes, not N dispatches" needs N actual
     * DocumentEvents, which is what this produces. Must be called on
     * Dispatchers.EDT.
     */
    internal fun typeForTest(char: Char) {
        WriteCommandAction.runWriteCommandAction(project) {
            editor.document.insertString(editor.document.textLength, char.toString())
        }
    }

    /** Must be called on Dispatchers.EDT -- touches Swing components. */
    fun appendOutput(text: String) {
        rawOutput.append(text)
        outputArea.text = renderHtml(rawOutput.toString())
    }

    /** Read-only, for tests to verify accumulated output without reaching into Swing internals. Plain text, never HTML. */
    val outputText: String get() = rawOutput.toString()

    /**
     * Test-only: the http/https URLs actually rendered as `<a href>` in the
     * output, read back from the live [HTMLDocument] rather than re-deriving
     * them with the same regex [renderHtml] uses -- a test that asserted
     * against its own copy of the linkify logic couldn't catch a bug in that
     * logic.
     */
    internal fun linkedUrls(): List<String> {
        val document = outputArea.document as? HTMLDocument ?: return emptyList()
        val urls = mutableListOf<String>()
        val iterator = document.getIterator(HTML.Tag.A)
        while (iterator.isValid) {
            (iterator.attributes.getAttribute(HTML.Attribute.HREF) as? String)?.let { urls += it }
            iterator.next()
        }
        return urls
    }

    private fun openLinkIfAllowed(url: String?) {
        if (url != null && isAllowedLinkScheme(url)) BrowserUtil.browse(url)
    }

    // releaseEditor() asserts EDT. dispose() itself is a plain synchronous
    // Disposable callback (not a suspend fun), and Disposer.dispose() never
    // hops threads on its own -- if whatever triggers disposal (e.g. a test,
    // or a caller that isn't already EDT-safe) runs from a background
    // thread, releasing here directly would fail exactly like this failed
    // the first time this was written, before invokeAndWait was added.
    //
    // invokeAndWait does NOT deadlock/throw when already called from EDT --
    // checked against this pinned build's actual bytecode
    // (ApplicationImpl.invokeAndWait, ideaIC-2025.1.3), not assumed: it
    // checks EDT.isCurrentThreadEdt() first and, if true, runs the runnable
    // immediately in place via runIntendedWriteActionOnCurrentThread() and
    // returns -- it never waits on itself. (The only throw in that method is
    // for a caller already holding the read lock, unrelated to this path.)
    // So this is correct from either thread, not just a defensive nicety --
    // see JupyterFileEditorProviderTest for a test exercising both.
    override fun dispose() {
        // Stop first: javax.swing.Timer callbacks are posted to the EDT event
        // queue, not synchronous with restart()/stop() -- without this, a
        // pending debounce fire could still land after this view (and the
        // cellId it closes over) is gone, calling onSourceChanged for a
        // cell whose CodeCellView no longer exists.
        debounceTimer.stop()
        ApplicationManager.getApplication().invokeAndWait {
            EditorFactory.getInstance().releaseEditor(editor)
        }
    }

    /**
     * Escapes [raw] as HTML text, then turns http/https URLs into `<a href>`
     * -- in that order, so a URL's own characters (e.g. a literal `&` in a
     * query string) are only ever inserted pre-escaped, never as raw HTML.
     * Anything that isn't an http/https URL -- a bare `javascript:...`,
     * `file://...`, `data:...`, or any other scheme -- is never wrapped in a
     * link and stays plain (escaped) text, however URL-shaped it looks:
     * [URL_PATTERN] only matches the http/https prefix in the first place, so
     * there is nothing for [isAllowedLinkScheme] to even reject here -- that
     * check exists for [openLinkIfAllowed], the second, independent gate at
     * click time.
     */
    private fun renderHtml(raw: String): String {
        val escaped = raw
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
        val linked = URL_PATTERN.replace(escaped) { match -> "<a href=\"${match.value}\">${match.value}</a>" }
        val withBreaks = linked.replace("\n", "<br>")
        return "<html><body>$withBreaks</body></html>"
    }

    /**
     * Defense in depth for [openLinkIfAllowed]: only http/https ever reach
     * [BrowserUtil.browse]. [renderHtml] already only linkifies http/https
     * text, so in practice [event.description][HyperlinkEvent.description]
     * should never carry anything else -- but a click handler is exactly the
     * kind of place where "should never happen" isn't good enough on its
     * own, since the output text itself comes from a kernel/API response
     * this plugin does not control. A URL this rejects is silently ignored,
     * not surfaced as an error -- the click just does nothing, same as
     * clicking non-link text.
     */
    private fun isAllowedLinkScheme(url: String): Boolean {
        val scheme = runCatching { URI(url).scheme }.getOrNull() ?: return false
        return scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)
    }

    private companion object {
        const val LANGUAGE_EXTENSION = "py"
        const val OUTPUT_HEIGHT = 80
        const val DEBOUNCE_MS = 400
        val RUNNING_BORDER = BorderFactory.createLineBorder(JBColor.ORANGE, 2)
        val URL_PATTERN = Regex("""https?://[^\s<>"']+""")
    }
}
