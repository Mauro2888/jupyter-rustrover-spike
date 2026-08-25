package dev.jupyterspike.domain

/**
 * Domain-owned stand-in for arbitrary JSON (nbformat metadata is an open
 * object -- kernelspec, language_info, and whatever else a tool stashed
 * there). The domain must not import kotlinx.serialization.json.JsonElement
 * directly (see the Persistence Boundary rule), so this is its own small
 * tree type; the dto/mapper layer converts to and from real JsonElement.
 */
sealed interface MetadataValue {
    data class StringValue(val value: String) : MetadataValue
    data class NumberValue(val value: Double) : MetadataValue
    data class BooleanValue(val value: Boolean) : MetadataValue
    data class ObjectValue(val value: Map<String, MetadataValue>) : MetadataValue
    data class ArrayValue(val value: List<MetadataValue>) : MetadataValue
    data object NullValue : MetadataValue
}
