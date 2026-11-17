package dev.testingsuite.rest

import com.fasterxml.jackson.databind.ObjectMapper
import dev.testingsuite.core.TraceCarrier
import dev.testingsuite.core.TraceCarriers
import java.net.URI
import java.net.http.HttpClient
import java.util.function.Supplier

/**
 * How requests reach the application: where it listens, which header carries the test id, how bodies
 * are converted. One per test run, shared by all scenarios and thread-safe.
 *
 * Calls go over a real HTTP connection with the JDK client, so the application sees what it sees in
 * production. The client is asynchronous: the test thread stays free to handle exit calls while a request is in flight.
 */
public class RestTransport @JvmOverloads constructor(
    private val baseUri: Supplier<URI>,
    public val carrier: TraceCarrier = TraceCarriers.w3c(),
    public val mapper: ObjectMapper = ObjectMapper().findAndRegisterModules(),
    public val client: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
) {
    /** For an application whose address is known up front. */
    public constructor(baseUri: URI) : this(Supplier { baseUri })

    /** Asked for on every call: the port of an application that listens on a random one is known only after it started. */
    internal fun base(): URI = baseUri.get()
}
