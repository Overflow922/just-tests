package dev.testingsuite.core

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class TraceCarrierTest {
    private val id = TestId.random()

    private fun inject(carrier: TraceCarrier): Map<String, String> =
        LinkedHashMap<String, String>().also { carrier.inject(id, it) }

    @Test
    fun `w3c writes a sampled traceparent that carries the test id as trace id`() {
        val headers = inject(TraceCarriers.w3c())

        assertThat(headers["traceparent"]).matches("00-${id.value}-[0-9a-f]{16}-01")
        assertThat(TraceCarriers.w3c().extract(headers)).isEqualTo(id)
    }

    @Test
    fun `every injection starts a new span of the same trace`() {
        val first = inject(TraceCarriers.w3c())["traceparent"]
        val second = inject(TraceCarriers.w3c())["traceparent"]

        assertThat(first).isNotEqualTo(second)
    }

    @Test
    fun `header names are matched case-insensitively`() {
        val headers = mapOf("TraceParent" to "00-${id.value}-0123456789abcdef-01")

        assertThat(TraceCarriers.w3c().extract(headers)).isEqualTo(id)
    }

    @Test
    fun `a traceparent from a later version with extra fields is still read`() {
        val headers = mapOf("traceparent" to "01-${id.value}-0123456789abcdef-01-extra")

        assertThat(TraceCarriers.w3c().extract(headers)).isEqualTo(id)
    }

    @Test
    fun `malformed or missing w3c headers give no test id`() {
        val carrier = TraceCarriers.w3c()

        assertThat(carrier.extract(emptyMap())).isNull()
        assertThat(carrier.extract(mapOf("traceparent" to ""))).isNull()
        assertThat(carrier.extract(mapOf("traceparent" to "00-abc-def"))).isNull()
        assertThat(carrier.extract(mapOf("traceparent" to "00-${"0".repeat(32)}-0123456789abcdef-01"))).isNull()
        assertThat(carrier.extract(mapOf("traceparent" to "00-${"Z".repeat(32)}-0123456789abcdef-01"))).isNull()
    }

    @Test
    fun `a test id that is not a valid w3c trace id is refused when injecting`() {
        assertThatThrownBy { TraceCarriers.w3c().inject(TestId.of("order-42"), HashMap()) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("order-42")
    }

    @Test
    fun `b3 single header round trip`() {
        val headers = inject(TraceCarriers.b3())

        assertThat(headers["b3"]).matches("${id.value}-[0-9a-f]{16}-1")
        assertThat(TraceCarriers.b3().extract(headers)).isEqualTo(id)
    }

    @Test
    fun `b3 single header that only carries a sampling decision gives no test id`() {
        assertThat(TraceCarriers.b3().extract(mapOf("b3" to "0"))).isNull()
        assertThat(TraceCarriers.b3().extract(mapOf("b3" to "d"))).isNull()
    }

    @Test
    fun `b3 multiple headers round trip`() {
        val headers = inject(TraceCarriers.b3Multi())

        assertThat(headers).containsKeys("X-B3-TraceId", "X-B3-SpanId", "X-B3-Sampled")
        assertThat(TraceCarriers.b3Multi().extract(headers)).isEqualTo(id)
    }

    @Test
    fun `raw carrier keeps the test id as is in the configured header`() {
        val carrier = TraceCarriers.raw("X-Correlation-Id")
        val custom = TestId.of("order-42")
        val headers = HashMap<String, String>()

        carrier.inject(custom, headers)

        assertThat(headers).containsEntry("X-Correlation-Id", "order-42")
        assertThat(carrier.extract(mapOf("x-correlation-id" to " order-42 "))).isEqualTo(custom)
        assertThat(carrier.extract(mapOf("x-correlation-id" to " "))).isNull()
    }

    @Test
    fun `w3c and b3 travel in a renamed header when the application renamed it`() {
        val w3c = TraceCarriers.w3c("X-Trace")
        val headers = inject(w3c)
        assertThat(headers.keys).containsExactly("X-Trace")
        assertThat(w3c.extract(mapOf("x-trace" to headers.getValue("X-Trace")))).isEqualTo(id)
        assertThat(TraceCarriers.w3c().extract(headers)).isNull()

        val b3 = TraceCarriers.b3("X-B3")
        assertThat(b3.extract(inject(b3))).isEqualTo(id)
    }

    @Test
    fun `a blank header name is refused`() {
        assertThatThrownBy { TraceCarriers.raw(" ") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { TraceCarriers.w3c(" ") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { TraceCarriers.b3("") }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
