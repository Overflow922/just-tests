package dev.testingsuite.core

public enum class ProblemKind {
    /** An exit call that matches no expectation of its scenario. */
    UNEXPECTED_CALL,

    /** A call that matches an expectation which has already received all the calls it allows (also violates never()). */
    EXCEEDED_EXPECTATION,

    /** An expectation did not receive the calls it needs before the timeout. */
    MISSING_CALLS,
    VALIDATION_FAILED,
    REACTION_FAILED,
    RESPONDER_FAILED,
    MATCHER_FAILED,
    ENTRY_FAILED,

    /** The application answered an entry call, and a check declared with `expect(...)` on the call rejected the answer. */
    RESPONSE_REJECTED,
    TIMEOUT,
}

public class Problem @JvmOverloads constructor(
    public val kind: ProblemKind,
    public val message: String,
    public val cause: Throwable? = null,
    public val callSite: List<StackTraceElement> = emptyList(),
) {
    public fun describe(): String = buildString {
        append('[').append(kind).append("] ").append(message)
        if (cause != null) append("\n      cause: ").append(cause)
        val frames = callSite.filterNot { it.className.startsWith(FRAMEWORK_PACKAGE) }.take(MAX_FRAMES)
        if (frames.isNotEmpty()) {
            append("\n      application call site:")
            frames.forEach { append("\n        at ").append(it) }
        }
    }

    override fun toString(): String = describe()

    private companion object {
        const val FRAMEWORK_PACKAGE = "dev.testingsuite.core."
        const val MAX_FRAMES = 8
    }
}

/** A scenario did not meet its expectations. Carries every problem found so far. */
public class ScenarioFailure(
    public val scenarioId: TestId,
    public val problems: List<Problem>,
) : AssertionError(
    buildString {
        append("Scenario ").append(scenarioId).append(" failed with ").append(problems.size).append(" problem(s):")
        problems.forEachIndexed { i, p -> append("\n  ").append(i + 1).append(". ").append(p.describe()) }
    },
    problems.firstNotNullOfOrNull { it.cause },
)
