package dev.jupyterspike.application.controller

import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.Notebook

/**
 * The porting plan (PR 6) doesn't specify [KernelUiState]'s shape, only that
 * [NotebookUiState] has a `kernelState` field -- this is the minimal set
 * that makes [NotebookController]'s transitions unambiguous:
 * - [Idle]: no kernel yet, ExecuteCell/Interrupt are no-ops until StartKernel.
 * - [Starting]: StartKernel dispatched, no [KernelId] yet -- Interrupt still
 *   has nothing to act on.
 * - [Ready]: a live, idle kernel -- [executingCells][NotebookUiState.executingCells]
 *   is empty.
 * - [Busy]: same kernel, at least one cell in
 *   [executingCells][NotebookUiState.executingCells]. Derived, not
 *   independently settable -- see [NotebookController].
 * - [Dead]: the kernel process is gone (an [dev.jupyterspike.application.kernel.ExecutionEvent.Error]
 *   named "KernelDied", same detection [dev.jupyterspike.ui.JupyterToolWindowFactory]
 *   already does). Requires a fresh StartKernel to recover.
 *
 * [Ready] and [Busy] carry the [KernelId] rather than the controller keeping
 * it in a separate private field -- one source of truth for "is there a
 * kernel, and which one" instead of two things that could disagree.
 */
sealed interface KernelUiState {
    data object Idle : KernelUiState
    data object Starting : KernelUiState
    data class Ready(val kernelId: KernelId) : KernelUiState
    data class Busy(val kernelId: KernelId) : KernelUiState
    data object Dead : KernelUiState
}

/**
 * Signature fixed by the porting plan (PR 6). No cell output is folded in
 * here yet -- [executingCells] only tracks "is this cell mid-execution",
 * which is all [NotebookController] is responsible for in this PR; applying
 * [dev.jupyterspike.application.kernel.ExecutionEvent] output to the
 * [Notebook]'s cells is streaming wiring for a later PR (the plan's own
 * Concurrency/UI-Structure sections for output rendering point at PR 8, not
 * this one).
 */
data class NotebookUiState(
    val notebook: Notebook,
    val selectedCell: CellId?,
    val executingCells: Set<CellId>,
    val kernelState: KernelUiState,
    /**
     * True once [notebook] has an edit (via [NotebookIntent.UpdateSource])
     * that hasn't gone through [NotebookIntent.Save] yet -- what
     * [dev.jupyterspike.platform.editor.JupyterFileEditor.isModified] reports
     * to the IDE (asterisk/tab-close warning) and what gates whether an
     * external on-disk change is safe to silently reload. See
     * [NotebookController.handleUpdateSource]/[NotebookController.handleSave].
     */
    val isDirty: Boolean = false,
    /**
     * Bumped by [NotebookController.handleSave] each time a save actually
     * completes -- lets a caller (JupyterFileEditor) detect "one more save
     * finished" via `state.first { it.saveVersion != before }` even when
     * [isDirty] was already false before the save (e.g. Save with no pending
     * edits), where `state.first { !it.isDirty }` would resolve immediately
     * against the *old* value and never actually observe this save.
     */
    val saveVersion: Int = 0,
)
