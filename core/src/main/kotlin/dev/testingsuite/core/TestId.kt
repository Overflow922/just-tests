package dev.testingsuite.core

import java.util.UUID

/**
 * Identifier of one scenario. It is also the trace id that travels through the application,
 * so by default it is a 128-bit value in hex (valid for W3C traceparent, B3 and raw headers).
 */
public class TestId private constructor(public val value: String) {
    override fun equals(other: Any?): Boolean = other is TestId && other.value == value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value

    public companion object {
        @JvmStatic
        public fun random(): TestId = TestId(UUID.randomUUID().toString().replace("-", ""))

        @JvmStatic
        public fun of(value: String): TestId {
            require(value.isNotBlank()) { "TestId must not be blank" }
            return TestId(value)
        }
    }
}
