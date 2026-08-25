package dev.jupyterspike.application.usecase

import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.NotebookRepository

class LoadNotebook(private val repository: NotebookRepository) {
    suspend operator fun invoke(id: NotebookId): Notebook = repository.load(id)
}
