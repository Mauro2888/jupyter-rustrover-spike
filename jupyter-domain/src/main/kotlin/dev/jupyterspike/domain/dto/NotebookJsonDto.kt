package dev.jupyterspike.domain.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * The .ipynb wire shape (nbformat 4). This is NOT the domain model -- see
 * NotebookMapper for the DTO -> domain boundary. Only this file (and
 * CellJsonDto / OutputJsonDto) may be @Serializable.
 */
@Serializable
data class NotebookJsonDto(
    val cells: List<CellJsonDto> = emptyList(),
    val metadata: JsonObject = JsonObject(emptyMap()),
    val nbformat: Int = 4,
    @SerialName("nbformat_minor") val nbformatMinor: Int = 5,
)
