package dev.testingsuite.tooling

import dev.testingsuite.model.Config
import dev.testingsuite.model.Endpoints
import dev.testingsuite.model.EndpointsYaml
import dev.testingsuite.model.Group
import dev.testingsuite.model.KafkaBinding
import dev.testingsuite.model.Kind
import dev.testingsuite.model.Origin
import dev.testingsuite.model.ParamKind
import dev.testingsuite.model.Point
import dev.testingsuite.model.RestBinding
import dev.testingsuite.model.RestParam
import dev.testingsuite.model.Source
import dev.testingsuite.tooling.sample.Shop
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ToolingTest {
    private val shop = "dev.testingsuite.tooling.sample.Shop"
    private val loader = ToolingTest::class.java.classLoader

    @Test
    fun `types are parsed as java writes them and found on the classpath`() {
        val t = JavaType.parse("java.util.Map<java.lang.String, java.util.List<? extends $shop.Item>>[]")
        assertThat(t.toString()).isEqualTo("java.util.Map<java.lang.String, java.util.List<? extends $shop.Item>>[]")
        assertThat(t.names()).containsExactly("java.util.Map", "java.lang.String", "java.util.List", "$shop.Item")
        assertThat(JavaType.parse("long").isPrimitive).isTrue()
        assertThatThrownBy { JavaType.parse("java.util.List<") }.hasMessageContaining("is not a Java type")

        val classes = Classes(loader)
        assertThat(classes.find("$shop.Legacy.Address")).isEqualTo(Shop.Legacy.Address::class.java)
        assertThat(classes.find("String")).isEqualTo(String::class.java)
        assertThat(classes.problem("java.util.List<$shop.Order>")).isNull()
        assertThat(classes.problem("java.util.List<com.acme.Gone>")).isEqualTo(
            "the type 'java.util.List<com.acme.Gone>' needs 'com.acme.Gone', which is not on the test classpath",
        )
    }

    @Test
    fun `scan owns bindings and the presence of found entries, people own names, notes and manual entries`() {
        val file = Endpoints(
            "0.0.1", "spring",
            listOf(
                group("entry:rest:a.Orders", "OrdersDriver", point("POST /orders", "create").copy(note = "keep me"), point("GET /gone", "gone")),
                group("entry:rest:a.Removed", "RemovedDriver", point("GET /r", "r")),
                group("exit:rest:payment", "PaymentStub", point("POST /charge", "charge", baseUrl = "\${p}"), kind = Kind.EXIT, origin = Origin.MANUAL),
            ),
        )
        val found = listOf(
            group("entry:rest:a.Orders", "OrderControllerDriver", point("POST /orders", "createOrder", response = "a.Created"), point("GET /orders", "list")),
            group("entry:rest:a.New", "OrdersDriver", point("GET /new", "fresh"), point("GET /actuator/health", "health")),
        )

        val result = ScanMerge.merge(file, found, "spring", "0.2.0", Config(scanExclude = listOf("**#GET /actuator/**")))

        val orders = result.endpoints.group("entry:rest:a.Orders")!!
        assertThat(orders.javaName).isEqualTo("OrdersDriver")
        assertThat(orders.points.map { it.id to it.javaName }).containsExactly("GET /orders" to "list", "POST /orders" to "create")
        assertThat(orders.points[1].note).isEqualTo("keep me")
        assertThat((orders.points[1].binding as RestBinding).response).isEqualTo("a.Created")
        assertThat(result.endpoints.group("entry:rest:a.Removed")).isNull()
        assertThat(result.endpoints.group("exit:rest:payment")).isEqualTo(file.group("exit:rest:payment"))
        // a new group whose default name is taken gets another one
        assertThat(result.endpoints.group("entry:rest:a.New")!!.javaName).isEqualTo("OrdersDriver2")
        assertThat(result.endpoints.group("entry:rest:a.New")!!.points.map { it.id }).containsExactly("GET /new")
        assertThat(result.endpoints.generator).isEqualTo("0.2.0")
        assertThat(result.changes).containsExactly(
            "added entry:rest:a.New as OrdersDriver2, with GET /new",
            "added entry:rest:a.Orders#GET /orders as list",
            "changed entry:rest:a.Orders#POST /orders",
            "removed entry:rest:a.Orders#GET /gone: the application does not have it any more",
            "removed entry:rest:a.Removed: the application does not have it any more",
        )
        assertThat(result.problems).isEmpty()

        val again = ScanMerge.merge(result.endpoints, found, "spring", "0.2.0", Config(scanExclude = listOf("**#GET /actuator/**")))
        assertThat(again.changes).isEmpty()
        assertThat(EndpointsYaml.write(again.endpoints)).isEqualTo(EndpointsYaml.write(result.endpoints))
    }

    @Test
    fun `a manual entry with the id of a found one stops the scan`() {
        val file = Endpoints("1", "spring", listOf(group("entry:rest:a.Orders", "OrdersDriver", point("GET /a", "a"), origin = Origin.MANUAL)))
        val result = ScanMerge.merge(file, listOf(group("entry:rest:a.Orders", "X", point("GET /a", "a"))), "spring", "1", Config())
        assertThat(result.problems).containsExactly(
            "entry:rest:a.Orders is in endpoints.yaml as 'origin: manual', and scan has found it too: delete the manual entry, scan owns it now",
        )
    }

    @Test
    fun `the generated classes compile, and the copy facade copies with changes`(@TempDir dir: Path) {
        val endpoints = sample()
        val generator = Generator(Classes(loader), "com.acme.generated")
        val files = generator.generate(endpoints)

        // in the order of the group ids
        assertThat(files.map { it.name }).containsExactly("ReservedDriver.java", "OrdersDriver.java", "PlacedStub.java", "PaymentStub.java", "Defaults.java")
        assertThat(generator.warnings).isEmpty()
        val classes = compile(dir, files)

        URLClassLoader(arrayOf(classes.toUri().toURL()), loader).use { generated ->
            val defaults = generated.loadClass("com.acme.generated.Defaults")
            val order = Shop.Order(1L, "ann", Shop.Address("Main 1", "Paris"), listOf(Shop.Item("A", 1)), mapOf("k" to "v"), false)
            val copy = defaults.getMethod("from", Shop.Order::class.java).invoke(null, order)
            copy.javaClass.getMethod("customer", String::class.java).invoke(copy, "bob")
            copy.javaClass.getMethod("express", Boolean::class.javaPrimitiveType).invoke(copy, true)
            val changeCity = java.util.function.Consumer<Any> { a -> a.javaClass.getMethod("city", String::class.java).invoke(a, "Rome") }
            copy.javaClass.getMethod("withDelivery", java.util.function.Consumer::class.java).invoke(copy, changeCity)
            val built = copy.javaClass.getMethod("build").invoke(copy) as Shop.Order

            assertThat(built).isEqualTo(Shop.Order(1L, "bob", Shop.Address("Main 1", "Rome"), listOf(Shop.Item("A", 1)), mapOf("k" to "v"), true))
            assertThat(built.items).isNotSameAs(order.items)
            assertThat(order.customer).isEqualTo("ann")
        }
        val defaults = files.single { it.name == "Defaults.java" }.content
        assertThat(defaults).contains(
            "public static ShopAddressCopy from(Address source)",
            "public static ShopLegacyAddressCopy from(dev.testingsuite.tooling.sample.Shop.Legacy.Address source)",
        )
        val driver = files.single { it.name == "OrdersDriver.java" }.content
        assertThat(driver).contains(
            "public RestCall<Created> create(Order order, String xRequestId) {",
            "return this.rest.call(HttpMethod.POST, \"/orders\", Created.class)",
            ".header(\"X-Request-Id\", xRequestId)",
            "public RestCall<List<Created>> find(String customer) {",
            "new TypeReference<List<Created>>() {}",
            "public RestCall<Void> cancel(long id) {",
        )
    }

    @Test
    fun `generate writes what changed, deletes what is gone and check sees every difference`(@TempDir dir: Path) {
        val layout = Layout(dir.resolve("files"), dir.resolve("java"), dir.resolve("classes"))
        Files.createDirectories(layout.files)
        layout.endpoints.writeText(EndpointsYaml.write(sample()))
        val out = ByteArrayOutputStream()
        val tool = Tool(layout, loader, PrintStream(out, true))

        assertThat(tool.check()).isEqualTo(1)
        assertThat(out.toString()).contains("problem: OrdersDriver.java is missing")
        assertThat(tool.generate()).isZero()
        val generated = layout.sources.resolve("a/generated")
        assertThat(generated.resolve("OrdersDriver.java")).exists()
        out.reset()
        assertThat(tool.check()).isZero()
        assertThat(tool.generate()).isZero()
        assertThat(out.toString()).contains("are up to date")

        // a change by hand is drift; so is a file of an entry that is gone
        generated.resolve("OrdersDriver.java").writeText(generated.resolve("OrdersDriver.java").readText().replace("create", "make"))
        generated.resolve("OldStub.java").writeText(Generator.HEADER + "class OldStub {}\n")
        out.reset()
        assertThat(tool.check()).isEqualTo(1)
        assertThat(out.toString()).contains(
            "problem: OrdersDriver.java is out of date: run testing-suite:generate and commit the result",
            "problem: OldStub.java is generated from an entry endpoints.yaml does not have any more",
        )
        assertThat(tool.generate()).isZero()
        assertThat(generated.resolve("OldStub.java")).doesNotExist()

        // a class of a person in the generated package is never overwritten
        generated.resolve("Mine.java").writeText("package a.generated; class Mine {}\n")
        out.reset()
        assertThat(tool.generate()).isEqualTo(1)
        assertThat(out.toString()).contains("Mine.java is in the generated package but was not written by generate")
    }

    @Test
    fun `check reports types that are not on the classpath`(@TempDir dir: Path) {
        val layout = Layout(dir, dir.resolve("java"), dir.resolve("classes"))
        val endpoints = sample().let { e -> e.copy(groups = e.groups + group("exit:kafka:x", "XStub", Point("kafka:x", "x", KafkaBinding("x", "com.acme.Gone")), kind = Kind.EXIT, protocol = "kafka")) }
        layout.endpoints.writeText(EndpointsYaml.write(endpoints))
        val out = ByteArrayOutputStream()

        assertThat(Tool(layout, loader, PrintStream(out, true)).check()).isEqualTo(1)
        assertThat(out.toString()).contains(
            "problem: endpoints.yaml: exit:kafka:x#kafka:x: payload: the type 'com.acme.Gone' needs 'com.acme.Gone', which is not on the test classpath",
        )
    }

    private fun sample(): Endpoints = Endpoints(
        "1", "spring",
        listOf(
            group(
                "entry:rest:a.OrderController", "OrdersDriver",
                Point(
                    "POST /orders", "create",
                    RestBinding("POST", "/orders", listOf(RestParam(ParamKind.BODY, "order", "$shop.Order"), RestParam(ParamKind.HEADER, "X-Request-Id", "java.lang.String", required = false)), "$shop.Created"),
                ),
                Point("GET /orders", "find", RestBinding("GET", "/orders", listOf(RestParam(ParamKind.QUERY, "customer", "java.lang.String")), "java.util.List<$shop.Created>")),
                Point("DELETE /orders/{id}", "cancel", RestBinding("DELETE", "/orders/{id}", listOf(RestParam(ParamKind.PATH, "id", "long")))),
            ),
            group("entry:kafka:a.Listener", "ReservedDriver", Point("kafka:\${reserved.topic}", "reserved", KafkaBinding("\${reserved.topic}", "java.lang.String", "java.lang.String"), payloadType = "$shop.Placed"), protocol = "kafka"),
            group("exit:kafka:placed", "PlacedStub", Point("kafka:orders.placed", "placed", KafkaBinding("orders.placed", "$shop.Placed")), kind = Kind.EXIT, protocol = "kafka", origin = Origin.MANUAL),
            group(
                "exit:rest:payment", "PaymentStub",
                Point("POST /pay", "pay", RestBinding("POST", "/pay", listOf(RestParam(ParamKind.BODY, "payment", "$shop.Payment")), null, "\${payment.url}")),
                Point("GET /migrations", "migration", RestBinding("GET", "/migrations", listOf(RestParam(ParamKind.QUERY, "m", "$shop.Migration")), null, "\${payment.url}")),
                kind = Kind.EXIT, origin = Origin.MANUAL,
            ),
        ),
    )

    private fun compile(dir: Path, files: List<GeneratedFile>): Path {
        val sources = dir.resolve("src/com/acme/generated")
        Files.createDirectories(sources)
        val paths = files.map { f -> sources.resolve(f.name).also { it.writeText(f.content) } }
        val out = dir.resolve("classes")
        Files.createDirectories(out)
        val compiler = ToolProvider.getSystemJavaCompiler()
        val diagnostics = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics, null, Charsets.UTF_8).use { fm ->
            val ok = compiler.getTask(
                null, fm, diagnostics,
                listOf("-classpath", classpath(), "-d", out.toString(), "-Xlint:all", "-Werror", "--release", "17"),
                null, fm.getJavaFileObjectsFromPaths(paths),
            ).call()
            assertThat(diagnostics.diagnostics.map { "${it.source?.name}:${it.lineNumber}: ${it.getMessage(null)}" }).isEmpty()
            assertThat(ok).isTrue()
        }
        return out
    }

    /**
     * Where the classes the generated code uses come from. Not java.class.path: surefire puts the class path into the
     * manifest of a jar, and javac does not follow it there when the paths have characters it would have to decode.
     */
    private fun classpath(): String = listOf(
        dev.testingsuite.core.Scenario::class.java, dev.testingsuite.rest.RestDriver::class.java, dev.testingsuite.kafka.KafkaDriver::class.java,
        dev.testingsuite.adapter.SuiteContext::class.java, dev.testingsuite.model.Endpoints::class.java, Shop::class.java,
        com.fasterxml.jackson.databind.ObjectMapper::class.java, com.fasterxml.jackson.core.type.TypeReference::class.java,
        com.fasterxml.jackson.annotation.JsonProperty::class.java, Unit::class.java,
    ).map { Path.of(it.protectionDomain.codeSource.location.toURI()).toString() }.distinct().joinToString(java.io.File.pathSeparator)

    private fun point(id: String, javaName: String, response: String? = null, baseUrl: String? = null): Point {
        val (method, path) = id.split(' ', limit = 2)
        return Point(id, javaName, RestBinding(method, path, emptyList(), response, baseUrl))
    }

    private fun group(
        id: String,
        javaName: String,
        vararg points: Point,
        kind: Kind = Kind.ENTRY,
        protocol: String = "rest",
        origin: Origin = Origin.SCAN,
    ): Group = Group(id, kind, protocol, origin, javaName, points.toList(), if (origin == Origin.SCAN) Source(id.substringAfterLast(':')) else null)
}
