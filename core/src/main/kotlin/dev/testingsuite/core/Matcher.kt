package dev.testingsuite.core

import com.fasterxml.jackson.databind.ObjectMapper
import java.util.function.Predicate

/** Decides whether a payload received at an exit point belongs to an expectation. */
public fun interface Matcher<T> {
    public fun matches(actual: T): Boolean

    /** Human-readable description used in failure messages. */
    public fun describe(): String = "custom matcher"

    /**
     * Why [actual] does not match, one difference per line, or null if the matcher has nothing to add to [describe].
     * Used in the report of an exit call that no expectation took, so the reader sees the fields that differ
     * instead of comparing two long payloads by eye.
     */
    public fun explain(actual: T): String? = null
}

public object Matchers {
    @JvmStatic
    public fun <T> any(): Matcher<T> = object : Matcher<T> {
        override fun matches(actual: T): Boolean = true
        override fun describe(): String = "any"
    }

    /**
     * Compares with [expected] field by field, **only the fields that [expected] sets**: a field that is null
     * in [expected] is not compared, whatever the actual value is. This is the way to check dozens of fields in one
     * line without listing them: build the expected object with the application's own builder or constructor, set
     * what the test cares about, leave the rest out.
     *
     * ```java
     * ordersEvents.receive(OrderPlaced.class, Matchers.like(OrderPlaced.builder()
     *         .customerId(customer).delivery(request.delivery()).items(request.items()).build()));
     * ```
     *
     * Nested objects are compared the same way. Lists must have the same size, and their elements are compared
     * in order, each one the same way. A mismatch is reported with the path of every differing field.
     * Limits: a null in [expected] cannot be asserted (check it with a validator), and a primitive field
     * (`int`, `long`) is always set, to zero if nobody set it, so use the wrapper type or leave the field to a validator.
     * The comparison goes through the JSON tree of both objects, so what Jackson does not write is not compared.
     */
    @JvmStatic
    public fun <T : Any> like(expected: T): Matcher<T> = LikeMatcher(expected, LikeMatcher.defaultMapper)

    /** [like] with the application's own `ObjectMapper` (modules, date format, naming). */
    @JvmStatic
    public fun <T : Any> like(expected: T, mapper: ObjectMapper): Matcher<T> = LikeMatcher(expected, mapper)

    /** Exact comparison with [Any.equals]. For partial comparison use [like]. */
    @JvmStatic
    public fun <T> equalTo(expected: T): Matcher<T> = object : Matcher<T> {
        override fun matches(actual: T): Boolean = actual == expected
        override fun describe(): String = "equal to $expected"
    }

    @JvmStatic
    public fun <T> of(description: String, predicate: Predicate<T>): Matcher<T> = object : Matcher<T> {
        override fun matches(actual: T): Boolean = predicate.test(actual)
        override fun describe(): String = description
    }
}
