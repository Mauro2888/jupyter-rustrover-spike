package dev.jupyterspike.platform.editor

import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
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
 * [onRun] is a plain callback, not a NotebookController reference -- this
 * view has zero knowledge of the controller (jupyter-application), MVI
 * intents, or the kernel. The wiring (JupyterFileEditor) decides what "Run"
 * means; this class only reports that the button was clicked, for the same
 * cellId it was built with.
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
    project: Project,
    cell: CodeCell,
    private val onRun: (CellId) -> Unit,
) : Disposable {

    val cellId: CellId = cell.id

    private val editor: Editor = EditorFactory.getInstance().let { factory ->
        val document = factory.createDocument(cell.source.text)
        val fileType = FileTypeManager.getInstance().getFileTypeByExtension(LANGUAGE_EXTENSION)
        factory.createEditor(document, project, fileType, /* isViewer = */ false)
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

    val component: JComponent = JPanel(BorderLayout()).apply {
        // Explicit FlowLayout.LEFT -- manual verification (see the git log
        // for this change) found the default-constructed JPanel's FlowLayout
        // rendering Run at the far right of the cell, not next to the code
        // it runs, on a panel this wide.
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
            add(JButton("Run").apply { addActionListener { onRun(cellId) } })
            add(statusLabel)
        }
        add(toolbar, BorderLayout.NORTH)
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
        val RUNNING_BORDER = BorderFactory.createLineBorder(JBColor.ORANGE, 2)
        val URL_PATTERN = Regex("""https?://[^\s<>"']+""")
    }
}
