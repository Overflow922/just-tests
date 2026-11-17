package dev.testingsuite.core

import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

public class ScenarioConfig private constructor(
    /** How long the scenario waits for its expectations and entry calls. */
    public val timeout: Duration,
    /** Quiet period observed after all expectations are met, to catch extra and forbidden calls. */
    public val settle: Duration,
) {
    public fun withTimeout(timeout: Duration): ScenarioConfig = ScenarioConfig(timeout, settle)
    public fun withSettle(settle: Duration): ScenarioConfig = ScenarioConfig(timeout, settle)

    public companion object {
        @JvmStatic
        public fun defaults(): ScenarioConfig = ScenarioConfig(Duration.ofSeconds(30), Duration.ofMillis(500))
    }
}

/**
 * One test scenario: its expectations, entry calls and an event loop that runs in the **test thread**.
 *
 * Application threads only match a call against the expectations and put an event into a queue
 * (see [onExitCall]). Everything else (validators, reactions, verdicts) happens in the test thread
 * while it is blocked in [await] or [awaitExpectations]. No threads are created by the framework.
 *
 * Methods other than [onExitCall] must be called from one thread, the test thread.
 */
public class Scenario @JvmOverloads constructor(
    public val config: ScenarioConfig = ScenarioConfig.defaults(),
    override val id: TestId = TestId.random(),
    private val registry: ScenarioRegistry = ScenarioRegistry.global(),
) : ScenarioView, AutoCloseable {

    private sealed interface Event

    /** Everything the application thread learned about one call travels in one event, so it is seen atomically. */
    private class ExitEvent(
        val call: ExitCall,
        val matched: Expectation<*>?,
        val exceeded: Expectation<*>?,
        val matcherErrors: List<Problem>,
    ) : Event
    private class EntryDone(
        val handle: EntryHandle<*>,
        val response: Any?,
        val error: Throwable?,
        val checks: List<EntryCheck<*>>,
    ) : Event
    private class ProblemEvent(val problem: Problem) : Event

    internal val lock: Any = Any()

    // guarded by lock
    private val expectations = ArrayList<Expectation<*>>()

    private val queue = LinkedBlockingQueue<Event>()
    private val requests = CopyOnWriteArrayList<Any>()

    /** Calls the scenario has to see finished before its verdict: fired by reactions, or with checks on their answer. */
    private val pendingTracked = AtomicInteger()

    // test thread only
    private val problems = ArrayList<Problem>()

    @Volatile
    private var closed = false

    init {
        registry.register(this)
    }

    // ---------------------------------------------------------------- expectations

    public fun <T : Any> expect(exitPoint: String, type: Class<T>, matcher: Matcher<T>): Expectation<T> {
        val expectation = Expectation(exitPoint, type, matcher, this)
        synchronized(lock) { expectations.add(expectation) }
        return expectation
    }

    // ---------------------------------------------------------------- entry calls

    /** Starts [call] asynchronously. Its completion is just another event of the loop. */
    public fun <R> fire(call: EntryCall<R>): EntryHandle<R> = start(call, detached = false)

    internal fun fireDetached(call: EntryCall<*>) {
        start(call, detached = true)
    }

    /**
     * Waits for [handle] while processing exit events, so reactions can run while the call is in flight.
     * Returns once the answer has arrived and its checks (see [EntryCall.expect]) have run: a rejected answer
     * throws [ScenarioFailure] here, together with whatever else is already known to be wrong.
     */
    public fun <R> await(handle: EntryHandle<R>): R {
        pumpUntil(deadline(), { "entry call '${handle.name}' did not complete" }) { handle.processed }
        try {
            return handle.future.join()
        } catch (e: CompletionException) {
            throw EntryCallException(handle.name, e.cause ?: e)
        } catch (e: CancellationException) {
            throw EntryCallException(handle.name, e)
        }
    }

    public fun <R> execute(call: EntryCall<R>): R = await(fire(call))

    /**
     * Blocks until every expectation is met and detached entry calls are done, then keeps listening
     * for [ScenarioConfig.settle] to catch extra calls. Throws [ScenarioFailure] if anything went wrong.
     */
    public fun awaitExpectations() {
        val deadline = deadline()
        val settleNanos = config.settle.toNanos()
        while (true) {
            pumpUntil(deadline, ::describePending) { allSettled() }
            val wait = minOf(settleNanos, deadline - System.nanoTime())
            val event = if (wait > 0) queue.poll(wait, TimeUnit.NANOSECONDS) else null
            if (event == null) break
            handle(event)
        }
        failIfProblems()
    }

    /**
     * Problems found so far, without running validators or reactions and without waiting.
     * For diagnostics when the test failed on its own: the cause is often a call the scenario did not expect.
     */
    public fun knownProblems(): List<Problem> {
        drainKnownProblems()
        return problems.toList()
    }

    override fun close() {
        if (!closed) {
            closed = true
            registry.unregister(this)
        }
    }

    // ---------------------------------------------------------------- application side

    /**
     * Called from application threads (through [ScenarioRegistry.dispatch]). Picks the expectation
     * for [call], posts an event for the test thread and returns the reply for the application.
     * Counting and enqueueing happen under one lock, so a satisfied expectation always has its
     * event in the queue.
     */
    internal fun onExitCall(call: ExitCall): Any? {
        var matched: Expectation<*>? = null
        var exceeded: Expectation<*>? = null
        val matcherErrors = ArrayList<Problem>()
        synchronized(lock) {
            for (e in expectations) {
                val isMatch = e.matches(call) {
                    matcherErrors += Problem(ProblemKind.MATCHER_FAILED, "matcher of ${e.describe()} threw", it)
                }
                if (!isMatch) continue
                if (e.hasCapacity()) {
                    matched = e
                    break
                }
                if (exceeded == null) exceeded = e
            }
            matched?.consume()
            if (matched == null) call.callSite = Throwable().stackTrace.toList()
            queue.add(ExitEvent(call, matched, if (matched == null) exceeded else null, matcherErrors))
        }
        val m = matched ?: return null
        return try {
            m.reply(call)
        } catch (t: Throwable) {
            queue.add(ProblemEvent(Problem(ProblemKind.RESPONDER_FAILED, "responder of ${m.describe()} threw", t)))
            null
        }
    }

    // ---------------------------------------------------------------- ScenarioView

    override fun <R> inputs(type: Class<R>): List<R> = requests.filter { type.isInstance(it) }.map { type.cast(it) }

    override fun <R> input(type: Class<R>): R {
        val found = inputs(type)
        check(found.size == 1) { "Expected exactly one request of type ${type.name} in scenario $id, found ${found.size}" }
        return found[0]
    }

    // ---------------------------------------------------------------- event loop (test thread)

    private fun <R> start(call: EntryCall<R>, detached: Boolean): EntryHandle<R> {
        call.request?.let { requests.add(it) }
        val checks = call.checks()
        // A call nobody awaits (fired by a reaction) or whose answer is checked is part of the verdict.
        val tracked = detached || checks.isNotEmpty()
        if (tracked) pendingTracked.incrementAndGet()
        val future = try {
            call.start(id)
        } catch (t: Throwable) {
            CompletableFuture.failedFuture(t)
        }
        val handle = EntryHandle(call.name, future, detached)
        future.whenComplete { response, error ->
            queue.add(EntryDone(handle, response, error, checks))
            // after the enqueue: a zero counter must imply the event is already queued
            if (tracked) pendingTracked.decrementAndGet()
        }
        return handle
    }

    private fun deadline(): Long = System.nanoTime() + config.timeout.toNanos()

    private fun allSettled(): Boolean =
        pendingTracked.get() == 0 && synchronized(lock) { expectations.all { it.isSatisfied() } }

    private fun pumpUntil(deadlineNanos: Long, pending: () -> String, done: () -> Boolean) {
        while (true) {
            failIfProblems()
            if (done() && queue.isEmpty()) return
            val remaining = deadlineNanos - System.nanoTime()
            val event = if (remaining > 0) queue.poll(remaining, TimeUnit.NANOSECONDS) else queue.poll()
            if (event != null) {
                handle(event)
            } else if (remaining <= 0 && !done()) {
                timedOut(pending())
            }
        }
    }

    private fun handle(event: Event) {
        when (event) {
            is ExitEvent -> handleExit(event)
            is EntryDone -> handleEntryDone(event)
            is ProblemEvent -> problems += event.problem
        }
    }

    private fun handleEntryDone(event: EntryDone) {
        recordEntryProblem(event)
        if (event.error == null) runChecks(event)
        event.handle.processed = true
    }

    /** Every check runs, and every rejection is a problem of its own, so one wrong answer does not hide another. */
    @Suppress("UNCHECKED_CAST")
    private fun runChecks(event: EntryDone) {
        for (check in event.checks) {
            try {
                (check as EntryCheck<Any?>).check(event.response)
            } catch (t: Throwable) {
                problems += Problem(ProblemKind.RESPONSE_REJECTED, "the answer to entry call '${event.handle.name}' was rejected", t)
            }
        }
    }

    private fun recordEntryProblem(event: EntryDone) {
        if (event.handle.detached && event.error != null) {
            problems += Problem(ProblemKind.ENTRY_FAILED, "entry call '${event.handle.name}' fired by a reaction failed", event.error)
        }
    }

    private fun handleExit(event: ExitEvent) {
        recordExitProblems(event)
        val matched = event.matched ?: return
        val call = event.call
        matched.deliver(call) { kind, t ->
            problems += Problem(kind, "${matched.describe()} for payload ${call.payload}", t)
        }
    }

    /** Problems that follow from the call itself: matcher errors, and a call nobody wanted. */
    private fun recordExitProblems(event: ExitEvent) {
        problems += event.matcherErrors
        if (event.matched != null) return
        val call = event.call
        val candidates = synchronized(lock) { expectations.filter { it.exitPoint == call.exitPoint } }
        val registered = candidates.map { "${it.describe()} (matched ${it.matchedTimes})" }
        var known = if (registered.isEmpty()) "no expectations are registered for this exit point"
        else "registered for this exit point: ${registered.joinToString("; ")}"
        // outside the lock: explaining runs matcher code. For payloads with dozens of fields the list of what
        // differs is the part of the report that is actually read.
        for (expectation in candidates) {
            val why = expectation.whyNotMatched(call) ?: continue
            known += "\n      not taken by ${expectation.describe()}:" + why.lines().joinToString("") { "\n        $it" }
        }
        problems += if (event.exceeded != null) {
            Problem(
                ProblemKind.EXCEEDED_EXPECTATION,
                "exit '${call.exitPoint}' received a call beyond what ${event.exceeded.describe()} allows: ${call.payload}",
                callSite = call.callSite,
            )
        } else {
            Problem(
                ProblemKind.UNEXPECTED_CALL,
                "exit '${call.exitPoint}' received an unexpected call: ${call.payload}; $known",
                callSite = call.callSite,
            )
        }
    }

    private fun describePending(): String {
        val unsatisfied = synchronized(lock) { expectations.filter { !it.isSatisfied() }.map { it.describe() } }
        val running = pendingTracked.get()
        return buildList {
            if (unsatisfied.isNotEmpty()) add("unsatisfied expectations: ${unsatisfied.joinToString("; ")}")
            if (running > 0) add("$running entry call(s) fired by reactions or with checks on their answer still running")
        }.joinToString("; ").ifEmpty { "nothing pending" }
    }

    private fun timedOut(what: String): Nothing {
        synchronized(lock) { expectations.filter { !it.isSatisfied() } }.forEach {
            problems += Problem(ProblemKind.MISSING_CALLS, "expected ${it.describe()} but matched ${it.matchedTimes} time(s)")
        }
        problems += Problem(ProblemKind.TIMEOUT, "timed out after ${config.timeout}: $what")
        throw failure()
    }

    private fun failIfProblems() {
        if (problems.isEmpty()) return
        drainKnownProblems()
        throw failure()
    }

    /** Reports what is already known, but does not run validators or reactions of a failing scenario. */
    private fun drainKnownProblems() {
        while (true) {
            when (val event = queue.poll() ?: break) {
                is ProblemEvent -> problems += event.problem
                is ExitEvent -> recordExitProblems(event)
                is EntryDone -> recordEntryProblem(event)
            }
        }
    }

    private fun failure(): ScenarioFailure = ScenarioFailure(id, problems.toList())
}
