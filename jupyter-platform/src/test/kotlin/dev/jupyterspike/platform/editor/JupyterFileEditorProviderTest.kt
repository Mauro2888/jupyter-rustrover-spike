package dev.jupyterspike.platform.editor

import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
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
    fun `renders a real-world-shaped notebook, not just our own tidy fixtures`() {
        val notebookPath = tempDir.resolve("messy.ipynb").also { Files.writeString(it, REAL_WORLD_NOTEBOOK_JSON) }
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(notebookPath)!!

        val provider = JupyterFileEditorProvider()
        val editor = provider.createEditor(project, file)
        try {
            val textArea = editor.preferredFocusedComponent as JTextArea

            val deadline = System.currentTimeMillis() + 5_000
            while (textArea.text.startsWith("Loading") && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }

            val rendered = textArea.text
            assertTrue("import pandas as pd" in rendered) { "expected the code cell's source in:\n$rendered" }
            assertTrue("# A messy real notebook" in rendered) { "expected the markdown cell's source in:\n$rendered" }
            assertFalse(rendered.startsWith("Failed to load")) { "editor failed to load a real-world notebook: $rendered" }
        } finally {
            Disposer.dispose(editor)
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
