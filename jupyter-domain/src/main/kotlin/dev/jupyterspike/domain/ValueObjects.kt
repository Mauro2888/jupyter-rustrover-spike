package dev.jupyterspike.domain

@JvmInline
value class NotebookId(val value: String)

@JvmInline
value class CellId(val value: String)

@JvmInline
value class ExecutionCount(val value: Int)

@JvmInline
value class Source(val text: String)
