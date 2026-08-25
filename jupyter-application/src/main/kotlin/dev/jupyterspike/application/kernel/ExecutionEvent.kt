package dev.jupyterspike.application.kernel

/**
 * The public contract of [dev.jupyterspike.application.usecase.ExecuteCell] --
 * what a UI/state layer actually consumes. Not to be confused with
 * dev.jupyterspike.kernel.ExecutionEvent in the plugin module (the spike's
 * own ZMQ transport): that one is pre-existing, untouched infrastructure
 * living in the wrong architectural place on purpose (it predates this PR).
 * Reconnecting the spike's KernelClient to this port, and retiring its
 * ExecutionEvent in favor of this one, is future work (PR 3), not this PR.
 */
sealed interface ExecutionEvent {
    data object Started : ExecutionEvent
    data class Stream(val name: String, val text: String) : ExecutionEvent
    data class DisplayData(val mimeType: String, val data: String) : ExecutionEvent
    data class Result(val text: String, val executionCount: Int?) : ExecutionEvent
    data class Error(val name: String, val value: String, val traceback: List<String>) : ExecutionEvent
    data object Completed : ExecutionEvent
}
