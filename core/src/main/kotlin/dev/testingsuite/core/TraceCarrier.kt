package dev.testingsuite.core

import java.util.UUID

/**
 * Puts the test id into the headers of an outgoing message and takes it out of an incoming one.
 *
 * The application must propagate the trace context itself (that is a precondition of the framework);
 * the carrier only says in which header and format the test id travels.
 */
public interface TraceCarrier {
    /** Writes [id] into the headers of a message that goes into the application. */
    public fun inject(id: TestId, headers: MutableMap<String, String>)

    /** The test id in the headers of a message that came out of the application, or null if there is none or it is malformed. */
    public fun extract(headers: Map<String, String>): TestId?
}

public object TraceCarriers {
    /** W3C Trace Context: `traceparent: 00-<trace id>-<span id>-01`. The test id must be 32 lowercase hex characters. */
    @JvmStatic
    public fun w3c(): TraceCarrier = W3C

    /** W3C Trace Context in a header of another name, for applications that renamed it. */
    @JvmStatic
    public fun w3c(header: String): TraceCarrier = W3c(header)

    /** B3 single header: `b3: <trace id>-<span id>-1`. */
    @JvmStatic
    public fun b3(): TraceCarrier = B3

    /** The B3 single-header format in a header of another name. */
    @JvmStatic
    public fun b3(header: String): TraceCarrier = B3Single(header)

    /** B3 multiple headers: `X-B3-TraceId`, `X-B3-SpanId`, `X-B3-Sampled`. */
    @JvmStatic
    public fun b3Multi(): TraceCarrier = B3Multi

    /** The test id as is in the header [header]. For applications with their own correlation header. */
    @JvmStatic
    public fun raw(header: String): TraceCarrier = Raw(header)
}

private val HEX32 = Regex("[0-9a-f]{32}")
private val HEX16 = Regex("[0-9a-f]{16}")
private val ZERO32 = "0".repeat(32)

private fun newSpanId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

/** Header names are case-insensitive: HTTP stacks and Kafka clients disagree about the case. */
private fun Map<String, String>.headerValue(name: String): String? =
    entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.trim()?.takeIf { it.isNotEmpty() }

private fun requireHex(id: TestId, format: String, vararg accepted: Regex) {
    require(accepted.any { it.matches(id.value) }) {
        "Test id '${id.value}' cannot travel in $format: it must be lowercase hex of the right length (32 characters for W3C)"
    }
}

private val W3C: TraceCarrier = W3c("traceparent")
private val B3: TraceCarrier = B3Single("b3")

private class W3c(private val header: String) : TraceCarrier {
    init {
        require(header.isNotBlank()) { "The header name must not be blank" }
    }

    override fun inject(id: TestId, headers: MutableMap<String, String>) {
        requireHex(id, "a W3C traceparent header", HEX32)
        headers[header] = "00-${id.value}-${newSpanId()}-01"
    }

    override fun extract(headers: Map<String, String>): TestId? {
        val parts = headers.headerValue(header)?.split('-') ?: return null
        if (parts.size < 4) return null
        val traceId = parts[1]
        if (!HEX32.matches(traceId) || traceId == ZERO32) return null
        return TestId.of(traceId)
    }
}

private class B3Single(private val header: String) : TraceCarrier {
    init {
        require(header.isNotBlank()) { "The header name must not be blank" }
    }

    override fun inject(id: TestId, headers: MutableMap<String, String>) {
        requireHex(id, "a B3 header", HEX32, HEX16)
        headers[header] = "${id.value}-${newSpanId()}-1"
    }

    override fun extract(headers: Map<String, String>): TestId? {
        val traceId = headers.headerValue(header)?.substringBefore('-') ?: return null
        return if (HEX32.matches(traceId) || HEX16.matches(traceId)) TestId.of(traceId) else null
    }
}

private object B3Multi : TraceCarrier {
    override fun inject(id: TestId, headers: MutableMap<String, String>) {
        requireHex(id, "B3 headers", HEX32, HEX16)
        headers["X-B3-TraceId"] = id.value
        headers["X-B3-SpanId"] = newSpanId()
        headers["X-B3-Sampled"] = "1"
    }

    override fun extract(headers: Map<String, String>): TestId? {
        val traceId = headers.headerValue("X-B3-TraceId") ?: return null
        return if (HEX32.matches(traceId) || HEX16.matches(traceId)) TestId.of(traceId) else null
    }
}

private class Raw(private val header: String) : TraceCarrier {
    init {
        require(header.isNotBlank()) { "The header name must not be blank" }
    }

    override fun inject(id: TestId, headers: MutableMap<String, String>) {
        headers[header] = id.value
    }

    override fun extract(headers: Map<String, String>): TestId? = headers.headerValue(header)?.let { TestId.of(it) }
}
