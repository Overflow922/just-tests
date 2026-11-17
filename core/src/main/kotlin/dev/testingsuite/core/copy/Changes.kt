package dev.testingsuite.core.copy

import java.util.SortedMap
import java.util.SortedSet
import java.util.TreeMap
import java.util.TreeSet

/**
 * The changes a generated copy facade collects before it builds the copy:
 *
 * ```java
 * OrderRq rq = Defaults.from(ORDER).a("123").build();   // OrderRqCopy keeps a Changes of OrderRq
 * ```
 *
 * [applyTo] makes a deep copy of the default object (nested DTOs, lists, sets and maps are copied, so no two tests
 * share a mutable object) and puts the changed values in. Not thread-safe: one per copy being built.
 */
public class Changes(private val type: Class<*>) {
    private val mapper: DtoMapper = DtoMappers.of(type)
    private val names: Set<String> = mapper.properties(type).mapTo(LinkedHashSet()) { it.name }
    private val values = LinkedHashMap<String, Any?>()

    /** Sets [property] in the copy to [value]. The value itself is not copied: it is what the test passes. */
    public fun set(property: String, value: Any?) {
        require(property in names) {
            "${type.simpleName} has no property '$property' (it has ${names.joinToString()}). " +
                "The class changed after the copy facades were generated: run the generate tool again."
        }
        values[property] = value
    }

    /** The value [property] will have in the copy: the changed one, or the one of [source]. */
    public fun current(source: Any, property: String): Any? =
        if (values.containsKey(property)) values[property] else mapper.read(source)[property]

    /** A deep copy of [source] with the changes. [source] is not changed. */
    public fun <T : Any> applyTo(source: T): T {
        require(type.isInstance(source)) { "Expected a ${type.name}, got ${source.javaClass.name}" }
        val all = mapper.read(source)
        val result = LinkedHashMap<String, Any?>()
        for ((name, value) in all) result[name] = if (values.containsKey(name)) values[name] else Copies.copy(value)
        @Suppress("UNCHECKED_CAST")
        return mapper.create(source.javaClass as Class<T>, result)
    }
}

/** Deep copies of the values in a DTO: JDK values and enums are shared, they cannot be changed. */
public object Copies {
    private const val MAX_DEPTH = 64

    /** A copy of [value] that shares nothing mutable with it, as far as the framework can tell. */
    @JvmStatic
    public fun <T> copy(value: T): T = copy(value, 0)

    @Suppress("UNCHECKED_CAST")
    private fun <T> copy(value: T, depth: Int): T {
        if (value == null) return value
        check(depth < MAX_DEPTH) { "Objects nested more than $MAX_DEPTH deep, probably a cycle: ${value.javaClass.name}" }
        val next = depth + 1
        return when (value) {
            is SortedSet<*> -> TreeSet<Any?>(value.comparator() as Comparator<Any?>?).also { s -> value.forEach { s.add(copy(it, next)) } } as T
            is Set<*> -> value.mapTo(LinkedHashSet()) { copy(it, next) } as T
            is Collection<*> -> value.mapTo(ArrayList(value.size)) { copy(it, next) } as T
            is SortedMap<*, *> -> TreeMap<Any?, Any?>(value.comparator() as Comparator<Any?>?).also { m -> value.forEach { (k, v) -> m[k] = copy(v, next) } } as T
            is Map<*, *> -> LinkedHashMap<Any?, Any?>(value.size).also { m -> value.forEach { (k, v) -> m[k] = copy(v, next) } } as T
            is Array<*> -> java.lang.reflect.Array.newInstance(value.javaClass.componentType, value.size).also { a ->
                value.forEachIndexed { i, v -> java.lang.reflect.Array.set(a, i, copy(v, next)) }
            } as T
            else -> {
                val type = value.javaClass
                if (type.isArray) return cloneArray(value)
                val mapper = DtoMappers.find(type) ?: return value
                val values = mapper.read(value as Any).mapValues { (_, v) -> copy(v, next) }
                mapper.create(type as Class<Any>, values) as T
            }
        }
    }

    /** Arrays of primitives: a copy of the same length. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> cloneArray(value: T): T {
        val length = java.lang.reflect.Array.getLength(value)
        val copy = java.lang.reflect.Array.newInstance((value as Any).javaClass.componentType, length)
        System.arraycopy(value, 0, copy, 0, length)
        return copy as T
    }
}
