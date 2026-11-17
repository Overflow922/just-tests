package dev.testingsuite.rest

import dev.testingsuite.core.Expectation
import dev.testingsuite.core.Matcher
import dev.testingsuite.core.Matchers
import dev.testingsuite.core.Scenario

/**
 * An exit point: one call of the application to another service. Generated stubs extend it.
 * By default the application gets an empty 200 answer; `respond` and `returns` change that.
 * A call that matches no expectation makes the application see a 501 and fails the scenario.
 */
public open class RestStub(
    protected val scenario: Scenario,
    private val exitPoint: String,
) {
    /** Expects one request whose body, seen as [type], satisfies [matcher]. */
    public fun <T : Any> receive(type: Class<T>, matcher: Matcher<T>): Expectation<T> =
        scenario.expect(exitPoint, type, matcher).respond { RestReply.ok() }

    /** Expects one request whose body can be seen as [type]. */
    public fun <T : Any> receive(type: Class<T>): Expectation<T> = receive(type, Matchers.any())

    /** For requests without a body, and for checks of path variables, query and headers. */
    public fun receiveRequest(matcher: Matcher<RestRequest>): Expectation<RestRequest> = receive(RestRequest::class.java, matcher)
}
