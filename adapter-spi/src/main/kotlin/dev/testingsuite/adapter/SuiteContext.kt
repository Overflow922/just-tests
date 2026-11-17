package dev.testingsuite.adapter

import com.fasterxml.jackson.databind.ObjectMapper
import dev.testingsuite.core.ScenarioRegistry
import dev.testingsuite.core.TraceCarrier
import dev.testingsuite.kafka.KafkaEntry
import dev.testingsuite.kafka.KafkaExits
import dev.testingsuite.model.Placeholders
import dev.testingsuite.rest.RestExits
import dev.testingsuite.rest.RestTransport
import java.util.function.Function

/**
 * Everything the drivers and stubs of a test run need to know about the application under test.
 * An adapter builds it once the application has started; one instance serves all scenarios and is thread-safe.
 *
 * Generated drivers and stubs get it in their constructor `(Scenario, SuiteContext)`, see [SuiteParticipants].
 */
public class SuiteContext(
    public val registry: ScenarioRegistry,
    public val mapper: ObjectMapper,
    public val restCarrier: TraceCarrier,
    public val kafkaCarrier: TraceCarrier,
    public val restExits: RestExits,
    public val kafkaExits: KafkaExits,
    /** Reaches the REST API of the application. */
    public val restTransport: RestTransport,
    /** Reaches the Kafka listeners of the application; null if the adapter has none. */
    private val kafkaEntry: KafkaEntry?,
    /** Reads a property of the running application, such as a topic name. */
    private val properties: Function<String, String?>,
) {
    /** The value of the application's property [name]. Topic names and URLs of the manifest are such properties. */
    public fun property(name: String): String =
        properties.apply(name) ?: throw IllegalStateException("The application has no property '$name'")

    /** [text] of endpoints.yaml with its placeholders (`${orders.events.topic}`) replaced by the application's properties. */
    public fun resolve(text: String): String = Placeholders.resolve(text) { properties.apply(it) }

    /** How records reach the Kafka listeners of the application. A Kafka driver gets it in its constructor. */
    public fun kafkaEntry(): KafkaEntry =
        checkNotNull(kafkaEntry) { "This adapter cannot deliver Kafka records to the application: it has no Kafka listeners" }
}
