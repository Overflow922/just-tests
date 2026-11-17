package dev.testingsuite.rest

/**
 * The answer a test gives to a request of the application: `expectation.respond(r -> RestReply.status(404))`.
 * An expectation may also answer with a plain object: that is a 200 response with the object as JSON.
 */
public class RestReply private constructor(
    public val status: Int,
    public val headers: Map<String, String>,
    /** A `String` is sent as is, any other object as JSON, null as no body. */
    public val body: Any?,
) {
    public fun withHeader(name: String, value: String): RestReply = RestReply(status, headers + (name to value), body)

    public companion object {
        @JvmStatic
        public fun ok(): RestReply = RestReply(200, emptyMap(), null)

        @JvmStatic
        public fun ok(body: Any?): RestReply = RestReply(200, emptyMap(), body)

        @JvmStatic
        public fun status(status: Int): RestReply = RestReply(status, emptyMap(), null)

        @JvmStatic
        public fun status(status: Int, body: Any?): RestReply = RestReply(status, emptyMap(), body)
    }
}

/** What the exit seam hands back to the adapter, ready to be written into the application's HTTP client response. */
public class RestRawResponse(
    public val status: Int,
    public val headers: Map<String, String>,
    public val body: String?,
)
