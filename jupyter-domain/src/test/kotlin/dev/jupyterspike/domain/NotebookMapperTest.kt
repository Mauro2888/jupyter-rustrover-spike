package dev.jupyterspike.domain

import dev.jupyterspike.domain.dto.NotebookJsonCodec
import dev.jupyterspike.domain.dto.NotebookParseException
import dev.jupyterspike.domain.mapper.NotebookMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotebookMapperTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResourceAsStream("/notebooks/$name")) { "missing fixture $name" }
            .bufferedReader()
            .readText()

    @Test
    fun `parses a valid notebook`() {
        val dto = NotebookJsonCodec.parse(fixture("python.ipynb"))
        val notebook = NotebookMapper.toDomain(dto)

        assertEquals(1, notebook.cells.size)
        val cell = notebook.cells.single() as CodeCell
        assertEquals("print(\"hello\")", cell.source.text)
        assertEquals(ExecutionCount(1), cell.executionCount)
    }

    @Test
    fun `empty notebook has no cells`() {
        val dto = NotebookJsonCodec.parse(fixture("empty.ipynb"))
        val notebook = NotebookMapper.toDomain(dto)

        assertTrue(notebook.cells.isEmpty())
    }

    @Test
    fun `malformed JSON fails in a controlled way, not with a raw parser exception`() {
        val text = fixture("malformed.ipynb")

        val thrown = assertThrows(NotebookParseException.InvalidJson::class.java) {
            NotebookJsonCodec.parse(text)
        }
        // The controlled exception wraps the raw parser failure as its cause,
        // it doesn't swallow it.
        assertTrue(thrown.cause != null)
    }

    @Test
    fun `missing optional fields fall back to sane defaults`() {
        // No id, no metadata, no outputs, no execution_count -- everything
        // that nbformat allows a cell to omit.
        val minimal = """
            {
              "cells": [
                { "cell_type": "code", "source": "1 + 1" }
              ],
              "nbformat": 4,
              "nbformat_minor": 5
            }
        """.trimIndent()

        val notebook = NotebookMapper.toDomain(NotebookJsonCodec.parse(minimal))

        val cell = notebook.cells.single() as CodeCell
        assertEquals("1 + 1", cell.source.text)
        assertEquals(null, cell.executionCount)
        assertTrue(cell.outputs.isEmpty())
        assertTrue(cell.metadata.values.isEmpty())
        // No "id" in the JSON -- mapper must still produce a valid CellId.
        assertTrue(cell.id.value.isNotBlank())
    }

    @Test
    fun `unknown cell_type fails in a controlled way`() {
        val text = """
            {
              "cells": [
                { "cell_type": "slideshow-divider", "source": "" }
              ]
            }
        """.trimIndent()

        val dto = NotebookJsonCodec.parse(text)
        assertThrows(NotebookParseException.UnknownCellType::class.java) {
            NotebookMapper.toDomain(dto)
        }
    }

    @Test
    fun `multiple cell types coexist in one notebook`() {
        val text = """
            {
              "cells": [
                { "cell_type": "code", "id": "c1", "source": "1", "outputs": [] },
                { "cell_type": "markdown", "id": "m1", "source": "# hi" },
                { "cell_type": "raw", "id": "r1", "source": "raw text" }
              ]
            }
        """.trimIndent()

        val notebook = NotebookMapper.toDomain(NotebookJsonCodec.parse(text))

        assertEquals(3, notebook.cells.size)
        assertTrue(notebook.cells[0] is CodeCell)
        assertTrue(notebook.cells[1] is MarkdownCell)
        assertTrue(notebook.cells[2] is RawCell)
    }

    @Test
    fun `rich outputs map to the right CellOutput variants`() {
        val notebook = NotebookMapper.toDomain(NotebookJsonCodec.parse(fixture("outputs.ipynb")))

        val cell = notebook.cells.single() as CodeCell
        assertEquals(3, cell.outputs.size)

        val stream = cell.outputs[0] as StreamOutput
        assertEquals("stdout", stream.name)
        assertEquals("hi\n", stream.text)

        val result = cell.outputs[1] as ExecuteResultOutput
        assertEquals("4", result.data["text/plain"])
        assertEquals(ExecutionCount(3), result.executionCount)

        val display = cell.outputs[2] as DisplayDataOutput
        assertTrue(display.data.containsKey("image/png"))
        assertEquals("<Figure>", display.data["text/plain"])
    }

    @Test
    fun `error output maps ename, evalue and traceback`() {
        val notebook = NotebookMapper.toDomain(NotebookJsonCodec.parse(fixture("errors.ipynb")))

        val cell = notebook.cells.single() as CodeCell
        val error = cell.outputs.single() as ErrorOutput
        assertEquals("ZeroDivisionError", error.name)
        assertEquals("division by zero", error.value)
        assertEquals(2, error.traceback.size)
    }

    @Test
    fun `markdown attachments map filename to mimetype payloads`() {
        val notebook = NotebookMapper.toDomain(NotebookJsonCodec.parse(fixture("attachments.ipynb")))

        val cell = notebook.cells.single() as MarkdownCell
        val attachment = cell.attachments.single()
        assertEquals("cat.png", attachment.filename)
        assertEquals("iVBORw0KGgoAAAANSUhEUgAAAAUA", attachment.data["image/png"])
    }

    @Test
    fun `array-form source (real Jupyter save shape) is joined line by line`() {
        val notebook = NotebookMapper.toDomain(NotebookJsonCodec.parse(fixture("array_source.ipynb")))

        val cell = notebook.cells.single() as CodeCell
        assertEquals(
            "import pandas as pd\ndf = pd.read_csv(\"x.csv\")\ndf.head()",
            cell.source.text,
        )
    }

    @Test
    fun `array-form source round-trips through save as the equivalent string form`() {
        val fixedId = NotebookId("test-notebook")
        val original = NotebookMapper.toDomain(NotebookJsonCodec.parse(fixture("array_source.ipynb")), fixedId)

        // nbformat doesn't require preserving whether source was originally
        // an array or a string, only the resulting content -- toDto() always
        // emits the string form (see NotebookMapper.toSourceText()).
        val roundTripped = NotebookMapper.toDomain(NotebookMapper.toDto(original), fixedId)

        assertEquals(original, roundTripped)
    }

    @Test
    fun `round-trip through the DTO layer preserves the domain notebook`() {
        val fixedId = NotebookId("test-notebook")
        val original = NotebookMapper.toDomain(NotebookJsonCodec.parse(fixture("outputs.ipynb")), fixedId)

        val roundTripped = NotebookMapper.toDomain(NotebookMapper.toDto(original), fixedId)

        assertEquals(original, roundTripped)
    }
}
