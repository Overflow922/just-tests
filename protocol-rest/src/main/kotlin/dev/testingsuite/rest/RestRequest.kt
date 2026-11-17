package dev.testingsuite.rest

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import dev.testingsuite.core.CachedConversions
import java.net.URI
import java.net.URLDecoder

/**
 * A request the application sent to another service. It is the payload of the exit call: an
 * expectation for a body class sees the body converted to it, an expectation for [RestRequest]
 * sees the whole request (path variables, query, headers).
 */
public class RestRequest(
    public val method: String,
    public val uri: URI,
    public val headers: Map<String, String>,
    /** The body as sent, or null if there is none. */
    public val body: String?,
    /** Variables of the matched path template, `{id}` of `/users/{id}`. Empty if no route matched. */
    public val pathVariables: Map<String, String>,
    private val mapper: ObjectMapper,
) : CachedConversions() {

    public fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /** Query parameters, decoded. A parameter given several times has several values. */
    public fun query(): Map<String, List<String>> {
        val raw = uri.rawQuery ?: return emptyMap()
        val parameters = LinkedHashMap<String, MutableList<String>>()
        for (pair in raw.split('&').filter { it.isNotEmpty() }) {
            val name = URLDecoder.decode(pair.substringBefore('='), Charsets.UTF_8)
            val value = URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8)
            parameters.getOrPut(name) { ArrayList() } += value
        }
        return parameters
    }

    public fun query(name: String): String? = query()[name]?.firstOrNull()

    override fun <T> convert(type: Class<T>): T? {
        val text = body?.takeIf { it.isNotBlank() } ?: return null
        if (type == String::class.java) return type.cast(text)
        return try {
            mapper.readValue(text, type)
        } catch (e: JsonProcessingException) {
            null
        }
    }

    override fun toString(): String {
        val shown = body?.let { if (it.length <= MAX_BODY) it else it.take(MAX_BODY) + "... (${it.length} chars)" }
        return "$method $uri" + (shown?.let { " body=$it" } ?: "")
    }

    private companion object {
        const val MAX_BODY = 500
    }
}
