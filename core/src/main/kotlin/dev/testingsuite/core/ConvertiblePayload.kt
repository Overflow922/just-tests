package dev.testingsuite.core

import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/**
 * A payload that is not an object of the expected type yet, such as a JSON body or a Kafka record
 * value. When an expectation asks for [Class] `T` and the payload is not one, the payload is
 * asked to present itself as `T`.
 */
public interface ConvertiblePayload {
    /**
     * The payload as [type], or null if it does not have that shape. A payload that merely belongs
     * to another type (one topic often carries several event types) must give null, not throw.
     */
    public fun <T> convertOrNull(type: Class<T>): T?
}

/**
 * Remembers conversions: all expectations of a scenario that ask for the same type share one
 * conversion, which matters for large payloads.
 */
public abstract class CachedConversions : ConvertiblePayload {
    private val cache = ConcurrentHashMap<Class<*>, Optional<Any>>()

    final override fun <T> convertOrNull(type: Class<T>): T? {
        val converted: Optional<Any> = cache.computeIfAbsent(type) { Optional.ofNullable(convert(type)) }
        return type.cast(converted.orElse(null))
    }

    /** Does the conversion. Called at most once per type. */
    protected abstract fun <T> convert(type: Class<T>): T?
}
