package dev.testingsuite.core

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.function.Predicate

public enum class OrphanKind {
    /** No test id on the call: the application did not propagate the trace context (or this is background traffic). */
    NO_CONTEXT,

    /** The test id belongs to a scenario that has already finished. */
    LATE,

    /** A test id that no scenario in this registry ever had. */
    UNKNOWN_ID,
}

/** An exit call that could not be attributed to a running scenario. */
public class OrphanCall(
    public val kind: OrphanKind,
    public val testId: TestId?,
    public val call: ExitCall,
) {
    public fun describe(): String =
        Problem(ProblemKind.UNEXPECTED_CALL, "$kind: exit '${call.exitPoint}' called by thread '${call.thread}'" +
            " (test id: ${testId ?: "none"}) with ${call.payload}", callSite = call.callSite).describe()
}

public class OrphanCallsFailure(public val orphans: List<OrphanCall>) : AssertionError(
    buildString {
        append(orphans.size).append(" exit call(s) could not be attributed to any scenario:")
        orphans.forEachIndexed { i, o -> append("\n  ").append(i + 1).append(". ").append(o.describe()) }
    },
)

/**
 * Routes exit calls to the scenario that owns them. One registry is shared by all scenarios of a
 * test run (see [global]); protocol adapters call [dispatch] at their seam.
 */
public class ScenarioRegistry {
    private val active = ConcurrentHashMap<TestId, Scenario>()

    private val closed: MutableMap<TestId, Boolean> = Collections.synchronizedMap(
        object : LinkedHashMap<TestId, Boolean>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TestId, Boolean>?): Boolean =
                size > MAX_REMEMBERED_CLOSED
        },
    )

    private val orphanCalls = ConcurrentLinkedQueue<OrphanCall>()

    @Volatile
    private var allowed: Predicate<ExitCall> = Predicate { false }

    internal fun register(scenario: Scenario) {
        check(active.putIfAbsent(scenario.id, scenario) == null) { "A scenario with id ${scenario.id} is already running" }
    }

    internal fun unregister(scenario: Scenario) {
        active.remove(scenario.id)
        closed[scenario.id] = true
    }

    /**
     * Delivers [call] to the scenario identified by [testId] and returns the reply for the application.
     * Thread-safe; called from application threads. Calls that belong to no running scenario are
     * recorded as orphans and answered with null.
     */
    public fun dispatch(testId: TestId?, call: ExitCall): Any? {
        val scenario = testId?.let { active[it] }
        if (scenario != null) return scenario.onExitCall(call)
        if (allowed.test(call)) return null
        call.callSite = Throwable().stackTrace.toList()
        val kind = when {
            testId == null -> OrphanKind.NO_CONTEXT
            closed.containsKey(testId) -> OrphanKind.LATE
            else -> OrphanKind.UNKNOWN_ID
        }
        orphanCalls.add(OrphanCall(kind, testId, call))
        return null
    }

    /** Declares calls without a scenario that are legal, such as cron jobs or heartbeats. */
    public fun allowOrphans(predicate: Predicate<ExitCall>) {
        allowed = predicate
    }

    public fun orphans(): List<OrphanCall> = orphanCalls.toList()

    public fun clearOrphans() {
        orphanCalls.clear()
    }

    /** For the end of a test run: fails if any exit call could not be attributed to a scenario. */
    public fun assertNoOrphans() {
        val found = orphans()
        if (found.isNotEmpty()) throw OrphanCallsFailure(found)
    }

    public companion object {
        private const val MAX_REMEMBERED_CLOSED = 10_000
        private val GLOBAL = ScenarioRegistry()

        @JvmStatic
        public fun global(): ScenarioRegistry = GLOBAL
    }
}
