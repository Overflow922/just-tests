package dev.testingsuite.rest

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * A local HTTP server that stands in for the services the application calls. It hands every request
 * to [RestExits], so the application's HTTP client of any kind (RestTemplate, WebClient, Feign, a
 * client inside a dependency) works unchanged. The only thing that has to change is the address:
 * the application is started with the URL of this server in place of the real one
 * (`payment.url=` [baseUri]).
 *
 * Each declared service gets its own path on the server, so one server can stand in for several services.
 */
public class RestStubServer(private val exits: RestExits) : AutoCloseable {
    private val threadNumber = AtomicInteger()
    private val threads = Executors.newCachedThreadPool { r ->
        Thread(r, "testing-suite-rest-stub-${threadNumber.incrementAndGet()}").apply { isDaemon = true }
    }
    private val host = "127.0.0.1"
    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getByName(host), 0), 0)

    init {
        server.executor = threads
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    /** The address of the server, or of [path] on it. */
    @JvmOverloads
    public fun baseUri(path: String = ""): URI = URI.create("http://$host:${server.address.port}$path")

    private fun handle(exchange: HttpExchange) {
        try {
            val target = exchange.requestURI
            val uri = URI.create("http://$host:${server.address.port}${target.rawPath}" + (target.rawQuery?.let { "?$it" } ?: ""))
            val headers = LinkedHashMap<String, String>()
            exchange.requestHeaders.forEach { (name, values) -> values.firstOrNull()?.let { headers[name] = it } }
            val body = exchange.requestBody.readAllBytes().takeIf { it.isNotEmpty() }?.toString(Charsets.UTF_8)

            write(exchange, exits.handle(exchange.requestMethod, uri, headers, body))
        } catch (t: Throwable) {
            write(exchange, RestRawResponse(500, emptyMap(), "The stub server failed to handle the request: $t"))
        } finally {
            exchange.close()
        }
    }

    private fun write(exchange: HttpExchange, response: RestRawResponse) {
        response.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
        val bytes = response.body?.toByteArray(Charsets.UTF_8)
        val bodyless = bytes == null || bytes.isEmpty() || exchange.requestMethod == "HEAD" ||
            response.status == 204 || response.status == 304 || response.status in 100..199
        if (bodyless) {
            exchange.sendResponseHeaders(response.status, -1)
        } else {
            exchange.sendResponseHeaders(response.status, bytes.size.toLong())
            exchange.responseBody.write(bytes)
        }
    }

    override fun close() {
        server.stop(0)
        threads.shutdownNow()
    }
}
