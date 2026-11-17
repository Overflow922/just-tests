package dev.testingsuite.kafka

import dev.testingsuite.core.Expectation
import dev.testingsuite.core.Matcher
import dev.testingsuite.core.Matchers
import dev.testingsuite.core.Scenario

/**
 * An exit point: records the application publishes to [topic]. Generated stubs extend it.
 * Expectations are registered in the [scenario] of the test; nothing reaches a broker.
 */
public open class KafkaStub(
    protected val scenario: Scenario,
    topic: String,
) {
    private val exitPoint: String = KafkaMessage.exitPoint(topic)

    /** Expects one record whose value, seen as [type], satisfies [matcher]. Use `times`, `never`, `validate`, `then` on the result. */
    public fun <T : Any> receive(type: Class<T>, matcher: Matcher<T>): Expectation<T> =
        scenario.expect(exitPoint, type, matcher)

    /** Expects one record whose value can be seen as [type]. */
    public fun <T : Any> receive(type: Class<T>): Expectation<T> = receive(type, Matchers.any())

    /** For checks of the key, the headers or the raw value. */
    public fun receiveMessage(matcher: Matcher<KafkaMessage>): Expectation<KafkaMessage> =
        scenario.expect(exitPoint, KafkaMessage::class.java, matcher)
}
