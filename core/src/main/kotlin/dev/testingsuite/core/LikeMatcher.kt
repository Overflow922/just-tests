package dev.testingsuite.core

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode

/** See [Matchers.like]. */
internal class LikeMatcher<T : Any>(private val expected: T, private val mapper: ObjectMapper) : Matcher<T> {
    private val expectedTree: JsonNode = mapper.valueToTree(expected)

    override fun matches(actual: T): Boolean = differences(actual).isEmpty()

    override fun explain(actual: T): String? {
        val found = differences(actual)
        if (found.isEmpty()) return null
        val shown = found.take(MAX_SHOWN)
        val more = found.size - shown.size
        return shown.joinToString("\n") + if (more > 0) "\n... and $more more" else ""
    }

    override fun describe(): String = "like ${expected.javaClass.simpleName} ${show(expectedTree)}"

    private fun differences(actual: T): List<String> {
        val found = ArrayList<String>()
        compare("", expectedTree, mapper.valueToTree(actual), found)
        return found
    }

    private fun compare(path: String, expected: JsonNode, actual: JsonNode?, found: MutableList<String>) {
        if (expected.isNull) return // not set: not compared
        val name = path.ifEmpty { "(the object itself)" }
        when {
            actual == null || actual.isNull || actual.isMissingNode ->
                found += "$name: expected ${show(expected)} but was ${if (actual == null || actual.isMissingNode) "missing" else "null"}"
            expected.isObject -> {
                if (!actual.isObject) {
                    found += "$name: expected an object but was ${show(actual)}"
                    return
                }
                for ((field, value) in expected.properties()) {
                    compare(if (path.isEmpty()) field else "$path.$field", value, actual.get(field), found)
                }
            }
            expected.isArray -> {
                if (!actual.isArray) {
                    found += "$name: expected a list but was ${show(actual)}"
                    return
                }
                if (expected.size() != actual.size()) {
                    found += "$name: expected ${expected.size()} element(s) but was ${actual.size()}"
                    return
                }
                for (i in 0 until expected.size()) compare("$path[$i]", expected[i], actual[i], found)
            }
            expected.isNumber && actual.isNumber ->
                if (expected.decimalValue().compareTo(actual.decimalValue()) != 0) found += "$name: expected ${show(expected)} but was ${show(actual)}"
            expected != actual -> found += "$name: expected ${show(expected)} but was ${show(actual)}"
        }
    }

    /** The expected tree without the fields nobody set, which is all that is compared. */
    private fun onlySet(node: JsonNode): JsonNode = when {
        node.isObject -> ObjectNode(JsonNodeFactory.instance).also { copy ->
            for ((field, value) in node.properties()) if (!value.isNull) copy.set<JsonNode>(field, onlySet(value))
        }
        node.isArray -> ArrayNode(JsonNodeFactory.instance).also { copy -> node.forEach { copy.add(onlySet(it)) } }
        else -> node
    }

    private fun show(node: JsonNode): String = abbreviated(render(onlySet(node)))

    /** JSON text, except that decimals are written in plain form: Jackson prints 10.00 as `1E+1`, which nobody can read in a report. */
    private fun render(node: JsonNode): String = when {
        node.isObject -> node.properties().joinToString(",", "{", "}") { (field, value) -> "\"$field\":${render(value)}" }
        node.isArray -> node.joinToString(",", "[", "]") { render(it) }
        node.isBigDecimal -> node.decimalValue().toPlainString()
        else -> node.toString()
    }

    private fun abbreviated(text: String): String = if (text.length <= MAX_TEXT) text else text.take(MAX_TEXT) + "... (${text.length} chars)"

    companion object {
        val defaultMapper: ObjectMapper by lazy { ObjectMapper().findAndRegisterModules() }
        private const val MAX_SHOWN = 20
        private const val MAX_TEXT = 300
    }
}
