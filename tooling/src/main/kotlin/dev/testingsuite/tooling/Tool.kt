package dev.testingsuite.tooling

import dev.testingsuite.adapter.scan.EndpointScanner
import dev.testingsuite.adapter.scan.ScanRequest
import dev.testingsuite.model.Config
import dev.testingsuite.model.ConfigYaml
import dev.testingsuite.model.Endpoints
import dev.testingsuite.model.EndpointsYaml
import dev.testingsuite.model.KafkaBinding
import dev.testingsuite.model.ModelException
import dev.testingsuite.model.RestBinding
import dev.testingsuite.model.ToolVersion
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceLoader
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.relativeTo
import kotlin.io.path.writeText

/** Where the files of a suite are. All paths of a Maven project by default. */
internal class Layout(
    /** `src/test/resources/testing-suite`: config.yaml and endpoints.yaml. */
    val files: Path,
    /** `src/test/java`: the generated package goes below it. */
    val sources: Path,
    /** `target/classes`: the application's own classes, where scan looks for its main class. */
    val classes: Path,
) {
    val config: Path get() = files.resolve(Config.FILE)
    val endpoints: Path get() = files.resolve(EndpointsYaml.FILE)
}

/**
 * The commands. Each prints what it did, or what is wrong and what to do about it, in sentences a person or an LLM
 * can act on, and returns the exit code: 0 done, 1 problems found.
 */
internal class Tool(private val layout: Layout, private val loader: ClassLoader, private val out: PrintStream) {
    private val classes = Classes(loader)

    /** Creates config.yaml if there is none, then scans and generates. */
    fun init(): Int {
        if (!layout.config.exists()) {
            Files.createDirectories(layout.files)
            layout.config.writeText(ConfigYaml.TEMPLATE)
            out.println("created ${display(layout.config)}: every setting is optional, the defaults are in it as comments")
        }
        val scanned = scan()
        return if (scanned != 0) scanned else generate()
    }

    fun scan(): Int {
        val config = config() ?: return 1
        val existing = if (layout.endpoints.exists()) endpoints() ?: return 1 else null
        val names = mainClasses()
        val request = ScanRequest(names, config, loader)
        val scanners = ServiceLoader.load(EndpointScanner::class.java, loader).toList()
        val scanner = scanners.firstOrNull { it.accepts(request) } ?: run {
            out.println(
                "No adapter on the test classpath knows the application in ${display(layout.classes)} " +
                    "(adapters found: ${scanners.joinToString { it.adapter }.ifEmpty { "none" }}). " +
                    "A Spring Boot application needs testing-suite-adapter-spring as a test dependency, and its main class compiled.",
            )
            return 1
        }
        out.println("scanning with the ${scanner.adapter} adapter: the application starts and stops")
        val result = scanner.scan(request)
        val merged = ScanMerge.merge(existing, result.groups, scanner.adapter, ToolVersion.VALUE, config)
        result.warnings.forEach { out.println("note: $it") }
        if (merged.problems.isNotEmpty()) {
            merged.problems.forEach { out.println("problem: $it") }
            out.println("endpoints.yaml is not written")
            return 1
        }
        val text = EndpointsYaml.write(merged.endpoints)
        val before = if (layout.endpoints.exists()) layout.endpoints.readText() else null
        if (text == before) {
            out.println("${display(layout.endpoints)} is up to date")
        } else {
            Files.createDirectories(layout.files)
            layout.endpoints.writeText(text)
            merged.changes.forEach { out.println(it) }
            out.println("wrote ${display(layout.endpoints)}")
        }
        out.println(
            "Calls the application makes to other services are mostly not found by scan: add them to endpoints.yaml " +
                "as 'origin: manual' groups (see docs/schema/README.md), then run testing-suite:generate.",
        )
        return 0
    }

    fun generate(): Int {
        val (endpoints, generator) = prepare() ?: return 1
        val files = generator.generate(endpoints)
        generator.warnings.forEach { out.println("note: $it") }
        val directory = directory(generator)
        val foreign = GeneratedSources.foreign(directory)
        if (foreign.isNotEmpty()) {
            foreign.forEach { out.println("problem: ${display(it)} is in the generated package but was not written by generate: move it to another package") }
            return 1
        }
        val changes = GeneratedSources.write(directory, files)
        if (changes.isEmpty()) out.println("the generated classes in ${display(directory)} are up to date")
        changes.forEach { out.println(it) }
        return 0
    }

    fun check(): Int {
        val (endpoints, generator) = prepare() ?: return 1
        val files = generator.generate(endpoints)
        val directory = directory(generator)
        val problems = GeneratedSources.foreign(directory).map { "${display(it)} is in the generated package but was not written by generate: move it to another package" } +
            GeneratedSources.differences(directory, files).map { "$it: run testing-suite:generate and commit the result" }
        problems.forEach { out.println("problem: $it") }
        if (problems.isEmpty()) out.println("endpoints.yaml and the generated classes agree")
        return if (problems.isEmpty()) 0 else 1
    }

    private fun directory(generator: Generator): Path = layout.sources.resolve(generator.pkg.replace('.', '/'))

    /** endpoints.yaml checked by every rule, and a generator for its package; null (and the problems printed) if anything is wrong. */
    private fun prepare(): Pair<Endpoints, Generator>? {
        val config = config() ?: return null
        if (!layout.endpoints.exists()) {
            out.println("problem: there is no ${display(layout.endpoints)}: run testing-suite:init (or testing-suite:scan)")
            return null
        }
        val endpoints = endpoints() ?: return null
        val problems = EndpointsYaml.rules(endpoints) + typeProblems(endpoints)
        if (problems.isNotEmpty()) {
            problems.forEach { out.println("problem: $it") }
            return null
        }
        val pkg = config.generatePackage ?: defaultPackage(endpoints) ?: run {
            out.println("problem: the package of the generated classes cannot be told from endpoints.yaml: set generate.package in config.yaml")
            return null
        }
        return endpoints to Generator(classes, pkg)
    }

    private fun typeProblems(endpoints: Endpoints): List<String> {
        val problems = ArrayList<String>()
        for (group in endpoints.groups.filter { !it.ignore }) for (point in group.points.filter { !it.ignore }) {
            val types = when (val b = point.binding) {
                is RestBinding -> b.params.map { "parameter ${it.name}" to it.type } + listOfNotNull(b.response?.let { "response" to it })
                is KafkaBinding -> listOfNotNull("payload" to b.payload, b.key?.let { "key" to it }, point.payloadType?.let { "payloadType" to it })
                else -> emptyList()
            }
            for ((what, type) in types) classes.problem(type)?.let { problems += "${EndpointsYaml.FILE}: ${group.address(point)}: $what: $it" }
        }
        return problems
    }

    /** The common package of the classes scan found, plus `.generated`. */
    private fun defaultPackage(endpoints: Endpoints): String? {
        val packages = endpoints.groups.mapNotNull { g -> g.source?.className?.let { classes.find(it)?.packageName ?: it.substringBeforeLast('.', "") } }
            .filter { it.isNotEmpty() }.map { it.split('.') }
        if (packages.isEmpty()) return null
        var common = packages.first()
        for (p in packages.drop(1)) common = common.zip(p).takeWhile { (a, b) -> a == b }.map { it.first }
        return if (common.isEmpty()) null else common.joinToString(".") + ".generated"
    }

    private fun config(): Config? = if (!layout.config.exists()) Config.DEFAULT else try {
        ConfigYaml.read(layout.config.readText(), display(layout.config))
    } catch (e: ModelException) {
        e.problems.forEach { out.println("problem: $it") }
        null
    }

    private fun endpoints(): Endpoints? = try {
        EndpointsYaml.read(layout.endpoints.readText(), display(layout.endpoints))
    } catch (e: ModelException) {
        e.problems.forEach { out.println("problem: $it") }
        null
    }

    private fun mainClasses(): List<String> {
        if (!Files.isDirectory(layout.classes)) return emptyList()
        Files.walk(layout.classes).use { paths ->
            return paths.filter { it.isRegularFile() && it.extension == "class" && !it.name.contains('$') && it.name != "module-info.class" }
                .map { it.relativeTo(layout.classes).toString().removeSuffix(".class").replace('\\', '.').replace('/', '.') }
                .sorted().toList()
        }
    }

    private fun display(path: Path): String = path.toString().replace('\\', '/')
}

/** The generated package is owned by `generate`: it writes what changed and deletes what is gone. */
internal object GeneratedSources {
    /** Java files of [directory] that `generate` did not write. */
    fun foreign(directory: Path): List<Path> = javaFiles(directory).filter { !it.readText().startsWith(Generator.MARKER) }

    fun differences(directory: Path, files: List<GeneratedFile>): List<String> {
        val expected = files.associateBy { it.name }
        val actual = javaFiles(directory).filter { it.readText().startsWith(Generator.MARKER) }.associateBy { it.name }
        val differences = ArrayList<String>()
        for ((name, file) in expected) {
            val path = actual[name]
            when {
                path == null -> differences += "$name is missing in ${directory.toString().replace('\\', '/')}"
                normalize(path.readText()) != file.content -> differences += "$name is out of date"
            }
        }
        (actual.keys - expected.keys).sorted().forEach { differences += "$it is generated from an entry endpoints.yaml does not have any more" }
        return differences
    }

    fun write(directory: Path, files: List<GeneratedFile>): List<String> {
        val changes = ArrayList<String>()
        Files.createDirectories(directory)
        val existing = javaFiles(directory).filter { it.readText().startsWith(Generator.MARKER) }.associateBy { it.name }
        for (file in files) {
            val path = directory.resolve(file.name)
            val before = existing[file.name]?.let { normalize(it.readText()) }
            if (before == file.content) continue
            path.writeText(file.content)
            changes += (if (before == null) "created " else "updated ") + path.toString().replace('\\', '/')
        }
        for ((name, path) in existing) if (files.none { it.name == name }) {
            Files.delete(path)
            changes += "deleted ${path.toString().replace('\\', '/')}"
        }
        return changes
    }

    private fun javaFiles(directory: Path): List<Path> {
        if (!Files.isDirectory(directory)) return emptyList()
        Files.list(directory).use { paths -> return paths.filter { it.isRegularFile() && it.extension == "java" }.sorted().toList() }
    }

    /** Git on Windows may check the files out with CRLF; they are the same files. */
    private fun normalize(text: String): String = text.replace("\r\n", "\n")
}
