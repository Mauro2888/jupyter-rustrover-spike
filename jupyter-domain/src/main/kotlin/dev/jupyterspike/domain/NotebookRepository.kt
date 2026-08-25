package dev.jupyterspike.domain

/** Port. No implementation here -- that's infrastructure (PR 3+). */
interface NotebookRepository {
    suspend fun load(id: NotebookId): Notebook
    suspend fun save(notebook: Notebook)
}
