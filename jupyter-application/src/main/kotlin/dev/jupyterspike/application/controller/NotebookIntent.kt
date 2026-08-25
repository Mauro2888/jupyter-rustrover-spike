package dev.jupyterspike.application.controller

import dev.jupyterspike.application.kernel.KernelSpec
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.Source

/**
 * [StartKernel] isn't in the plan's PR 6 signature list, but nothing else
 * moves [KernelUiState] out of [KernelUiState.Idle] -- without it there is
 * no way to ever reach [KernelUiState.Ready], so ExecuteCell/Interrupt would
 * be permanently unreachable from outside. Added for that reason alone.
 */
sealed interface NotebookIntent {
    data class ExecuteCell(val cellId: CellId) : NotebookIntent

    /**
     * Runs every [dev.jupyterspike.domain.CodeCell] in notebook order, one at
     * a time, stopping at the first cell whose execution produces an
     * [dev.jupyterspike.application.kernel.ExecutionEvent.Error] --
     * `stop_on_error` semantics, matching what the gateway already sends to
     * the kernel on a normal `execute_request`. See
     * [NotebookController.handleExecuteAll].
     */
    data object ExecuteAll : NotebookIntent
    data class SelectCell(val cellId: CellId) : NotebookIntent

    /**
     * Pure in-memory edit -- mutates [NotebookUiState.notebook] and sets
     * [NotebookUiState.isDirty], nothing else. Deliberately does NOT go
     * through [dev.jupyterspike.application.usecase.UpdateCellSource] (that
     * use case round-trips through the repository -- load, mutate, save --
     * which would mean a VFS write on every debounced keystroke; see
     * [NotebookController.handleUpdateSource]). Persisting is a separate,
     * explicit step: [Save].
     */
    data class UpdateSource(val cellId: CellId, val source: Source) : NotebookIntent

    /**
     * Persists [NotebookUiState.notebook] as it currently stands via
     * [dev.jupyterspike.application.usecase.SaveNotebook] and clears
     * [NotebookUiState.isDirty]. See [NotebookController.handleSave].
     */
    data object Save : NotebookIntent

    /**
     * Replaces [NotebookUiState.notebook] wholesale with [notebook] and
     * clears [NotebookUiState.isDirty] -- for the platform layer's "the
     * .ipynb changed on disk outside the IDE" handling. A no-op if
     * [NotebookUiState.isDirty] is already true: this intent must never
     * silently discard an unsaved local edit, and the platform layer is
     * expected to check the same thing itself before even loading a fresh
     * copy from disk (see JupyterFileEditor) -- this is the second,
     * independent guard, not the only one.
     */
    data class ReloadFromDisk(val notebook: Notebook) : NotebookIntent

    data object Interrupt : NotebookIntent
    data class StartKernel(val spec: KernelSpec) : NotebookIntent
}
