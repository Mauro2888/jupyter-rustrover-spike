package dev.jupyterspike.application.kernel

data class ExecuteRequest(
    val code: String,
    val silent: Boolean = false,
    val storeHistory: Boolean = true,
)
