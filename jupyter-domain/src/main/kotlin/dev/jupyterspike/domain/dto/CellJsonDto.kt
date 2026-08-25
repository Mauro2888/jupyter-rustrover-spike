package dev.jupyterspike.domain.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * One flat shape for all three cell_type values, discriminated by [cellType]
 * at the mapper layer rather than via kotlinx.serialization polymorphism --
 * simpler for a shape this small. Fields irrelevant to a given cell_type
 * (e.g. executionCount on markdown) are just ignored by the mapper.
 *
 * source is stored as a plain JSON string. nbformat also allows an array of
 * lines; our own fixtures always use the string form, so no custom
 * serializer is needed here.
 */
@Serializable
data class CellJsonDto(
    @SerialName("cell_type") val cellType: String,
    val id: String? = null,
    val metadata: JsonObject = JsonObject(emptyMap()),
    val source: String = "",
    val outputs: List<OutputJsonDto> = emptyList(),
    @SerialName("execution_count") val executionCount: Int? = null,
    val attachments: JsonObject? = null,
)
