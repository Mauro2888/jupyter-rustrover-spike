package dev.jupyterspike.platform.editor

import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import dev.jupyterspike.application.usecase.LoadNotebook
import dev.jupyterspike.domain.NotebookId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.beans.PropertyChangeListener
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * [FileEditor] for .ipynb: a [NotebookEditorPanel] with a real native
 * [com.intellij.openapi.editor.Editor] per code cell (porting plan, PR 5).
 * It never touches [VirtualFile] itself; all I/O goes through [LoadNotebook]
 * (jupyter-application) -> [dev.jupyterspike.platform.repository.IntellijNotebookRepository]
 * -- see PR 4's "Do not make the UI directly mutate VirtualFile", still true
 * here even though cells are now individually editable: nothing in this
 * class writes to [file] or calls SaveNotebook. That wiring, and the save
 * strategy note below, is PR 6+.
 *
 * Cell insertion/deletion/reordering is out of scope for this PR -- see
 * [NotebookEditorPanel]'s doc comment.
 *
 * Save strategy (still no save use case wired up, so still nothing writes):
 * once wired, saves should be explicit/debounced -- driven by a
 * document-change signal collapsed onto a delay/conflate, or an explicit
 * save action -- never a VFS write per keystroke. [scope] is owned by and
 * cancelled with this editor, not one coroutine per keystroke.
 *
 * Lifecycle: [notebookPanel] is registered with Disposer against `this` as
 * soon as it's built, so [Disposer.dispose] on this editor cascades into
 * every cell's native Editor via [NotebookEditorPanel] -- see that class for
 * the rest of the ownership chain. All UI mutation happens on
 * Dispatchers.EDT, the notebook load itself on [scope]'s Dispatchers.Default
 * -- never runBlocking from an action.
 */
class JupyterFileEditor(
    private val project: Project,
    private val file: VirtualFile,
    private val loadNotebook: LoadNotebook,
) : UserDataHolderBase(), FileEditor {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val rootPanel = JPanel(BorderLayout()).apply {
        add(JBLabel("Loading ${file.name}...", JBLabel.CENTER), BorderLayout.CENTER)
    }

    private var notebookPanel: NotebookEditorPanel? = null

    init {
        scope.launch {
            val notebook = try {
                loadNotebook(NotebookId(file.path))
            } catch (e: Exception) {
                withContext(Dispatchers.EDT) { showMessage("Failed to load ${file.name}: ${e.message}") }
                return@launch
            }

            withContext(Dispatchers.EDT) {
                val panel = NotebookEditorPanel(project, notebook)
                Disposer.register(this@JupyterFileEditor, panel)
                notebookPanel = panel

                rootPanel.removeAll()
                rootPanel.add(JBScrollPane(panel), BorderLayout.CENTER)
                rootPanel.revalidate()
                rootPanel.repaint()
            }
        }
    }

    private fun showMessage(text: String) {
        rootPanel.removeAll()
        rootPanel.add(JBLabel(text, JBLabel.CENTER), BorderLayout.CENTER)
        rootPanel.revalidate()
        rootPanel.repaint()
    }

    override fun getComponent(): JComponent = rootPanel
    override fun getPreferredFocusedComponent(): JComponent = notebookPanel?.preferredFocusedComponent ?: rootPanel
    override fun getName(): String = "Jupyter Notebook"

    override fun getState(level: FileEditorStateLevel): FileEditorState = FileEditorState.INSTANCE
    override fun setState(state: FileEditorState) {}

    override fun isModified(): Boolean = false
    override fun isValid(): Boolean = file.isValid

    // No edit ever changes isModified()/isValid() yet (no save wiring), so
    // there is never an event to fire -- no listener bookkeeping needed
    // until saving lands.
    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}

    override fun getFile(): VirtualFile = file

    override fun dispose() {
        scope.cancel()
    }
}
