package dev.testingsuite.core.copy

import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.ServiceLoader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Finds the [DtoMapper] of a class: the registered ones first, then those of `META-INF/services`, then the built-in
 * ones, in this order:
 *
 * 1. [RECORD]: a record, made through its canonical constructor;
 * 2. [BUILDER]: a class with a static `builder()` whose builder has a method per field and `build()` (Lombok
 *    `@Builder`, OpenAPI Generator with builders);
 * 3. [SETTERS]: a class with a no-argument constructor and no final fields, filled through its setters
 *    (`setA`, `a(..)` or `withA(..)`) or its fields (OpenAPI Generator and jsonschema2pojo models, `@Data`);
 * 4. [CONSTRUCTOR]: an immutable class with a constructor that takes every field by name (the names are in the
 *    bytecode when the class is compiled with `-parameters`, which the Spring Boot parent does).
 *
 * Fields are read with [VarHandle]s and written only through constructors, builders and setters, never into a final
 * field: the JDK is closing that door (JEP 500). What is found is kept per class.
 */
public object DtoMappers {
    @JvmField
    public val RECORD: DtoMapper = RecordMapper()

    @JvmField
    public val BUILDER: DtoMapper = BuilderMapper()

    @JvmField
    public val SETTERS: DtoMapper = SetterMapper()

    @JvmField
    public val CONSTRUCTOR: DtoMapper = ConstructorMapper()

    private val registered = CopyOnWriteArrayList<DtoMapper>()
    private val loaded: List<DtoMapper> by lazy { ServiceLoader.load(DtoMapper::class.java).toList() }
    private val chosen = ConcurrentHashMap<Class<*>, DtoMapper>()

    /** Puts [mapper] before every other one. For classes it supports, it replaces what was chosen before. */
    @JvmStatic
    public fun register(mapper: DtoMapper) {
        registered.add(0, mapper)
        chosen.clear()
    }

    /** The mapper of [type], or null if no mapper knows it (it is then shared by reference when copied). */
    @JvmStatic
    public fun find(type: Class<*>): DtoMapper? {
        chosen[type]?.let { return it }
        if (!isDto(type)) return null
        val mapper = (registered + loaded + listOf(RECORD, BUILDER, SETTERS, CONSTRUCTOR)).firstOrNull { it.supports(type) }
            ?: return null
        chosen[type] = mapper
        return mapper
    }

    /** The mapper of [type], or an error that says what a class needs to be copied. */
    @JvmStatic
    public fun of(type: Class<*>): DtoMapper = find(type) ?: throw IllegalArgumentException(
        "${type.name} cannot be copied: it is not a record, it has no static builder() with build(), it is not a class " +
            "with a no-argument constructor and no final fields, and it has no constructor that takes every field by name " +
            "(constructor parameter names are in the bytecode only when the class is compiled with -parameters). " +
            "A DtoMapper for it can be registered with DtoMappers.register.",
    )

    /** Values the framework never copies: JDK and Kotlin types, enums, primitives, arrays, interfaces. */
    internal fun isDto(type: Class<*>): Boolean {
        if (type.isPrimitive || type.isArray || type.isEnum || type.isInterface || type.isAnnotation) return false
        if (Modifier.isAbstract(type.modifiers) && !type.isRecord) return false
        val name = type.name
        return !(name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.") || name.startsWith("kotlin."))
    }
}

/** Shared parts of the built-in mappers: fields, reading them, and calling what the class offers. */
private abstract class ReflectiveMapper : DtoMapper {
    private class Shape(val fields: List<Field>, val readers: List<VarHandle>)

    private val shapes = ConcurrentHashMap<Class<*>, Shape>()

    /** Instance fields of the class and its superclasses, the superclass ones first; a subclass field hides one above it. */
    protected fun fields(type: Class<*>): List<Field> = shape(type).fields

    private fun shape(type: Class<*>): Shape = shapes.computeIfAbsent(type) {
        val byName = LinkedHashMap<String, Field>()
        generateSequence<Class<*>>(type) { it.superclass }.takeWhile { it != Any::class.java }.toList().asReversed().forEach { c ->
            c.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.forEach { byName[it.name] = it }
        }
        val fields = byName.values.toList()
        Shape(fields, fields.map { lookupIn(it.declaringClass).unreflectVarHandle(it) })
    }

    override fun properties(type: Class<*>): List<DtoProperty> = fields(type).map { DtoProperty(it.name, it.genericType) }

    override fun read(source: Any): Map<String, Any?> {
        val shape = shape(source.javaClass)
        val values = LinkedHashMap<String, Any?>()
        for (i in shape.fields.indices) values[shape.fields[i].name] = shape.readers[i].get(source)
        return values
    }

    protected fun lookupIn(type: Class<*>): MethodHandles.Lookup = try {
        MethodHandles.privateLookupIn(type, MethodHandles.lookup())
    } catch (e: IllegalAccessException) {
        throw IllegalStateException("The fields of ${type.name} cannot be reached: its module does not open ${type.packageName}", e)
    }

    protected fun <R> invoking(what: String, call: () -> R): R = try {
        call()
    } catch (e: InvocationTargetException) {
        throw IllegalStateException("$what failed: ${e.targetException}", e.targetException)
    }

    /** A value for a parameter: a missing primitive gets its zero, so a partly filled map still builds. */
    protected fun argument(value: Any?, type: Class<*>): Any? = value ?: if (type.isPrimitive) zero(type) else null

    private fun zero(type: Class<*>): Any = when (type) {
        Boolean::class.javaPrimitiveType -> false
        Char::class.javaPrimitiveType -> '\u0000'
        Byte::class.javaPrimitiveType -> 0.toByte()
        Short::class.javaPrimitiveType -> 0.toShort()
        Int::class.javaPrimitiveType -> 0
        Long::class.javaPrimitiveType -> 0L
        Float::class.javaPrimitiveType -> 0f
        else -> 0.0
    }
}

private class RecordMapper : ReflectiveMapper() {
    private val constructors = ConcurrentHashMap<Class<*>, Constructor<*>>()

    override fun supports(type: Class<*>): Boolean = type.isRecord

    override fun properties(type: Class<*>): List<DtoProperty> =
        type.recordComponents.map { DtoProperty(it.name, it.genericType) }

    override fun read(source: Any): Map<String, Any?> {
        val values = LinkedHashMap<String, Any?>()
        for (c in source.javaClass.recordComponents) {
            val accessor = c.accessor.also { it.trySetAccessible() }
            values[c.name] = invoking("${source.javaClass.simpleName}.${c.name}()") { accessor.invoke(source) }
        }
        return values
    }

    override fun <T : Any> create(type: Class<T>, values: Map<String, Any?>): T {
        val components = type.recordComponents
        val constructor = constructors.computeIfAbsent(type) {
            type.getDeclaredConstructor(*components.map { it.type }.toTypedArray()).also { it.trySetAccessible() }
        }
        val args = Array(components.size) { argument(values[components[it].name], components[it].type) }
        return type.cast(invoking("new ${type.simpleName}(...)") { constructor.newInstance(*args) })
    }
}

private class BuilderMapper : ReflectiveMapper() {
    private class Plan(val builder: Method, val build: Method, val setters: Map<String, Method>)

    private val plans = ConcurrentHashMap<Class<*>, Plan?>()

    private fun plan(type: Class<*>): Plan? = plans.computeIfAbsent(type) { findPlan(type) ?: NONE }.takeIf { it !== NONE }

    private fun findPlan(type: Class<*>): Plan? {
        val builder = type.declaredMethods.firstOrNull {
            Modifier.isStatic(it.modifiers) && it.name == "builder" && it.parameterCount == 0
        } ?: return null
        val builderType = builder.returnType
        val build = builderType.methods.firstOrNull { it.name == "build" && it.parameterCount == 0 && type.isAssignableFrom(it.returnType) }
            ?: return null
        val setters = LinkedHashMap<String, Method>()
        for (field in fields(type)) {
            val setter = builderType.methods.firstOrNull {
                it.parameterCount == 1 && it.name == field.name && accepts(it.parameterTypes[0], field.type)
            } ?: return null // a field the builder cannot set would be lost in the copy
            setters[field.name] = setter.also { it.trySetAccessible() }
        }
        builder.trySetAccessible()
        build.trySetAccessible()
        return Plan(builder, build, setters)
    }

    override fun supports(type: Class<*>): Boolean = plan(type) != null

    override fun <T : Any> create(type: Class<T>, values: Map<String, Any?>): T {
        val plan = checkNotNull(plan(type)) { "${type.name} has no usable builder" }
        val builder = invoking("${type.simpleName}.builder()") { plan.builder.invoke(null) }
        for ((name, setter) in plan.setters) {
            val value = values[name]
            if (value == null && setter.parameterTypes[0].isPrimitive) continue
            invoking("${type.simpleName}.builder().$name(..)") { setter.invoke(builder, value) }
        }
        return type.cast(invoking("${type.simpleName}.builder()...build()") { plan.build.invoke(builder) })
    }

    companion object {
        private val NONE = Plan(Any::class.java.getMethod("toString"), Any::class.java.getMethod("toString"), emptyMap())
    }
}

private class SetterMapper : ReflectiveMapper() {
    private class Plan(val constructor: Constructor<*>, val setters: Map<String, (Any, Any?) -> Unit>)

    private val plans = ConcurrentHashMap<Class<*>, Plan?>()

    private fun plan(type: Class<*>): Plan? = plans.computeIfAbsent(type) { findPlan(type) ?: NONE }.takeIf { it !== NONE }

    private fun findPlan(type: Class<*>): Plan? {
        val constructor = type.declaredConstructors.firstOrNull { it.parameterCount == 0 } ?: return null
        val fields = fields(type)
        if (fields.isEmpty() || fields.any { Modifier.isFinal(it.modifiers) }) return null
        constructor.trySetAccessible()
        val setters = LinkedHashMap<String, (Any, Any?) -> Unit>()
        for (field in fields) {
            val capitalized = field.name.replaceFirstChar { it.uppercaseChar() }
            val method = listOf("set$capitalized", field.name, "with$capitalized").firstNotNullOfOrNull { name ->
                type.methods.firstOrNull { it.name == name && it.parameterCount == 1 && accepts(it.parameterTypes[0], field.type) }
            }
            setters[field.name] = if (method != null) {
                val setter: (Any, Any?) -> Unit = { target, value ->
                    invoking("${type.simpleName}.${method.name}(..)") { method.invoke(target, value) }
                }
                setter
            } else {
                // a field without a setter: written directly, it is not final
                val handle = lookupIn(field.declaringClass).unreflectVarHandle(field)
                val setter: (Any, Any?) -> Unit = { target, value -> handle.set(target, value) }
                setter
            }
        }
        return Plan(constructor, setters)
    }

    override fun supports(type: Class<*>): Boolean = plan(type) != null

    override fun <T : Any> create(type: Class<T>, values: Map<String, Any?>): T {
        val plan = checkNotNull(plan(type)) { "${type.name} has no no-argument constructor with setters" }
        val target = invoking("new ${type.simpleName}()") { plan.constructor.newInstance() }
        val fields = fields(type).associateBy { it.name }
        for ((name, setter) in plan.setters) {
            val value = values[name]
            if (value == null && fields.getValue(name).type.isPrimitive) continue
            setter(target, value)
        }
        return type.cast(target)
    }

    companion object {
        private val NONE = Plan(Any::class.java.getDeclaredConstructor(), emptyMap())
    }
}

private class ConstructorMapper : ReflectiveMapper() {
    private val constructors = ConcurrentHashMap<Class<*>, Constructor<*>?>()

    private fun constructor(type: Class<*>): Constructor<*>? = constructors.computeIfAbsent(type) { t ->
        val fields = fields(t).associateBy { it.name }
        t.declaredConstructors.firstOrNull { c ->
            c.parameterCount == fields.size && fields.isNotEmpty() &&
                c.parameters.all { p -> p.isNamePresent && fields[p.name]?.type == p.type }
        }?.also { it.trySetAccessible() } ?: NONE
    }.takeIf { it !== NONE }

    override fun supports(type: Class<*>): Boolean = constructor(type) != null

    override fun <T : Any> create(type: Class<T>, values: Map<String, Any?>): T {
        val c = checkNotNull(constructor(type)) { "${type.name} has no constructor that takes every field by name" }
        val args = c.parameters.map { argument(values[it.name], it.type) }.toTypedArray()
        return type.cast(invoking("new ${type.simpleName}(...)") { c.newInstance(*args) })
    }

    companion object {
        private val NONE: Constructor<*> = Any::class.java.getDeclaredConstructor()
    }
}

/** Whether a method parameter of type [parameter] takes a value of a field of type [field]: same type, or a wider one. */
private fun accepts(parameter: Class<*>, field: Class<*>): Boolean = parameter == field || parameter.isAssignableFrom(field)
