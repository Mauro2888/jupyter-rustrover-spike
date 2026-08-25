package dev.jupyterspike.domain.mapper

import dev.jupyterspike.domain.Attachment
import dev.jupyterspike.domain.Cell
import dev.jupyterspike.domain.CellId
import dev.jupyterspike.domain.CellMetadata
import dev.jupyterspike.domain.CellOutput
import dev.jupyterspike.domain.CodeCell
import dev.jupyterspike.domain.DisplayDataOutput
import dev.jupyterspike.domain.ErrorOutput
import dev.jupyterspike.domain.ExecuteResultOutput
import dev.jupyterspike.domain.ExecutionCount
import dev.jupyterspike.domain.MarkdownCell
import dev.jupyterspike.domain.Notebook
import dev.jupyterspike.domain.NotebookId
import dev.jupyterspike.domain.NotebookMetadata
import dev.jupyterspike.domain.RawCell
import dev.jupyterspike.domain.Source
import dev.jupyterspike.domain.StreamOutput
import dev.jupyterspike.domain.dto.CellJsonDto
import dev.jupyterspike.domain.dto.NotebookJsonDto
import dev.jupyterspike.domain.dto.NotebookParseException
import dev.jupyterspike.domain.dto.OutputJsonDto
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/**
 * DTO <-> domain boundary (Persistence Boundary in the porting plan). The
 * domain model is never @Serializable directly; everything crosses here.
 */
object NotebookMapper {

    fun toDomain(dto: NotebookJsonDto, id: NotebookId = NotebookId(UUID.randomUUID().toString())): Notebook =
        Notebook(
            id = id,
            metadata = NotebookMetadata(dto.metadata.toMetadataMap()),
            cells = dto.cells.map { it.toDomain() },
            nbformat = dto.nbformat,
            nbformatMinor = dto.nbformatMinor,
        )

    fun toDto(notebook: Notebook): NotebookJsonDto =
        NotebookJsonDto(
            cells = notebook.cells.map { it.toDto() },
            metadata = notebook.metadata.values.toJsonObject(),
            nbformat = notebook.nbformat,
            nbformatMinor = notebook.nbformatMinor,
        )

    private fun CellJsonDto.toDomain(): Cell {
        val cellId = CellId(id ?: UUID.randomUUID().toString())
        val cellMetadata = CellMetadata(metadata.toMetadataMap())
        val cellSource = Source(source)
        return when (cellType) {
            "code" -> CodeCell(
                id = cellId,
                metadata = cellMetadata,
                source = cellSource,
                outputs = outputs.map { it.toDomain() },
                executionCount = executionCount?.let { ExecutionCount(it) },
            )

            "markdown" -> MarkdownCell(
                id = cellId,
                metadata = cellMetadata,
                source = cellSource,
                attachments = attachments?.toAttachments() ?: emptyList(),
            )

            "raw" -> RawCell(id = cellId, metadata = cellMetadata, source = cellSource)

            else -> throw NotebookParseException.UnknownCellType(cellType)
        }
    }

    private fun Cell.toDto(): CellJsonDto = when (this) {
        is CodeCell -> CellJsonDto(
            cellType = "code",
            id = id.value,
            metadata = metadata.values.toJsonObject(),
            source = source.text,
            outputs = outputs.map { it.toDto() },
            executionCount = executionCount?.value,
        )

        is MarkdownCell -> CellJsonDto(
            cellType = "markdown",
            id = id.value,
            metadata = metadata.values.toJsonObject(),
            source = source.text,
            attachments = attachments.toAttachmentsJson(),
        )

        is RawCell -> CellJsonDto(
            cellType = "raw",
            id = id.value,
            metadata = metadata.values.toJsonObject(),
            source = source.text,
        )
    }

    private fun OutputJsonDto.toDomain(): CellOutput = when (outputType) {
        "stream" -> StreamOutput(name = name ?: "stdout", text = text.orEmpty())

        "display_data" -> DisplayDataOutput(
            data = data?.toMimeMap() ?: emptyMap(),
            metadata = metadata.toMetadataMap(),
        )

        "execute_result" -> ExecuteResultOutput(
            data = data?.toMimeMap() ?: emptyMap(),
            executionCount = executionCount?.let { ExecutionCount(it) },
            metadata = metadata.toMetadataMap(),
        )

        "error" -> ErrorOutput(name = ename.orEmpty(), value = evalue.orEmpty(), traceback = traceback)

        else -> throw NotebookParseException.UnknownOutputType(outputType)
    }

    private fun CellOutput.toDto(): OutputJsonDto = when (this) {
        is StreamOutput -> OutputJsonDto(outputType = "stream", name = name, text = text)

        is DisplayDataOutput -> OutputJsonDto(
            outputType = "display_data",
            data = data.toMimeJson(),
            metadata = metadata.toJsonObject(),
        )

        is ExecuteResultOutput -> OutputJsonDto(
            outputType = "execute_result",
            data = data.toMimeJson(),
            executionCount = executionCount?.value,
            metadata = metadata.toJsonObject(),
        )

        is ErrorOutput -> OutputJsonDto(outputType = "error", ename = name, evalue = value, traceback = traceback)
    }

    /** mimetype -> content, content assumed to be a plain JSON string per mimetype (matches our fixtures). */
    private fun JsonObject.toMimeMap(): Map<String, String> =
        mapValues { (_, v) -> (v as? JsonPrimitive)?.content.orEmpty() }

    private fun Map<String, String>.toMimeJson(): JsonObject =
        JsonObject(mapValues { (_, v) -> JsonPrimitive(v) })

    private fun JsonObject.toAttachments(): List<Attachment> =
        map { (filename, mimebundle) ->
            Attachment(
                filename = filename,
                data = (mimebundle as? JsonObject)?.toMimeMap() ?: emptyMap(),
            )
        }

    private fun List<Attachment>.toAttachmentsJson(): JsonObject? =
        if (isEmpty()) null else JsonObject(associate { it.filename to it.data.toMimeJson() })
}
