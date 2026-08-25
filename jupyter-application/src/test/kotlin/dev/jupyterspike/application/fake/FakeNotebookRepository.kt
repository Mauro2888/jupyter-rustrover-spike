package dev.jupyterspike.application.fake

import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.NotebookRepository

class FakeNotebookRepository(seed: List<Notebook> = emptyList()) : NotebookRepository {

    private val storage = seed.associateByTo(mutableMapOf()) { it.id }
    val saveCalls = mutableListOf<Notebook>()

    override suspend fun load(id: NotebookId): Notebook =
        storage[id] ?: error("no notebook with id $id")

    override suspend fun save(notebook: Notebook) {
        saveCalls += notebook
        storage[notebook.id] = notebook
    }
}
