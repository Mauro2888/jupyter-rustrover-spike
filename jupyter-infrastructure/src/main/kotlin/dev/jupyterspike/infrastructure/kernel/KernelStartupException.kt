package dev.jupyterspike.infrastructure.kernel

/** Controlled failure for everything that can go wrong before a kernel is usable. */
class KernelStartupException(message: String) : Exception(message)
