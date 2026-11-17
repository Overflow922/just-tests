package dev.testingsuite.model

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator
import java.time.Duration

private val YAML = ObjectMapper(
    YAMLFactory.builder()
        .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
        .disable(YAMLGenerator.Feature.SPLIT_LINES)
        .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
        .enable(YAMLGenerator.Feature.ALWAYS_QUOTE_NUMBERS_AS_STRINGS)
        .enable(YAMLGenerator.Feature.INDENT_ARRAYS_WITH_INDICATOR)
        .build(),
)

private val NODES = JsonNodeFactory.instance

private val NAME = Regex("^[a-z][a-z0-9-]*$")
private val GROUP_ID = Regex("^(entry|exit):[a-z][a-z0-9-]*:.+$")
private val CLASS_NAME = Regex("^[A-Z][A-Za-z0-9_]*$")
private val METHOD_NAME = Regex("^[a-z_][A-Za-z0-9_]*$")
private val JAVA_TYPE = Regex("^[A-Za-z_][A-Za-z0-9_.$]*(<.+>)?(\\[])*$")
private val DURATION = Regex("^([0-9]+)(ms|s|m)$")
private val METHODS = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")

/** Collects the problems of one file with the path of each, in the words of docs/schema. */
private class Problems(private val file: String) {
    val all = ArrayList<String>()

    fun add(path: String, message: String) {
        all += if (path.isEmpty()) "$file: $message" else "$file: $path: $message"
    }

    /** [node] as an object with only [allowed] keys, or null (and a problem) if it is not an object. */
    fun obj(node: JsonNode?, path: String, allowed: Set<String>?): ObjectNode? {
        if (node == null || node.isNull) return null
        if (node !is ObjectNode) {
            add(path, "must be an object")
            return null
        }
        if (allowed != null) unknown(node, path, allowed)
        return node
    }

    fun unknown(node: ObjectNode, path: String, allowed: Set<String>) {
        node.fieldNames().asSequence().filter { it !in allowed }.forEach {
            add(path, "unknown field '$it' (allowed: ${allowed.joinToString()})")
        }
    }

    fun text(node: ObjectNode, field: String, path: String, required: Boolean, pattern: Regex? = null, what: String? = null): String? {
        val value = node.get(field)
        if (value == null || value.isNull) {
            if (required) add(path, "'$field' is required")
            return null
        }
        if (!value.isTextual && !value.isNumber && !value.isBoolean) {
            add(path, "'$field' must be a string")
            return null
        }
        val text = value.asText()
        if (text.isEmpty() && required) {
            add(path, "'$field' must not be empty")
            return null
        }
        if (pattern != null && !pattern.matches(text)) {
            add(path, "'$field' is '$text', which is not ${what ?: "of the form ${pattern.pattern}"}")
            return null
        }
        return text
    }

    fun bool(node: ObjectNode, field: String, path: String, default: Boolean): Boolean {
        val value = node.get(field) ?: return default
        if (value.isNull) return default
        if (!value.isBoolean) {
            add(path, "'$field' must be true or false")
            return default
        }
        return value.booleanValue()
    }

    fun list(node: ObjectNode, field: String, path: String, required: Boolean): List<JsonNode> {
        val value = node.get(field)
        if (value == null || value.isNull) {
            if (required) add(path, "'$field' is required")
            return emptyList()
        }
        if (value !is ArrayNode) {
            add(path, "'$field' must be a list")
            return emptyList()
        }
        return value.toList()
    }

    fun strings(node: ObjectNode, field: String, path: String): List<String> =
        list(node, field, path, required = false).mapIndexedNotNull { i, item ->
            if (item.isTextual && item.asText().isNotEmpty()) item.asText() else null.also { add("$path$field[$i]", "must be a non-empty string") }
        }

    fun <E> enum(node: ObjectNode, field: String, path: String, required: Boolean, values: List<String>, of: (String) -> E?): E? {
        val text = text(node, field, path, required) ?: return null
        return of(text) ?: null.also { add(path, "'$field' is '$text', it must be one of ${values.joinToString()}") }
    }

    fun throwIfAny() {
        if (all.isNotEmpty()) throw ModelException(all.toList())
    }
}

private fun parse(text: String, file: String): JsonNode? = try {
    YAML.readTree(text)
} catch (e: Exception) {
    throw ModelException(listOf("$file: not valid YAML: ${e.message?.lineSequence()?.firstOrNull()}"))
}

/** endpoints.yaml: [read] checks the form of docs/schema/endpoints.schema.json, [rules] what a schema cannot say. */
public object EndpointsYaml {
    public const val FILE: String = "endpoints.yaml"

    private const val HEADER = "# The endpoints of the application under test, see docs/schema/README.md.\n" +
        "# Written by testing-suite:scan, which owns 'binding', 'source' and the presence of 'origin: scan' entries.\n" +
        "# People own 'javaName', 'ignore', 'note', 'payloadType' and all of 'origin: manual' entries.\n" +
        "# Comments are lost when scan writes the file: explanations go into 'note'.\n"

    @JvmStatic
    @JvmOverloads
    public fun read(text: String, file: String = FILE): Endpoints {
        val problems = Problems(file)
        val root = problems.obj(parse(text, file), "", setOf("schemaVersion", "generator", "adapter", "groups"))
            ?: throw ModelException(listOf("$file: is empty; it must have schemaVersion, generator, adapter and groups"))
        val version = root.get("schemaVersion")
        if (version == null || !version.canConvertToInt() || version.asInt() != Endpoints.SCHEMA_VERSION) {
            problems.add("", "'schemaVersion' must be ${Endpoints.SCHEMA_VERSION}")
        }
        val generator = problems.text(root, "generator", "", required = true) ?: ""
        val adapter = problems.text(root, "adapter", "", required = true, pattern = NAME) ?: ""
        val groups = problems.list(root, "groups", "", required = true).mapIndexedNotNull { i, node -> group(problems, node, "groups[$i]") }
        problems.throwIfAny()
        return Endpoints(generator, adapter, groups)
    }

    private fun group(problems: Problems, node: JsonNode, at: String): Group? {
        val g = problems.obj(node, at, null) ?: return null
        val id = problems.text(g, "id", at, required = true, pattern = GROUP_ID, what = "<entry|exit>:<protocol>:<key>")
        val path = if (id != null) "$at ($id)" else at
        problems.unknown(g, path, setOf("id", "kind", "protocol", "origin", "javaName", "source", "ignore", "note", "points"))
        val kind = problems.enum(g, "kind", path, required = true, values = Kind.entries.map { it.yaml }, of = Kind::of)
        val protocol = problems.text(g, "protocol", path, required = true, pattern = NAME)
        val origin = problems.enum(g, "origin", path, required = true, values = Origin.entries.map { it.yaml }, of = Origin::of)
        val javaName = problems.text(g, "javaName", path, required = true, pattern = CLASS_NAME, what = "a Java class name")
        val source = problems.obj(g.get("source"), "$path.source", setOf("class", "artifact"))?.let { s ->
            problems.text(s, "class", "$path.source", required = true)?.let { Source(it, problems.text(s, "artifact", "$path.source", required = false)) }
        }
        if (origin == Origin.SCAN && source == null && g.get("source") == null) problems.add(path, "'source' is required for 'origin: scan'")
        val ignore = problems.bool(g, "ignore", path, default = false)
        val note = problems.text(g, "note", path, required = false)
        val pointNodes = problems.list(g, "points", path, required = true)
        if (g.get("points") != null && pointNodes.isEmpty()) problems.add(path, "'points' must have at least one point")
        val points = pointNodes.mapIndexedNotNull { i, p -> point(problems, p, "$path.points[$i]", kind, protocol) }
        if (id == null || kind == null || protocol == null || origin == null || javaName == null) return null
        return Group(id, kind, protocol, origin, javaName, points, source, ignore, note)
    }

    private fun point(problems: Problems, node: JsonNode, at: String, kind: Kind?, protocol: String?): Point? {
        val p = problems.obj(node, at, null) ?: return null
        val id = problems.text(p, "id", at, required = true)
        val path = if (id != null) "$at ($id)" else at
        problems.unknown(p, path, setOf("id", "javaName", "ignore", "note", "payloadType", "binding"))
        val javaName = problems.text(p, "javaName", path, required = true, pattern = METHOD_NAME, what = "a Java method name")
        val ignore = problems.bool(p, "ignore", path, default = false)
        val note = problems.text(p, "note", path, required = false)
        val payloadType = problems.text(p, "payloadType", path, required = false, pattern = JAVA_TYPE, what = "a Java type")
        val bindingNode = p.get("binding")
        if (bindingNode == null || bindingNode.isNull) problems.add(path, "'binding' is required")
        val binding = bindingNode?.takeIf { !it.isNull }?.let { binding(problems, it, "$path.binding", kind, protocol) }
        if (id == null || javaName == null || binding == null) return null
        return Point(id, javaName, binding, ignore, note, payloadType)
    }

    private fun binding(problems: Problems, node: JsonNode, at: String, kind: Kind?, protocol: String?): Binding? = when (protocol) {
        Protocols.REST -> {
            val allowed = if (kind == Kind.EXIT) setOf("baseUrl", "method", "path", "params", "response") else setOf("method", "path", "params", "response")
            problems.obj(node, at, allowed)?.let { b ->
                val method = problems.enum(b, "method", at, required = true, values = METHODS) { m -> m.takeIf { it in METHODS } }
                val path = problems.text(b, "path", at, required = true, pattern = Regex("^/.*"), what = "a path starting with /")
                val params = problems.list(b, "params", at, required = false).mapIndexedNotNull { i, n -> param(problems, n, "$at.params[$i]") }
                val response = problems.text(b, "response", at, required = false, pattern = JAVA_TYPE, what = "a Java type")
                val baseUrl = if (kind == Kind.EXIT) problems.text(b, "baseUrl", at, required = true) else null
                if (method != null && path != null) RestBinding(method, path, params, response, baseUrl) else null
            }
        }
        Protocols.KAFKA -> problems.obj(node, at, setOf("topic", "payload", "key"))?.let { b ->
            val topic = problems.text(b, "topic", at, required = true)
            val payload = problems.text(b, "payload", at, required = true, pattern = JAVA_TYPE, what = "a Java type")
            val key = problems.text(b, "key", at, required = false, pattern = JAVA_TYPE, what = "a Java type")
            if (topic != null && payload != null) KafkaBinding(topic, payload, key) else null
        }
        else -> if (node is ObjectNode) OtherBinding(node) else null.also { problems.add(at, "must be an object") }
    }

    private fun param(problems: Problems, node: JsonNode, at: String): RestParam? {
        val p = problems.obj(node, at, setOf("kind", "name", "javaName", "type", "required")) ?: return null
        val kind = problems.enum(p, "kind", at, required = true, values = ParamKind.entries.map { it.yaml }, of = ParamKind::of)
        val name = problems.text(p, "name", at, required = true)
        val javaName = problems.text(p, "javaName", at, required = false, pattern = METHOD_NAME, what = "a Java parameter name")
        val type = problems.text(p, "type", at, required = true, pattern = JAVA_TYPE, what = "a Java type")
        val required = problems.bool(p, "required", at, default = true)
        if (kind == null || name == null || type == null) return null
        return RestParam(kind, name, type, required, javaName)
    }

    /** The file as scan writes it: sorted by id, keys in a fixed order, `\n` line ends. */
    @JvmStatic
    public fun write(endpoints: Endpoints): String {
        val root = NODES.objectNode()
        root.put("schemaVersion", endpoints.schemaVersion)
        root.put("generator", endpoints.generator)
        root.put("adapter", endpoints.adapter)
        val groups = root.putArray("groups")
        for (g in endpoints.sorted().groups) {
            val n = groups.addObject()
            n.put("id", g.id)
            n.put("kind", g.kind.yaml)
            n.put("protocol", g.protocol)
            n.put("origin", g.origin.yaml)
            n.put("javaName", g.javaName)
            if (g.ignore) n.put("ignore", true)
            g.note?.let { n.put("note", it) }
            g.source?.let { s ->
                val sn = n.putObject("source")
                sn.put("class", s.className)
                s.artifact?.let { sn.put("artifact", it) }
            }
            val points = n.putArray("points")
            for (p in g.points) {
                val pn = points.addObject()
                pn.put("id", p.id)
                pn.put("javaName", p.javaName)
                if (p.ignore) pn.put("ignore", true)
                p.note?.let { pn.put("note", it) }
                p.payloadType?.let { pn.put("payloadType", it) }
                pn.set<JsonNode>("binding", bindingNode(p.binding))
            }
        }
        return HEADER + YAML.writeValueAsString(root).replace("\r\n", "\n")
    }

    private fun bindingNode(binding: Binding): JsonNode = when (binding) {
        is RestBinding -> NODES.objectNode().apply {
            binding.baseUrl?.let { put("baseUrl", it) }
            put("method", binding.method)
            put("path", binding.path)
            if (binding.params.isNotEmpty()) {
                val params = putArray("params")
                for (p in binding.params) {
                    val pn = params.addObject()
                    pn.put("kind", p.kind.yaml)
                    pn.put("name", p.name)
                    p.javaName?.let { pn.put("javaName", it) }
                    pn.put("type", p.type)
                    pn.put("required", p.required)
                }
            }
            binding.response?.let { put("response", it) }
        }
        is KafkaBinding -> NODES.objectNode().apply {
            put("topic", binding.topic)
            binding.key?.let { put("key", it) }
            put("payload", binding.payload)
        }
        is OtherBinding -> binding.tree
    }

    /**
     * What `check` finds wrong in a file that has the right form: the rules of docs/schema/README.md that need no
     * classpath. Types are resolved by the tools, which have the classpath.
     */
    @JvmStatic
    @JvmOverloads
    public fun rules(endpoints: Endpoints, file: String = FILE): List<String> {
        val problems = ArrayList<String>()
        fun add(where: String, message: String) {
            problems += "$file: $where: $message"
        }
        endpoints.groups.groupBy { it.id }.filter { it.value.size > 1 }.keys.forEach {
            add(it, "the group id is used ${endpoints.groups.count { g -> g.id == it }} times; ids must be unique (a manual entry with the id of a scanned one must be deleted)")
        }
        endpoints.groups.filter { !it.ignore }.groupBy { it.javaName }.filter { it.value.size > 1 }.forEach { (name, groups) ->
            add(groups.joinToString { it.id }, "the javaName '$name' is used by ${groups.size} groups; the generated classes need different names")
        }
        for (g in endpoints.groups) {
            val parts = g.id.split(':', limit = 3)
            if (parts.size == 3 && (parts[0] != g.kind.yaml || parts[1] != g.protocol)) {
                add(g.id, "the id says '${parts[0]}:${parts[1]}' but the group is 'kind: ${g.kind.yaml}', 'protocol: ${g.protocol}'")
            }
            g.points.groupBy { it.id }.filter { it.value.size > 1 }.keys.forEach { add("${g.id}#$it", "the point id is used more than once in the group") }
            g.points.filter { !it.ignore }.groupBy { it.javaName }.filter { it.value.size > 1 }.forEach { (name, points) ->
                add(g.id, "the javaName '$name' is used by the points ${points.joinToString { it.id }}; methods of a class need different names")
            }
            for (p in g.points) pointRules(g, p) { message -> add("${g.id}#${p.id}", message) }
        }
        return problems
    }

    private fun pointRules(group: Group, point: Point, add: (String) -> Unit) {
        val binding = point.binding
        when (binding) {
            is RestBinding -> {
                val expected = Protocols.restPointId(binding.method, binding.path)
                if (point.id != expected) add("the point id must be '$expected', the method and path of its binding")
                val variables = Regex("\\{([^/{}]+)}").findAll(binding.path).map { it.groupValues[1] }.toSet()
                val pathParams = binding.params.filter { it.kind == ParamKind.PATH }.map { it.name }.toSet()
                (variables - pathParams).forEach { add("the path has {$it} but no 'kind: path' parameter of that name") }
                (pathParams - variables).forEach { add("the path parameter '$it' is not in the path ${binding.path}") }
                if (binding.params.count { it.kind == ParamKind.BODY } > 1) add("a request has at most one body parameter")
                binding.params.groupBy { it.javaName ?: it.name }.filter { it.value.size > 1 }.keys.forEach {
                    add("the parameter name '$it' is used more than once; give one of them a javaName")
                }
                if (group.kind == Kind.EXIT) {
                    val baseUrl = binding.baseUrl
                    if (baseUrl == null) add("an exit needs a baseUrl")
                    else Placeholders.problem(baseUrl)?.let(add)
                }
                if (point.payloadType != null) add("payloadType is for Kafka points; a REST point's types are in its binding")
            }
            is KafkaBinding -> {
                val expected = Protocols.kafkaPointId(binding.topic)
                if (point.id != expected) add("the point id must be '$expected', 'kafka:' and the topic of its binding")
                Placeholders.problem(binding.topic)?.let(add)
            }
            is OtherBinding -> Unit
        }
    }
}

/** config.yaml: optional, and every field has a default. The tools never write it. */
public object ConfigYaml {
    @JvmStatic
    @JvmOverloads
    public fun read(text: String, file: String = Config.FILE): Config {
        val problems = Problems(file)
        val tree = parse(text, file)
        if (tree == null || tree.isNull || tree.isMissingNode) return Config.DEFAULT
        val root = problems.obj(tree, "", setOf("schemaVersion", "trace", "timeouts", "backgroundAllowlist", "drift", "scan", "generate"))
            ?: run { problems.throwIfAny(); return Config.DEFAULT }
        root.get("schemaVersion")?.let { if (!it.canConvertToInt() || it.asInt() != 1) problems.add("", "'schemaVersion' must be 1") }

        val trace = LinkedHashMap<String, CarrierConfig>()
        problems.obj(root.get("trace"), "trace", null)?.fields()?.forEach { (protocol, node) ->
            val at = "trace.$protocol"
            if (!NAME.matches(protocol)) problems.add(at, "a protocol name must look like ${NAME.pattern}")
            val c = problems.obj(node, at, setOf("header", "format", "class")) ?: return@forEach
            val format = problems.enum(c, "format", at, required = false, values = TraceFormat.entries.map { it.yaml }, of = TraceFormat::of) ?: TraceFormat.W3C
            val header = problems.text(c, "header", at, required = false)
            val className = problems.text(c, "class", at, required = false)
            if (format == TraceFormat.RAW && header == null && className == null) problems.add(at, "'format: raw' needs a 'header'")
            trace[protocol] = CarrierConfig(format, header, className)
        }

        var timeout = Config.DEFAULT.scenarioTimeout
        var settle = Config.DEFAULT.settle
        problems.obj(root.get("timeouts"), "timeouts", setOf("scenario", "settle"))?.let { t ->
            problems.text(t, "scenario", "timeouts", required = false, pattern = DURATION, what = "a duration like 30s, 500ms or 2m")?.let { timeout = duration(it) }
            problems.text(t, "settle", "timeouts", required = false, pattern = DURATION, what = "a duration like 30s, 500ms or 2m")?.let { settle = duration(it) }
        }
        val allowlist = problems.strings(root, "backgroundAllowlist", "")
        val drift = problems.enum(root, "drift", "", required = false, values = DriftMode.entries.map { it.yaml }, of = DriftMode::of) ?: DriftMode.FAIL

        var packages = emptyList<String>()
        var exclude = emptyList<String>()
        problems.obj(root.get("scan"), "scan", setOf("packages", "exclude"))?.let { s ->
            packages = problems.strings(s, "packages", "scan.")
            exclude = problems.strings(s, "exclude", "scan.")
        }
        var generatePackage: String? = null
        problems.obj(root.get("generate"), "generate", setOf("package"))?.let { g ->
            generatePackage = problems.text(g, "package", "generate", required = false, pattern = Regex("^[a-z_][a-z0-9_]*(\\.[a-z_][a-z0-9_]*)*$"), what = "a Java package name")
        }
        problems.throwIfAny()
        return Config(trace, timeout, settle, allowlist, drift, packages, exclude, generatePackage)
    }

    private fun duration(text: String): Duration {
        val m = checkNotNull(DURATION.matchEntire(text))
        val n = m.groupValues[1].toLong()
        return when (m.groupValues[2]) {
            "ms" -> Duration.ofMillis(n)
            "s" -> Duration.ofSeconds(n)
            else -> Duration.ofMinutes(n)
        }
    }

    /** What `init` writes: every default, commented out, so the file says what can be set. */
    public const val TEMPLATE: String = """# Settings of testing-suite, see docs/schema/README.md. Every field is optional; the values below are the defaults.
schemaVersion: 1

# How the test id travels through the application, by protocol (http, kafka). The application must pass it on.
# trace:
#   http: { format: w3c }                      # w3c (traceparent), b3, or raw with a header
#   kafka: { format: raw, header: X-Correlation-Id }

# timeouts:
#   scenario: 30s                              # how long a test waits for what it expects
#   settle: 500ms                              # how long it watches for calls that must not happen

# Calls out of the application that belong to no test (cron jobs, heartbeats): globs of <groupId>#<pointId>.
# backgroundAllowlist:
#   - "exit:rest:metrics#POST /push"

# drift: fail                                  # or warn: the application and endpoints.yaml disagree

# scan:
#   packages: [com.acme]                       # default: everything but the frameworks' own classes
#   exclude: ["entry:rest:*#GET /actuator/**"]

# generate:
#   package: com.acme.orders.generated         # default: the common package of the scanned classes + .generated
"""
}

/**
 * Differences between endpoints.yaml and what the running application has. The adapter lists what it can see
 * ([listable]: kind and protocol); everything else is only caught when an unknown call arrives.
 */
public object Drift {
    @JvmStatic
    public fun compare(file: Endpoints, live: List<Group>, listable: Set<Pair<Kind, String>>, config: Config = Config.DEFAULT): List<String> {
        val differences = ArrayList<String>()
        val known = file.groups.associateBy { it.id }
        for (g in live) {
            if ((g.kind to g.protocol) !in listable) continue
            val fileGroup = known[g.id]
            for (p in g.points) {
                val address = g.address(p)
                if (config.excludedFromScan(address)) continue
                val filePoint = fileGroup?.points?.firstOrNull { it.id == p.id }
                when {
                    fileGroup == null || filePoint == null ->
                        differences += "the application has $address, endpoints.yaml does not: run testing-suite:scan"
                    fileGroup.ignore || filePoint.ignore -> Unit
                    fileGroup.origin == Origin.SCAN && filePoint.binding != p.binding ->
                        differences += "$address changed in the application: ${describe(filePoint.binding)} in endpoints.yaml, " +
                            "${describe(p.binding)} now: run testing-suite:scan and testing-suite:generate"
                }
            }
        }
        val liveIds = live.flatMap { g -> g.points.map { g.address(it) } }.toSet()
        for (g in file.groups) {
            if ((g.kind to g.protocol) !in listable || g.origin != Origin.SCAN || g.ignore) continue
            for (p in g.points) {
                val address = g.address(p)
                if (!p.ignore && address !in liveIds) differences += "endpoints.yaml has $address, the application does not any more: run testing-suite:scan"
            }
        }
        return differences
    }

    private fun describe(binding: Binding): String = when (binding) {
        is RestBinding -> buildString {
            append(binding.method).append(' ').append(binding.path)
            if (binding.params.isNotEmpty()) append(binding.params.joinToString(", ", " (", ")") { "${it.kind.yaml} ${it.name}: ${it.type}${if (it.required) "" else "?"}" })
            binding.response?.let { append(" -> ").append(it) }
        }
        is KafkaBinding -> "${binding.topic}: ${binding.key?.let { "$it, " } ?: ""}${binding.payload}"
        is OtherBinding -> binding.tree.toString()
    }
}
