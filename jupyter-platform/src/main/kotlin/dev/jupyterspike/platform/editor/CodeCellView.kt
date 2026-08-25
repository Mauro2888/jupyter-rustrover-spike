package dev.jupyterspike.platform.editor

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
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextArea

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
    private val outputArea = JTextArea().apply {
        isEditable = false
        rows = OUTPUT_ROWS
        border = JBUI.Borders.empty(4)
    }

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
        outputArea.append(text)
    }

    /** Read-only, for tests to verify accumulated output without reaching into Swing internals. */
    val outputText: String get() = outputArea.text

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

    private companion object {
        const val LANGUAGE_EXTENSION = "py"
        const val OUTPUT_ROWS = 4
        const val OUTPUT_HEIGHT = 80
        val RUNNING_BORDER = BorderFactory.createLineBorder(JBColor.ORANGE, 2)
    }
}
