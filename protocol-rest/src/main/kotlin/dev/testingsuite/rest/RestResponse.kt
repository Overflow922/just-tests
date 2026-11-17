package dev.testingsuite.rest

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import java.lang.reflect.Type
import java.util.TreeMap

/** What the application answered. A 4xx or 5xx status is an ordinary response here, not an exception. */
public class RestResponse<R> internal constructor(
    public val status: Int,
    headers: Map<String, List<String>>,
    public val rawBody: String,
    private val mapper: ObjectMapper,
    private val bodyType: Type?,
) {
    /** Header names are case-insensitive. */
    public val headers: Map<String, List<String>> = TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER).apply { putAll(headers) }

    public fun header(name: String): String? = headers[name]?.firstOrNull()

    public val isSuccessful: Boolean
        get() = status in 200..299

    /** The body converted to the response type of the call; null if the body is empty. Converted on every call. */
    public fun body(): R? {
        val type = checkNotNull(bodyType) { "No response type was declared for this call, so the body cannot be converted: $this" }
        if (rawBody.isBlank()) return null
        return try {
            mapper.readValue(rawBody, mapper.typeFactory.constructType(type))
        } catch (e: JsonProcessingException) {
            throw IllegalStateException("The response body is not a $type: ${abbreviate(rawBody)}", e)
        }
    }

    override fun toString(): String = "RestResponse(status=$status, body=${abbreviate(rawBody)})"
}

internal fun abbreviate(text: String, max: Int = 500): String =
    if (text.length <= max) text else text.take(max) + "... (${text.length} chars)"
