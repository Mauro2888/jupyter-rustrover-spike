package dev.jupyterspike.application.kernel

/** What to launch, not how -- the "how" (Python path, ZMQ, process) is infrastructure. */
data class KernelSpec(
    val name: String,
    val displayName: String = name,
    val language: String = "python",
)
