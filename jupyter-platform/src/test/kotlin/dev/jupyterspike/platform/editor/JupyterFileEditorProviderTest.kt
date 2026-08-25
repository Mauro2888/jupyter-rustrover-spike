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

    private companion object {
        const val MINIMAL_NOTEBOOK_JSON = """{"cells": [], "metadata": {}, "nbformat": 4, "nbformat_minor": 5}"""
    }
}
