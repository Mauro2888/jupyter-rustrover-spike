package dev.jupyterspike.application.usecase

import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookRepository

class SaveNotebook(private val repository: NotebookRepository) {
    suspend operator fun invoke(notebook: Notebook) = repository.save(notebook)
}
