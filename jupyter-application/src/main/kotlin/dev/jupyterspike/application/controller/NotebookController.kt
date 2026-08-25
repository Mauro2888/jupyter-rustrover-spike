package dev.jupyterspike.application.controller

import dev.jupyterspike.application.kernel.ExecuteRequest
import dev.jupyterspike.application.kernel.ExecutionEvent
import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.usecase.ExecuteCell as ExecuteCellUseCase
import dev.jupyterspike.application.usecase.InterruptKernel
import dev.jupyterspike.application.usecase.SaveNotebook
import dev.jupyterspike.application.usecase.StartKernel as StartKernelUseCase
import dev.jupyterspike.domain.Cell
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.MarkdownCell
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookRepository
import dev.jupyterspike.domain.RawCell
import dev.jupyterspike.domain.Source
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * MVI/UDF state holder for one notebook (porting plan, PR 6). Translates
 * every [NotebookIntent] into the matching jupyter-application use case
 * (all already existing from PR 2) and folds the result into [state].
 *
 * Threading: [dispatch] is called from whatever thread the caller is on --
 * once the UI is wired up (PR 8+), that will often be EDT. [dispatch] itself
 * never suspends: it either mutates [state] synchronously (SelectCell, pure
 * state, no use case involved) or launches onto [scope] and returns
 * immediately. [scope] is this controller's own
 * `SupervisorJob() + Dispatchers.Default`, never the caller's -- a slow
 * kernel round trip must not block whoever called dispatch(), and
 * Dispatchers.Default (not IO) because the actual blocking work (ZMQ) is
 * already isolated onto its own thread inside JupyterKernelGateway
 * (jupyter-infrastructure); nothing this controller does is I/O-blocking on
 * the calling thread. SupervisorJob so one intent's failure (e.g. a gateway
 * exception) can't cancel a sibling intent's in-flight coroutine -- see the
 * concurrent-execution test.
 *
 * [close] cancels [scope] and waits for it -- for tests and for whoever owns
 * this controller's lifecycle to shut it down deterministically. It's the
 * only suspend function here on purpose: it's a lifecycle operation, not
 * something dispatched from a UI action.
 */
class NotebookController(
    initialNotebook: Notebook,
    kernelGateway: KernelGateway,
    notebookRepository: NotebookRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val executeCell = ExecuteCellUseCase(kernelGateway)
    private val startKernel = StartKernelUseCase(kernelGateway)
    private val interruptKernel = InterruptKernel(kernelGateway)
    private val saveNotebook = SaveNotebook(notebookRepository)

    private val _state = MutableStateFlow(
        NotebookUiState(
            notebook = initialNotebook,
            selectedCell = null,
            executingCells = emptySet(),
            kernelState = KernelUiState.Idle,
        ),
    )
    val state: StateFlow<NotebookUiState> = _state.asStateFlow()

    // TEMPORARY, pre-PR-8 escape hatch: applying Stream/Result/Error onto the
    // Cell itself needs a real streaming reducer (porting plan, PR 8) that
    // this PR doesn't build. Something still has to let a caller show raw
    // output *now* (this is what wires the native cell editors, PR 5, to
    // this controller for the first time) without that caller re-invoking
    // ExecuteCell itself and running the code twice, and without this
    // controller reaching into IntelliJ Editor/Swing to render anything --
    // that would break the zero-platform-dependency rule this class exists
    // to satisfy. A side-channel SharedFlow of the same events already
    // flowing through executeOneCell's collect is the smallest change
    // that avoids both: the platform layer gets what it needs, this
    // controller's only IntelliJ-facing surface stays these two Flows.
    private val _events = MutableSharedFlow<Pair<CellId, ExecutionEvent>>(extraBufferCapacity = 64)
    val events: SharedFlow<Pair<CellId, ExecutionEvent>> = _events.asSharedFlow()

    // Tracks the in-flight ExecuteAll coroutine (if any) so Interrupt can
    // cancel the *sequence*, not just ask the kernel to interrupt whatever
    // cell happens to be running -- otherwise Interrupt during Run All would
    // stop the current cell and handleExecuteAll would go on to start the
    // next one. Only ExecuteAll writes it; a lone ExecuteCell leaves it
    // untouched, so Interrupt during a single-cell run is still just the
    // kernel interrupt it always was.
    private var runAllJob: Job? = null

    fun dispatch(intent: NotebookIntent) {
        when (intent) {
            is NotebookIntent.SelectCell ->
                _state.update { it.copy(selectedCell = intent.cellId) }

            is NotebookIntent.UpdateSource ->
                handleUpdateSource(intent)

            is NotebookIntent.Save ->
                scope.launch { handleSave() }

            is NotebookIntent.ReloadFromDisk ->
                handleReloadFromDisk(intent)

            is NotebookIntent.ExecuteCell ->
                scope.launch { executeOneCell(intent.cellId) }

            is NotebookIntent.ExecuteAll ->
                runAllJob = scope.launch { handleExecuteAll() }

            is NotebookIntent.Interrupt ->
                scope.launch { handleInterrupt() }

            is NotebookIntent.StartKernel ->
                scope.launch { handleStartKernel(intent) }
        }
    }

    suspend fun close() {
        scope.coroutineContext.job.cancelAndJoin()
    }

    /**
     * Pure state mutation, no repository call -- see [NotebookIntent.UpdateSource].
     * Synchronous like [NotebookIntent.SelectCell], not `scope.launch`, for
     * the same reason: nothing here suspends.
     *
     * The no-op guard (skip entirely if [Source] is unchanged) is the
     * recursion breaker this whole feature depends on: the platform layer
     * (JupyterFileEditor) pushes reloaded-from-disk text into a cell's native
     * Editor via [dev.jupyterspike.platform.editor.CodeCellView.setSource],
     * which fires that Editor's own DocumentListener, which schedules this
     * same intent with the text that was *just* written -- i.e. always
     * identical to what's already in [NotebookUiState.notebook] for that
     * cell. Without this guard that dispatch would still go through,
     * needlessly flip [NotebookUiState.isDirty] back to true right after a
     * reload that's supposed to leave the notebook clean, and (had
     * [dev.jupyterspike.platform.editor.CodeCellView.setSource] not also had
     * its own suppression flag as a second, independent guard) could round-trip
     * back into the Editor again. [Notebook]/[Cell] are data classes, so
     * `it.copy(notebook = current)` below would also be filtered by
     * [MutableStateFlow]'s own conflation even without this check -- but
     * relying on that alone would still flip [NotebookUiState.isDirty],
     * which is exactly the bug this guard exists to prevent.
     */
    private fun handleUpdateSource(intent: NotebookIntent.UpdateSource) {
        val current = _state.value.notebook
        val cell = current.cells.find { it.id == intent.cellId } ?: return
        if (cell.source == intent.source) return

        val updated = current.copy(
            cells = current.cells.map { c -> if (c.id == intent.cellId) c.withSource(intent.source) else c },
        )
        _state.update { it.copy(notebook = updated, isDirty = true) }
    }

    private fun Cell.withSource(source: Source): Cell = when (this) {
        is CodeCell -> copy(source = source)
        is MarkdownCell -> copy(source = source)
        is RawCell -> copy(source = source)
    }

    private suspend fun handleSave() {
        saveNotebook(_state.value.notebook)
        _state.update { it.copy(isDirty = false, saveVersion = it.saveVersion + 1) }
    }

    /**
     * See [NotebookIntent.ReloadFromDisk] -- refuses to run if
     * [NotebookUiState.isDirty] is already true. This is the second,
     * independent guard against silently discarding an unsaved local edit:
     * the platform layer already checks the same flag before it even loads
     * the on-disk copy it would pass here (see JupyterFileEditor), but that
     * check-then-act has its own tiny race window (a keystroke landing
     * between that check and this call) -- this makes the controller itself,
     * the single source of truth for [NotebookUiState.isDirty], refuse to
     * overwrite regardless of what the caller already checked.
     */
    private fun handleReloadFromDisk(intent: NotebookIntent.ReloadFromDisk) {
        if (_state.value.isDirty) return
        _state.update { it.copy(notebook = intent.notebook, isDirty = false) }
    }

    /**
     * Runs every code cell in notebook order, awaiting each one's
     * Completed/Error before starting the next -- `stop_on_error`, the same
     * behavior a normal `execute_request` already gets from the gateway, made
     * explicit here too: the loop breaks on the first cell whose execution
     * reports an Error rather than pressing on with the rest. Cells added or
     * removed from the notebook after this starts aren't picked up -- the
     * cell list is snapshotted once, up front.
     */
    private suspend fun handleExecuteAll() {
        val codeCellIds = _state.value.notebook.cells.filterIsInstance<CodeCell>().map { it.id }
        for (cellId in codeCellIds) {
            val hadError = executeOneCell(cellId)
            if (hadError) break
        }
    }

    /**
     * Shared by both [NotebookIntent.ExecuteCell] and [handleExecuteAll] --
     * single-cell Run and Run All must behave identically for the cell
     * that's actually executing (same executingCells/kernelState updates,
     * same event emission), the only difference is who decides what runs
     * next. Returns whether the execution produced an
     * [ExecutionEvent.Error], which is [handleExecuteAll]'s stop signal; the
     * single-cell caller ignores it.
     */
    private suspend fun executeOneCell(cellId: CellId): Boolean {
        val kernelId = currentKernelId() ?: return true
        val cell = _state.value.notebook.cells.find { it.id == cellId } as? CodeCell ?: return false

        _state.update {
            it.copy(
                executingCells = it.executingCells + cellId,
                kernelState = if (it.kernelState is KernelUiState.Ready) KernelUiState.Busy(kernelId) else it.kernelState,
            )
        }

        var hadError = false
        try {
            executeCell(kernelId, ExecuteRequest(code = cell.source.text)).collect { event ->
                _events.emit(cellId to event)

                if (event is ExecutionEvent.Error) {
                    hadError = true
                    // Applying Stream/DisplayData/Result/Started output onto
                    // the Cell itself is streaming wiring for a later PR (see
                    // this package's doc comments) -- only the KernelDied
                    // signal matters here, same detection the ToolWindow
                    // already does.
                    if (event.name == "KernelDied") _state.update { it.copy(kernelState = KernelUiState.Dead) }
                }
            }
        } finally {
            // Single place that clears executingCells, reached on Completed,
            // on Error, on an exception from the gateway, AND on
            // cancellation (e.g. close() while this is in flight, or
            // Interrupt cancelling runAllJob mid-cell) -- so a cell can never
            // stay stuck "executing" forever no matter how this coroutine
            // ends. Not a suspend call, so it's safe to run during
            // cancellation unwinding without NonCancellable.
            _state.update {
                val remaining = it.executingCells - cellId
                val kernelState = it.kernelState
                it.copy(
                    executingCells = remaining,
                    kernelState = if (remaining.isEmpty() && kernelState is KernelUiState.Busy) {
                        KernelUiState.Ready(kernelState.kernelId)
                    } else {
                        kernelState
                    },
                )
            }
        }
        return hadError
    }

    private suspend fun handleInterrupt() {
        // Cancel the Run All sequence itself first, not just the kernel-side
        // execution -- otherwise the cell currently running would stop (via
        // the interruptKernel() call below surfacing as an Error/KernelDied
        // on its event flow) but handleExecuteAll's loop would still move on
        // to the next cell. cancel() on a job that's already finished (no
        // Run All in flight, or a previous one already completed) is a no-op.
        runAllJob?.cancel()

        val kernelId = currentKernelId() ?: return
        interruptKernel(kernelId)
    }

    private suspend fun handleStartKernel(intent: NotebookIntent.StartKernel) {
        _state.update { it.copy(kernelState = KernelUiState.Starting) }
        val id = startKernel(intent.spec)
        _state.update { it.copy(kernelState = KernelUiState.Ready(id)) }
    }

    private fun currentKernelId(): KernelId? = when (val kernelState = _state.value.kernelState) {
        is KernelUiState.Ready -> kernelState.kernelId
        is KernelUiState.Busy -> kernelState.kernelId
        KernelUiState.Idle, KernelUiState.Starting, KernelUiState.Dead -> null
    }
}
