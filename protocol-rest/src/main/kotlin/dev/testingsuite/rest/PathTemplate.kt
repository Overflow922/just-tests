package dev.testingsuite.rest

import java.net.URLDecoder

/** A path with variables, `/users/{id}/orders/{orderId}`. */
public class PathTemplate(public val template: String) {
    private val names = ArrayList<String>()
    private val regex: Regex

    init {
        val pattern = StringBuilder("^")
        var last = 0
        for (variable in VARIABLE.findAll(template)) {
            pattern.append(Regex.escape(template.substring(last, variable.range.first)))
            names += variable.groupValues[1]
            pattern.append("([^/]+)")
            last = variable.range.last + 1
        }
        pattern.append(Regex.escape(template.substring(last))).append("/?$") // a trailing slash does not matter
        regex = Regex(pattern.toString())
    }

    /** The variables of [rawPath] (percent-encoded, without the query), or null if it does not fit the template. */
    public fun match(rawPath: String): Map<String, String>? {
        val found = regex.matchEntire(rawPath) ?: return null
        val values = LinkedHashMap<String, String>()
        names.forEachIndexed { i, name -> values[name] = decode(found.groupValues[i + 1]) }
        return values
    }

    private fun decode(segment: String): String = URLDecoder.decode(segment.replace("+", "%2B"), Charsets.UTF_8)

    override fun toString(): String = template

    private companion object {
        val VARIABLE = Regex("\\{([^/{}]+)}")
    }
}
