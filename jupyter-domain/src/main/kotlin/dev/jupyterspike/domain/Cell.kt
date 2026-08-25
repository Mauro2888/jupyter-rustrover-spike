package dev.jupyterspike.domain

data class CellMetadata(val values: Map<String, MetadataValue> = emptyMap())

sealed interface Cell {
    val id: CellId
    val metadata: CellMetadata
    val source: Source
}

data class CodeCell(
    override val id: CellId,
    override val metadata: CellMetadata,
    override val source: Source,
    val outputs: List<CellOutput> = emptyList(),
    val executionCount: ExecutionCount? = null,
) : Cell

data class MarkdownCell(
    override val id: CellId,
    override val metadata: CellMetadata,
    override val source: Source,
    val attachments: List<Attachment> = emptyList(),
) : Cell

data class RawCell(
    override val id: CellId,
    override val metadata: CellMetadata,
    override val source: Source,
) : Cell

/** filename -> mimetype -> base64 payload, one entry per mimetype. */
data class Attachment(val filename: String, val data: Map<String, String>)
