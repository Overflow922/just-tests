package dev.testingsuite.junit5

import dev.testingsuite.core.OrphanCallsFailure
import dev.testingsuite.core.Participants
import dev.testingsuite.core.Scenario
import dev.testingsuite.core.ScenarioConfig
import dev.testingsuite.core.ScenarioFailure
import dev.testingsuite.core.ScenarioRegistry
import dev.testingsuite.core.TestId
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.AfterTestExecutionCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.ExtensionContext.Namespace
import org.junit.jupiter.api.extension.ParameterContext
import org.junit.jupiter.api.extension.ParameterResolver
import org.opentest4j.TestAbortedException
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One [Scenario] per test.
 *
 * - Before the test: creates the scenario, applies the implicit expectations ([Participants] customizers)
 *   and injects the scenario and the drivers/stubs into the test's null fields. The same objects are
 *   available as parameters of test and lifecycle methods.
 * - After the test body: waits for the expectations ([Scenario.awaitExpectations]) in the test thread,
 *   so unmet expectations and unexpected calls fail the test.
 * - After the test: closes the scenario. Calls that arrive later are orphans.
 * - After the whole run: fails if any exit call could not be attributed to a scenario.
 *
 * Use `@ExtendWith(TestingSuiteExtension.class)` (or [TestingSuite]) for the configuration of the adapter
 * (config.yaml), or `@RegisterExtension` with the constructor to pass one.
 */
public class TestingSuiteExtension @JvmOverloads constructor(
    /** Null: the one of [Participants.scenarioConfig], which an adapter sets when the application starts. */
    private val config: ScenarioConfig? = null,
    private val registry: ScenarioRegistry = ScenarioRegistry.global(),
    private val participants: Participants = Participants.global(),
) : BeforeEachCallback, AfterTestExecutionCallback, AfterEachCallback, ParameterResolver {

    private val namespace: Namespace = Namespace.create(TestingSuiteExtension::class.java, this)

    /** The scenario of one running test and the objects created for it. */
    private class Run(val scenario: Scenario) {
        private val created = ConcurrentHashMap<Class<*>, Any>()

        fun participant(type: Class<*>, create: () -> Any): Any = created.computeIfAbsent(type) { create() }
    }

    /**
     * Lives in the root store, so it is closed once, after the last test of the run.
     *
     * It is both kinds of closeable on purpose. JUnit 5.14 and later close an `AutoCloseable` in a store, and
     * deprecate [ExtensionContext.Store.CloseableResource]; JUnit before 5.14, which is what Spring Boot 3.5
     * brings, closes only the latter, and silently ignores the former. Ignored here would mean a guard that
     * never fires. The flag makes a second close, by an engine that knows both, harmless.
     */
    @Suppress("DEPRECATION")
    private class OrphanGuard(private val registry: ScenarioRegistry) : ExtensionContext.Store.CloseableResource, AutoCloseable {
        private val closed = AtomicBoolean()

        override fun close() {
            if (closed.compareAndSet(false, true)) registry.assertNoOrphans()
        }
    }

    override fun beforeEach(context: ExtensionContext) {
        context.root.getStore(GUARD_NAMESPACE).getOrComputeIfAbsent(registry, { OrphanGuard(it) }, OrphanGuard::class.java)

        val run = Run(Scenario(config ?: participants.scenarioConfig(), TestId.random(), registry))
        // stored first: afterEach closes the scenario even if the steps below fail
        context.getStore(namespace).put(RUN_KEY, run)
        participants.customize(run.scenario)
        context.requiredTestInstances.allInstances.forEach { inject(it, run) }
    }

    override fun afterTestExecution(context: ExtensionContext) {
        val run = run(context) ?: return
        val failure = context.executionException.orElse(null)
        when {
            failure == null -> try {
                run.scenario.awaitExpectations()
            } catch (e: ScenarioFailure) {
                withOrphans(e)
                throw e
            }
            failure is TestAbortedException -> Unit
            else -> {
                // The test failed on its own. Do not wait for calls that will not come, but keep
                // what the scenario already knows: an unexpected call often is the reason for the failure.
                val problems = run.scenario.knownProblems()
                if (problems.isNotEmpty()) failure.addSuppressed(ScenarioFailure(run.scenario.id, problems))
                withOrphans(failure)
            }
        }
    }

    /**
     * A call that arrived without a test id cannot be told to belong to this test, but it is the most likely
     * reason for a call that never arrived or an answer that never came: the application did not pass the trace
     * context on. The failure carries these calls so that the reason is next to the symptom, not only at the end of the run.
     */
    private fun withOrphans(failure: Throwable) {
        val orphans = registry.orphans()
        if (orphans.isNotEmpty()) failure.addSuppressed(OrphanCallsFailure(orphans))
    }

    override fun afterEach(context: ExtensionContext) {
        run(context)?.scenario?.close()
    }

    override fun supportsParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Boolean {
        if (run(extensionContext) == null) return false
        return injectable(parameterContext.parameter.type)
    }

    override fun resolveParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Any =
        resolve(checkNotNull(run(extensionContext)), parameterContext.parameter.type)

    private fun run(context: ExtensionContext): Run? = context.getStore(namespace).get(RUN_KEY, Run::class.java)

    private fun injectable(type: Class<*>): Boolean = type == Scenario::class.java || participants.supports(type)

    private fun resolve(run: Run, type: Class<*>): Any =
        if (type == Scenario::class.java) run.scenario
        else run.participant(type) { participants.create(type, run.scenario) }

    private fun inject(testInstance: Any, run: Run) {
        generateSequence<Class<*>>(testInstance.javaClass) { it.superclass }
            .takeWhile { it != Any::class.java }
            .flatMap { it.declaredFields.asSequence() }
            .filter { !Modifier.isStatic(it.modifiers) && !Modifier.isFinal(it.modifiers) && !it.type.isPrimitive }
            .filter { injectable(it.type) }
            .forEach { field ->
                field.trySetAccessible()
                if (field.get(testInstance) == null) field.set(testInstance, resolve(run, field.type))
            }
    }

    private companion object {
        const val RUN_KEY = "run"
        val GUARD_NAMESPACE: Namespace = Namespace.create(TestingSuiteExtension::class.java)
    }
}
