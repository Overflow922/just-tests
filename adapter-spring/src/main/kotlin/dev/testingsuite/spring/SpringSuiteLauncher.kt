package dev.testingsuite.spring

import com.fasterxml.jackson.databind.ObjectMapper
import dev.testingsuite.adapter.SuiteContext
import dev.testingsuite.adapter.SuiteFiles
import dev.testingsuite.core.ScenarioRegistry
import dev.testingsuite.kafka.KafkaExits
import dev.testingsuite.kafka.KafkaMessage
import dev.testingsuite.model.Drift
import dev.testingsuite.model.DriftMode
import dev.testingsuite.model.Group
import dev.testingsuite.model.KafkaBinding
import dev.testingsuite.model.Kind
import dev.testingsuite.model.Placeholders
import dev.testingsuite.model.Protocols
import dev.testingsuite.model.RestBinding
import dev.testingsuite.rest.RestExitRoute
import dev.testingsuite.rest.RestExits
import dev.testingsuite.rest.RestStubServer
import dev.testingsuite.rest.RestTransport
import org.apache.commons.logging.LogFactory
import org.junit.jupiter.api.extension.ExtensionContext
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Function
import java.util.function.Supplier

/**
 * An application that is up, and what the tests need to reach it. It lives in the root store of the test run.
 * Both kinds of closeable, because JUnit before 5.14 (Spring Boot 3.5 brings 5.12) closes only
 * `CloseableResource` and silently ignores `AutoCloseable`.
 */
@Suppress("DEPRECATION")
internal class RunningSuite(
    val context: SuiteContext,
    val files: SuiteFiles,
    val application: ConfigurableApplicationContext,
    private val stubServer: RestStubServer,
) : ExtensionContext.Store.CloseableResource, AutoCloseable {
    private val closed = AtomicBoolean()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            application.close()
        } finally {
            stubServer.close()
        }
    }
}

/** The application does not match endpoints.yaml. */
internal class DriftFailure(message: String) : IllegalStateException(message)

internal object SpringSuiteLauncher {
    private val log = LogFactory.getLog(SpringSuiteLauncher::class.java)

    fun launch(spec: SuiteSpec, files: SuiteFiles = SuiteFiles.load(spec.application.classLoader), checkDrift: Boolean = true): RunningSuite {
        val registry = ScenarioRegistry.global()
        val mapper = ObjectMapper().findAndRegisterModules()
        val restCarrier = files.carrier(Protocols.REST)
        val kafkaCarrier = files.carrier(Protocols.KAFKA)
        val restExits = RestExits(registry, restCarrier, mapper)
        val kafkaExits = KafkaExits(registry, kafkaCarrier, mapper)
        val stubServer = RestStubServer(restExits)
        val exitGroups = files.endpoints?.groups.orEmpty().filter { it.kind == Kind.EXIT && !it.ignore }

        try {
            val addresses = HashMap<String, String>()
            val args = arguments(spec, exitGroups, restExits, stubServer, addresses)
            val kafka = KafkaWiring.available()
            val application = SpringApplicationBuilder(spec.application)
                .initializers(
                    ApplicationContextInitializer<ConfigurableApplicationContext> { context ->
                        if (kafka) KafkaWiring.installProducerSeam(context, kafkaExits)
                    },
                )
                .run(*args.toTypedArray())

            try {
                val properties = Function<String, String?> { name -> application.environment.getProperty(name) }
                kafkaAddresses(exitGroups, properties, addresses)
                registry.allowOrphans(files.backgroundCalls(addresses))

                val port = application.environment.getRequiredProperty("local.server.port", Int::class.java)
                val context = SuiteContext(
                    registry,
                    mapper,
                    restCarrier,
                    kafkaCarrier,
                    restExits,
                    kafkaExits,
                    RestTransport(Supplier { URI.create("http://127.0.0.1:$port") }, restCarrier, mapper),
                    if (kafka) KafkaWiring.listenerEntry(application) else null,
                    properties,
                )
                if (checkDrift) checkDrift(application, files)
                return RunningSuite(context, files, application, stubServer)
            } catch (t: Throwable) {
                application.close()
                throw t
            }
        } catch (t: Throwable) {
            stubServer.close()
            throw t
        }
    }

    /**
     * Command line arguments, because they win over the application's own configuration:
     * the address of the stub server must beat the real address in `application.properties`.
     */
    private fun arguments(
        spec: SuiteSpec,
        exits: List<Group>,
        restExits: RestExits,
        stubServer: RestStubServer,
        addresses: MutableMap<String, String>,
    ): List<String> {
        val args = ArrayList<String>()
        args += "--server.port=0"
        args += "--spring.kafka.listener.auto-startup=false"
        val properties = HashMap<String, String>()
        for (group in exits.filter { it.protocol == Protocols.REST }) {
            val stub = stubServer.baseUri("/" + group.id.replace(Regex("[^A-Za-z0-9._-]"), "_")).toString()
            for (point in group.points.filter { !it.ignore }) {
                val binding = point.binding as RestBinding
                val baseUrl = checkNotNull(binding.baseUrl) { "${group.address(point)} has no baseUrl" }
                val (property, rest) = splitBaseUrl(baseUrl, group.address(point))
                val previous = properties.putIfAbsent(property, stub)
                check(previous == null || previous == stub) {
                    "endpoints.yaml: the property $property is the base URL of two REST exit groups; the stub server cannot tell their calls apart"
                }
                val exitPoint = RestExitRoute.exitPoint(group.id, point.id)
                restExits.addRoute(RestExitRoute(exitPoint, binding.method, URI.create(stub + rest), binding.path))
                addresses[exitPoint] = group.address(point)
            }
        }
        properties.forEach { (name, value) -> args += "--$name=$value" }
        spec.properties.forEach { args += "--$it" }
        return args
    }

    /** `${payment.url}` or `${payment.url}/v1`: the property the stub server's address goes into, and what follows it. */
    private fun splitBaseUrl(baseUrl: String, address: String): Pair<String, String> {
        val match = Regex("^(\\$\\{[^{}:]+})(.*)$").matchEntire(baseUrl)
        val property = match?.groupValues?.get(1)?.let { Placeholders.single(it) }
            ?: throw IllegalStateException(
                "endpoints.yaml: $address: the baseUrl '$baseUrl' must start with the placeholder of the application property " +
                    "that holds the URL, like \${payment.url}: the tests put the address of their stub server into that property",
            )
        return property to match.groupValues[2]
    }

    /** Kafka exit points are known by their topic, which is a property of the application. */
    private fun kafkaAddresses(exits: List<Group>, properties: Function<String, String?>, addresses: MutableMap<String, String>) {
        for (group in exits.filter { it.protocol == Protocols.KAFKA }) for (point in group.points) {
            val topic = Placeholders.resolve((point.binding as KafkaBinding).topic) { properties.apply(it) }
            addresses[KafkaMessage.exitPoint(topic)] = group.address(point)
        }
    }

    private fun checkDrift(application: ConfigurableApplicationContext, files: SuiteFiles) {
        val endpoints = files.endpoints
        if (endpoints == null) {
            log.warn("testing-suite: there is no testing-suite/endpoints.yaml on the test classpath, so nothing is compared with the application: run testing-suite:init")
            return
        }
        val live = SpringEndpoints.list(application, files.config)
        val differences = Drift.compare(endpoints, live.groups, SpringEndpoints.LISTABLE, files.config)
        if (differences.isEmpty()) return
        val message = "The application and testing-suite/endpoints.yaml differ (drift: ${files.config.drift.yaml}):\n" +
            differences.joinToString("\n") { "  - $it" }
        if (files.config.drift == DriftMode.WARN) log.warn(message) else throw DriftFailure(message)
    }
}
