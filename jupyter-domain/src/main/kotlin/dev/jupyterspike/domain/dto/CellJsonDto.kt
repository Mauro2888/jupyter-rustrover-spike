package dev.jupyterspike.domain.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One flat shape for all three cell_type values, discriminated by [cellType]
 * at the mapper layer rather than via kotlinx.serialization polymorphism --
 * simpler for a shape this small. Fields irrelevant to a given cell_type
 * (e.g. executionCount on markdown) are just ignored by the mapper.
 *
 * source is kept as a raw [JsonElement] here, not a plain String: nbformat
 * allows it to be either a single string or a JSON array of per-line
 * strings (the form most real Jupyter/JupyterLab saves actually produce),
 * and this DTO must decode both without failing. Normalizing the array form
 * down to one String is the DTO <-> domain boundary's job -- see
 * NotebookMapper.toSourceText() -- same principle as metadata/attachments
 * staying raw JsonObject here and getting shaped in the mapper.
 */
@Serializable
data class CellJsonDto(
    @SerialName("cell_type") val cellType: String,
    val id: String? = null,
    val metadata: JsonObject = JsonObject(emptyMap()),
    val source: JsonElement = JsonPrimitive(""),
    val outputs: List<OutputJsonDto> = emptyList(),
    @SerialName("execution_count") val executionCount: Int? = null,
    val attachments: JsonObject? = null,
)
