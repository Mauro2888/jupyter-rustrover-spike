package dev.jupyterspike.application.usecase

import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.NotebookRepository

/** No-op for markdown/raw cells -- only code cells have outputs to clear. */
class ClearCellOutput(private val repository: NotebookRepository) {

    suspend operator fun invoke(notebookId: NotebookId, cellId: CellId): Notebook {
        val notebook = repository.load(notebookId)
        val updated = notebook.copy(
            cells = notebook.cells.map { cell ->
                if (cell is CodeCell && cell.id == cellId) cell.copy(outputs = emptyList()) else cell
            },
        )
        repository.save(updated)
        return updated
    }
}
