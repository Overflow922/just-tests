package dev.testingsuite.kafka

import com.fasterxml.jackson.databind.ObjectMapper
import dev.testingsuite.core.ExitCall
import dev.testingsuite.core.ScenarioRegistry
import dev.testingsuite.core.TraceCarrier
import dev.testingsuite.core.TraceCarriers

/**
 * The seam for records the application publishes. An adapter calls [publish] instead of sending the
 * record to a broker, from whatever place it controls: a producer wrapper, a producer factory, an interceptor.
 *
 * The test id is read from the record's headers with the [carrier]; the application has to propagate
 * it (that is a precondition of the framework). A record without it is an orphan, see [ScenarioRegistry].
 */
public class KafkaExits @JvmOverloads constructor(
    private val registry: ScenarioRegistry = ScenarioRegistry.global(),
    private val carrier: TraceCarrier = TraceCarriers.w3c(),
    private val mapper: ObjectMapper = ObjectMapper().findAndRegisterModules(),
) {
    /** [value] may be the object the application published or its serialized form (JSON text or bytes). */
    public fun publish(topic: String, key: Any?, value: Any?, headers: Map<String, String>) {
        val message = KafkaMessage(topic, key, value, headers, mapper)
        registry.dispatch(carrier.extract(headers), ExitCall(KafkaMessage.exitPoint(topic), message, headers))
    }
}
