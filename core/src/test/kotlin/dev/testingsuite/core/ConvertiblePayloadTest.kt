package dev.testingsuite.core

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@Timeout(30)
class ConvertiblePayloadTest {
    private val registry = ScenarioRegistry()

    private fun scenario(): Scenario = Scenario(
        ScenarioConfig.defaults().withTimeout(Duration.ofMillis(300)).withSettle(Duration.ofMillis(20)),
        TestId.random(),
        registry,
    )

    data class Size(val chars: Int)
    data class Other(val text: String)

    /** Plays a raw record: it can be seen as [Size] and as nothing else. */
    private class Raw(val text: String) : CachedConversions() {
        val conversions = AtomicInteger()

        @Suppress("UNCHECKED_CAST")
        override fun <T> convert(type: Class<T>): T? {
            conversions.incrementAndGet()
            return if (type == Size::class.java) Size(text.length) as T else null
        }
    }

    @Test
    fun `an expectation of a convertible type sees the converted payload in matcher, responder and validator`() {
        scenario().use { sc ->
            val seen = CopyOnWriteArrayList<String>()
            sc.expect("raw", Size::class.java, Matchers.of("5 chars") { it.chars == 5 })
                .validate { size, _ -> seen += "validated $size" }
                .respond { size -> "reply for ${size.chars}" }
            val raw = Raw("hello")

            val reply = registry.dispatch(sc.id, ExitCall("raw", raw))
            sc.awaitExpectations()

            assertThat(reply).isEqualTo("reply for 5")
            assertThat(seen).containsExactly("validated Size(chars=5)")
        }
    }

    @Test
    fun `many expectations for the same type share one conversion`() {
        scenario().use { sc ->
            sc.expect("raw", Size::class.java, Matchers.of("matches nothing") { false }).never()
            sc.expect("raw", Size::class.java, Matchers.of("matches nothing either") { false }).never()
            sc.expect("raw", Size::class.java, Matchers.any())
            val raw = Raw("hello")

            registry.dispatch(sc.id, ExitCall("raw", raw))
            sc.awaitExpectations()

            assertThat(raw.conversions.get()).isEqualTo(1)
        }
    }

    @Test
    fun `a payload that has no such shape does not match, and the call is reported as unexpected`() {
        scenario().use { sc ->
            sc.expect("raw", Other::class.java, Matchers.any())
            registry.dispatch(sc.id, ExitCall("raw", Raw("hello")))

            val failure = runCatching { sc.awaitExpectations() }.exceptionOrNull()

            assertThat(failure).isInstanceOf(ScenarioFailure::class.java)
            assertThat((failure as ScenarioFailure).problems.map { it.kind }).contains(ProblemKind.UNEXPECTED_CALL)
        }
    }

    @Test
    fun `an expectation for the payload class itself still works without conversion`() {
        scenario().use { sc ->
            val raw = Raw("hello")
            sc.expect("raw", Raw::class.java, Matchers.any())

            registry.dispatch(sc.id, ExitCall("raw", raw))
            sc.awaitExpectations()

            assertThat(raw.conversions.get()).isZero()
        }
    }
}
