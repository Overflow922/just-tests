package dev.testingsuite.model

import java.time.Duration

public enum class TraceFormat(public val yaml: String, public val defaultHeader: String?) {
    W3C("w3c", "traceparent"),
    B3("b3", "b3"),
    RAW("raw", null);

    public companion object {
        public fun of(yaml: String): TraceFormat? = entries.firstOrNull { it.yaml == yaml }
    }
}

/** How the test id travels in the messages of one protocol. */
public data class CarrierConfig(
    val format: TraceFormat = TraceFormat.W3C,
    /** The header; by default the one of the format (`traceparent`, `b3`). `raw` needs one. */
    val header: String? = null,
    /** An own `TraceCarrier` implementation: then [format] and [header] do not apply. */
    val className: String? = null,
) {
    public fun headerName(): String = header ?: format.defaultHeader ?: error("A raw trace carrier needs a header")

    public companion object {
        @JvmField
        public val DEFAULT: CarrierConfig = CarrierConfig()
    }
}

public enum class DriftMode(public val yaml: String) {
    FAIL("fail"),
    WARN("warn");

    public companion object {
        public fun of(yaml: String): DriftMode? = entries.firstOrNull { it.yaml == yaml }
    }
}

/** The contents of config.yaml. Every field has a default, and the file itself is optional. */
public data class Config(
    /** By protocol: `http` (also `rest`), `kafka`, ... */
    val trace: Map<String, CarrierConfig> = emptyMap(),
    val scenarioTimeout: Duration = Duration.ofSeconds(30),
    val settle: Duration = Duration.ofMillis(500),
    /** Globs of `<groupId>#<pointId>`: exit calls outside any scenario that are fine (cron jobs, heartbeats). */
    val backgroundAllowlist: List<String> = emptyList(),
    val drift: DriftMode = DriftMode.FAIL,
    /** Package prefixes the scanner looks at; empty: all but the frameworks' own. */
    val scanPackages: List<String> = emptyList(),
    /** Globs of `<groupId>#<pointId>` the scanner leaves out of endpoints.yaml. */
    val scanExclude: List<String> = emptyList(),
    /** The package of the generated classes; by default the common package of the scanned classes plus `.generated`. */
    val generatePackage: String? = null,
) {
    /** The carrier of [protocol]; for REST `http` and `rest` are the same. */
    public fun carrier(protocol: String): CarrierConfig {
        val keys = if (protocol == "rest" || protocol == "http") listOf("http", "rest") else listOf(protocol)
        return keys.firstNotNullOfOrNull { trace[it] } ?: CarrierConfig.DEFAULT
    }

    /** Whether [address] (`<groupId>#<pointId>`) is in the background allowlist. */
    public fun allowedInBackground(address: String): Boolean = backgroundAllowlist.any { Glob.matches(it, address) }

    /** Whether the scanner leaves [address] out. */
    public fun excludedFromScan(address: String): Boolean = scanExclude.any { Glob.matches(it, address) }

    public companion object {
        public const val FILE: String = "config.yaml"

        @JvmField
        public val DEFAULT: Config = Config()
    }
}

// Globs over <groupId>#<pointId>: a double star is anything, a single star anything but a slash or '#', '?' one such
// character. "entry:rest:*#GET /actuator/**" leaves out the actuator of every controller.
// (A line comment: a KDoc would be closed by the star and slash of the example.)
public object Glob {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Regex>()

    public fun matches(glob: String, text: String): Boolean = cache.computeIfAbsent(glob) { toRegex(it) }.matches(text)

    private fun toRegex(glob: String): Regex {
        val out = StringBuilder()
        var i = 0
        while (i < glob.length) {
            val c = glob[i]
            when {
                c == '*' && glob.getOrNull(i + 1) == '*' -> { out.append(".*"); i++ }
                c == '*' -> out.append("[^/#]*")
                c == '?' -> out.append("[^/#]")
                else -> out.append(Regex.escape(c.toString()))
            }
            i++
        }
        return Regex(out.toString())
    }
}

/** `${name}` and `${name:default}` in topics and URLs. They are resolved by the adapter, against the running application. */
public object Placeholders {
    private val PLACEHOLDER = Regex("\\$\\{([^{}:]+)(?::([^{}]*))?}")

    /** What is wrong with the placeholders of [text], or null. */
    public fun problem(text: String): String? {
        val rest = PLACEHOLDER.replace(text, "")
        return when {
            rest.contains("\${") -> "'$text' has a malformed placeholder: it must look like \${name} or \${name:default}"
            PLACEHOLDER.findAll(text).any { it.groupValues[1].isBlank() } -> "'$text' has a placeholder without a name"
            else -> null
        }
    }

    /** The names of the properties [text] refers to. */
    public fun names(text: String): List<String> = PLACEHOLDER.findAll(text).map { it.groupValues[1].trim() }.toList()

    /** [text] as a single placeholder `${name}`: its name, or null if it is anything else. */
    public fun single(text: String): String? = PLACEHOLDER.matchEntire(text)?.takeIf { it.groups[2] == null }?.groupValues?.get(1)?.trim()

    /** [text] with every placeholder replaced by [lookup] or its default; a property without either is an error. */
    public fun resolve(text: String, lookup: (String) -> String?): String = PLACEHOLDER.replace(text) { m ->
        val name = m.groupValues[1].trim()
        lookup(name) ?: m.groups[2]?.value ?: throw IllegalStateException("The application has no property '$name' (in '$text')")
    }
}
