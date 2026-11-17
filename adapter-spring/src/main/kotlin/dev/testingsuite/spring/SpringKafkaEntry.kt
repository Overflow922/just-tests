package dev.testingsuite.spring

import dev.testingsuite.kafka.KafkaEntry
import dev.testingsuite.kafka.KafkaMessage
import org.apache.kafka.clients.consumer.Consumer
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.springframework.kafka.config.KafkaListenerEndpointRegistry
import org.springframework.kafka.listener.AcknowledgingConsumerAwareMessageListener
import org.springframework.kafka.listener.AcknowledgingMessageListener
import org.springframework.kafka.listener.ConsumerAwareMessageListener
import org.springframework.kafka.listener.MessageListener
import org.springframework.kafka.support.Acknowledgment
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * What the application's value deserializer hands to the listener, which is what the entry has to imitate:
 * a `String` deserializer gives the JSON text, a `byte[]` one the bytes, anything else (a JSON deserializer
 * that builds objects) the object the test sent.
 */
internal enum class ValueForm {
    TEXT,
    BYTES,
    OBJECT,
    ;

    companion object {
        fun of(deserializer: String): ValueForm = when {
            deserializer.contains("Json", ignoreCase = true) -> OBJECT
            deserializer.endsWith("StringDeserializer") -> TEXT
            deserializer.endsWith("ByteArrayDeserializer") -> BYTES
            else -> OBJECT
        }
    }
}

/**
 * Calls the application's `@KafkaListener` method for a record, as the listener container would after
 * polling it, but without a broker: the containers are never started. The method gets the value as the
 * test gave it, so a test that sends an object feeds a listener that expects one. Retries, error handlers
 * and dead-letter topics of the container are not part of this: an exception comes back to the test.
 *
 * The method runs on a thread of its own, so the test thread stays free to handle exit calls meanwhile.
 */
internal class SpringKafkaEntry(
    private val registry: KafkaListenerEndpointRegistry,
    private val valueForm: ValueForm,
) : KafkaEntry {
    private val offsets = AtomicLong()
    private val threads = AtomicInteger()

    override fun deliver(message: KafkaMessage): CompletableFuture<Void> {
        val listener = try {
            listenerOf(message.topic)
        } catch (e: IllegalStateException) {
            return CompletableFuture.failedFuture(e)
        }
        val value = when (valueForm) {
            ValueForm.TEXT -> message.valueAsText()
            ValueForm.BYTES -> message.valueAsBytes()
            ValueForm.OBJECT -> message.value
        }
        val record = ConsumerRecord<Any?, Any?>(message.topic, 0, offsets.incrementAndGet(), message.key, value)
        message.headers.forEach { (name, value) -> record.headers().add(name, value.toByteArray(Charsets.UTF_8)) }

        val processed = CompletableFuture<Void>()
        Thread({
            try {
                invoke(listener, record)
                processed.complete(null)
            } catch (t: Throwable) {
                processed.completeExceptionally(t)
            }
        }, "testing-suite-kafka-entry-${threads.incrementAndGet()}").apply { isDaemon = true }.start()
        return processed
    }

    private fun listenerOf(topic: String): Any {
        val containers = registry.listenerContainers
        val container = containers.firstOrNull { c -> c.containerProperties.topics?.contains(topic) == true }
            ?: error(
                "No @KafkaListener of the application consumes topic '$topic'. " +
                    "Topics it consumes: ${containers.flatMap { it.containerProperties.topics.orEmpty().toList() }}",
            )
        return checkNotNull(container.containerProperties.messageListener) { "The listener container of topic '$topic' has no listener" }
    }

    /**
     * There is no broker, so there is no `Consumer` and no `Acknowledgment`: they are passed as null, which Spring's
     * own listener adapters accept (the demo exercises that) although the Kafka and Spring signatures call them
     * non-null; the compiler warns about it, and the warning is right. A listener method that takes one of them
     * as a parameter gets null.
     */
    @Suppress("UNCHECKED_CAST")
    private fun invoke(listener: Any, record: ConsumerRecord<Any?, Any?>) {
        when (listener) {
            is AcknowledgingConsumerAwareMessageListener<*, *> ->
                (listener as AcknowledgingConsumerAwareMessageListener<Any?, Any?>).onMessage(record, null, null)
            is ConsumerAwareMessageListener<*, *> ->
                (listener as ConsumerAwareMessageListener<Any?, Any?>).onMessage(record, null as Consumer<*, *>?)
            is AcknowledgingMessageListener<*, *> ->
                (listener as AcknowledgingMessageListener<Any?, Any?>).onMessage(record, null as Acknowledgment?)
            is MessageListener<*, *> -> (listener as MessageListener<Any?, Any?>).onMessage(record)
            else -> error("Cannot call a listener of type ${listener.javaClass.name}: batch listeners are not supported yet")
        }
    }
}
