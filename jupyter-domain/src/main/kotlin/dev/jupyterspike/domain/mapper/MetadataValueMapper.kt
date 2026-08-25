package dev.jupyterspike.domain.mapper

import dev.jupyterspike.domain.MetadataValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** The only place kotlinx.serialization.json.JsonElement and MetadataValue meet. */
internal fun JsonElement.toMetadataValue(): MetadataValue = when (this) {
    is JsonNull -> MetadataValue.NullValue
    is JsonArray -> MetadataValue.ArrayValue(map { it.toMetadataValue() })
    is JsonObject -> MetadataValue.ObjectValue(mapValues { (_, v) -> v.toMetadataValue() })
    is JsonPrimitive -> when {
        isString -> MetadataValue.StringValue(content)
        booleanOrNull != null -> MetadataValue.BooleanValue(booleanOrNull!!)
        doubleOrNull != null -> MetadataValue.NumberValue(doubleOrNull!!)
        else -> MetadataValue.StringValue(content)
    }
}

internal fun MetadataValue.toJsonElement(): JsonElement = when (this) {
    is MetadataValue.NullValue -> JsonNull
    is MetadataValue.StringValue -> JsonPrimitive(value)
    is MetadataValue.NumberValue -> JsonPrimitive(value)
    is MetadataValue.BooleanValue -> JsonPrimitive(value)
    is MetadataValue.ArrayValue -> JsonArray(value.map { it.toJsonElement() })
    is MetadataValue.ObjectValue -> JsonObject(value.mapValues { (_, v) -> v.toJsonElement() })
}

internal fun JsonObject.toMetadataMap(): Map<String, MetadataValue> = mapValues { (_, v) -> v.toMetadataValue() }

internal fun Map<String, MetadataValue>.toJsonObject(): JsonObject =
    JsonObject(mapValues { (_, v) -> v.toJsonElement() })
