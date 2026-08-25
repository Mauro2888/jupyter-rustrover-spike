package dev.jupyterspike.domain

data class NotebookMetadata(val values: Map<String, MetadataValue> = emptyMap())

/**
 * Aggregate root. Deliberately does not own a KernelSession -- notebook and
 * kernel lifecycle are separate aggregates (PR 2).
 */
data class Notebook(
    val id: NotebookId,
    val metadata: NotebookMetadata,
    val cells: List<Cell>,
    val nbformat: Int = 4,
    val nbformatMinor: Int = 5,
)
