package dev.jupyterspike.infrastructure.kernel

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * A decoded Jupyter message. This is the boundary type: above this line nobody
 * knows ZMQ exists.
 */
data class JupyterMessage(
    val header: JsonObject,
    val parentHeader: JsonObject,
    val metadata: JsonObject,
    val content: JsonObject,
) {
    val type: String get() = header["msg_type"]?.jsonPrimitive?.content.orEmpty()
    val parentMsgId: String? get() = parentHeader["msg_id"]?.jsonPrimitive?.content
}

/**
 * Wire protocol v5 encode/decode.
 *
 * Frame layout:
 *   [identities...] | "<IDS|MSG>" | signature | header | parent | metadata | content | buffers...
 *
 * The signature is HMAC-SHA256 over exactly the four JSON blobs, in order,
 * as raw UTF-8 bytes. Getting the order or the encoding wrong is the single
 * most common reason a kernel silently ignores you.
 */
class MessageCodec(private val key: String) {

    private val json = Json { encodeDefaults = true }
    private val session = UUID.randomUUID().toString()

    fun newHeader(msgType: String): JsonObject = buildJsonObject {
        put("msg_id", UUID.randomUUID().toString())
        put("session", session)
        put("username", "jupyter-spike")
        put("date", Instant.now().toString())
        put("msg_type", msgType)
        put("version", PROTOCOL_VERSION)
    }

    /** Returns the frames to send, excluding routing identities. */
    fun encode(
        msgType: String,
        content: JsonObject,
        metadata: JsonObject = JsonObject(emptyMap()),
        parentHeader: JsonObject = JsonObject(emptyMap()),
    ): List<ByteArray> {
        val header = newHeader(msgType)
        val blobs = listOf(header, parentHeader, metadata, content)
            .map { json.encodeToString(JsonObject.serializer(), it).toByteArray(Charsets.UTF_8) }

        return buildList {
            add(DELIMITER.toByteArray(Charsets.UTF_8))
            add(sign(blobs).toByteArray(Charsets.UTF_8))
            addAll(blobs)
        }
    }

    /**
     * Decodes a received multipart message, skipping any leading identity
     * frames. Returns null if the delimiter is missing or the signature does
     * not verify.
     */
    fun decode(frames: List<ByteArray>): JupyterMessage? {
        val delimiterIndex = frames.indexOfFirst {
            it.toString(Charsets.UTF_8) == DELIMITER
        }
        if (delimiterIndex < 0 || frames.size < delimiterIndex + 6) return null

        val signature = frames[delimiterIndex + 1].toString(Charsets.UTF_8)
        val blobs = frames.subList(delimiterIndex + 2, delimiterIndex + 6)

        if (key.isNotEmpty() && !constantTimeEquals(signature, sign(blobs))) return null

        fun parse(b: ByteArray): JsonObject =
            runCatching { json.parseToJsonElement(b.toString(Charsets.UTF_8)) as JsonObject }
                .getOrElse { JsonObject(emptyMap()) }

        return JupyterMessage(
            header = parse(blobs[0]),
            parentHeader = parse(blobs[1]),
            metadata = parse(blobs[2]),
            content = parse(blobs[3]),
        )
    }

    private fun sign(blobs: List<ByteArray>): String {
        if (key.isEmpty()) return ""
        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        }
        blobs.forEach { mac.update(it) }
        return mac.doFinal().joinToString("") { "%02x".format(it) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    companion object {
        const val DELIMITER = "<IDS|MSG>"
        const val PROTOCOL_VERSION = "5.3"
    }
}
