package dev.jupyterspike.domain.dto

import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Controlled failure modes for the .ipynb boundary -- never a raw kotlinx.serialization exception. */
sealed class NotebookParseException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidJson(cause: Throwable) : NotebookParseException("Notebook JSON is malformed", cause)
    class UnknownCellType(cellType: String) : NotebookParseException("Unknown cell_type: \"$cellType\"")
    class UnknownOutputType(outputType: String) : NotebookParseException("Unknown output_type: \"$outputType\"")
}

object NotebookJsonCodec {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        prettyPrint = true
    }

    fun parse(text: String): NotebookJsonDto =
        try {
            json.decodeFromString(NotebookJsonDto.serializer(), text)
        } catch (e: SerializationException) {
            throw NotebookParseException.InvalidJson(e)
        } catch (e: IllegalArgumentException) {
            // kotlinx.serialization throws this (not SerializationException)
            // for some malformed-structure cases, e.g. a field with the wrong
            // JSON kind for its declared type.
            throw NotebookParseException.InvalidJson(e)
        }

    fun stringify(dto: NotebookJsonDto): String = json.encodeToString(dto)
}
