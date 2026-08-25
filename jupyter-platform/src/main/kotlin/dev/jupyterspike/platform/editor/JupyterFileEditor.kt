package dev.jupyterspike.platform.editor

import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorLocation
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import dev.jupyterspike.application.usecase.LoadNotebook
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.MarkdownCell
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.RawCell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.JTextArea

/**
 * Placeholder [FileEditor] for .ipynb: a read-only, textual rendering of the
 * parsed [Notebook] -- native per-cell editors are PR 5. It never touches
 * [VirtualFile] itself; all I/O goes through [LoadNotebook] (jupyter-
 * application), which in turn goes through
 * [dev.jupyterspike.platform.repository.IntellijNotebookRepository] --
 * see the porting plan's PR 4 "Do not make the UI directly mutate
 * VirtualFile."
 *
 * Save strategy (this PR has no editing, so there is nothing to save yet):
 * once PR 5 adds cell editing, saves should be explicit/debounced -- driven
 * by a document-change signal collapsed onto a delay/conflate, or an
 * explicit save action -- never a VFS write per keystroke. This editor's own
 * lifecycle already demonstrates the shape that will need: a single
 * [scope] owned by and cancelled with this editor, not one coroutine per
 * keystroke.
 */
class JupyterFileEditor(
    private val file: VirtualFile,
    private val loadNotebook: LoadNotebook,
) : UserDataHolderBase(), FileEditor {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val textArea = JTextArea().apply {
        isEditable = false
        border = JBUI.Borders.empty(8)
        text = "Loading ${file.name}..."
    }

    private val scrollPane = JBScrollPane(textArea)

    init {
        scope.launch {
            val rendered = try {
                render(loadNotebook(NotebookId(file.path)))
            } catch (e: Exception) {
                "Failed to load ${file.name}: ${e.message}"
            }
            withContext(Dispatchers.EDT) { textArea.text = rendered }
        }
    }

    private fun render(notebook: Notebook): String = buildString {
        notebook.cells.forEachIndexed { index, cell ->
            val kind = when (cell) {
                is CodeCell -> "code"
                is MarkdownCell -> "markdown"
                is RawCell -> "raw"
            }
            append("--- cell $index [$kind] ---\n")
            append(cell.source.text)
            append("\n\n")
        }
    }

    override fun getComponent(): JComponent = scrollPane
    override fun getPreferredFocusedComponent(): JComponent = textArea
    override fun getName(): String = "Jupyter Notebook"

    override fun getState(level: FileEditorStateLevel): FileEditorState = FileEditorState.INSTANCE
    override fun setState(state: FileEditorState) {}

    override fun isModified(): Boolean = false
    override fun isValid(): Boolean = file.isValid

    // Read-only placeholder never changes isModified()/isValid(), so there is
    // never an event to fire -- no listener bookkeeping needed until PR 5.
    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}

    override fun getFile(): VirtualFile = file

    override fun dispose() {
        scope.cancel()
    }
}
