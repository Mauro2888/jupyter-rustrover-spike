package dev.jupyterspike.application.kernel

/**
 * One message as decoded by the (future) infrastructure adapter, still
 * un-correlated to any specific execution request -- that correlation and
 * the translation into the public [ExecutionEvent] contract is [ExecuteCell]'s
 * job, not the gateway's. In particular [Idle] just means "the kernel went
 * idle"; it becomes [ExecutionEvent.Completed] only once the use case has
 * matched it to the request currently in flight.
 */
sealed interface KernelMessage {
    data class Stream(val name: String, val text: String) : KernelMessage
    data class DisplayData(val mimeType: String, val data: String) : KernelMessage
    data class ExecuteResult(val text: String, val executionCount: Int?) : KernelMessage
    data class KernelError(val name: String, val value: String, val traceback: List<String>) : KernelMessage
    data object Idle : KernelMessage
}
