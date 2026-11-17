package dev.testingsuite.rest

import dev.testingsuite.core.EntryCall
import dev.testingsuite.core.EntryCallable
import dev.testingsuite.core.EntryCheck
import dev.testingsuite.core.EntryHandle
import dev.testingsuite.core.Scenario
import dev.testingsuite.core.ScenarioFailure
import dev.testingsuite.core.TestId
import java.lang.reflect.Type
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CompletableFuture
import java.util.function.Function

/**
 * One request to the application, prepared by a driver. Nothing is sent until [execute], [fire], or a reaction
 * fires it with `then(...)`.
 *
 * What the application answers is checked with [expect], which describes the call and so works wherever the
 * call is fired from:
 *
 * ```java
 * OrderCreated created = orders.create(order).expect(Responses.created()).execute().body();
 *
 * events.receive(OrderPlaced.class).then(placed -> orders.get(placed.orderId()).expect(Responses.ok()));
 * ```
 */
public class RestCall<R> internal constructor(
    private val scenario: Scenario,
    private val transport: RestTransport,
    private val method: HttpMethod,
    private val template: String,
    private val responseType: Type?,
) : EntryCallable {
    private val pathVariables = LinkedHashMap<String, String>()
    private val query = ArrayList<Pair<String, String>>()
    private val headers = LinkedHashMap<String, String>()
    private val checks = ArrayList<ResponseCheck<R>>()
    private var body: Any? = null

    /** Fills `{name}` of the path. The value is encoded. */
    public fun path(name: String, value: Any): RestCall<R> = apply { pathVariables[name] = value.toString() }

    /** Adds a query parameter. A null value leaves the parameter out, which is what optional parameters want. */
    public fun query(name: String, value: Any?): RestCall<R> = apply { if (value != null) query += name to value.toString() }

    public fun header(name: String, value: Any?): RestCall<R> = apply { if (value != null) headers[name] = value.toString() }

    /** The request body, sent as JSON. */
    public fun body(body: Any?): RestCall<R> = apply { this.body = body }

    /**
     * What the answer must look like, for example `Responses.created()`. Several `expect`s all apply, and each one
     * that fails is a problem of the scenario. The checks run in the test thread when the answer arrives.
     */
    public fun expect(check: ResponseCheck<R>): RestCall<R> = apply { checks += check }

    /** The call, with its checks, as an entry call of the scenario. This is what `Expectation.then(...)` fires. */
    override fun toEntryCall(): EntryCall<RestResponse<R>> {
        val call = EntryCall("$method $template", body, Function { id -> start(id) })
        checks.toList().forEach { check -> call.expect(EntryCheck { response -> check.check(response) }) }
        return call
    }

    /** Starts the call and returns at once. Wait with [Scenario.await]. */
    public fun fire(): EntryHandle<RestResponse<R>> = scenario.fire(toEntryCall())

    /**
     * Sends the request and waits for the answer, handling exit calls of the scenario meanwhile.
     * If a check declared with [expect] rejects the answer, this throws [ScenarioFailure].
     */
    public fun execute(): RestResponse<R> = scenario.execute(toEntryCall())

    private fun start(id: TestId): CompletableFuture<RestResponse<R>> {
        val sent = LinkedHashMap(headers)
        sent.putIfMissing("Accept", "application/json")
        val publisher = if (body == null) {
            HttpRequest.BodyPublishers.noBody()
        } else {
            sent.putIfMissing("Content-Type", "application/json")
            HttpRequest.BodyPublishers.ofString(transport.mapper.writeValueAsString(body))
        }
        transport.carrier.inject(id, sent)

        val request = HttpRequest.newBuilder(uri())
            .timeout(scenario.config.timeout)
            .method(method.name, publisher)
        sent.forEach { (name, value) -> request.header(name, value) }

        return transport.client.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString()).thenApply { response ->
            RestResponse<R>(response.statusCode(), response.headers().map(), response.body(), transport.mapper, responseType)
        }
    }

    private fun uri(): URI {
        var path = template
        for ((name, value) in pathVariables) path = path.replace("{$name}", encodePath(value))
        val missing = UNRESOLVED.findAll(path).map { it.value }.toList()
        check(missing.isEmpty()) { "Path variable(s) $missing of '$method $template' were not set" }
        val queryString = if (query.isEmpty()) "" else query.joinToString("&", "?") { (name, value) -> "${encode(name)}=${encode(value)}" }
        return URI.create(transport.base().toString().trimEnd('/') + path + queryString)
    }

    private fun MutableMap<String, String>.putIfMissing(name: String, value: String) {
        if (keys.none { it.equals(name, ignoreCase = true) }) this[name] = value
    }

    private companion object {
        val UNRESOLVED = Regex("\\{[^/{}]+}")

        fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)

        /** URLEncoder is for forms: a space would become '+', which in a path means a plus. */
        fun encodePath(value: String): String = encode(value).replace("+", "%20")
    }
}
