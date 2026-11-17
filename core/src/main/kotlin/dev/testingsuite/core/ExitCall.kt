package dev.testingsuite.core

/**
 * One call that the application made to an exit point (a Kafka publish, an outgoing REST call, ...).
 * Protocol adapters create it at the lowest seam they control and hand it to
 * [ScenarioRegistry.dispatch] together with the test id extracted from the call's headers.
 */
public class ExitCall @JvmOverloads constructor(
    public val exitPoint: String,
    public val payload: Any?,
    public val headers: Map<String, String> = emptyMap(),
) {
    /** Name of the application thread that made the call. */
    public val thread: String = Thread.currentThread().name

    /** Stack of the application code that made the call. Captured only for calls that fail a scenario. */
    @Volatile
    public var callSite: List<StackTraceElement> = emptyList()
        internal set

    override fun toString(): String = "ExitCall(exitPoint=$exitPoint, payload=$payload)"
}
