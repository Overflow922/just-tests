package dev.testingsuite.tooling

/**
 * A type of endpoints.yaml, parsed: `java.util.Map<java.lang.String, com.acme.Order[]>`. Wildcards are kept as
 * written; a type variable cannot occur, the scanner writes its bound.
 */
internal class JavaType(
    val name: String,
    val arguments: List<JavaType> = emptyList(),
    val dimensions: Int = 0,
    /** For a type argument: `?`, `? extends` or `? super`. */
    val wildcard: String? = null,
) {
    val isPrimitive: Boolean get() = dimensions == 0 && wildcard == null && name in PRIMITIVES
    val isGeneric: Boolean get() = arguments.isNotEmpty()

    /** Every class name in the type, arguments included. */
    fun names(): List<String> = (if (wildcard == "?" || name in PRIMITIVES) emptyList() else listOf(name)) + arguments.flatMap { it.names() }

    override fun toString(): String = buildString {
        when (wildcard) {
            "?" -> { append("?"); return@buildString }
            null -> Unit
            else -> append(wildcard).append(' ')
        }
        append(name)
        if (arguments.isNotEmpty()) append(arguments.joinToString(", ", "<", ">"))
        repeat(dimensions) { append("[]") }
    }

    companion object {
        val PRIMITIVES = setOf("boolean", "byte", "char", "short", "int", "long", "float", "double")

        val BOXES = mapOf(
            "boolean" to "Boolean", "byte" to "Byte", "char" to "Character", "short" to "Short",
            "int" to "Integer", "long" to "Long", "float" to "Float", "double" to "Double",
        )

        /** Parses [text], or throws with what is wrong in it. */
        fun parse(text: String): JavaType {
            val parser = Parser(text)
            val type = parser.type()
            parser.end()
            return type
        }
    }

    private class Parser(val text: String) {
        var i = 0

        fun type(): JavaType {
            skip()
            val name = name()
            skip()
            val arguments = ArrayList<JavaType>()
            if (peek() == '<') {
                i++
                do {
                    arguments += argument()
                    skip()
                } while (accept(','))
                expect('>')
            }
            var dimensions = 0
            skip()
            while (peek() == '[') {
                i++
                expect(']')
                dimensions++
                skip()
            }
            return JavaType(name, arguments, dimensions)
        }

        fun argument(): JavaType {
            skip()
            if (peek() != '?') return type()
            i++
            skip()
            for (bound in listOf("extends", "super")) {
                if (text.startsWith(bound, i) && text.getOrNull(i + bound.length)?.isWhitespace() == true) {
                    i += bound.length
                    val t = type()
                    return JavaType(t.name, t.arguments, t.dimensions, "? $bound")
                }
            }
            return JavaType("?", wildcard = "?")
        }

        fun name(): String {
            val start = i
            while (i < text.length && (text[i].isJavaIdentifierPart() || text[i] == '.')) i++
            val name = text.substring(start, i)
            if (name.isEmpty() || !name[0].isJavaIdentifierStart() || name.split('.').any { it.isEmpty() }) {
                fail("a type name was expected at position ${start + 1}")
            }
            return name
        }

        fun skip() {
            while (i < text.length && text[i].isWhitespace()) i++
        }

        fun peek(): Char? = text.getOrNull(i)

        fun accept(c: Char): Boolean = (peek() == c).also { if (it) i++ }

        fun expect(c: Char) {
            skip()
            if (!accept(c)) fail("'$c' was expected at position ${i + 1}")
        }

        fun end() {
            skip()
            if (i != text.length) fail("unexpected '${text.substring(i)}'")
        }

        fun fail(message: String): Nothing = throw IllegalArgumentException("'$text' is not a Java type: $message")
    }
}

/** Finds the classes of [JavaType] names on a class path: `com.acme.Messages.Order` is the nested `com.acme.Messages$Order`. */
internal class Classes(private val loader: ClassLoader) {
    private val cache = HashMap<String, Class<*>?>()

    fun find(name: String): Class<*>? = cache.getOrPut(name) { load(name) }

    private fun load(name: String): Class<*>? {
        var candidate = name
        while (true) {
            try {
                return Class.forName(candidate, false, loader)
            } catch (e: ClassNotFoundException) {
                val dot = candidate.lastIndexOf('.')
                if (dot < 0) return if (!name.contains('.')) find("java.lang.$name") else null
                candidate = candidate.substring(0, dot) + '$' + candidate.substring(dot + 1)
            } catch (e: LinkageError) {
                return null
            }
        }
    }

    /** The problem of [text] as a type, or null if it parses and every class in it is found. */
    fun problem(text: String): String? {
        val type = try {
            JavaType.parse(text)
        } catch (e: IllegalArgumentException) {
            return e.message
        }
        val missing = type.names().filter { find(it) == null }
        return if (missing.isEmpty()) null else "the type '$text' needs ${missing.joinToString { "'$it'" }}, which ${if (missing.size == 1) "is" else "are"} not on the test classpath"
    }
}
