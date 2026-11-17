package dev.testingsuite.core.copy

import java.lang.reflect.Type

/** A property of a DTO: what a generated copy facade offers a setter for. */
public class DtoProperty(
    public val name: String,
    /** The generic type, for the parameter of the generated setter. */
    public val type: Type,
) {
    override fun toString(): String = "$name: ${type.typeName}"
}

/**
 * How one way of writing a DTO class is read and made: a record, a class with a builder, a bean with setters,
 * an immutable class with a constructor... One mapper serves every class written that way.
 *
 * The built-in mappers are in [DtoMappers]. A team with DTOs written another way (a corporate code generator)
 * writes its own and registers it with [DtoMappers.register] or through `META-INF/services`.
 */
public interface DtoMapper {
    /** Whether this mapper knows how objects of [type] are read and made. Must be cheap and must not throw. */
    public fun supports(type: Class<*>): Boolean

    /** The properties of [type], in a stable order. Every one of them is read by [read] and given to [create]. */
    public fun properties(type: Class<*>): List<DtoProperty>

    /** The value of every property of [source], by name. */
    public fun read(source: Any): Map<String, Any?>

    /** A new object of [type] whose properties are [values]: a value for every property of [properties]. */
    public fun <T : Any> create(type: Class<T>, values: Map<String, Any?>): T
}
