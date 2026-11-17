package dev.testingsuite.core

/**
 * Runs in the test thread after a call matched an expectation. May fire further entry calls,
 * for example the answer a simulated service sends back to the application.
 */
public fun interface Reaction<T> {
    public fun react(payload: T, scenario: Scenario)
}

/** Checks a matched payload. Runs in the test thread. Throw (for example an AssertionError) to fail the scenario. */
public fun interface Validator<T> {
    public fun validate(payload: T, view: ScenarioView)
}

/**
 * Produces the reply the application gets from a synchronous exit point.
 * Runs in the application thread that made the call, so keep it cheap and side-effect free.
 */
public fun interface Responder<T> {
    public fun respond(payload: T): Any?
}

/**
 * Checks what an entry point answered, the way [Validator] checks what an exit point received. Declared on the call
 * with `expect(...)`, run in the test thread when the answer arrives, wherever the call was fired from (the test
 * or a reaction). Throw (for example an AssertionError) to fail the scenario; the call itself is not interrupted.
 */
public fun interface EntryCheck<R> {
    public fun check(response: R)
}

/** Read-only view of a scenario for validators. */
public interface ScenarioView {
    public val id: TestId

    /** All request objects sent by entry calls of this scenario that are instances of [type]. */
    public fun <R> inputs(type: Class<R>): List<R>

    /** The only request of [type] sent by this scenario; fails if there is none or more than one. */
    public fun <R> input(type: Class<R>): R
}
