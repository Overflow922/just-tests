package dev.testingsuite.tooling

import dev.testingsuite.adapter.scan.TypeNames
import dev.testingsuite.core.copy.DtoMappers
import dev.testingsuite.model.Endpoints
import dev.testingsuite.model.Group
import dev.testingsuite.model.KafkaBinding
import dev.testingsuite.model.Kind
import dev.testingsuite.model.ParamKind
import dev.testingsuite.model.Point
import dev.testingsuite.model.Protocols
import dev.testingsuite.model.RestBinding
import dev.testingsuite.model.RestParam
import java.lang.reflect.GenericArrayType
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import java.util.TreeMap

/** One file `generate` writes. */
internal class GeneratedFile(val name: String, val content: String)

/**
 * Writes the Java classes of endpoints.yaml: one class per group (a driver for an entry, a stub for an exit, one
 * method per point) and `Defaults`, the copy facade of the DTOs the points use. Only endpoints.yaml decides what is
 * written; the classpath is read for the shape of the DTOs and the exact names of the types.
 */
internal class Generator(private val classes: Classes, val pkg: String) {
    /** What could not be generated, for the report. */
    val warnings: MutableList<String> = ArrayList()

    fun generate(endpoints: Endpoints): List<GeneratedFile> {
        val groups = endpoints.sorted().groups.filter { !it.ignore }
        val reserved = groups.map { it.javaName }.toSet() + DEFAULTS
        val files = ArrayList<GeneratedFile>()
        for (group in groups) {
            val points = group.points.filter { !it.ignore }
            if (points.isEmpty()) continue
            val body = when (group.protocol) {
                Protocols.REST -> if (group.kind == Kind.ENTRY) restDriver(group, points, reserved) else restStub(group, points, reserved)
                Protocols.KAFKA -> if (group.kind == Kind.ENTRY) kafkaDriver(group, points, reserved) else kafkaStub(group, points, reserved)
                else -> null.also { warnings += "${group.id}: the protocol '${group.protocol}' has no generator; the group is not generated" }
            } ?: continue
            files += GeneratedFile("${group.javaName}.java", body)
        }
        defaults(groups, reserved)?.let { files += it }
        return files
    }

    // ------------------------------------------------------------------------------------------------ participants

    private fun restDriver(group: Group, points: List<Point>, reserved: Set<String>): String {
        val imports = Imports(pkg, reserved)
        val scenario = imports.name("dev.testingsuite.core.Scenario")
        val context = imports.name("dev.testingsuite.adapter.SuiteContext")
        val participant = imports.name("dev.testingsuite.adapter.SuiteParticipant")
        val driver = imports.name("dev.testingsuite.rest.RestDriver")
        val methods = StringBuilder()
        for (point in points) {
            val b = point.binding as RestBinding
            val response = b.response?.let { JavaType.parse(it) }
            val call = imports.name("dev.testingsuite.rest.RestCall")
            val method = imports.name("dev.testingsuite.rest.HttpMethod")
            val (resultType, typeArgument) = when {
                response == null -> "Void" to ""
                response.isGeneric -> render(response, imports, boxed = true).let { t -> t to ", new ${imports.name("com.fasterxml.jackson.core.type.TypeReference")}<$t>() {}" }
                else -> render(response, imports, boxed = true).let { t -> t to ", ${render(JavaType(response.name, emptyList(), response.dimensions), imports, boxed = true)}.class" }
            }
            val params = parameters(b.params)
            methods.append(javadoc(INDENT, "{@code ${point.id}}." + noteOf(point)))
            methods.append("${INDENT}public $call<$resultType> ${point.javaName}(${params.joinToString { (p, name) -> "${render(JavaType.parse(p.type), imports)} $name" }}) {\n")
            methods.append("${INDENT}${INDENT}return this.rest.call($method.${b.method}, ${literal(b.path)}$typeArgument)")
            for ((p, name) in params) {
                val setter = when (p.kind) {
                    ParamKind.PATH -> "path"
                    ParamKind.QUERY -> "query"
                    ParamKind.HEADER -> "header"
                    ParamKind.BODY -> null
                }
                methods.append("\n$INDENT$INDENT$INDENT$INDENT")
                methods.append(if (setter == null) ".body($name)" else ".$setter(${literal(p.name)}, $name)")
            }
            methods.append(";\n$INDENT}\n\n")
        }
        val fields = "${INDENT}private final $driver rest;\n\n"
        val constructor = "${INDENT}public ${group.javaName}($scenario scenario, $context context) {\n" +
            "$INDENT${INDENT}this.rest = new $driver(scenario, context.getRestTransport());\n$INDENT}\n\n"
        return file(imports, group, "Entry point: the test calls the application.", participant, fields + constructor + methods)
    }

    private fun restStub(group: Group, points: List<Point>, reserved: Set<String>): String {
        val imports = Imports(pkg, reserved)
        val scenario = imports.name("dev.testingsuite.core.Scenario")
        val context = imports.name("dev.testingsuite.adapter.SuiteContext")
        val participant = imports.name("dev.testingsuite.adapter.SuiteParticipant")
        val stub = imports.name("dev.testingsuite.rest.RestStub")
        val route = imports.name("dev.testingsuite.rest.RestExitRoute")
        val expectation = imports.name("dev.testingsuite.core.Expectation")
        val matcher = imports.name("dev.testingsuite.core.Matcher")
        val fields = StringBuilder()
        val init = StringBuilder()
        val methods = StringBuilder()
        for (point in points) {
            val b = point.binding as RestBinding
            val field = "${point.javaName}Point"
            fields.append("${INDENT}private final $stub $field;\n")
            init.append("$INDENT${INDENT}this.$field = new $stub(scenario, $route.exitPoint(${literal(group.id)}, ${literal(point.id)}));\n")
            val body = b.body()?.let { JavaType.parse(it.type) }
            val about = "{@code ${point.id}} of {@code ${b.baseUrl}}." + noteOf(point)
            if (body != null && !body.isGeneric && !body.isPrimitive) {
                val t = render(body, imports)
                methods.append(javadoc(INDENT, "$about Expects one call whose body matches; the application gets an empty 200 unless {@code respond} or {@code returns} say otherwise."))
                methods.append("${INDENT}public $expectation<$t> ${point.javaName}($matcher<$t> matcher) {\n$INDENT${INDENT}return this.$field.receive($t.class, matcher);\n$INDENT}\n\n")
                methods.append(javadoc(INDENT, "$about Expects one call, whatever its body."))
                methods.append("${INDENT}public $expectation<$t> ${point.javaName}() {\n$INDENT${INDENT}return this.$field.receive($t.class);\n$INDENT}\n\n")
                methods.append(javadoc(INDENT, "$about For the path, the query and the headers of the call."))
                methods.append("${INDENT}public $expectation<${imports.name("dev.testingsuite.rest.RestRequest")}> ${point.javaName}Request($matcher<${imports.name("dev.testingsuite.rest.RestRequest")}> matcher) {\n")
                methods.append("$INDENT${INDENT}return this.$field.receiveRequest(matcher);\n$INDENT}\n\n")
            } else {
                val request = imports.name("dev.testingsuite.rest.RestRequest")
                val why = if (body != null) " The body is a {@code ${body.toString().replace("<", "&lt;").replace(">", "&gt;")}}: read it from the request." else ""
                methods.append(javadoc(INDENT, "$about Expects one call that matches.$why"))
                methods.append("${INDENT}public $expectation<$request> ${point.javaName}($matcher<$request> matcher) {\n$INDENT${INDENT}return this.$field.receiveRequest(matcher);\n$INDENT}\n\n")
                methods.append(javadoc(INDENT, "$about Expects one call."))
                methods.append("${INDENT}public $expectation<$request> ${point.javaName}() {\n")
                methods.append("$INDENT${INDENT}return this.$field.receiveRequest(${imports.name("dev.testingsuite.core.Matchers")}.any());\n$INDENT}\n\n")
            }
        }
        val constructor = "\n${INDENT}public ${group.javaName}($scenario scenario, $context context) {\n$init$INDENT}\n\n"
        return file(imports, group, "Exit point: the application calls out, and the test says what it expects.", participant, fields.toString() + constructor + methods)
    }

    private fun kafkaDriver(group: Group, points: List<Point>, reserved: Set<String>): String {
        val imports = Imports(pkg, reserved)
        val scenario = imports.name("dev.testingsuite.core.Scenario")
        val context = imports.name("dev.testingsuite.adapter.SuiteContext")
        val participant = imports.name("dev.testingsuite.adapter.SuiteParticipant")
        val driver = imports.name("dev.testingsuite.kafka.KafkaDriver")
        val entryCall = imports.name("dev.testingsuite.core.EntryCall")
        val fields = StringBuilder()
        val init = StringBuilder()
        val methods = StringBuilder()
        for (point in points) {
            val b = point.binding as KafkaBinding
            val field = "${point.javaName}Topic"
            fields.append("${INDENT}private final $driver $field;\n")
            init.append("$INDENT${INDENT}this.$field = new $driver(scenario, context.resolve(${literal(b.topic)}), context.kafkaEntry(), context.getKafkaCarrier(), context.getMapper());\n")
            val payload = render(JavaType.parse(point.payloadType ?: b.payload), imports)
            val about = "A record to {@code ${b.topic}}." + noteOf(point)
            methods.append(javadoc(INDENT, "$about Sends it and waits until the listener has processed it, handling the calls of the scenario meanwhile."))
            methods.append("${INDENT}public void ${point.javaName}($payload payload) {\n$INDENT${INDENT}this.$field.send(payload);\n$INDENT}\n\n")
            b.key?.let { k ->
                val key = render(JavaType.parse(k), imports)
                methods.append(javadoc(INDENT, "$about With a key."))
                methods.append("${INDENT}public void ${point.javaName}($key key, $payload payload) {\n$INDENT${INDENT}this.$field.send(key, payload);\n$INDENT}\n\n")
            }
            methods.append(javadoc(INDENT, "$about The record as a call that is not sent yet, for {@code Expectation.then(...)}: the test answers an exit with it."))
            methods.append("${INDENT}public $entryCall<Void> ${point.javaName}Call($payload payload) {\n$INDENT${INDENT}return this.$field.prepare(payload);\n$INDENT}\n\n")
        }
        val constructor = "\n${INDENT}public ${group.javaName}($scenario scenario, $context context) {\n$init$INDENT}\n\n"
        return file(imports, group, "Entry point: the test feeds the application's listener, without a broker.", participant, fields.toString() + constructor + methods)
    }

    private fun kafkaStub(group: Group, points: List<Point>, reserved: Set<String>): String {
        val imports = Imports(pkg, reserved)
        val scenario = imports.name("dev.testingsuite.core.Scenario")
        val context = imports.name("dev.testingsuite.adapter.SuiteContext")
        val participant = imports.name("dev.testingsuite.adapter.SuiteParticipant")
        val stub = imports.name("dev.testingsuite.kafka.KafkaStub")
        val expectation = imports.name("dev.testingsuite.core.Expectation")
        val matcher = imports.name("dev.testingsuite.core.Matcher")
        val message = imports.name("dev.testingsuite.kafka.KafkaMessage")
        val fields = StringBuilder()
        val init = StringBuilder()
        val methods = StringBuilder()
        for (point in points) {
            val b = point.binding as KafkaBinding
            val field = "${point.javaName}Topic"
            fields.append("${INDENT}private final $stub $field;\n")
            init.append("$INDENT${INDENT}this.$field = new $stub(scenario, context.resolve(${literal(b.topic)}));\n")
            val payload = JavaType.parse(point.payloadType ?: b.payload)
            val about = "A record the application publishes to {@code ${b.topic}}." + noteOf(point)
            if (!payload.isGeneric && !payload.isPrimitive) {
                val t = render(payload, imports)
                methods.append(javadoc(INDENT, "$about Expects one whose value matches."))
                methods.append("${INDENT}public $expectation<$t> ${point.javaName}($matcher<$t> matcher) {\n$INDENT${INDENT}return this.$field.receive($t.class, matcher);\n$INDENT}\n\n")
                methods.append(javadoc(INDENT, "$about Expects one, whatever its value."))
                methods.append("${INDENT}public $expectation<$t> ${point.javaName}() {\n$INDENT${INDENT}return this.$field.receive($t.class);\n$INDENT}\n\n")
            }
            methods.append(javadoc(INDENT, "$about For the key, the headers or the raw value."))
            methods.append("${INDENT}public $expectation<$message> ${point.javaName}Message($matcher<$message> matcher) {\n$INDENT${INDENT}return this.$field.receiveMessage(matcher);\n$INDENT}\n\n")
        }
        val constructor = "\n${INDENT}public ${group.javaName}($scenario scenario, $context context) {\n$init$INDENT}\n\n"
        return file(imports, group, "Exit point: the application publishes, and the test says what it expects.", participant, fields.toString() + constructor + methods)
    }

    private fun parameters(params: List<RestParam>): List<Pair<RestParam, String>> {
        val taken = HashSet<String>()
        return params.map { p ->
            var name = identifier(p.javaName ?: p.name)
            var n = 2
            val base = name
            while (!taken.add(name)) name = base + n++
            p to name
        }
    }

    private fun file(imports: Imports, group: Group, what: String, participant: String, members: CharSequence): String {
        val about = "{@code ${group.id}}" + (group.source?.let { " (found in {@code ${it.className}})" } ?: "") + ". " + what +
            (group.note?.let { "\n\n<p>${javadocText(it)}" } ?: "")
        return HEADER + "package $pkg;\n\n" + imports.lines() + "\n" + javadoc("", about) +
            "public final class ${group.javaName} implements $participant {\n" + members.toString().trimEnd() + "\n}\n"
    }

    // ------------------------------------------------------------------------------------------------ defaults

    /** The copy facade of every DTO the points use, and of the DTOs inside those. */
    private fun defaults(groups: List<Group>, reserved: Set<String>): GeneratedFile? {
        val dtos = TreeMap<String, Class<*>>()
        val queue = ArrayDeque<Class<*>>()
        fun offer(type: Class<*>) {
            val canonical = type.canonicalName ?: return
            if (canonical in dtos || DtoMappers.find(type) == null) return
            if (type.typeParameters.isNotEmpty()) return warnings.plusAssign("$canonical has type parameters; it gets no copy facade")
            if (!accessible(type)) return warnings.plusAssign("$canonical is not public; it gets no copy facade")
            dtos[canonical] = type
            queue += type
        }
        for (group in groups) for (point in group.points.filter { !it.ignore }) {
            typesOf(point).flatMap { JavaType.parse(it).names() }.mapNotNull { classes.find(it) }.forEach(::offer)
        }
        while (queue.isNotEmpty()) {
            val type = queue.removeFirst()
            DtoMappers.of(type).properties(type).forEach { property -> rawClasses(property.type).forEach(::offer) }
        }
        if (dtos.isEmpty()) return null

        val copyNames = copyNames(dtos.values)
        val imports = Imports(pkg, reserved + copyNames.values)
        val changes = imports.name("dev.testingsuite.core.copy.Changes")
        val objects = imports.name("java.util.Objects")
        val froms = StringBuilder()
        val copies = StringBuilder()
        for (type in dtos.values) {
            val dto = imports.name(type.canonicalName)
            val copy = copyNames.getValue(type)
            froms.append(javadoc(INDENT, "Changes to a copy of [source]; {@code build()} makes the copy.".replace("[source]", "{@code source}")))
            froms.append("${INDENT}public static $copy from($dto source) {\n$INDENT${INDENT}return new $copy(source);\n$INDENT}\n\n")

            val members = StringBuilder()
            for (property in DtoMappers.of(type).properties(type)) {
                val propertyClasses = rawClasses(property.type)
                if (!propertyClasses.all { accessible(it) }) {
                    warnings += "${type.canonicalName}.${property.name} has a type that is not public; its copy has no setter for it"
                    continue
                }
                val method = identifier(property.name).let { if (it in OBJECT_METHODS) it + "_" else it }
                val valueType = render(JavaType.parse(TypeNames.of(property.type)), imports)
                members.append("\n${INDENT}${INDENT}public $copy $method($valueType value) {\n")
                members.append("$INDENT$INDENT${INDENT}this.changes.set(${literal(property.name)}, value);\n$INDENT$INDENT${INDENT}return this;\n$INDENT$INDENT}\n")
                val nested = (property.type as? Class<*>)?.takeIf { it in dtos.values }
                if (nested != null) {
                    val nestedType = imports.name(nested.canonicalName)
                    val nestedCopy = copyNames.getValue(nested)
                    val consumer = imports.name("java.util.function.Consumer")
                    val with = "with" + method.replaceFirstChar { it.uppercaseChar() }
                    members.append("\n").append(javadoc("$INDENT$INDENT", "Changes some properties of {@code ${property.name}} and keeps the others."))
                    members.append("$INDENT${INDENT}public $copy $with($consumer<$nestedCopy> change) {\n")
                    members.append("$INDENT$INDENT${INDENT}$nestedType current = ($nestedType) this.changes.current(this.source, ${literal(property.name)});\n")
                    members.append("$INDENT$INDENT${INDENT}if (current == null) {\n")
                    members.append("$INDENT$INDENT$INDENT${INDENT}throw new IllegalStateException(${literal("${type.simpleName}.${property.name} is null, there is nothing to change: set it with ${method}(...)")});\n")
                    members.append("$INDENT$INDENT$INDENT}\n")
                    members.append("$INDENT$INDENT${INDENT}$nestedCopy copy = new $nestedCopy(current);\n")
                    members.append("$INDENT$INDENT${INDENT}change.accept(copy);\n")
                    members.append("$INDENT$INDENT${INDENT}this.changes.set(${literal(property.name)}, copy.build());\n")
                    members.append("$INDENT$INDENT${INDENT}return this;\n$INDENT$INDENT}\n")
                }
            }
            copies.append("\n").append(javadoc(INDENT, "Changes to a copy of a {@link $dto}."))
            copies.append("${INDENT}public static final class $copy {\n")
            copies.append("$INDENT${INDENT}private final $dto source;\n")
            copies.append("$INDENT${INDENT}private final $changes changes = new $changes($dto.class);\n\n")
            copies.append("$INDENT${INDENT}private $copy($dto source) {\n")
            copies.append("$INDENT$INDENT${INDENT}this.source = $objects.requireNonNull(source, \"the object to copy\");\n$INDENT$INDENT}\n")
            copies.append(members)
            copies.append("\n").append(javadoc("$INDENT$INDENT", "A new {@link $dto}: a deep copy of the source with the changes. The source does not change."))
            copies.append("$INDENT${INDENT}public $dto build() {\n$INDENT$INDENT${INDENT}return this.changes.applyTo(this.source);\n$INDENT$INDENT}\n")
            copies.append("$INDENT}\n")
        }
        val about = "Copies of default objects with a few properties changed, a new one for every test:\n\n" +
            "<pre>{@code\nOrderRequest request = Defaults.from(ORDER).quantity(0).withDelivery(a -> a.city(\"Rome\")).build();\n}</pre>\n\n" +
            "{@code build()} makes a deep copy of the object given to {@code from}: nested objects, lists and maps are copied\n" +
            "too, so no two tests share a mutable object. The default objects themselves are ordinary DTOs, written by people.\n" +
            "How a class is copied (record, builder, setters, constructor) is up to {@code DtoMappers}."
        val content = HEADER + "package $pkg;\n\n" + imports.lines() + "\n" + javadoc("", about) +
            "public final class $DEFAULTS {\n${INDENT}private $DEFAULTS() {\n$INDENT}\n\n" + froms.toString().trimEnd() + "\n" + copies + "}\n"
        return GeneratedFile("$DEFAULTS.java", content)
    }

    private fun typesOf(point: Point): List<String> = when (val b = point.binding) {
        is RestBinding -> b.params.map { it.type } + listOfNotNull(b.response)
        is KafkaBinding -> listOfNotNull(b.payload, b.key, point.payloadType)
        else -> emptyList()
    }

    /** `OrderRequestCopy`; for two DTOs of one simple name, the enclosing classes make the difference. */
    private fun copyNames(types: Collection<Class<*>>): Map<Class<*>, String> {
        val bySimple = types.groupBy { it.simpleName }
        val names = HashMap<Class<*>, String>()
        val taken = HashSet<String>()
        for (type in types) {
            var name = if (bySimple.getValue(type.simpleName).size == 1) type.simpleName + "Copy"
            else generateSequence(type) { it.enclosingClass }.toList().asReversed().joinToString("") { it.simpleName } + "Copy"
            val base = name
            var n = 2
            while (!taken.add(name)) name = base + n++
            names[type] = name
        }
        return names
    }

    private fun accessible(type: Class<*>): Boolean =
        type.isPrimitive || generateSequence(type) { it.enclosingClass }.all { Modifier.isPublic(it.modifiers) }

    private fun rawClasses(type: Type): List<Class<*>> = when (type) {
        is Class<*> -> if (type.isArray) rawClasses(type.componentType) else listOf(type)
        is ParameterizedType -> rawClasses(type.rawType) + type.actualTypeArguments.flatMap { rawClasses(it) }
        is GenericArrayType -> rawClasses(type.genericComponentType)
        is WildcardType -> (type.upperBounds + type.lowerBounds).flatMap { rawClasses(it) }
        else -> emptyList()
    }

    // ------------------------------------------------------------------------------------------------ Java text

    private fun render(type: JavaType, imports: Imports, boxed: Boolean = false): String {
        if (type.wildcard == "?") return "?"
        val base = if (type.name in JavaType.PRIMITIVES) {
            if (boxed && type.dimensions == 0) JavaType.BOXES.getValue(type.name) else type.name
        } else {
            imports.name(classes.find(type.name)?.canonicalName ?: type.name)
        }
        val arguments = if (type.arguments.isEmpty()) "" else type.arguments.joinToString(", ", "<", ">") { render(it, imports, boxed = true) }
        return (type.wildcard?.let { "$it " } ?: "") + base + arguments + "[]".repeat(type.dimensions)
    }

    private fun noteOf(point: Point): String = point.note?.let { " " + javadocText(it) } ?: ""

    companion object {
        const val MARKER = "// Generated by testing-suite from endpoints.yaml."
        const val HEADER = "$MARKER Do not edit: run testing-suite:generate.\n"
        const val DEFAULTS = "Defaults"
        private const val INDENT = "    "

        private val KEYWORDS = setOf(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue", "default", "do",
            "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if", "implements", "import", "instanceof",
            "int", "interface", "long", "native", "new", "package", "private", "protected", "public", "return", "short", "static",
            "strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void", "volatile", "while",
            "true", "false", "null", "var", "yield", "record",
        )

        /** Methods a copy cannot have under a property's name. */
        private val OBJECT_METHODS = setOf("build", "wait", "notify", "notifyAll", "getClass", "hashCode", "equals", "toString", "clone", "finalize")

        /** [raw] as a Java identifier: `X-Request-Id` is `xRequestId`, `class` is `class_`. */
        fun identifier(raw: String): String {
            val parts = raw.split(Regex("[^A-Za-z0-9_$]+")).filter { it.isNotEmpty() }
            var id = parts.mapIndexed { i, p -> if (i == 0) p.replaceFirstChar { it.lowercaseChar() } else p.replaceFirstChar { it.uppercaseChar() } }
                .joinToString("")
            if (id.isEmpty()) id = "value"
            if (!id[0].isJavaIdentifierStart()) id = "_$id"
            if (id in KEYWORDS) id += "_"
            return id
        }

        fun literal(text: String): String = buildString {
            append('"')
            for (c in text) when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
            }
            append('"')
        }

        private fun javadocText(text: String): String = text.replace("*/", "*&#47;").replace("\n", " ")

        private fun javadoc(indent: String, text: String): String {
            val lines = text.lines()
            if (lines.size == 1) return "$indent/** ${lines[0]} */\n"
            return "$indent/**\n" + lines.joinToString("") { if (it.isEmpty()) "$indent *\n" else "$indent * $it\n" } + "$indent */\n"
        }
    }
}

/** The imports of one generated file: a simple name where it is unambiguous, the full name otherwise. */
private class Imports(private val pkg: String, private val reserved: Set<String>) {
    private val chosen = TreeMap<String, String>()

    fun name(canonical: String): String {
        val simple = canonical.substringAfterLast('.')
        val owner = canonical.substringBeforeLast('.', "")
        if (owner == "java.lang" && simple !in reserved) return simple
        if (owner == pkg && simple !in reserved) return simple
        val current = chosen[simple]
        if (current == canonical) return simple
        if (current == null && simple !in reserved && simple !in JAVA_LANG) {
            chosen[simple] = canonical
            return simple
        }
        return canonical
    }

    fun lines(): String = chosen.values.sorted().joinToString("") { "import $it;\n" }

    private companion object {
        /** Simple names that would hide a class of java.lang if imported. */
        val JAVA_LANG = setOf("String", "Object", "Integer", "Long", "Boolean", "Double", "Float", "Short", "Byte", "Character", "Void", "Class", "Override", "Exception", "Error", "Record", "Enum", "Number", "Iterable", "Comparable", "Runnable", "Thread", "System", "Math")
    }
}
