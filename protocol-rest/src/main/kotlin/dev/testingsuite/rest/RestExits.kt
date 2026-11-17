package dev.testingsuite.rest

import com.fasterxml.jackson.databind.ObjectMapper
import dev.testingsuite.core.ExitCall
import dev.testingsuite.core.ScenarioRegistry
import dev.testingsuite.core.TraceCarrier
import dev.testingsuite.core.TraceCarriers
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The seam for calls the application makes to other services. An adapter calls [handle] instead of
 * sending the request over the network, from whatever place it controls (an HTTP client interceptor,
 * a request factory), and writes the returned response into the answer the application gets.
 *
 * The test id is read from the request's headers with the [carrier]; the application has to propagate
 * it (a precondition of the framework). A request without it is an orphan, see [ScenarioRegistry].
 */
public class RestExits @JvmOverloads constructor(
    private val registry: ScenarioRegistry = ScenarioRegistry.global(),
    private val carrier: TraceCarrier = TraceCarriers.w3c(),
    private val mapper: ObjectMapper = ObjectMapper().findAndRegisterModules(),
) {
    private val routes = CopyOnWriteArrayList<RestExitRoute>()

    /** Declares a call of the application to another service. Done once, after the application has started. */
    public fun addRoute(route: RestExitRoute): RestExits = apply { routes += route }

    public fun handle(method: String, uri: URI, headers: Map<String, String>, body: String?): RestRawResponse {
        val verb = method.uppercase()
        var exitPoint = "$verb $uri" // a call to a place nobody declared is reported as unexpected
        var pathVariables: Map<String, String> = emptyMap()
        for (route in routes) {
            val variables = route.match(verb, uri) ?: continue
            exitPoint = route.exitPoint
            pathVariables = variables
            break
        }
        val request = RestRequest(verb, uri, headers, body, pathVariables, mapper)
        val reply = registry.dispatch(carrier.extract(headers), ExitCall(exitPoint, request, headers))
        return toResponse(reply, "$verb $uri")
    }

    private fun toResponse(reply: Any?, what: String): RestRawResponse = when (reply) {
        // Nobody answered: no scenario, or no expectation. The application sees an error, the scenario a problem.
        null -> RestRawResponse(NOT_IMPLEMENTED, emptyMap(), "No expectation answers $what")
        is RestReply -> RestRawResponse(reply.status, withJsonType(reply.headers, reply.body), serialize(reply.body))
        else -> RestRawResponse(200, withJsonType(emptyMap(), reply), serialize(reply))
    }

    private fun serialize(body: Any?): String? = when (body) {
        null -> null
        is String -> body
        else -> mapper.writeValueAsString(body)
    }

    private fun withJsonType(headers: Map<String, String>, body: Any?): Map<String, String> =
        if (body == null || body is String || headers.keys.any { it.equals("Content-Type", ignoreCase = true) }) headers
        else headers + ("Content-Type" to "application/json")

    private companion object {
        const val NOT_IMPLEMENTED = 501
    }
}
