package dev.jupyterspike.platform.repository

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CellMetadata
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.MarkdownCell
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.Source
import dev.jupyterspike.domain.dto.NotebookJsonCodec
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

    /**
     * Roadmap (c) persistence criterion: a notebook whose cell list was
     * changed structurally (insert + delete + reorder, not just an edited
     * source) must round-trip through a real .ipynb file -- save it, then
     * load it back with a BRAND NEW [IntellijNotebookRepository] instance
     * (not the one that saved it, and not the in-memory [Notebook] object
     * either), and get the same order/content back. Nothing in
     * [dev.jupyterspike.domain.mapper.NotebookMapper]/[NotebookJsonCodec]
     * is specific to cell *count* or *order* -- they map whatever
     * [Notebook.cells] holds -- but this is the first test that actually
     * exercises a structurally-edited [Notebook] through that boundary
     * instead of a mapper-level unit fixture.
     */
    @Test
    fun `a structurally-edited notebook round-trips through disk with a fresh repository`() {
        val file = tempDir.resolve("structural.ipynb")
        Files.writeString(file, NOTEBOOK_JSON)
        val id = NotebookId(file.toString())

        val original = runBlocking { IntellijNotebookRepository().load(id) }
        val keepCell = original.cells.single() as CodeCell
        val inserted = MarkdownCell(id = CellId("md-1"), metadata = CellMetadata(), source = Source("# note"))
        val appended = CodeCell(id = CellId("c2"), metadata = CellMetadata(), source = Source("2 + 2"))
        // Head: appended, keep, inserted -- exercises insert-at-head,
        // insert-in-the-middle-relative-to-original, and reorder all in one
        // shot, same as a real InsertCell/MoveCell sequence would produce.
        val edited: Notebook = original.copy(cells = listOf(appended, keepCell, inserted))

        runBlocking { IntellijNotebookRepository().save(edited) }

        // A different IntellijNotebookRepository instance -- this repository
        // is VFS-backed and stateless (see its own doc comment), so "fresh
        // instance" only matters as documentation of intent here, but it's
        // the literal ask: no shared in-memory state between save and load.
        val reloaded = runBlocking { IntellijNotebookRepository().load(id) }

        assertEquals(listOf("c2", "c1", "md-1"), reloaded.cells.map { it.id.value })
        assertEquals("2 + 2", (reloaded.cells[0] as CodeCell).source.text)
        assertEquals("print(\"hello\")", (reloaded.cells[1] as CodeCell).source.text)
        assertEquals("# note", (reloaded.cells[2] as MarkdownCell).source.text)

        // nbformat-valid: re-parseable by the same codec that produced it,
        // not just "some bytes landed on disk".
        val rawJson = Files.readString(file)
        val reparsed = NotebookJsonCodec.parse(rawJson)
        assertEquals(listOf("c2", "c1", "md-1"), reparsed.cells.map { it.id })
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
