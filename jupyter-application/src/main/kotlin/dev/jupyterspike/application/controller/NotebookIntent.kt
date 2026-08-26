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

    /**
     * Structural editing (roadmap (c)) -- pure in-memory mutation of
     * [NotebookUiState.notebook]'s cell list, same "no repository, isDirty =
     * true" pattern as [UpdateSource]; persisting is still [Save]'s job
     * alone. See [NotebookController]'s handlers for exact semantics
     * (insert position, id generation, the executing-cell guard on
     * [DeleteCell]/[MoveCell]).
     */
    data class InsertCell(val afterCellId: CellId?, val type: CellType) : NotebookIntent
    data class DeleteCell(val cellId: CellId) : NotebookIntent
    data class MoveCell(val cellId: CellId, val direction: MoveDirection) : NotebookIntent
}

/**
 * What [NotebookIntent.InsertCell] can create. Only the two types the real
 * use case (roadmap doc, "uso reale accertato") actually needs -- script
 * cells and the occasional prose note; [dev.jupyterspike.domain.RawCell] has
 * no editing UI at all yet (see [dev.jupyterspike.platform.editor.MarkdownCellView]),
 * so there is nothing that would ever construct one here.
 */
enum class CellType { CODE, MARKDOWN }

/**
 * [NotebookIntent.MoveCell]'s direction, not a target index -- matches the
 * UI the roadmap doc itself recommends for (c) ("frecce su/giù... non
 * drag&drop"), and a relative one-step move is trivially safe at the list
 * boundaries (clamped to a no-op, see [NotebookController.handleMoveCell])
 * in a way an arbitrary target index would need extra validation for.
 */
enum class MoveDirection { UP, DOWN }
