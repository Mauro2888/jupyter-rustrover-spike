package dev.jupyterspike.platform.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CellMetadata
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.NotebookMetadata
import dev.jupyterspike.domain.Source
import org.junit.jupiter.api.Assertions.assertEquals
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
