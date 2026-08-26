package dev.jupyterspike.platform.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import dev.jupyterspike.application.controller.CellType
import dev.jupyterspike.application.controller.MoveDirection
import dev.jupyterspike.application.controller.NotebookController
import dev.jupyterspike.application.controller.NotebookIntent
import dev.jupyterspike.application.kernel.ExecuteRequest
import dev.jupyterspike.application.kernel.KernelGateway
import dev.jupyterspike.application.kernel.KernelId
import dev.jupyterspike.application.kernel.KernelMessage
import dev.jupyterspike.application.kernel.KernelSpec
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CellMetadata
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.NotebookMetadata
import dev.jupyterspike.domain.NotebookRepository
import dev.jupyterspike.domain.Source
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Roadmap (e1) acceptance criterion: a CYCLE of insert/remove via
 * [NotebookEditorPanel.updateCells], not just a single call -- the leak this
 * guards against (a threading or double-dispose bug in
 * [CodeCellView.dispose]'s EDT-hopping `releaseEditor()`) shows up only as
 * accumulation across many operations, never on the first one. See the
 * jupyter-jetbrains roadmap doc, section (c)'s acceptance criteria (this test
 * exercises the panel-level mechanism that criterion depends on, ahead of
 * (c) itself adding the UI that triggers it).
 */
@TestApplication
class NotebookEditorPanelLifecycleTest {

    private val project by projectFixture()

    @Test
    fun `insert-remove cycles leave no native Editor or Disposer registration behind`() {
        val baselineNotebook = notebookWith(listOf("keep"))
        val baselineEditors = EditorFactory.getInstance().allEditors.size
        lateinit var panel: NotebookEditorPanel

        ApplicationManager.getApplication().invokeAndWait {
            panel = NotebookEditorPanel(project, baselineNotebook, onRunCell = {})
        }

        try {
            val baselineTreeSize = disposerTreeSize()

            repeat(CYCLES) { i ->
                val withExtra = notebookWith(listOf("keep", "transient-$i"))
                ApplicationManager.getApplication().invokeAndWait { panel.updateCells(withExtra) }
                assertEquals(2, panel.codeCellViews.size) { "cycle $i: expected 2 live views after insert" }

                ApplicationManager.getApplication().invokeAndWait { panel.updateCells(baselineNotebook) }
                assertEquals(1, panel.codeCellViews.size) { "cycle $i: expected 1 live view after removal" }

                val liveEditors = EditorFactory.getInstance().allEditors.size
                assertEquals(baselineEditors + 1, liveEditors) {
                    "cycle $i: native Editor count did not return to baseline -- leaked ${liveEditors - baselineEditors - 1}"
                }

                val treeSize = disposerTreeSize()
                assertEquals(baselineTreeSize, treeSize) {
                    "cycle $i: Disposer tree grew by ${treeSize - baselineTreeSize} registrations -- a child was never removed on dispose"
                }
            }
        } finally {
            ApplicationManager.getApplication().invokeAndWait { Disposer.dispose(panel) }
        }

        assertEquals(baselineEditors, EditorFactory.getInstance().allEditors.size) {
            "native Editor(s) leaked after disposing the panel itself"
        }
    }

    /**
     * Roadmap (c) acceptance criterion: reordering must REUSE existing
     * [CodeCellView]s, not treat the move as delete+recreate -- verified
     * concretely (not just "no crash") by asserting the same [CodeCellView]
     * instance, hence the same native Editor, survives the reorder for both
     * the cell that moved and one that didn't.
     */
    @Test
    fun `reordering cells reuses existing CodeCellView instances, not create-then-destroy`() {
        val cellA = CellId("a")
        val cellC = CellId("c")
        val original = notebookWith(listOf("a", "b", "c"))
        lateinit var panel: NotebookEditorPanel

        ApplicationManager.getApplication().invokeAndWait {
            panel = NotebookEditorPanel(project, original, onRunCell = {})
        }

        try {
            val viewABefore = panel.codeCellViews.getValue(cellA)
            val viewCBefore = panel.codeCellViews.getValue(cellC)

            // c, a, b -- both cellA and cellC change position.
            val reordered = original.copy(cells = listOf(original.cells[2], original.cells[0], original.cells[1]))
            ApplicationManager.getApplication().invokeAndWait { panel.updateCells(reordered) }

            assertTrue(viewABefore === panel.codeCellViews.getValue(cellA)) {
                "reorder must reuse cellA's CodeCellView, not recreate it"
            }
            assertTrue(viewCBefore === panel.codeCellViews.getValue(cellC)) {
                "reorder must reuse cellC's CodeCellView, not recreate it"
            }
        } finally {
            ApplicationManager.getApplication().invokeAndWait { Disposer.dispose(panel) }
        }
    }

    /**
     * Roadmap (c) acceptance criterion: a stress cycle of real structural
     * intents (InsertCell x2, MoveCell, DeleteCell x2 -- not the raw
     * [Notebook] snapshots the other tests in this file build by hand) driven
     * through an actual [NotebookController], synced into the panel via
     * [NotebookEditorPanel.updateCells] after every dispatch the same way
     * [dev.jupyterspike.platform.editor.JupyterFileEditor] does. Same
     * criterion as the insert-remove test above: [EditorFactory.allEditors]
     * and the Disposer tree must return exactly to baseline after every
     * cycle, not just not-crash.
     */
    @Test
    fun `insert-move-delete cycles through the controller leave no native Editor or Disposer registration behind`() = runBlocking {
        val keep = CellId("keep")
        val baselineNotebook = Notebook(
            id = NotebookId("stress.ipynb"),
            metadata = NotebookMetadata(),
            cells = listOf(CodeCell(id = keep, metadata = CellMetadata(), source = Source("1"))),
        )
        val baselineEditors = EditorFactory.getInstance().allEditors.size
        val controller = NotebookController(baselineNotebook, NoOpKernelGateway(), NoOpNotebookRepository())
        lateinit var panel: NotebookEditorPanel

        ApplicationManager.getApplication().invokeAndWait {
            panel = NotebookEditorPanel(project, controller.state.value.notebook, onRunCell = {})
        }

        try {
            val baselineTreeSize = disposerTreeSize()

            repeat(CYCLES) { i ->
                controller.dispatch(NotebookIntent.InsertCell(afterCellId = keep, type = CellType.CODE))
                controller.dispatch(NotebookIntent.InsertCell(afterCellId = keep, type = CellType.MARKDOWN))
                ApplicationManager.getApplication().invokeAndWait { panel.updateCells(controller.state.value.notebook) }
                assertEquals(3, controller.state.value.notebook.cells.size) { "cycle $i: expected 3 cells after two inserts" }

                val insertedCodeCellId = controller.state.value.notebook.cells.first {
                    it.id != keep && it is CodeCell
                }.id
                controller.dispatch(NotebookIntent.MoveCell(insertedCodeCellId, MoveDirection.DOWN))
                ApplicationManager.getApplication().invokeAndWait { panel.updateCells(controller.state.value.notebook) }

                controller.state.value.notebook.cells.filter { it.id != keep }.forEach { cell ->
                    controller.dispatch(NotebookIntent.DeleteCell(cell.id))
                }
                ApplicationManager.getApplication().invokeAndWait { panel.updateCells(controller.state.value.notebook) }
                assertEquals(listOf(keep), controller.state.value.notebook.cells.map { it.id }) {
                    "cycle $i: expected only 'keep' left after deleting the rest"
                }

                val liveEditors = EditorFactory.getInstance().allEditors.size
                assertEquals(baselineEditors + 1, liveEditors) {
                    "cycle $i: native Editor count did not return to baseline -- leaked ${liveEditors - baselineEditors - 1}"
                }

                val treeSize = disposerTreeSize()
                assertEquals(baselineTreeSize, treeSize) {
                    "cycle $i: Disposer tree grew by ${treeSize - baselineTreeSize} registrations"
                }
            }
        } finally {
            ApplicationManager.getApplication().invokeAndWait { Disposer.dispose(panel) }
            controller.close()
        }
    }

    /** Never actually started/executed against in this file -- InsertCell/MoveCell/DeleteCell are all pure in-memory, no kernel round trip needed. */
    private class NoOpKernelGateway : KernelGateway {
        override suspend fun start(spec: KernelSpec): KernelId = KernelId("unused")
        override suspend fun interrupt(id: KernelId) {}
        override suspend fun shutdown(id: KernelId) {}
        override fun execute(id: KernelId, request: ExecuteRequest): Flow<KernelMessage> = flow {}
    }

    /** Never actually loaded/saved against in this file -- this stress test only exercises in-memory structural intents, never NotebookIntent.Save. */
    private class NoOpNotebookRepository : NotebookRepository {
        override suspend fun load(id: NotebookId): Notebook = error("not used by this test")
        override suspend fun save(notebook: Notebook) = error("not used by this test")
    }

    private fun notebookWith(ids: List<String>): Notebook = Notebook(
        id = NotebookId("test.ipynb"),
        metadata = NotebookMetadata(),
        cells = ids.map { id -> CodeCell(id = CellId(id), metadata = CellMetadata(), source = Source("1 + 1")) },
    )

    /**
     * Reflects into Disposer's internal ObjectTree -- no public API reports
     * "how many disposables are currently registered" (`Disposer.getTree()`
     * only exposes register/dispose/isDisposed-shaped operations, not a
     * count), and this is exactly the number the roadmap's acceptance
     * criterion asks for: "the number of children registered in the
     * Disposable parent must not grow" across a cycle. A private-field read,
     * not a supported API -- acceptable here because this asserts on this
     * pinned platform build's actual behavior, the same discipline this
     * module already applies to decompiled-bytecode verification elsewhere
     * (see e.g. CodeCellView.dispose's doc comment).
     */
    private fun disposerTreeSize(): Int {
        val tree = Disposer.getTree()
        val field = tree.javaClass.getDeclaredField("myObject2ParentNode")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val map = field.get(tree) as Map<*, *>
        return map.size
    }

    private companion object {
        const val CYCLES = 30
    }
}
