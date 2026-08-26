package dev.jupyterspike.platform.editor

import com.intellij.icons.AllIcons
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.jupyterspike.application.controller.MoveDirection
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.ExecutionCount
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.net.URI
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.KeyStroke
import javax.swing.JPanel
import javax.swing.SwingConstants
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
 * SCROLL (roadmap (e2), the "insidious" part): an IntelliJ [Editor] embedded
 * inside another scrollable container is a classic Swing trap -- by default
 * its own [EditorEx.getScrollPane] wants to be the thing that scrolls, which
 * inside [NotebookEditorPanel]'s outer `JBScrollPane` means nested
 * scrollbars and a viewport that never grows past its initial size. Fixed
 * here by disabling both of the Editor's own scrollbars
 * ([EditorEx.setVerticalScrollbarVisible]/[EditorEx.setHorizontalScrollbarVisible]),
 * turning on soft wraps (so a long line never needs horizontal scrolling
 * instead), and wrapping [editor]'s component in [editorHeightHost], whose
 * `getPreferredSize()` is overridden to report the Editor's actual visual
 * content height (`(visual line count) * lineHeight`, wrap-aware via
 * [Editor.offsetToVisualPosition] -- NOT [com.intellij.openapi.editor.Document.getLineCount],
 * which is wrap-*unaware*) instead of whatever the hidden scroll pane would
 * otherwise report. [NotebookEditorPanel]'s outer `JBScrollPane` is then the
 * only scrollbar in the whole editor -- see that class's own doc comment.
 * [updateContentHeight] re-triggers this on every document change (typing
 * grows/shrinks the cell immediately, not just on the next full panel
 * rebuild) and on every width change of [Editor.getContentComponent] (soft
 * wrap points move when the cell gets wider/narrower, e.g. the IDE window
 * resizing).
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
    private val onSelect: (CellId) -> Unit = {},
    // Roadmap (f): Shift+Enter's "select next, or append if this was the
    // last cell" and Alt+Shift+Enter's "insert a new cell below" both need
    // to know the cell's position in the notebook and dispatch a second
    // NotebookIntent beyond ExecuteCell -- this view has no notion of
    // "the notebook", only its own cellId, so both policies live in
    // JupyterFileEditor (same split of responsibility onRun already has).
    private val onRunAndSelectNext: (CellId) -> Unit = {},
    private val onRunAndInsertBelow: (CellId) -> Unit = {},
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

    // EditorFactory.createEditor always returns an EditorImpl in every
    // IntelliJ Platform version, including this pinned 2025.1.3 build
    // (verified: EditorEx is the interface EditorImpl implements, decompiled
    // alongside Editor/EditorSettings for this class's scroll-sizing work)
    // -- this cast is a standard, safe IntelliJ Platform idiom, not a guess.
    private val editorEx = editor as EditorEx

    private var lastExecutionCount: ExecutionCount? = cell.executionCount

    init {
        editorEx.setVerticalScrollbarVisible(false)
        editorEx.setHorizontalScrollbarVisible(false)
        // Soft wrap instead of horizontal scroll -- see the class doc
        // comment's SCROLL section: this cell has no scrollbar of its own at
        // all now, so a long line without wrapping would just be clipped,
        // invisible past the cell's width, with no way to reach it.
        editor.settings.isUseSoftWraps = true

        editor.document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (!suppressDocumentEvents) debounceTimer.restart()
                updateContentHeight()
            }
        })
        // Soft wrap points move when the cell's width changes (e.g. the IDE
        // window resizing) even with no document edit at all -- content
        // height must be recomputed then too, not just on typing.
        editor.contentComponent.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = updateContentHeight()
        })
        // Roadmap (e2), point 4: Tab-focusing into this cell's editor is
        // both how a mouse user's click ends up selecting it (focus follows
        // click for an editable Editor) and, more importantly, how a
        // keyboard-only user selects a cell at all -- see HoverReveal's doc
        // comment for why that matters (it's what makes this cell's
        // Delete/Up/Down toolbar keyboard-reachable, not just mouse-hover-
        // reachable).
        editor.contentComponent.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) = onSelect(cellId)
        })

        registerRunShortcuts()
    }

    /**
     * Roadmap (f) -- the delicate part: Shift+Enter and Ctrl+Enter/Cmd+Enter
     * both already mean something in a real IntelliJ Editor by default on
     * this pinned platform (verified by decompiling this build's actual
     * `keymaps/$default.xml`, not assumed): Shift+Enter is
     * `EditorStartNewLine`, Ctrl+Enter is `EditorSplitLine`. Registering a
     * plain global keymap action on the same keystrokes would shadow those
     * for every Editor in the IDE, not just notebook cells -- instead this
     * uses `registerCustomShortcutSet` scoped to [Editor.getContentComponent]
     * only, the exact same "local override wins over the global keymap
     * action while this component has focus" mechanism this class's own
     * doc comment already relies on for `saveShortcutAction` in
     * [JupyterFileEditor] -- other editors elsewhere in the IDE keep their
     * default Shift+Enter/Ctrl+Enter behavior untouched, since the override
     * only applies while this specific Editor's content component has
     * focus. Chose local scoping over a real registered keymap action (the
     * alternative that would show up, reassignable, in Settings -> Keymap)
     * because these three gestures only make sense while focus is inside a
     * CodeCell's own Editor -- a global action would need its own
     * `update()` logic to figure that out via DataContext anyway, for no
     * gain over this narrower, already-proven approach.
     *
     * The third gesture ("run + insert a new cell below") can't use
     * Alt+Enter -- that's `ShowIntentionActions` globally and explicitly
     * excluded by this section's own brief, worth keeping available even
     * inside a Python cell's Editor (real intentions, e.g. import
     * quick-fixes, can fire there). Ctrl+Alt+Enter and Ctrl+Shift+Enter are
     * also already bound to real editor actions in this build's default
     * keymap (`EditorStartNewLineBefore`/`QuickActionPopup` and
     * `EditorCompleteStatement`, respectively) -- overriding either would
     * cost more than Alt+Shift+Enter, whose default binding
     * (`SplitChooser`, an editor-tab window-split picker with no meaning
     * while typing in a cell) is the cheapest one available to give up
     * locally.
     */
    private fun registerRunShortcuts() {
        // SystemInfo.isMac, not Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx:
        // the latter initializes a real platform Toolkit, which throws
        // HeadlessException in this codebase's headless test fixtures (the
        // JVM has no display and java.awt.headless=true there) -- SystemInfo
        // is a pure OS-name check, no Toolkit/AWT involved.
        val menuMask = if (SystemInfo.isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK
        registerShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.SHIFT_DOWN_MASK)) { onRunAndSelectNext(cellId) }
        registerShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, menuMask)) { onRun(cellId) }
        registerShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.ALT_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK)) { onRunAndInsertBelow(cellId) }
    }

    private fun registerShortcut(keyStroke: KeyStroke, action: () -> Unit) {
        object : AnAction() {
            override fun actionPerformed(e: AnActionEvent) = action()
        }.registerCustomShortcutSet(CustomShortcutSet(keyStroke), editor.contentComponent, this)
    }

    private val statusLabel = JBLabel("")

    // Jupyter-style execution indicator to the left of the cell -- "[3]" once
    // run and saved with that execution_count, "[ ]" if never run, "[*]"
    // while running (see setRunning). Static otherwise: applying a FRESH
    // execution_count onto the domain Cell after a Run is streaming-reducer
    // wiring (porting plan PR 8, not built) -- this label reflects whatever
    // execution_count the cell had at load time, plus the live running
    // state this class already tracks, nothing more. Not a debt introduced
    // here, just a boundary this label makes visible instead of silently
    // implying a liveness it doesn't have.
    private val executionCountLabel = JBLabel(executionCountText(running = false)).apply {
        font = UIUtil.getLabelFont()
        foreground = UIUtil.getContextHelpForeground()
        horizontalAlignment = SwingConstants.RIGHT
        verticalAlignment = SwingConstants.TOP
        border = JBUI.Borders.empty(4, 8)
        preferredSize = Dimension(JBUI.scale(EXECUTION_LABEL_WIDTH), preferredSize.height)
    }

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

    private val outputScrollPane = JBScrollPane(outputArea).apply {
        preferredSize = Dimension(preferredSize.width, JBUI.scale(OUTPUT_HEIGHT))
        border = JBUI.Borders.customLineTop(JBUI.CurrentTheme.Editor.BORDER_COLOR)
    }

    /** Raw accumulated text, independent of HTML rendering -- what [outputText] reports. */
    private val rawOutput = StringBuilder()

    // Cell-level controls (roadmap (e1): "a defined place for controls").
    // Hidden by default -- see HoverReveal's doc comment (roadmap (e2),
    // point 5): with many cells, always-visible per-cell controls are noise.
    private val cellToolbar = JPanel(FlowLayout(FlowLayout.LEFT)).apply {
        isVisible = false
        // Explicit FlowLayout.LEFT -- manual verification (see the git log
        // for this change) found the default-constructed JPanel's FlowLayout
        // rendering Run at the far right of the cell, not next to the code
        // it runs, on a panel this wide.
        // Icon-only (roadmap (f)) -- plain JButton with an icon and no text,
        // not ActionButton/InplaceButton: those platform components expect
        // a real AnAction+Presentation+place wired into the action system,
        // which none of this toolbar's actions are (they're plain
        // callbacks into JupyterFileEditor, same as before this PR) --
        // adapting them would mean inventing a fake AnAction/DataContext
        // for no behavioral gain. A JButton stays natively keyboard-
        // reachable (Tab focus, Enter/Space activation) without extra work,
        // so nothing here regresses (e2)'s accessibility. A tooltip is
        // mandatory on every one of these -- an icon alone doesn't say what
        // it does.
        add(JButton(AllIcons.Actions.Execute).apply { toolTipText = "Run cell"; addActionListener { onRun(cellId) } })
        add(statusLabel)
        // NotebookController.handleMoveCell already no-ops a move past
        // either end of the list, so there's nothing incorrect about leaving
        // Up/Down always enabled here, just not polished.
        add(JButton(AllIcons.General.Remove).apply { toolTipText = "Delete cell"; addActionListener { onDelete(cellId) } })
        add(JButton(AllIcons.Actions.MoveUp).apply { toolTipText = "Move cell up"; addActionListener { onMove(cellId, MoveDirection.UP) } })
        add(JButton(AllIcons.Actions.MoveDown).apply { toolTipText = "Move cell down"; addActionListener { onMove(cellId, MoveDirection.DOWN) } })
    }

    private val hoverReveal = HoverReveal(cellToolbar) { isSelected }

    // See the class doc comment's SCROLL section -- getPreferredSize()
    // reports the Editor's actual visual content height instead of the
    // (now scrollbar-less, otherwise arbitrarily-sized) Editor component's
    // own notion of preferred size.
    private val editorHeightHost = object : JPanel(BorderLayout()) {
        override fun getPreferredSize(): Dimension {
            val natural = super.getPreferredSize()
            return Dimension(natural.width, contentHeightPx())
        }
    }.apply { add(editor.component, BorderLayout.CENTER) }

    val component: JComponent = JPanel(BorderLayout()).apply {
        add(executionCountLabel, BorderLayout.WEST)
        add(cellToolbar, BorderLayout.NORTH)
        add(editorHeightHost, BorderLayout.CENTER)
        add(outputScrollPane, BorderLayout.SOUTH)
        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) = onSelect(cellId)
        })
    }

    init {
        // Every component whose bounds the user would consider "still
        // hovering this cell" -- see HoverReveal's own doc comment for why
        // missing one here reintroduces flicker at that specific boundary.
        hoverReveal.watch(component, executionCountLabel, cellToolbar, editorHeightHost, editor.component, outputScrollPane)
    }

    var isRunning: Boolean = false
        private set

    private var isSelected: Boolean = false

    /** Must be called on Dispatchers.EDT -- touches Swing components. */
    fun setRunning(running: Boolean) {
        isRunning = running
        statusLabel.text = if (running) "running..." else ""
        executionCountLabel.text = executionCountText(running)
    }

    /**
     * Roadmap (e2), point 4: [NotebookEditorPanel] calls this for every cell
     * on every [dev.jupyterspike.application.controller.NotebookUiState]
     * emission, telling it whether it's the one in
     * [dev.jupyterspike.application.controller.NotebookUiState.selectedCell]
     * -- drives [hoverReveal]'s pinned-visible state (see that class's doc
     * comment). The visible "this cell is selected" border/frame chrome
     * lives in [NotebookEditorPanel], not here -- this view only owns what's
     * inside the cell itself.
     */
    fun setSelected(selected: Boolean) {
        isSelected = selected
        hoverReveal.refresh()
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

    /** Test-only: the live content height [editorHeightHost] reports, without reaching into the Editor itself -- see the class doc comment's SCROLL section. */
    internal val contentHeight: Int get() = editorHeightHost.preferredSize.height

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

    private fun executionCountText(running: Boolean): String = when {
        running -> "[*]"
        lastExecutionCount != null -> "[${lastExecutionCount!!.value}]"
        else -> "[ ]"
    }

    /**
     * Wrap-aware content height in pixels -- see the class doc comment's
     * SCROLL section. [Editor.offsetToVisualPosition] maps the last offset
     * in the document to its VISUAL line (post-wrap), which is what
     * [editorHeightHost] needs; [com.intellij.openapi.editor.Document.getLineCount]
     * would undercount whenever soft wrap has split a logical line into
     * more than one visual row.
     */
    private fun contentHeightPx(): Int {
        val visualEndLine = editor.offsetToVisualPosition(editor.document.textLength).line
        return (visualEndLine + 1) * editor.lineHeight + JBUI.scale(EDITOR_VERTICAL_PADDING)
    }

    private fun updateContentHeight() {
        editorHeightHost.revalidate()
        editorHeightHost.repaint()
    }

    private companion object {
        const val LANGUAGE_EXTENSION = "py"
        const val OUTPUT_HEIGHT = 80
        const val DEBOUNCE_MS = 400
        const val EDITOR_VERTICAL_PADDING = 8
        const val EXECUTION_LABEL_WIDTH = 48
        val URL_PATTERN = Regex("""https?://[^\s<>"']+""")
    }
}
