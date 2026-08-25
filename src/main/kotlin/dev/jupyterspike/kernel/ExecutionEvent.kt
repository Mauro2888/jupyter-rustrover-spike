package dev.jupyterspike.kernel

/**
 * What the UI actually consumes. No ZMQ, no JSON, no Jupyter message types.
 *
 * In the full plan this type lives in the application layer and is the
 * contract that FakeKernelGateway also satisfies.
 */
sealed interface ExecutionEvent {
    data object Started : ExecutionEvent

    data class Stream(val name: String, val text: String) : ExecutionEvent

    data class Result(val text: String, val executionCount: Int?) : ExecutionEvent

    data class DisplayData(val mimeType: String, val data: String) : ExecutionEvent

    data class Error(
        val name: String,
        val value: String,
        val traceback: List<String>,
    ) : ExecutionEvent

    data object Completed : ExecutionEvent
}
