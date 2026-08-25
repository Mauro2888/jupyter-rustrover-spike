package dev.jupyterspike.domain.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** One flat shape for stream / display_data / execute_result / error, discriminated by [outputType]. */
@Serializable
data class OutputJsonDto(
    @SerialName("output_type") val outputType: String,
    val name: String? = null,
    val text: String? = null,
    val data: JsonObject? = null,
    val metadata: JsonObject = JsonObject(emptyMap()),
    @SerialName("execution_count") val executionCount: Int? = null,
    val ename: String? = null,
    val evalue: String? = null,
    val traceback: List<String> = emptyList(),
)
