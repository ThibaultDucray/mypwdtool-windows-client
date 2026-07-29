package fr.tducray.mypwdtool.nativehost

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A dynamically-typed JSON object as a plain `Map<String, Any?>` — mirrors Swift's
 * `[String: Any]` / `JSONSerialization` usage in `ChromeHostSocketListener`/`NativeMessageRouter`,
 * since the native-messaging action vocabulary is intentionally loose JSON, not a fixed
 * `@Serializable` schema (every action has a different shape, and Chrome's own messages are
 * arbitrary JSON to begin with).
 */
object NativeHostJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun decode(bytes: ByteArray): Map<String, Any?> {
        val element = json.parseToJsonElement(bytes.decodeToString())
        return (element as? JsonObject)?.toKotlinMap() ?: emptyMap()
    }

    fun encode(map: Map<String, Any?>): ByteArray =
        JsonObject(map.mapValues { it.value.toJsonElement() }).toString().encodeToByteArray()

    private fun JsonObject.toKotlinMap(): Map<String, Any?> = mapValues { it.value.toKotlin() }

    private fun JsonElement.toKotlin(): Any? = when (this) {
        is JsonNull -> null
        is JsonObject -> toKotlinMap()
        is JsonArray -> jsonArray.map { it.toKotlin() }
        is JsonPrimitive -> when {
            !isString && booleanOrNull != null -> jsonPrimitive.boolean
            !isString && this.contentOrNull?.toLongOrNull() != null -> content.toLong()
            !isString && this.contentOrNull?.toDoubleOrNull() != null -> content.toDouble()
            else -> contentOrNull
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun Any?.toJsonElement(): JsonElement = when (this) {
        null -> JsonNull
        is JsonElement -> this
        is Map<*, *> -> JsonObject((this as Map<String, Any?>).mapValues { it.value.toJsonElement() })
        is List<*> -> JsonArray(map { it.toJsonElement() })
        is Boolean -> JsonPrimitive(this)
        is Number -> JsonPrimitive(this)
        is String -> JsonPrimitive(this)
        else -> JsonPrimitive(toString())
    }
}

/**
 * Chrome's native-messaging framing (https://developer.chrome.com/docs/extensions/develop/concepts/native-messaging):
 * a 4-byte little-endian message length, followed by that many bytes of UTF-8 JSON. The loopback
 * socket between the `:chromeHost` process and the desktopApp reuses the exact same framing —
 * `:chromeHost` just passes bytes straight through, nothing needs re-encoding — matching
 * `ChromeHostSocketListener.swift`'s own reasoning for doing the same on macOS.
 */
object NativeHostFraming {
    fun readMessage(input: InputStream): ByteArray? {
        val lengthBytes = readExact(input, 4) ?: return null
        val length = ByteBuffer.wrap(lengthBytes).order(ByteOrder.LITTLE_ENDIAN).int
        if (length <= 0 || length >= NativeHostProtocol.MAX_MESSAGE_BYTES) return null
        return readExact(input, length)
    }

    fun writeMessage(output: OutputStream, bytes: ByteArray) {
        val lengthBytes = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(bytes.size).array()
        output.write(lengthBytes)
        output.write(bytes)
        output.flush()
    }

    private fun readExact(input: InputStream, count: Int): ByteArray? {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(buffer, offset, count - offset)
            if (n < 0) return null
            offset += n
        }
        return buffer
    }
}
