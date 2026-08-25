package dev.jupyterspike.application.controller

import dev.jupyterspike.application.kernel.KernelSpec
import dev.jupyterspike.domain.CellId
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
    data class UpdateSource(val cellId: CellId, val source: Source) : NotebookIntent
    data object Interrupt : NotebookIntent
    data class StartKernel(val spec: KernelSpec) : NotebookIntent
}
