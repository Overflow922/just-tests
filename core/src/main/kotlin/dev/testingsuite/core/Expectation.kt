package dev.testingsuite.core

import java.util.concurrent.CopyOnWriteArrayList

/**
 * What a scenario expects to receive at one exit point. Created by [Scenario.expect], which also
 * registers it, so configuration chains like `expect(...).times(2).then(...)` need no extra step.
 *
 * By default an expectation means "exactly once". All counters and the reply are guarded by the
 * scenario lock because application threads match calls concurrently with the test thread.
 */
public class Expectation<T> internal constructor(
    public val exitPoint: String,
    private val type: Class<T>,
    private val matcher: Matcher<T>,
    private val scenario: Scenario,
) {
    private var expected: Int = 1
    private var matchedCount: Int = 0
    private var responder: Responder<T>? = null
    private val reactions = CopyOnWriteArrayList<Reaction<T>>()
    private val validators = CopyOnWriteArrayList<Validator<T>>()

    /** Exactly [n] matching calls are expected. */
    public fun times(n: Int): Expectation<T> {
        require(n >= 0) { "times must not be negative" }
        synchronized(scenario.lock) { expected = n }
        return this
    }

    /** No matching call is expected. Checked during the settle window after all other expectations are met. */
    public fun never(): Expectation<T> = times(0)

    /** Reply given to the application when the exit point is synchronous. */
    public fun returns(value: Any?): Expectation<T> = respond { value }

    public fun respond(responder: Responder<T>): Expectation<T> {
        synchronized(scenario.lock) { this.responder = responder }
        return this
    }

    /** Runs [reaction] in the test thread for every matching call. */
    public fun then(reaction: Reaction<T>): Expectation<T> {
        reactions.add(reaction)
        return this
    }

    /**
     * Fires [entry] in the scenario for every matching call: a prepared call of a driver, with the checks
     * declared on it. Nobody awaits it, so its failure and its rejected answer fail the scenario.
     */
    public fun then(entry: EntryCallable): Expectation<T> = then { _, sc -> sc.fireDetached(entry.toEntryCall()) }

    /** Fires the entry call built from the payload of each matching call: the answer depends on what the application sent. */
    public fun then(entry: java.util.function.Function<T, EntryCallable>): Expectation<T> =
        then { payload, sc -> sc.fireDetached(entry.apply(payload).toEntryCall()) }

    public fun validate(validator: Validator<T>): Expectation<T> {
        validators.add(validator)
        return this
    }

    public val expectedTimes: Int
        get() = synchronized(scenario.lock) { expected }

    public val matchedTimes: Int
        get() = synchronized(scenario.lock) { matchedCount }

    public fun describe(): String = "$exitPoint ${matcher.describe()} x$expectedTimes"

    // --- called under scenario.lock ---

    /**
     * The payload of [call] as this expectation's type: the payload itself, or its conversion if it
     * is a [ConvertiblePayload]. Null if the payload cannot be seen that way.
     */
    private fun payloadOf(call: ExitCall): T? {
        val payload = call.payload ?: return null
        if (type.isInstance(payload)) return type.cast(payload)
        return (payload as? ConvertiblePayload)?.convertOrNull(type)
    }

    /** Same exit point, a payload of the right type, and the matcher agrees. A throwing matcher counts as "no match". */
    internal fun matches(call: ExitCall, onMatcherError: (Throwable) -> Unit): Boolean {
        if (call.exitPoint != exitPoint) return false
        return try {
            val payload = payloadOf(call) ?: return false
            matcher.matches(payload)
        } catch (t: Throwable) {
            onMatcherError(t)
            false
        }
    }

    /**
     * What differs between [call] and what this expectation wants, for the report of a call nobody took. Null when the
     * call is for another exit point or the matcher cannot say. Runs in the test thread and never throws.
     */
    internal fun whyNotMatched(call: ExitCall): String? {
        if (call.exitPoint != exitPoint) return null
        return try {
            val payload = payloadOf(call) ?: return "the payload cannot be read as ${type.simpleName} (a different shape)"
            matcher.explain(payload)
        } catch (t: Throwable) {
            null
        }
    }

    internal fun hasCapacity(): Boolean = matchedCount < expected

    internal fun consume() {
        matchedCount++
    }

    internal fun isSatisfied(): Boolean = matchedCount >= expected

    // --- called without the lock ---

    internal fun reply(call: ExitCall): Any? {
        val r = synchronized(scenario.lock) { responder } ?: return null
        return r.respond(checkNotNull(payloadOf(call)) { "payload of $call matched ${describe()} but no longer converts" })
    }

    /** Test thread only: run validators, then reactions. Every failure is reported, none is thrown. */
    internal fun deliver(call: ExitCall, onProblem: (ProblemKind, Throwable) -> Unit) {
        val payload = checkNotNull(payloadOf(call)) { "payload of $call matched ${describe()} but no longer converts" }
        for (v in validators) {
            try {
                v.validate(payload, scenario)
            } catch (t: Throwable) {
                onProblem(ProblemKind.VALIDATION_FAILED, t)
            }
        }
        for (r in reactions) {
            try {
                r.react(payload, scenario)
            } catch (t: Throwable) {
                onProblem(ProblemKind.REACTION_FAILED, t)
            }
        }
    }
}
