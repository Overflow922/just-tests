package dev.testingsuite.adapter

import dev.testingsuite.core.ExitCall
import dev.testingsuite.core.TestId
import dev.testingsuite.core.TraceCarrier
import dev.testingsuite.model.CarrierConfig
import dev.testingsuite.model.TraceFormat
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration

class SuiteFilesTest {
    private val id = TestId.of("4bf92f3577b34da6a3ce929d0e0e4736")

    private fun headers(carrier: TraceCarrier): Map<String, String> = HashMap<String, String>().also { carrier.inject(id, it) }

    @Test
    fun `config yaml on the test classpath sets the carriers, the timeouts and the background calls`() {
        val files = SuiteFiles.load(SuiteFilesTest::class.java.classLoader)

        assertThat(headers(files.carrier("rest")).keys).containsExactly("b3")
        assertThat(headers(files.carrier("kafka"))).containsExactly(java.util.Map.entry("X-Correlation-Id", id.value))
        assertThat(files.scenarioConfig().timeout).isEqualTo(Duration.ofSeconds(5))
        assertThat(files.scenarioConfig().settle).isEqualTo(Duration.ofMillis(200))
        assertThat(files.endpoints).isNull()

        val background = files.backgroundCalls(
            mapOf(
                "exit:rest:metrics POST /push" to "exit:rest:metrics#POST /push",
                "kafka:heartbeats.v1" to "exit:kafka:heartbeats#kafka:\${heartbeats.topic}",
                "kafka:orders.events" to "exit:kafka:orders#kafka:\${orders.topic}",
            ),
        )
        assertThat(background.test(ExitCall("exit:rest:metrics POST /push", null))).isTrue()
        assertThat(background.test(ExitCall("kafka:heartbeats.v1", null))).isTrue()
        assertThat(background.test(ExitCall("kafka:orders.events", null))).isFalse()
        assertThat(background.test(ExitCall("kafka:unknown", null))).isFalse()
    }

    @Test
    fun `every format of config yaml becomes its carrier, in the header it names`() {
        assertThat(headers(SuiteFiles.carrierOf(CarrierConfig.DEFAULT)).keys).containsExactly("traceparent")
        assertThat(headers(SuiteFiles.carrierOf(CarrierConfig(TraceFormat.W3C, "X-Trace"))).keys).containsExactly("X-Trace")
        assertThat(headers(SuiteFiles.carrierOf(CarrierConfig(TraceFormat.B3))).keys).containsExactly("b3")
        assertThat(headers(SuiteFiles.carrierOf(CarrierConfig(TraceFormat.RAW, "X-Id")))).containsExactly(java.util.Map.entry("X-Id", id.value))
        assertThat(SuiteFiles.carrierOf(CarrierConfig(className = OwnCarrier::class.java.name))).isInstanceOf(OwnCarrier::class.java)
        assertThatThrownBy { SuiteFiles.carrierOf(CarrierConfig(className = String::class.java.name)) }
            .hasMessageContaining("java.lang.String is not a dev.testingsuite.core.TraceCarrier")
    }

    class OwnCarrier : TraceCarrier {
        override fun inject(id: TestId, headers: MutableMap<String, String>) {
            headers["own"] = id.value
        }

        override fun extract(headers: Map<String, String>): TestId? = headers["own"]?.let { TestId.of(it) }
    }
}
