package dev.testingsuite.rest

import dev.testingsuite.core.Matcher
import dev.testingsuite.core.Matchers
import java.util.function.Consumer

/** A check of the application's answer, run in the test thread after the call has completed. Throw to fail. */
public fun interface ResponseCheck<R> {
    public fun check(response: RestResponse<R>)

    /** Both checks must pass. */
    public fun and(other: ResponseCheck<R>): ResponseCheck<R> = ResponseCheck { response ->
        this@ResponseCheck.check(response)
        other.check(response)
    }
}

/** Ready-made [ResponseCheck]s. Use as `driver.create(order).expect(Responses.created())`. */
public object Responses {
    /** The message carries the body, because the reason for a wrong status is usually in it. */
    @JvmStatic
    public fun <R> status(expected: Int): ResponseCheck<R> = ResponseCheck { response ->
        if (response.status != expected) {
            throw AssertionError("Expected HTTP status $expected but got ${response.status}. Response body: ${abbreviate(response.rawBody)}")
        }
    }

    @JvmStatic
    public fun <R> ok(): ResponseCheck<R> = status(200)

    @JvmStatic
    public fun <R> created(): ResponseCheck<R> = status(201)

    @JvmStatic
    public fun <R> accepted(): ResponseCheck<R> = status(202)

    @JvmStatic
    public fun <R> noContent(): ResponseCheck<R> = status(204)

    @JvmStatic
    public fun <R> badRequest(): ResponseCheck<R> = status(400)

    @JvmStatic
    public fun <R> unauthorized(): ResponseCheck<R> = status(401)

    @JvmStatic
    public fun <R> forbidden(): ResponseCheck<R> = status(403)

    @JvmStatic
    public fun <R> notFound(): ResponseCheck<R> = status(404)

    @JvmStatic
    public fun <R> conflict(): ResponseCheck<R> = status(409)

    @JvmStatic
    public fun <R> unprocessableEntity(): ResponseCheck<R> = status(422)

    @JvmStatic
    public fun <R> internalServerError(): ResponseCheck<R> = status(500)

    /** Runs [validator] on the converted body. A response without a body fails. */
    @JvmStatic
    public fun <R> body(validator: Consumer<R>): ResponseCheck<R> = ResponseCheck { response ->
        val body = response.body() ?: throw AssertionError("Expected a response body but it is empty (status ${response.status})")
        validator.accept(body)
    }

    /**
     * The body is like [expected]: only the fields that [expected] sets are compared (see `Matchers.like`), so one
     * line checks dozens of fields. The failure lists every field that differs, with its path.
     */
    @JvmStatic
    public fun <R : Any> bodyLike(expected: R): ResponseCheck<R> = bodyLike(Matchers.like(expected))

    /** [bodyLike] with a matcher built by hand, for example `Matchers.like(expected, mapper)`. */
    @JvmStatic
    public fun <R : Any> bodyLike(matcher: Matcher<R>): ResponseCheck<R> = ResponseCheck { response ->
        val body = response.body() ?: throw AssertionError("Expected a response body ${matcher.describe()} but it is empty (status ${response.status})")
        if (!matcher.matches(body)) {
            val why = matcher.explain(body) ?: "it does not match"
            throw AssertionError("The response body is not ${matcher.describe()}:\n$why\nResponse body: ${abbreviate(response.rawBody)}")
        }
    }
}
