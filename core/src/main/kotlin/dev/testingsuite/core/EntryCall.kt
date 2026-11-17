package dev.testingsuite.core

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Function

/**
 * Anything that can be fired as an entry call: the prepared call of a driver (`orders.get(id)`, a REST call) or an
 * [EntryCall] itself. This is what `Expectation.then(...)` takes, so a reaction can fire whatever a driver prepared,
 * together with the checks of its answer.
 */
public interface EntryCallable {
    public fun toEntryCall(): EntryCall<*>
}

/**
 * Description of a call into the application (an entry point). Protocol drivers create it;
 * nothing happens until a [Scenario] fires it.
 *
 * What the application answers is checked with [expect], and a check belongs to the call, so it applies
 * wherever the call is fired from.
 *
 * @param request the request object, kept so validators can compare outputs with it
 * @param starter starts the call asynchronously. It receives the scenario's [TestId] and must
 *   put it into the outgoing message (headers) using the configured trace carrier.
 */
public class EntryCall<R>(
    public val name: String,
    public val request: Any?,
    private val starter: Function<TestId, CompletableFuture<R>>,
) : EntryCallable {
    private val checks = CopyOnWriteArrayList<EntryCheck<R>>()

    /**
     * Declares what the answer must look like. Every failing check is a problem of the scenario, so one wrong
     * answer does not hide another. Checks do not run if the call itself failed: that failure is reported instead.
     */
    public fun expect(check: EntryCheck<R>): EntryCall<R> {
        checks.add(check)
        return this
    }

    internal fun checks(): List<EntryCheck<R>> = checks.toList()

    internal fun start(id: TestId): CompletableFuture<R> = starter.apply(id)

    override fun toEntryCall(): EntryCall<R> = this

    override fun toString(): String = "EntryCall($name)"
}

/** A fired [EntryCall]. */
public class EntryHandle<R> internal constructor(
    public val name: String,
    public val future: CompletableFuture<R>,
    /** True for calls fired by reactions: nobody awaits them, so their failures are reported by the scenario. */
    internal val detached: Boolean,
) {
    /** Set by the scenario, in the test thread, when the completion of the call has been handled and its checks have run. */
    internal var processed: Boolean = false
}

/** The entry call itself failed (as opposed to the application answering with an error). */
public class EntryCallException(public val callName: String, cause: Throwable) :
    RuntimeException("Entry call '$callName' failed: ${cause.message}", cause)
