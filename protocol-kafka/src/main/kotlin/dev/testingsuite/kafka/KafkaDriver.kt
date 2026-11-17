package dev.testingsuite.kafka

import com.fasterxml.jackson.databind.ObjectMapper
import dev.testingsuite.core.EntryCall
import dev.testingsuite.core.Scenario
import dev.testingsuite.core.TraceCarrier
import java.util.concurrent.CompletableFuture
import java.util.function.Function

/**
 * How a record gets into the application's listener. Implemented by an adapter: it may call the
 * listener directly, or put the record on a broker the application listens to.
 */
public fun interface KafkaEntry {
    /**
     * Hands [message] to the application. The future completes when the listener has processed it,
     * or, if the adapter cannot tell, when the message is delivered. The message's headers already
     * carry the test id.
     */
    public fun deliver(message: KafkaMessage): CompletableFuture<Void>
}

/** An entry point: a listener of the application that the test feeds. Generated drivers extend it. */
public open class KafkaDriver(
    protected val scenario: Scenario,
    private val topic: String,
    private val entry: KafkaEntry,
    private val carrier: TraceCarrier,
    private val mapper: ObjectMapper,
) {
    /** The call without firing it, for `Expectation.then(...)`: the test answers an exit with a new record. */
    public fun prepare(key: Any?, value: Any?, headers: Map<String, String>): EntryCall<Void> =
        EntryCall(KafkaMessage.exitPoint(topic), value, Function { id ->
            val withTrace = LinkedHashMap(headers)
            carrier.inject(id, withTrace)
            entry.deliver(KafkaMessage(topic, key, value, withTrace, mapper))
        })

    public fun prepare(value: Any?): EntryCall<Void> = prepare(null, value, emptyMap())

    /** Sends the record and waits until it is processed, handling exit calls of the scenario meanwhile. */
    public fun send(key: Any?, value: Any?, headers: Map<String, String>) {
        scenario.execute(prepare(key, value, headers))
    }

    public fun send(key: Any?, value: Any?) {
        send(key, value, emptyMap())
    }

    public fun send(value: Any?) {
        send(null, value, emptyMap())
    }
}
