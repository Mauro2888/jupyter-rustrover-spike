package dev.jupyterspike.application.usecase

import dev.jupyterspike.application.fake.FakeNotebookRepository
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CellMetadata
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.NotebookMetadata
import dev.jupyterspike.domain.RawCell
import dev.jupyterspike.domain.Source
import dev.jupyterspike.domain.StreamOutput
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NotebookUseCasesTest {

    private val cellId = CellId("c1")

    private fun notebookWith(cell: CodeCell) = Notebook(
        id = NotebookId("n1"),
        metadata = NotebookMetadata(),
        cells = listOf(cell),
    )

    private fun codeCell(source: String = "1 + 1", outputs: List<StreamOutput> = emptyList()) = CodeCell(
        id = cellId,
        metadata = CellMetadata(),
        source = Source(source),
        outputs = outputs,
    )

    @Test
    fun `LoadNotebook returns what is in the repository`() {
        val notebook = notebookWith(codeCell())
        val repository = FakeNotebookRepository(seed = listOf(notebook))

        val loaded = runBlocking { LoadNotebook(repository)(notebook.id) }

        assertEquals(notebook, loaded)
    }

    @Test
    fun `LoadNotebook fails for an unknown id instead of returning null silently`() {
        val repository = FakeNotebookRepository()

        assertThrows(IllegalStateException::class.java) {
            runBlocking { LoadNotebook(repository)(NotebookId("missing")) }
        }
    }

    @Test
    fun `SaveNotebook writes through to the repository`() {
        val repository = FakeNotebookRepository()
        val notebook = notebookWith(codeCell())

        runBlocking { SaveNotebook(repository)(notebook) }

        assertEquals(listOf(notebook), repository.saveCalls)
    }

    @Test
    fun `UpdateCellSource replaces only the targeted cell's source and persists it`() {
        val original = notebookWith(codeCell(source = "old"))
        val repository = FakeNotebookRepository(seed = listOf(original))

        val updated = runBlocking { UpdateCellSource(repository)(original.id, cellId, Source("new")) }

        val cell = updated.cells.single() as CodeCell
        assertEquals("new", cell.source.text)
        assertEquals(updated, repository.saveCalls.single())
    }

    @Test
    fun `UpdateCellSource leaves other cells untouched`() {
        val other = RawCell(id = CellId("other"), metadata = CellMetadata(), source = Source("untouched"))
        val notebook = Notebook(
            id = NotebookId("n1"),
            metadata = NotebookMetadata(),
            cells = listOf(codeCell(), other),
        )
        val repository = FakeNotebookRepository(seed = listOf(notebook))

        val updated = runBlocking { UpdateCellSource(repository)(notebook.id, cellId, Source("new")) }

        assertEquals(other, updated.cells.single { it.id == other.id })
    }

    @Test
    fun `ClearCellOutput empties the outputs of the targeted code cell`() {
        val original = notebookWith(codeCell(outputs = listOf(StreamOutput("stdout", "hi"))))
        val repository = FakeNotebookRepository(seed = listOf(original))

        val updated = runBlocking { ClearCellOutput(repository)(original.id, cellId) }

        val cell = updated.cells.single() as CodeCell
        assertEquals(emptyList<StreamOutput>(), cell.outputs)
        assertEquals(updated, repository.saveCalls.single())
    }
}
