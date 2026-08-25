package dev.jupyterspike.application.usecase

import dev.jupyterspike.domain.Cell
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.MarkdownCell
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.NotebookRepository
import dev.jupyterspike.domain.RawCell
import dev.jupyterspike.domain.Source

class UpdateCellSource(private val repository: NotebookRepository) {

    suspend operator fun invoke(notebookId: NotebookId, cellId: CellId, source: Source): Notebook {
        val notebook = repository.load(notebookId)
        val updated = notebook.copy(
            cells = notebook.cells.map { cell -> if (cell.id == cellId) cell.withSource(source) else cell },
        )
        repository.save(updated)
        return updated
    }

    private fun Cell.withSource(source: Source): Cell = when (this) {
        is CodeCell -> copy(source = source)
        is MarkdownCell -> copy(source = source)
        is RawCell -> copy(source = source)
    }
}
