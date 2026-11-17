package dev.testingsuite.model

import com.fasterxml.jackson.databind.JsonNode

/** `entry`: the test calls the application (a driver). `exit`: the application calls out, the test expects it (a stub). */
public enum class Kind(public val yaml: String) {
    ENTRY("entry"),
    EXIT("exit");

    public companion object {
        public fun of(yaml: String): Kind? = entries.firstOrNull { it.yaml == yaml }
    }
}

/** `scan`: the scanner owns the entry. `manual`: a person (or an LLM) owns all of it, the scanner never touches it. */
public enum class Origin(public val yaml: String) {
    SCAN("scan"),
    MANUAL("manual");

    public companion object {
        public fun of(yaml: String): Origin? = entries.firstOrNull { it.yaml == yaml }
    }
}

/** Where the scanner found a group. */
public data class Source(val className: String, val artifact: String? = null)

/** How a point is bound to its protocol. */
public sealed interface Binding

public enum class ParamKind(public val yaml: String) {
    PATH("path"),
    QUERY("query"),
    HEADER("header"),
    BODY("body");

    public companion object {
        public fun of(yaml: String): ParamKind? = entries.firstOrNull { it.yaml == yaml }
    }
}

public data class RestParam(
    val kind: ParamKind,
    /** The name on the wire; for a body, the name of the method parameter. */
    val name: String,
    /** A Java type with full names: `long`, `java.util.List<com.acme.Order>`. */
    val type: String,
    val required: Boolean = true,
    /** The name of the generated method parameter, when the one made from [name] does not fit. */
    val javaName: String? = null,
)

public data class RestBinding(
    val method: String,
    val path: String,
    val params: List<RestParam> = emptyList(),
    /** The type of the response body; null if there is none. */
    val response: String? = null,
    /** Exits only: the base URL of the other service, a placeholder like `${payment.url}`. */
    val baseUrl: String? = null,
) : Binding {
    public fun body(): RestParam? = params.firstOrNull { it.kind == ParamKind.BODY }
}

public data class KafkaBinding(
    /** A topic name or a placeholder like `${orders.events.topic}`. */
    val topic: String,
    val payload: String,
    val key: String? = null,
) : Binding

/** The binding of a protocol the model does not know: kept as it is, checked by the module of that protocol. */
public data class OtherBinding(val tree: JsonNode) : Binding

public data class Point(
    /** REST: `METHOD path`. Kafka: `kafka:<topic>`. */
    val id: String,
    /** The name of the generated method. */
    val javaName: String,
    val binding: Binding,
    val ignore: Boolean = false,
    val note: String? = null,
    /**
     * Kafka: the type the tests send or expect instead of `binding.payload`. For a listener that takes the record
     * as text and reads the JSON itself, the payload is `java.lang.String`, and the tests still want the object.
     * Owned by people, like [javaName]: the scanner keeps it.
     */
    val payloadType: String? = null,
)

public data class Group(
    /** `<kind>:<protocol>:<key>`: the key is the owner class for found groups, any unique name for manual ones. */
    val id: String,
    val kind: Kind,
    val protocol: String,
    val origin: Origin,
    /** The name of the generated class. */
    val javaName: String,
    val points: List<Point>,
    val source: Source? = null,
    val ignore: Boolean = false,
    val note: String? = null,
) {
    /** The address of a point in globs of config.yaml: `<groupId>#<pointId>`. */
    public fun address(point: Point): String = "$id#${point.id}"
}

/** The contents of endpoints.yaml. */
public data class Endpoints(
    val generator: String,
    val adapter: String,
    val groups: List<Group>,
    val schemaVersion: Int = 1,
) {
    public fun group(id: String): Group? = groups.firstOrNull { it.id == id }

    /** Sorted by id, groups and points: what is written, so that a scan without changes gives no diff. */
    public fun sorted(): Endpoints = copy(groups = groups.sortedBy { it.id }.map { g -> g.copy(points = g.points.sortedBy { it.id }) })

    public companion object {
        public const val SCHEMA_VERSION: Int = 1
    }
}

public object Protocols {
    public const val REST: String = "rest"
    public const val KAFKA: String = "kafka"

    /** The id of a REST point. */
    public fun restPointId(method: String, path: String): String = "${method.uppercase()} $path"

    /** The id of a Kafka point. */
    public fun kafkaPointId(topic: String): String = "kafka:$topic"
}

/** Problems found in a file. Each says where it is and what to do, so that a person or an LLM can fix it. */
public class ModelException(public val problems: List<String>) :
    IllegalArgumentException(problems.joinToString(separator = "\n", prefix = "${problems.size} problem(s):\n"))

/** The version of the tools: written into endpoints.yaml. */
public object ToolVersion {
    @JvmStatic
    public val VALUE: String by lazy {
        val properties = java.util.Properties()
        ToolVersion::class.java.getResourceAsStream("version.properties")?.use { properties.load(it) }
        properties.getProperty("version")?.takeIf { !it.startsWith("\${") } ?: "dev"
    }
}
