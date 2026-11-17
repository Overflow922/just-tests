package dev.testingsuite.adapter

import dev.testingsuite.core.ExitCall
import dev.testingsuite.core.ScenarioConfig
import dev.testingsuite.core.TraceCarrier
import dev.testingsuite.core.TraceCarriers
import dev.testingsuite.model.CarrierConfig
import dev.testingsuite.model.Config
import dev.testingsuite.model.ConfigYaml
import dev.testingsuite.model.Endpoints
import dev.testingsuite.model.EndpointsYaml
import dev.testingsuite.model.ModelException
import dev.testingsuite.model.TraceFormat
import java.util.function.Predicate

/**
 * The two files of a suite, as the tests see them on their classpath: `testing-suite/config.yaml` (optional) and
 * `testing-suite/endpoints.yaml` (written by `scan`, see docs/schema). An adapter loads them when the application starts.
 */
public class SuiteFiles(
    public val config: Config,
    /** Null if the suite has no endpoints.yaml yet. */
    public val endpoints: Endpoints?,
) {
    /** How the test id travels in messages of [protocol] (`rest`, `kafka`), as config.yaml says. */
    public fun carrier(protocol: String): TraceCarrier = carrierOf(config.carrier(protocol))

    public fun scenarioConfig(): ScenarioConfig = ScenarioConfig.defaults().withTimeout(config.scenarioTimeout).withSettle(config.settle)

    /**
     * Which exit calls outside any scenario are fine: those whose address `<groupId>#<pointId>` is in
     * `backgroundAllowlist`. [addresses] maps the exit point of a call (`kafka:orders.events`, with the topic
     * resolved) to its address in endpoints.yaml (`exit:kafka:orders-events#kafka:${orders.events.topic}`);
     * a call of an exit point endpoints.yaml does not know is matched by its exit point.
     */
    public fun backgroundCalls(addresses: Map<String, String>): Predicate<ExitCall> {
        val known = HashMap(addresses)
        return Predicate { call -> config.allowedInBackground(known[call.exitPoint] ?: call.exitPoint) }
    }

    public companion object {
        public const val DIRECTORY: String = "testing-suite"

        @JvmStatic
        @JvmOverloads
        public fun load(loader: ClassLoader = Thread.currentThread().contextClassLoader ?: SuiteFiles::class.java.classLoader): SuiteFiles {
            val config = read(loader, Config.FILE)?.let { ConfigYaml.read(it, "$DIRECTORY/${Config.FILE}") } ?: Config.DEFAULT
            val endpoints = read(loader, EndpointsYaml.FILE)?.let { text ->
                val file = "$DIRECTORY/${EndpointsYaml.FILE}"
                EndpointsYaml.read(text, file).also { e ->
                    val problems = EndpointsYaml.rules(e, file)
                    if (problems.isNotEmpty()) throw ModelException(problems)
                }
            }
            return SuiteFiles(config, endpoints)
        }

        private fun read(loader: ClassLoader, name: String): String? =
            loader.getResourceAsStream("$DIRECTORY/$name")?.use { String(it.readAllBytes(), Charsets.UTF_8) }

        /** The carrier [config] describes: one of the built-in formats in a header, or a class of the application's own. */
        @JvmStatic
        public fun carrierOf(config: CarrierConfig): TraceCarrier {
            config.className?.let { name ->
                val type = Class.forName(name, true, Thread.currentThread().contextClassLoader ?: SuiteFiles::class.java.classLoader)
                require(TraceCarrier::class.java.isAssignableFrom(type)) { "config.yaml: trace: $name is not a ${TraceCarrier::class.java.name}" }
                return type.getDeclaredConstructor().also { it.trySetAccessible() }.newInstance() as TraceCarrier
            }
            val header = config.headerName()
            return when (config.format) {
                TraceFormat.W3C -> if (header == "traceparent") TraceCarriers.w3c() else TraceCarriers.w3c(header)
                TraceFormat.B3 -> if (header == "b3") TraceCarriers.b3() else TraceCarriers.b3(header)
                TraceFormat.RAW -> TraceCarriers.raw(header)
            }
        }
    }
}
