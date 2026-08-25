package dev.jupyterspike.platform.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Component
import java.awt.Container
import java.nio.file.Files
import javax.swing.JTextArea

@TestApplication
class JupyterFileEditorProviderTest {

    private val project by projectFixture()
    private val tempDir by tempPathFixture()

    @Test
    fun `accept is true only for ipynb`() {
        val notebookPath = tempDir.resolve("a.ipynb").also { Files.writeString(it, "{}") }
        val otherPath = tempDir.resolve("a.py").also { Files.writeString(it, "print(1)") }

        val notebookFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(notebookPath)!!
        val otherFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(otherPath)!!

        val provider = JupyterFileEditorProvider()

        assertTrue(provider.accept(project, notebookFile))
        assertFalse(provider.accept(project, otherFile))
    }

    @Test
    fun `editor disposes without exceptions`() {
        val notebookPath = tempDir.resolve("a.ipynb").also { Files.writeString(it, MINIMAL_NOTEBOOK_JSON) }
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(notebookPath)!!

        val provider = JupyterFileEditorProvider()
        val editor = provider.createEditor(project, file)

        Disposer.dispose(editor)
    }

    @Test
    fun `one native Editor is created per CodeCell`() {
        val notebookPath = tempDir.resolve("messy.ipynb").also { Files.writeString(it, REAL_WORLD_NOTEBOOK_JSON) }
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(notebookPath)!!

        val before = EditorFactory.getInstance().allEditors.toSet()
        val provider = JupyterFileEditorProvider()
        val editor = provider.createEditor(project, file)
        try {
            waitForLoad(editor)

            // REAL_WORLD_NOTEBOOK_JSON has exactly 2 code cells among its 4
            // cells (markdown/code/code/raw) -- only those get a native
            // Editor, per NotebookEditorPanel's cell-type dispatch.
            val ours = EditorFactory.getInstance().allEditors.toSet() - before
            assertEquals(2, ours.size) { "expected one Editor per CodeCell, got $ours" }

            val sources = ours.map { it.document.text }.toSet()
            assertTrue("import pandas as pd\ndf = pd.read_csv('x.csv')" in sources) { "sources were: $sources" }
            assertTrue("1 / 0" in sources) { "sources were: $sources" }
        } finally {
            Disposer.dispose(editor)
        }
    }

    @Test
    fun `markdown and raw cells still render as plain text, not a native Editor`() {
        val notebookPath = tempDir.resolve("messy.ipynb").also { Files.writeString(it, REAL_WORLD_NOTEBOOK_JSON) }
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(notebookPath)!!

        val provider = JupyterFileEditorProvider()
        val editor = provider.createEditor(project, file)
        try {
            waitForLoad(editor)

            val texts = editor.component.deepChildren().filterIsInstance<JTextArea>().map { it.text }
            assertTrue(texts.any { "# A messy real notebook" in it }) { "expected the markdown cell's source in: $texts" }
        } finally {
            Disposer.dispose(editor)
        }
    }

    @Test
    fun `disposing the editor releases every cell's native Editor, no leak`() {
        val notebookPath = tempDir.resolve("messy.ipynb").also { Files.writeString(it, REAL_WORLD_NOTEBOOK_JSON) }
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(notebookPath)!!

        val before = EditorFactory.getInstance().allEditors.toSet()
        val provider = JupyterFileEditorProvider()
        val editor = provider.createEditor(project, file)
        waitForLoad(editor)

        val ours = EditorFactory.getInstance().allEditors.toSet() - before
        assertEquals(2, ours.size)

        // The real assertion: dispose() on the FileEditor -- not on any
        // CodeCellView directly -- must cascade through Disposer down to
        // every native Editor it owns.
        Disposer.dispose(editor)

        val afterDispose = EditorFactory.getInstance().allEditors.toSet()
        assertTrue(ours.none { it in afterDispose }) {
            "editors leaked after dispose: ${ours.filter { it in afterDispose }}"
        }
    }

    @Test
    fun `disposing from the EDT itself does not deadlock`() {
        val notebookPath = tempDir.resolve("messy.ipynb").also { Files.writeString(it, REAL_WORLD_NOTEBOOK_JSON) }
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(notebookPath)!!

        val before = EditorFactory.getInstance().allEditors.toSet()
        val provider = JupyterFileEditorProvider()
        val editor = provider.createEditor(project, file)
        waitForLoad(editor)

        val ours = EditorFactory.getInstance().allEditors.toSet() - before
        assertEquals(2, ours.size)

        // CodeCellView.dispose() calls invokeAndWait -- calling it FROM the
        // EDT is exactly the case that deadlocks with a naive
        // "always invokeAndWait" implementation (waiting on a thread that is
        // itself blocked waiting). This must complete, not hang, and this
        // test times out (not just fails) if it ever regresses back to that.
        ApplicationManager.getApplication().invokeAndWait {
            Disposer.dispose(editor)
        }

        val afterDispose = EditorFactory.getInstance().allEditors.toSet()
        assertTrue(ours.none { it in afterDispose }) {
            "editors leaked after EDT dispose: ${ours.filter { it in afterDispose }}"
        }
    }

    /**
     * Project-close disposal: NOT covered here. This test creates the
     * FileEditor directly via the provider, bypassing FileEditorManager, so
     * there is no project-level Disposer registration to exercise -- the
     * lightweight @TestApplication + projectFixture() setup doesn't drive a
     * real FileEditorManager tab lifecycle, and the project fixture's own
     * teardown happens after the test method returns, when nothing could
     * still be asserted. Wiring a full FileEditorManager.openFile() flow
     * would mostly be testing the platform's own "dispose open editors on
     * project close" contract, not this module's code -- the dispose-cascade
     * test above already exercises the actual ownership chain this class is
     * responsible for.
     *
     * Plugin unload/reload: also NOT covered here -- no reasonable way to
     * simulate a dynamic plugin unload with the fixtures available in this
     * version without a real installed plugin descriptor and DynamicPlugin
     * test harness, which is a different order of test setup than this PR's
     * scope.
     */
    @Test
    fun `renders a real-world-shaped notebook, not just our own tidy fixtures`() {
        val notebookPath = tempDir.resolve("messy.ipynb").also { Files.writeString(it, REAL_WORLD_NOTEBOOK_JSON) }
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(notebookPath)!!

        val provider = JupyterFileEditorProvider()
        val editor = provider.createEditor(project, file)
        try {
            waitForLoad(editor)

            val panel = editor.component.deepChildren().filterIsInstance<NotebookEditorPanel>().single()
            assertTrue(panel.componentCount > 0) { "expected the notebook panel to have cell views" }
        } finally {
            Disposer.dispose(editor)
        }
    }

    private fun waitForLoad(editor: FileEditor) {
        val deadline = System.currentTimeMillis() + 5_000
        while (editor.component.deepChildren().none { it is NotebookEditorPanel } && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
    }

    private fun Container.deepChildren(): Sequence<Component> = sequence {
        for (child in components) {
            yield(child)
            if (child is Container) yieldAll(child.deepChildren())
        }
    }

    private companion object {
        const val MINIMAL_NOTEBOOK_JSON = """{"cells": [], "metadata": {}, "nbformat": 4, "nbformat_minor": 5}"""

        // Modeled on an actual `jupyter nbconvert`-untouched export, not our
        // own tidy jupyter-domain fixtures: widgets/kernelspec/language_info
        // clutter in metadata, a cell with no "id" (pre-4.5 nbformat), a null
        // execution_count (never run), an error output, and an empty raw
        // cell -- the kind of mess accept()/createEditor() need to survive,
        // not just the hand-crafted happy path.
        val REAL_WORLD_NOTEBOOK_JSON = """
            {
             "cells": [
              {
               "cell_type": "markdown",
               "id": "md-1",
               "metadata": {},
               "source": "# A messy real notebook\nSome prose."
              },
              {
               "cell_type": "code",
               "metadata": {"tags": ["parameters"], "collapsed": false},
               "source": "import pandas as pd\ndf = pd.read_csv('x.csv')",
               "outputs": [],
               "execution_count": null
              },
              {
               "cell_type": "code",
               "id": "c-err",
               "metadata": {},
               "source": "1 / 0",
               "outputs": [
                {
                 "output_type": "error",
                 "ename": "ZeroDivisionError",
                 "evalue": "division by zero",
                 "traceback": ["Traceback (most recent call last):", "ZeroDivisionError: division by zero"]
                }
               ],
               "execution_count": 3
              },
              {
               "cell_type": "raw",
               "id": "raw-1",
               "metadata": {"raw_mimetype": "text/restructuredtext"},
               "source": ""
              }
             ],
             "metadata": {
              "kernelspec": {"display_name": "Python 3", "language": "python", "name": "python3"},
              "language_info": {
               "codemirror_mode": {"name": "ipython", "version": 3},
               "file_extension": ".py",
               "mimetype": "text/x-python",
               "name": "python",
               "nbconvert_exporter": "python",
               "pygments_lexer": "ipython3",
               "version": "3.11.6"
              },
              "widgets": {
               "application/vnd.jupyter.widget-state+json": {"state": {}, "version_major": 2, "version_minor": 0}
              }
             },
             "nbformat": 4,
             "nbformat_minor": 5
            }
        """.trimIndent()
    }
}
