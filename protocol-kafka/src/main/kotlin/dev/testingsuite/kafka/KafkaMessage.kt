package dev.testingsuite.kafka

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import dev.testingsuite.core.CachedConversions

/**
 * One record on a topic, in either direction. The [value] is whatever the seam has: the object the
 * application handed to its producer, or the serialized form (a JSON `String` or `byte[]`).
 * Expectations ask for the type they need and get the value converted to it.
 */
public class KafkaMessage(
    public val topic: String,
    public val key: Any?,
    public val value: Any?,
    public val headers: Map<String, String>,
    private val mapper: ObjectMapper,
) : CachedConversions() {

    /** The value as the text that goes on the wire: strings and bytes as they are, objects as JSON. */
    public fun valueAsText(): String? = when (value) {
        null -> null
        is String -> value
        is ByteArray -> String(value, Charsets.UTF_8)
        else -> mapper.writeValueAsString(value)
    }

    /** The value as the bytes that go on the wire. */
    public fun valueAsBytes(): ByteArray? = when (value) {
        is ByteArray -> value
        else -> valueAsText()?.toByteArray(Charsets.UTF_8)
    }

    override fun <T> convert(type: Class<T>): T? {
        val v = value ?: return null
        if (type.isInstance(v)) return type.cast(v)
        return try {
            when (v) {
                is String -> mapper.readValue(v, type)
                is ByteArray -> mapper.readValue(v, type)
                else -> mapper.convertValue(v, type)
            }
        } catch (e: JsonProcessingException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    override fun toString(): String = "KafkaMessage(topic=$topic, key=$key, value=${abbreviated(value)})"

    public companion object {
        /** The id of the exit point of [topic], as used in expectations and in the manifest. */
        @JvmStatic
        public fun exitPoint(topic: String): String = "kafka:$topic"

        private fun abbreviated(value: Any?): String {
            val text = if (value is ByteArray) String(value, Charsets.UTF_8) else value.toString()
            return if (text.length <= MAX_TEXT) text else text.take(MAX_TEXT) + "... (${text.length} chars)"
        }

        private const val MAX_TEXT = 500
    }
}
