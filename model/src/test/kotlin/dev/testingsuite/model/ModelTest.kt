package dev.testingsuite.model

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

class ModelTest {
    private val examples: Path = Path.of("..", "docs", "schema", "examples")

    private fun example(name: String): String = Files.readString(examples.resolve(name))

    @Test
    fun `the example of docs schema is read`() {
        val endpoints = EndpointsYaml.read(example("endpoints.yaml"))

        assertThat(endpoints.adapter).isEqualTo("spring")
        assertThat(endpoints.groups).extracting<String> { it.id }.containsExactly(
            "entry:kafka:com.acme.messaging.InventoryListener",
            "entry:rest:com.acme.web.OrderController",
            "exit:kafka:com.acme.messaging.OrderPublisher",
            "exit:rest:payment",
        )
        val payment = endpoints.group("exit:rest:payment")!!
        assertThat(payment.origin).isEqualTo(Origin.MANUAL)
        assertThat(payment.points.single().binding).isEqualTo(
            RestBinding("POST", "/charge", listOf(RestParam(ParamKind.BODY, "request", "com.acme.payment.ChargeRequest")), "com.acme.payment.ChargeResponse", "\${payment.url}"),
        )
        val listener = endpoints.group("entry:kafka:com.acme.messaging.InventoryListener")!!
        assertThat(listener.points.single().binding).isEqualTo(KafkaBinding("\${inventory.events.topic}", "com.acme.dto.StockReserved", "java.lang.String"))
        assertThat(EndpointsYaml.rules(endpoints)).isEmpty()
    }

    @Test
    fun `what is written is read back the same, and writing it again gives the same text`() {
        val endpoints = EndpointsYaml.read(example("endpoints.yaml"))
            .let { e -> e.copy(groups = e.groups.map { g -> g.copy(note = g.note ?: "a note: with # and \"quotes\"") }) }

        val text = EndpointsYaml.write(endpoints)
        val again = EndpointsYaml.read(text)

        assertThat(again).isEqualTo(endpoints.sorted())
        assertThat(EndpointsYaml.write(again)).isEqualTo(text)
        assertThat(text).doesNotContain("\r").startsWith("# The endpoints")
    }

    @Test
    fun `the output is sorted by id whatever order the groups and points were in`() {
        val a = group("entry:rest:b.B", point("POST /b"), point("GET /a"))
        val b = group("entry:rest:a.A", point("GET /x"))
        val text = EndpointsYaml.write(Endpoints("1", "spring", listOf(a, b)))

        assertThat(text.indexOf("entry:rest:a.A")).isLessThan(text.indexOf("entry:rest:b.B"))
        assertThat(text.indexOf("GET /a")).isLessThan(text.indexOf("POST /b"))
    }

    @Test
    fun `every form problem is reported at once with where it is`() {
        val text = """
            schemaVersion: 2
            generator: x
            adapter: Spring
            groups:
              - id: entry:rest:a.A
                kind: entry
                protocol: rest
                origin: scanned
                javaName: aDriver
                colour: red
                points:
                  - id: GET /a
                    javaName: get
                    binding: { method: FETCH, path: a }
        """.trimIndent()

        assertThatThrownBy { EndpointsYaml.read(text) }.isInstanceOf(ModelException::class.java).satisfies({ e ->
            assertThat((e as ModelException).problems).containsExactlyInAnyOrder(
                "endpoints.yaml: 'schemaVersion' must be 1",
                "endpoints.yaml: 'adapter' is 'Spring', which is not of the form ^[a-z][a-z0-9-]*\$",
                "endpoints.yaml: groups[0] (entry:rest:a.A): unknown field 'colour' (allowed: id, kind, protocol, origin, javaName, source, ignore, note, points)",
                "endpoints.yaml: groups[0] (entry:rest:a.A): 'origin' is 'scanned', it must be one of scan, manual",
                "endpoints.yaml: groups[0] (entry:rest:a.A): 'javaName' is 'aDriver', which is not a Java class name",
                "endpoints.yaml: groups[0] (entry:rest:a.A).points[0] (GET /a).binding: 'method' is 'FETCH', it must be one of GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS",
                "endpoints.yaml: groups[0] (entry:rest:a.A).points[0] (GET /a).binding: 'path' is 'a', which is not a path starting with /",
            )
        })
    }

    @Test
    fun `a rest exit needs a base url and an entry must not have one`() {
        val exit = """
            schemaVersion: 1
            generator: x
            adapter: spring
            groups:
              - id: exit:rest:payment
                kind: exit
                protocol: rest
                origin: manual
                javaName: PaymentStub
                points:
                  - { id: POST /charge, javaName: charge, binding: { method: POST, path: /charge } }
        """.trimIndent()
        assertThatThrownBy { EndpointsYaml.read(exit) }.hasMessageContaining("'baseUrl' is required")

        assertThatThrownBy { EndpointsYaml.read(exit.replace("exit", "entry").replace("{ method", "{ baseUrl: x, method")) }
            .hasMessageContaining("unknown field 'baseUrl'")
    }

    @Test
    fun `the rules a schema cannot say are checked`() {
        val endpoints = Endpoints(
            "1", "spring",
            listOf(
                group("entry:rest:a.A", point("GET /orders/{id}", binding = RestBinding("GET", "/orders/{orderId}", listOf(RestParam(ParamKind.PATH, "id", "long"))))),
                group("exit:rest:a.B", point("POST /x"), javaName = "ADriver"),
                group("exit:kafka:events", Point("kafka:\${orders.topic", "events", KafkaBinding("\${orders.topic", "a.E")), javaName = "EventsStub", protocol = "kafka", kind = Kind.EXIT),
                group("entry:rest:a.A", point("GET /b")),
            ),
        )

        assertThat(EndpointsYaml.rules(endpoints)).containsExactlyInAnyOrder(
            "endpoints.yaml: entry:rest:a.A: the group id is used 2 times; ids must be unique (a manual entry with the id of a scanned one must be deleted)",
            "endpoints.yaml: entry:rest:a.A, exit:rest:a.B, entry:rest:a.A: the javaName 'ADriver' is used by 3 groups; the generated classes need different names",
            "endpoints.yaml: entry:rest:a.A#GET /orders/{id}: the point id must be 'GET /orders/{orderId}', the method and path of its binding",
            "endpoints.yaml: entry:rest:a.A#GET /orders/{id}: the path has {orderId} but no 'kind: path' parameter of that name",
            "endpoints.yaml: entry:rest:a.A#GET /orders/{id}: the path parameter 'id' is not in the path /orders/{orderId}",
            "endpoints.yaml: exit:rest:a.B: the id says 'exit:rest' but the group is 'kind: entry', 'protocol: rest'",
            "endpoints.yaml: exit:kafka:events#kafka:\${orders.topic: '\${orders.topic' has a malformed placeholder: it must look like \${name} or \${name:default}",
        )
    }

    @Test
    fun `config has a default for everything and reads the example`() {
        assertThat(ConfigYaml.read("")).isEqualTo(Config.DEFAULT)
        assertThat(ConfigYaml.read(ConfigYaml.TEMPLATE)).isEqualTo(Config.DEFAULT)

        val config = ConfigYaml.read(example("config.yaml"))

        assertThat(config.carrier("rest")).isEqualTo(CarrierConfig(TraceFormat.W3C, "traceparent"))
        assertThat(config.carrier("kafka")).isEqualTo(CarrierConfig(TraceFormat.RAW, "X-Correlation-Id"))
        assertThat(config.carrier("rabbit")).isEqualTo(CarrierConfig.DEFAULT)
        assertThat(config.scenarioTimeout).isEqualTo(Duration.ofSeconds(30))
        assertThat(config.settle).isEqualTo(Duration.ofMillis(500))
        assertThat(config.allowedInBackground("exit:rest:metrics#POST /push")).isTrue()
        assertThat(config.allowedInBackground("exit:rest:metrics#POST /other")).isFalse()
        assertThat(config.excludedFromScan("entry:rest:com.acme.Ops#GET /actuator/health/liveness")).isTrue()
        assertThat(config.excludedFromScan("entry:rest:com.acme.Ops#GET /orders")).isFalse()
        assertThat(config.drift).isEqualTo(DriftMode.FAIL)
    }

    @Test
    fun `config problems are reported with what is allowed`() {
        assertThatThrownBy { ConfigYaml.read("timeouts: { scenario: 30 }\ndrift: maybe\ntrace: { kafka: { format: raw } }\nextra: 1") }
            .isInstanceOf(ModelException::class.java)
            .hasMessageContaining("config.yaml: timeouts: 'scenario' is '30', which is not a duration like 30s, 500ms or 2m")
            .hasMessageContaining("config.yaml: 'drift' is 'maybe', it must be one of fail, warn")
            .hasMessageContaining("config.yaml: trace.kafka: 'format: raw' needs a 'header'")
            .hasMessageContaining("config.yaml: unknown field 'extra'")
    }

    @Test
    fun `globs and placeholders`() {
        assertThat(Glob.matches("entry:rest:*#GET /actuator/**", "entry:rest:a.B#GET /actuator/x/y")).isTrue()
        assertThat(Glob.matches("entry:rest:*#GET /actuator/*", "entry:rest:a.B#GET /actuator/x/y")).isFalse()
        assertThat(Glob.matches("exit:*#kafka:orders.?", "exit:kafka:x#kafka:orders.12")).isFalse()
        assertThat(Glob.matches("exit:**#kafka:orders.?", "exit:kafka:x#kafka:orders.1")).isTrue()

        val properties = mapOf("payment.url" to "http://localhost:1")
        assertThat(Placeholders.resolve("\${payment.url}/v1", properties::get)).isEqualTo("http://localhost:1/v1")
        assertThat(Placeholders.resolve("\${missing:fallback}", properties::get)).isEqualTo("fallback")
        assertThatThrownBy { Placeholders.resolve("\${missing}", properties::get) }.hasMessageContaining("no property 'missing'")
        assertThat(Placeholders.single("\${payment.url}")).isEqualTo("payment.url")
        assertThat(Placeholders.single("http://\${host}")).isNull()
        assertThat(Placeholders.problem("\${a}-\${b:c}")).isNull()
        assertThat(Placeholders.problem("\${}")).isNotNull()
    }

    @Test
    fun `drift says what the application has that the file has not, and the other way around`() {
        val file = Endpoints(
            "1", "spring",
            listOf(
                group("entry:rest:a.A", point("GET /a"), point("GET /gone"), point("GET /quiet").copy(ignore = true)),
                group("entry:rest:a.Manual", point("GET /manual")).copy(origin = Origin.MANUAL),
                group("exit:rest:payment", point("POST /charge", baseUrl = "\${p}"), kind = Kind.EXIT).copy(origin = Origin.MANUAL),
            ),
        )
        val live = listOf(
            group("entry:rest:a.A", point("GET /a", response = "a.Changed"), point("GET /new"), point("GET /quiet"), point("GET /actuator/health")),
        )
        val config = Config(scanExclude = listOf("entry:rest:*#GET /actuator/**"))

        val differences = Drift.compare(file, live, setOf(Kind.ENTRY to "rest"), config)

        assertThat(differences).containsExactlyInAnyOrder(
            "entry:rest:a.A#GET /a changed in the application: GET /a in endpoints.yaml, GET /a -> a.Changed now: run testing-suite:scan and testing-suite:generate",
            "the application has entry:rest:a.A#GET /new, endpoints.yaml does not: run testing-suite:scan",
            "endpoints.yaml has entry:rest:a.A#GET /gone, the application does not any more: run testing-suite:scan",
        )
    }

    private fun point(id: String, response: String? = null, baseUrl: String? = null, binding: RestBinding? = null): Point {
        val (method, path) = id.split(' ', limit = 2)
        return Point(id, method.lowercase() + path.filter { it.isLetter() }.replaceFirstChar { it.uppercaseChar() }, binding ?: RestBinding(method, path, emptyList(), response, baseUrl))
    }

    private fun group(id: String, vararg points: Point, javaName: String = "ADriver", protocol: String = "rest", kind: Kind = Kind.ENTRY): Group =
        Group(id, kind, protocol, Origin.SCAN, javaName, points.toList(), Source(id.substringAfterLast(':')))
}
