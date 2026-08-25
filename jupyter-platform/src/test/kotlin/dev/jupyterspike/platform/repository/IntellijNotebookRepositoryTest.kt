package dev.jupyterspike.platform.repository

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.Source
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Files

/**
 * Exercises LoadNotebook/SaveNotebook (jupyter-application) against a real
 * VirtualFile through IntellijNotebookRepository -- @TestApplication is the
 * lightweight JUnit5 platform fixture (just an Application, no project
 * needed here since the repository itself is project-agnostic).
 */
@TestApplication
class IntellijNotebookRepositoryTest {

    private val tempDir by tempPathFixture()

    @Test
    fun `load parses an existing ipynb file`() {
        val file = tempDir.resolve("notebook.ipynb")
        Files.writeString(file, NOTEBOOK_JSON)

        val repository = IntellijNotebookRepository()
        val notebook = runBlocking { repository.load(NotebookId(file.toString())) }

        val cell = notebook.cells.single() as CodeCell
        assertEquals("print(\"hello\")", cell.source.text)
    }

    @Test
    fun `save writes through VFS and reopening restores the notebook state`() {
        val file = tempDir.resolve("notebook.ipynb")
        Files.writeString(file, NOTEBOOK_JSON)

        val repository = IntellijNotebookRepository()
        val id = NotebookId(file.toString())

        val notebook = runBlocking { repository.load(id) }
        val edited = notebook.copy(
            cells = notebook.cells.map { cell ->
                (cell as CodeCell).copy(source = Source("print(\"changed\")"))
            },
        )

        runBlocking { repository.save(edited) }

        // A fresh load() (not the in-memory `edited`) proves the write
        // actually landed on disk through VFS, not just in the domain object.
        val reread = runBlocking { repository.load(id) }
        val cell = reread.cells.single() as CodeCell
        assertEquals("print(\"changed\")", cell.source.text)
    }

    private companion object {
        val NOTEBOOK_JSON = """
            {
             "cells": [
              {
               "cell_type": "code",
               "id": "c1",
               "metadata": {},
               "source": "print(\"hello\")",
               "outputs": [],
               "execution_count": 1
              }
             ],
             "metadata": {},
             "nbformat": 4,
             "nbformat_minor": 5
            }
        """.trimIndent()
    }
}
