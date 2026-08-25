package dev.jupyterspike.domain

sealed interface CellOutput

data class StreamOutput(val name: String, val text: String) : CellOutput

data class DisplayDataOutput(
    val data: Map<String, String>,
    val metadata: Map<String, MetadataValue> = emptyMap(),
) : CellOutput

data class ExecuteResultOutput(
    val data: Map<String, String>,
    val executionCount: ExecutionCount?,
    val metadata: Map<String, MetadataValue> = emptyMap(),
) : CellOutput

data class ErrorOutput(
    val name: String,
    val value: String,
    val traceback: List<String>,
) : CellOutput
