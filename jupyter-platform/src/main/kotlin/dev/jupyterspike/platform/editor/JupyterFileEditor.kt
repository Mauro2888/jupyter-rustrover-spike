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
import dev.jupyterspike.application.controller.KernelUiState
import dev.jupyterspike.application.controller.NotebookController
import dev.jupyterspike.application.controller.NotebookIntent
import dev.jupyterspike.application.kernel.ExecutionEvent
import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelSpec
import dev.jupyterspike.application.usecase.LoadNotebook
import dev.jupyterspike.application.usecase.ShutdownKernel
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.Source
import dev.jupyterspike.platform.repository.IntellijNotebookRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.BorderLayout
import java.beans.PropertyChangeListener
import java.io.Closeable
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * [FileEditor] for .ipynb -- this is where the three pieces that were each
 * built and tested in isolation actually meet: native code cell editors
 * (porting plan PR 5), the [NotebookController] MVI state holder
 * (jupyter-application, PR 6), and a real kernel transport
 * ([KernelGateway], jupyter-infrastructure PR 3). This wiring is NOT itself
 * a numbered PR in the plan -- it precedes/enables the plan's later PRs
 * (7's JCEF output, 8's streaming reducer), it doesn't follow them.
 *
 * It never touches [VirtualFile] itself; loading goes through [loadNotebook]
 * (jupyter-application) -> [IntellijNotebookRepository] -- see PR 4's "Do
 * not make the UI directly mutate VirtualFile", still true here.
 *
 * EDITING (closes part of the gap left by PR 5, which built the native
 * Editors but left them unused for editing): a [CodeCellView]'s edits flow
 * to `NotebookIntent.UpdateSource` (debounced, see [CodeCellView]), which
 * mutates [NotebookController]'s in-memory state. Persisting that edit (a
 * dirty flag, an explicit Save) is a separate follow-up, not part of this
 * change -- nothing here writes to [file] yet.
 *
 * Lazy kernel start: [kernelGateway] is real (JupyterKernelGateway,
 * constructed by [JupyterFileEditorProvider]), so starting it costs a real
 * Python process. Opening a file must not pay that cost just to look at a
 * notebook -- [ensureKernelStarted] only dispatches StartKernel the first
 * time a Run/Interrupt actually needs a kernel, same "ensureKernel" shape
 * the ToolWindow spike already used, now expressed as a controller dispatch
 * instead of a direct use-case call. [kernelStartMutex] exists because two
 * near-simultaneous Run clicks would otherwise both see [KernelUiState.Idle]
 * and both dispatch StartKernel.
 *
 * Threading: [scope] is this editor's own -- notebook loading and
 * ensureKernelStarted's suspend wait run on its Dispatchers.Default, every
 * UI mutation (building [notebookPanel], updating [kernelStateLabel], a
 * cell's running indicator/output text) hops to Dispatchers.EDT first.
 * [scope] is cancelled in [dispose]; the [controller]'s own state/events
 * collectors live on it too, so they stop with everything else -- no
 * orphaned collector after the file closes.
 *
 * Lifecycle (see [dispose]): [notebookPanel] is registered with Disposer
 * against `this` as soon as it's built, so [Disposer.dispose] on this
 * editor cascades into every cell's native Editor via [NotebookEditorPanel].
 * Kernel teardown is separate from that Disposer cascade -- see [dispose].
 */
class JupyterFileEditor(
    private val project: Project,
    private val file: VirtualFile,
    private val loadNotebook: LoadNotebook,
    private val kernelGateway: KernelGateway,
) : UserDataHolderBase(), FileEditor {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val shutdownKernel = ShutdownKernel(kernelGateway)
    private val kernelStartMutex = Mutex()

    // internal, not private: tests drive this editor through the same
    // surface production code uses (runCell()) and need to observe
    // controller state / cell views to verify running-indicator, output
    // text, and post-dispose kernel teardown -- see
    // JupyterFileEditorControllerWiringTest. Never set from outside this
    // class (private set).
    internal var controller: NotebookController? = null
        private set
    internal var notebookPanel: NotebookEditorPanel? = null
        private set
    private var lastKnownKernelId: KernelId? = null

    private val kernelStateLabel = JBLabel("Kernel: ${KernelUiState.Idle.label()}")
    private val runAllButton = JButton("Run All").apply { addActionListener { runAllCells() } }
    private val interruptButton = JButton("Interrupt").apply {
        addActionListener { controller?.dispatch(NotebookIntent.Interrupt) }
    }

    private val contentPanel = JPanel(BorderLayout()).apply {
        add(JBLabel("Loading ${file.name}...", JBLabel.CENTER), BorderLayout.CENTER)
    }

    private val rootPanel = JPanel(BorderLayout()).apply {
        add(
            JPanel().apply {
                add(kernelStateLabel)
                add(runAllButton)
                add(interruptButton)
            },
            BorderLayout.NORTH,
        )
        add(contentPanel, BorderLayout.CENTER)
    }

    init {
        scope.launch {
            val notebook = try {
                loadNotebook(NotebookId(file.path))
            } catch (e: Exception) {
                withContext(Dispatchers.EDT) { showMessage("Failed to load ${file.name}: ${e.message}") }
                return@launch
            }

            val newController = NotebookController(notebook, kernelGateway, IntellijNotebookRepository())

            withContext(Dispatchers.EDT) {
                val panel = NotebookEditorPanel(
                    project,
                    notebook,
                    onRunCell = ::runCell,
                    onSourceChanged = { cellId, text -> controller?.dispatch(NotebookIntent.UpdateSource(cellId, Source(text))) },
                )
                Disposer.register(this@JupyterFileEditor, panel)
                notebookPanel = panel
                controller = newController

                contentPanel.removeAll()
                contentPanel.add(JBScrollPane(panel), BorderLayout.CENTER)
                contentPanel.revalidate()
                contentPanel.repaint()
            }

            observeController(newController)
        }
    }

    internal fun runCell(cellId: CellId) {
        scope.launch {
            ensureKernelStarted()
            controller?.dispatch(NotebookIntent.ExecuteCell(cellId))
        }
    }

    /** Notebook-level Run All (next to Interrupt) -- see [NotebookIntent.ExecuteAll] for the stop-on-error/single-flight semantics; this method only does the same lazy-kernel-start dance [runCell] does before dispatching. */
    internal fun runAllCells() {
        scope.launch {
            ensureKernelStarted()
            controller?.dispatch(NotebookIntent.ExecuteAll)
        }
    }

    private suspend fun ensureKernelStarted() {
        val controller = controller ?: return
        kernelStartMutex.withLock {
            if (controller.state.value.kernelState is KernelUiState.Idle) {
                controller.dispatch(NotebookIntent.StartKernel(KernelSpec(name = "python3")))
                withTimeoutOrNull(KERNEL_START_TIMEOUT_MS) {
                    controller.state.first {
                        it.kernelState !is KernelUiState.Idle && it.kernelState !is KernelUiState.Starting
                    }
                }
            }
        }
    }

    private fun observeController(controller: NotebookController) {
        scope.launch {
            controller.state.collect { uiState ->
                val kernelState = uiState.kernelState
                if (kernelState is KernelUiState.Ready) lastKnownKernelId = kernelState.kernelId
                if (kernelState is KernelUiState.Busy) lastKnownKernelId = kernelState.kernelId

                withContext(Dispatchers.EDT) {
                    kernelStateLabel.text = "Kernel: ${kernelState.label()}"
                    notebookPanel?.codeCellViews?.forEach { (cellId, view) ->
                        view.setRunning(cellId in uiState.executingCells)
                    }
                }
            }
        }
        scope.launch {
            controller.events.collect { (cellId, event) ->
                val text = event.toOutputText()
                withContext(Dispatchers.EDT) { notebookPanel?.codeCellViews?.get(cellId)?.appendOutput(text) }
            }
        }
    }

    private fun showMessage(text: String) {
        contentPanel.removeAll()
        contentPanel.add(JBLabel(text, JBLabel.CENTER), BorderLayout.CENTER)
        contentPanel.revalidate()
        contentPanel.repaint()
    }

    override fun getComponent(): JComponent = rootPanel
    override fun getPreferredFocusedComponent(): JComponent = notebookPanel?.preferredFocusedComponent ?: rootPanel
    override fun getName(): String = "Jupyter Notebook"

    override fun getState(level: FileEditorStateLevel): FileEditorState = FileEditorState.INSTANCE
    override fun setState(state: FileEditorState) {}

    // Not yet true even after an edit -- there is no dirty flag/Save wired up
    // yet, that's a separate follow-up. isModified() must become real before
    // that follow-up ships, otherwise the IDE would let a tab with unsaved
    // in-memory edits close without warning.
    override fun isModified(): Boolean = false
    override fun isValid(): Boolean = file.isValid

    // No event to fire yet either -- see isModified()'s comment.
    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}

    override fun getFile(): VirtualFile = file

    /**
     * Two independent lifetimes, deliberately not run on the same scope:
     * [scope] (this editor's own UI/collectors/load work) is cancelled
     * immediately and synchronously -- dispose() must not block whoever
     * called it (often EDT, e.g. closing a tab), and there is nothing left
     * to observe once this editor is gone anyway.
     *
     * Kernel teardown is real I/O (process destroy + wait) that must not
     * block that same caller either, but it DOES need to finish in a
     * specific order to avoid the exact hazard called out for this wiring:
     * shutting down a kernel while an execute is still in flight. That
     * order -- cancel the controller's in-flight work first, wait for it,
     * only then shut down -- needs its own scope, separate from [scope],
     * because [scope] is already being cancelled above and a coroutine
     * launched on an already-cancelled scope never runs at all.
     *
     * [NotebookController.close] cancels and joins the controller's own
     * scope, which runs handleExecuteCell's `finally` (clears
     * executingCells) before returning -- so by the time ShutdownKernel
     * runs, nothing is still executing against this kernel.
     * [KernelGateway.close] (via the Closeable this module already treats
     * JupyterKernelGateway as, see the ToolWindow) is the final safety net:
     * idempotent, so calling it even after a successful ShutdownKernel is
     * harmless, and it's what actually guarantees no orphaned process if
     * ShutdownKernel itself never got a chance to run (e.g. the kernel was
     * never started, `lastKnownKernelId` is null, and there's nothing else
     * that would reap it).
     */
    override fun dispose() {
        scope.cancel()

        val controller = controller
        val kernelId = lastKnownKernelId
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            controller?.close()
            kernelId?.let { id -> runCatching { shutdownKernel(id) } }
            runCatching { (kernelGateway as? Closeable)?.close() }
        }
    }

    private fun KernelUiState.label(): String = when (this) {
        KernelUiState.Idle -> "idle"
        KernelUiState.Starting -> "starting"
        is KernelUiState.Ready -> "ready"
        is KernelUiState.Busy -> "busy"
        KernelUiState.Dead -> "dead"
    }

    private fun ExecutionEvent.toOutputText(): String = when (this) {
        is ExecutionEvent.Started -> "--- run ---\n"
        is ExecutionEvent.Stream -> text
        is ExecutionEvent.Result -> "$text\n"
        is ExecutionEvent.DisplayData -> "[$mimeType, ${data.length} bytes]\n"
        is ExecutionEvent.Error -> "$name: $value\n"
        is ExecutionEvent.Completed -> "--- done ---\n\n"
    }

    private companion object {
        const val KERNEL_START_TIMEOUT_MS = 15_000L
    }
}
