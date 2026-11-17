package dev.testingsuite.spring

import dev.testingsuite.adapter.SuiteContext
import dev.testingsuite.adapter.SuiteParticipants
import dev.testingsuite.core.Participants
import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.ExtensionContext.Namespace
import org.junit.jupiter.api.extension.ParameterContext
import org.junit.jupiter.api.extension.ParameterResolver
import org.junit.platform.commons.support.AnnotationSupport

/**
 * Starts the application of a [SpringSuite] before the first test that needs it, once per test run, and
 * stops it at the end of the run. Drivers and stubs of the application become injectable into tests, and new
 * scenarios get the timeouts of config.yaml. The extension also resolves [SuiteContext] as a parameter of test methods.
 *
 * An application that fails to start (or does not match endpoints.yaml) is not started again for every test
 * class: they all fail with the first failure.
 *
 * Applied through [SpringSuite]; it does not have to be registered by hand.
 */
public class SpringSuiteExtension : BeforeAllCallback, ParameterResolver {

    override fun beforeAll(context: ExtensionContext) {
        running(context)
    }

    override fun supportsParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Boolean =
        parameterContext.parameter.type == SuiteContext::class.java && specOf(extensionContext) != null

    override fun resolveParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Any =
        checkNotNull(running(extensionContext)) { "No @SpringSuite on ${extensionContext.requiredTestClass}" }.context

    private fun specOf(context: ExtensionContext): SuiteSpec? =
        AnnotationSupport.findAnnotation(context.requiredTestClass, SpringSuite::class.java).map { SuiteSpec.of(it) }.orElse(null)

    /** The application for the test class's suite. Started by the first caller, shared by all. */
    private fun running(context: ExtensionContext): RunningSuite? {
        val spec = specOf(context) ?: return null
        val launch = context.root.getStore(NAMESPACE).getOrComputeIfAbsent(spec, { start(it) }, Launch::class.java)
        launch.failure?.let { throw IllegalStateException("The application of the suite did not start: ${it.message}", it) }
        return launch.suite
    }

    private fun start(spec: SuiteSpec): Launch = try {
        val suite = SpringSuiteLauncher.launch(spec)
        Participants.global().register(SuiteParticipants(suite.context)).configure(suite.files.scenarioConfig())
        Launch(suite, null)
    } catch (t: Throwable) {
        Launch(null, t)
    }

    /** A started application, or why it did not start. Closing it stops the application. */
    @Suppress("DEPRECATION")
    private class Launch(val suite: RunningSuite?, val failure: Throwable?) : ExtensionContext.Store.CloseableResource, AutoCloseable {
        override fun close() {
            suite?.close()
        }
    }

    private companion object {
        val NAMESPACE: Namespace = Namespace.create(SpringSuiteExtension::class.java)
    }
}
