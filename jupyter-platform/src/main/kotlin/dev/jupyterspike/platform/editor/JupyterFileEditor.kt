package dev.jupyterspike.platform.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.FileEditorStateLevel
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import dev.jupyterspike.application.controller.CellType
import dev.jupyterspike.application.controller.KernelUiState
import dev.jupyterspike.application.controller.MoveDirection
import dev.jupyterspike.application.controller.NotebookController
import dev.jupyterspike.application.controller.NotebookIntent
import dev.jupyterspike.application.kernel.ExecutionEvent
import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelSpec
import dev.jupyterspike.application.usecase.LoadNotebook
import dev.jupyterspike.application.usecase.ShutdownKernel
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CodeCell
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
import java.beans.PropertyChangeSupport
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
 * It never touches [VirtualFile] itself; loading and saving go through
 * [loadNotebook]/`NotebookIntent.Save` (jupyter-application) ->
 * [IntellijNotebookRepository] -- see PR 4's "Do not make the UI directly
 * mutate VirtualFile", still true even with editing/saving wired up now.
 *
 * EDITING/SAVING (closes the gap left by PR 4/PR 5: PR 4 planned save
 * behavior, PR 5 built the native Editors but left them unused for editing;
 * neither was ever finished): a [CodeCellView]'s edits flow to
 * `NotebookIntent.UpdateSource` (debounced, see [CodeCellView]), an explicit
 * **Save Notebook** button dispatches `NotebookIntent.Save`, and
 * [isModified] reports [dev.jupyterspike.application.controller.NotebookUiState.isDirty]
 * so the IDE's own modified-indicator/close-tab-with-unsaved-changes
 * handling see the right thing.
 *
 * NOT wired to the IDE's own Ctrl+S/Cmd+S: decompiled bytecode of this
 * pinned platform's actual default keymap binding (`SaveAll`, not
 * `SaveDocument` -- verified in `keymaps/$default.xml`) shows it calls
 * `FileDocumentManager.saveAllDocuments()`, which only touches Documents
 * registered against a [VirtualFile]. Every [CodeCellView]'s Document is
 * deliberately NOT VirtualFile-backed (cell content lives in the domain
 * [dev.jupyterspike.domain.Notebook], not on disk, until Save runs) --
 * structurally, native Ctrl+S/Cmd+S can never reach this editor's save path.
 * [saveShortcutAction] below is a best-effort local override riding the same
 * physical keystroke (`registerCustomShortcutSet` on [rootPanel], scoped to
 * this editor's focus tree) -- it is NOT guaranteed across all focus states,
 * unlike the Save Notebook button, which always works.
 *
 * EXTERNAL CHANGES: a [BulkFileListener] on `VirtualFileManager.VFS_CHANGES`
 * (see [handleExternalChange]) reloads [file] when it changes on disk
 * outside the IDE, but only if there is no pending local edit
 * ([dev.jupyterspike.application.controller.NotebookUiState.isDirty]) and
 * the cell structure is unchanged (see [handleExternalChange]'s own doc
 * comment for both limits) -- otherwise it warns via
 * [externalChangeWarningLabel] instead of silently overwriting or silently
 * doing nothing.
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
    private val changeSupport = PropertyChangeSupport(this)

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
    private var lastFiredDirty = false

    // Set for the duration of our own Save (see saveNotebook()) so the VFS
    // listener below doesn't treat the write it *causes* as an external
    // change. Not perfectly race-proof against every possible interleaving,
    // but the VFS_CHANGES event for a writeAction we ourselves triggered
    // fires synchronously, nested inside that same writeAction call, which
    // is well inside this flag's window.
    @Volatile
    private var savingInFlight = false

    private val kernelStateLabel = JBLabel("Kernel: ${KernelUiState.Idle.label()}")
    // Icon-only (roadmap (f)) -- see CodeCellView.cellToolbar's doc comment
    // for why plain JButton over ActionButton (no real AnAction behind any
    // of these three), and PLAN.md's (f) entry for how AllIcons.Actions.RunAll/
    // MenuSaveall/Suspend were verified against this pinned build's
    // decompiled app-client.jar rather than assumed.
    private val runAllButton = JButton(AllIcons.Actions.RunAll).apply { toolTipText = "Run All"; addActionListener { runAllCells() } }
    private val saveButton = JButton(AllIcons.Actions.MenuSaveall).apply { toolTipText = "Save Notebook"; addActionListener { saveNotebook() } }
    private val interruptButton = JButton(AllIcons.Actions.Suspend).apply {
        toolTipText = "Interrupt"
        addActionListener { controller?.dispatch(NotebookIntent.Interrupt) }
    }

    // Roadmap (e2), point 4 revises (c)'s original choice here: (c) always
    // appended at the tail because selectedCell was never set by anything
    // except InsertCell itself, so "insert after selection" would have been
    // a control whose behavior looked arbitrary to a user with no way to
    // move that selection. Selection is now wired to click/Tab-focus (see
    // CodeCellView/MarkdownCellView's onSelect), so "insert after the
    // currently selected cell" is a real, predictable behavior -- falls
    // back to appending at the tail when nothing is selected (a fresh
    // notebook, or before the user has clicked into any cell yet), same
    // policy (c) already had for that case.
    private val addCodeCellButton = JButton("+ Code Cell").apply {
        addActionListener { controller?.dispatch(NotebookIntent.InsertCell(afterCellId = insertAfterId(), type = CellType.CODE)) }
    }
    private val addMarkdownCellButton = JButton("+ Markdown Cell").apply {
        addActionListener { controller?.dispatch(NotebookIntent.InsertCell(afterCellId = insertAfterId(), type = CellType.MARKDOWN)) }
    }

    private fun insertAfterId(): CellId? =
        controller?.state?.value?.let { it.selectedCell ?: it.notebook.cells.lastOrNull()?.id }

    // Best-effort local Ctrl+S/Cmd+S -- see the class doc comment for why
    // this can never be the *only* way to save. Bound in init{} to whatever
    // shortcut the active keymap currently resolves for the "SaveAll" action
    // id (the one Ctrl+S/Cmd+S is actually bound to by default, verified via
    // decompiled keymap XML -- not "SaveDocument", which is a different,
    // unbound-by-default action), so this tracks the user's actual keymap
    // instead of hardcoding a keystroke.
    private val saveShortcutAction = object : AnAction() {
        override fun actionPerformed(e: AnActionEvent) = saveNotebook()
    }

    // Internal, not private: tests assert on visibility/text directly (no
    // Swing-tree-walking helper exists for this in this module, and adding
    // one just for a single label would be more code than the assertion
    // itself) -- see JupyterFileEditorControllerWiringTest.
    internal val externalChangeWarningLabel = JBLabel("").apply {
        isVisible = false
        foreground = JBColor.RED
    }

    private val contentPanel = JPanel(BorderLayout()).apply {
        add(JBLabel("Loading ${file.name}...", JBLabel.CENTER), BorderLayout.CENTER)
    }

    // Notebook-level controls (roadmap (e1): "a defined place for controls" --
    // structural only, not the toolbar's look. Run All/Save/Interrupt live
    // here today; (c)'s "insert cell" control is the next thing that goes in
    // this panel, not a new one -- (e2) is what may later swap this JPanel
    // for a real ActionToolbar/icons, that's a look-and-feel change, not a
    // placement one.
    private val notebookToolbar = JPanel().apply {
        add(kernelStateLabel)
        add(runAllButton)
        add(saveButton)
        add(interruptButton)
        add(addCodeCellButton)
        add(addMarkdownCellButton)
    }

    private val rootPanel = JPanel(BorderLayout()).apply {
        add(
            JPanel(BorderLayout()).apply {
                add(notebookToolbar, BorderLayout.NORTH)
                add(externalChangeWarningLabel, BorderLayout.SOUTH)
            },
            BorderLayout.NORTH,
        )
        add(contentPanel, BorderLayout.CENTER)
    }

    init {
        ActionManager.getInstance().getAction("SaveAll")?.shortcutSet?.let { shortcuts ->
            saveShortcutAction.registerCustomShortcutSet(shortcuts, rootPanel, this)
        }

        // BulkFileListener/VFS_CHANGES verified against this pinned
        // platform's actual decompiled classes (util-8.jar), not assumed --
        // same discipline as the rest of this module's IntelliJ SDK usage.
        // connect(this) ties the subscription's lifetime to this editor's
        // own Disposable, same as everything else here -- no separate
        // teardown needed in dispose().
        project.messageBus.connect(this).subscribe(
            VirtualFileManager.VFS_CHANGES,
            object : BulkFileListener {
                override fun after(events: List<VFileEvent>) {
                    if (savingInFlight) return
                    if (events.none { it is VFileContentChangeEvent && it.file == file }) return
                    handleExternalChange()
                }
            },
        )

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
                    onDeleteCell = { cellId -> controller?.dispatch(NotebookIntent.DeleteCell(cellId)) },
                    onMoveCell = { cellId, direction -> controller?.dispatch(NotebookIntent.MoveCell(cellId, direction)) },
                    onSelectCell = { cellId -> controller?.dispatch(NotebookIntent.SelectCell(cellId)) },
                    onRunAndSelectNext = ::runCellAndSelectNext,
                    onRunAndInsertBelow = ::runCellAndInsertBelow,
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

    /**
     * Roadmap (f), Shift+Enter: runs [cellId] like [runCell] does, and
     * (independently, not waiting for the run to finish -- real Jupyter
     * moves the selection immediately, the execution itself happens in the
     * background) moves [NotebookIntent.SelectCell] to the next cell in
     * notebook order, or -- if [cellId] is already the last cell --
     * dispatches [NotebookIntent.InsertCell] at the tail instead (Jupyter's
     * own choice for Shift+Enter on the last cell, picked here too: it's
     * the more useful default for the "type a cell, run it, keep going"
     * workflow this codebase's confirmed real usage matches -- see PLAN.md).
     * `InsertCell` already sets the new cell as selected on its own (see
     * `NotebookController.handleInsertCell`), so there is nothing left to
     * do in that branch beyond dispatching it.
     */
    internal fun runCellAndSelectNext(cellId: CellId) {
        runCell(cellId)
        val ctrl = controller ?: return
        val cells = ctrl.state.value.notebook.cells
        val index = cells.indexOfFirst { it.id == cellId }
        if (index == -1) return
        if (index == cells.lastIndex) {
            ctrl.dispatch(NotebookIntent.InsertCell(afterCellId = cellId, type = CellType.CODE))
        } else {
            ctrl.dispatch(NotebookIntent.SelectCell(cells[index + 1].id))
        }
    }

    /**
     * Roadmap (f), Alt+Shift+Enter (see [CodeCellView.registerRunShortcuts]
     * for why not Alt+Enter): runs [cellId] like [runCell], and
     * unconditionally inserts a fresh cell right after it -- unlike
     * [runCellAndSelectNext], always inserts even when [cellId] isn't last,
     * matching Jupyter's own "run and insert below" gesture rather than
     * "run and select next existing cell".
     */
    internal fun runCellAndInsertBelow(cellId: CellId) {
        runCell(cellId)
        controller?.dispatch(NotebookIntent.InsertCell(afterCellId = cellId, type = CellType.CODE))
    }

    /**
     * Dispatches `NotebookIntent.Save` and waits for it to actually land
     * (via `NotebookUiState.saveVersion` bumping -- not `!isDirty`: if
     * nothing was dirty when this is called, `state.first { !it.isDirty }`
     * would resolve immediately against the *already-true* old value and
     * never actually observe this particular save completing) before
     * clearing [savingInFlight]. That window is what keeps the VFS listener
     * from mistaking our own write for an external one -- see
     * [savingInFlight]'s doc comment.
     */
    internal fun saveNotebook() {
        scope.launch {
            val ctrl = controller ?: return@launch
            val versionBefore = ctrl.state.value.saveVersion
            savingInFlight = true
            try {
                ctrl.dispatch(NotebookIntent.Save)
                withTimeoutOrNull(SAVE_TIMEOUT_MS) { ctrl.state.first { it.saveVersion != versionBefore } }
            } finally {
                savingInFlight = false
            }
        }
    }

    /**
     * The .ipynb changed on disk outside the IDE. Two independent things can
     * block a reload, each shown to the user rather than silently dropped:
     * - a pending local edit ([dev.jupyterspike.application.controller.NotebookUiState.isDirty])
     *   -- never overwritten, see [NotebookIntent.ReloadFromDisk]'s own
     *   guard, which this checks again before even bothering to load from
     *   disk (belt and suspenders, same reasoning as that intent's doc
     *   comment).
     * - a structural change (cells added/removed/reordered externally) --
     *   [NotebookEditorPanel] itself can now reflect a changed cell list (see
     *   [NotebookEditorPanel.updateCells], roadmap (e1)), but there is still
     *   no [NotebookIntent] that reloads a *structurally* different notebook
     *   from disk, only [NotebookIntent.ReloadFromDisk]'s same-cell-list
     *   case. Declared out of scope here too, not silently ignored: the user
     *   sees why nothing happened.
     */
    private fun handleExternalChange() {
        scope.launch {
            val ctrl = controller ?: return@launch
            val current = ctrl.state.value
            if (current.isDirty) {
                withContext(Dispatchers.EDT) {
                    showExternalChangeWarning("Notebook modificato esternamente -- ignorato: ci sono modifiche locali non salvate.")
                }
                return@launch
            }

            val fresh = runCatching { loadNotebook(NotebookId(file.path)) }.getOrNull() ?: return@launch
            if (fresh.cells.map { it.id } != current.notebook.cells.map { it.id }) {
                withContext(Dispatchers.EDT) {
                    showExternalChangeWarning(
                        "Notebook modificato esternamente in modo strutturale (celle aggiunte/rimosse/riordinate) -- " +
                            "non ricaricato: fuori scope per questa versione, riapri il file per vedere le modifiche.",
                    )
                }
                return@launch
            }

            ctrl.dispatch(NotebookIntent.ReloadFromDisk(fresh))
            withContext(Dispatchers.EDT) {
                fresh.cells.forEach { cell ->
                    if (cell is CodeCell) notebookPanel?.codeCellViews?.get(cell.id)?.setSource(cell.source.text)
                }
            }
        }
    }

    private fun showExternalChangeWarning(text: String) {
        externalChangeWarningLabel.text = text
        externalChangeWarningLabel.isVisible = true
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
                    // No-op unless uiState.notebook's cell list actually
                    // changed since the last emission -- see
                    // NotebookEditorPanel.updateCells's own guard.
                    notebookPanel?.updateCells(uiState.notebook)
                    // setSelectedCell/setExecutingCells have their own,
                    // separate no-op guards (see NotebookEditorPanel) -- both
                    // are cheap (border swap only) even when they do run, no
                    // need to gate the calls themselves here.
                    notebookPanel?.setSelectedCell(uiState.selectedCell)
                    notebookPanel?.setExecutingCells(uiState.executingCells)
                    notebookPanel?.codeCellViews?.forEach { (cellId, view) ->
                        view.setRunning(cellId in uiState.executingCells)
                    }
                }

                // Push-based, not polled: FileEditor.isModified() itself
                // just reads controller.state.value.isDirty live (see
                // below), but the IDE's tab-asterisk/close-warning UI only
                // re-checks isModified() in response to a PROP_MODIFIED
                // property-change event, not on a timer -- without firing
                // this, the asterisk would never appear until something else
                // happened to trigger a re-check.
                if (uiState.isDirty != lastFiredDirty) {
                    lastFiredDirty = uiState.isDirty
                    withContext(Dispatchers.EDT) {
                        // FileEditor.PROP_MODIFIED is exposed to Java as a
                        // static `getPropModified()` on the interface itself
                        // (verified via decompiled bytecode -- no nested
                        // Companion class exists for this interface in this
                        // pinned build), which Kotlin does not surface as a
                        // `FileEditor.PROP_MODIFIED` property reference --
                        // call the accessor directly instead.
                        changeSupport.firePropertyChange(FileEditor.getPropModified(), !uiState.isDirty, uiState.isDirty)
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

    override fun isModified(): Boolean = controller?.state?.value?.isDirty ?: false
    override fun isValid(): Boolean = file.isValid

    override fun addPropertyChangeListener(listener: PropertyChangeListener) = changeSupport.addPropertyChangeListener(listener)
    override fun removePropertyChangeListener(listener: PropertyChangeListener) = changeSupport.removePropertyChangeListener(listener)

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
        const val SAVE_TIMEOUT_MS = 10_000L
    }
}
