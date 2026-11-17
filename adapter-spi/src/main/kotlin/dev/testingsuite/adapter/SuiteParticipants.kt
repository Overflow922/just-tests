package dev.testingsuite.adapter

import dev.testingsuite.core.ParticipantFactory
import dev.testingsuite.core.Scenario
import dev.testingsuite.kafka.KafkaDriver
import dev.testingsuite.kafka.KafkaStub
import dev.testingsuite.rest.RestDriver
import dev.testingsuite.rest.RestStub
import java.lang.reflect.Constructor
import java.lang.reflect.InvocationTargetException

/**
 * Creates the drivers and stubs a test asks for: a [SuiteParticipant] (what `generate` writes) or a subclass of
 * [RestDriver], [RestStub], [KafkaDriver] or [KafkaStub] (written by hand), with a constructor `(Scenario, SuiteContext)`.
 * One instance is created per scenario, so a driver and a stub of one test share the scenario.
 */
public class SuiteParticipants(private val context: SuiteContext) : ParticipantFactory {

    override fun supports(type: Class<*>): Boolean = isParticipant(type) && constructorOf(type) != null

    override fun create(type: Class<*>, scenario: Scenario): Any {
        val constructor = checkNotNull(constructorOf(type)) { "${type.name} has no constructor (Scenario, SuiteContext)" }
        try {
            return constructor.newInstance(scenario, context)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    private fun isParticipant(type: Class<*>): Boolean =
        BASES.any { it.isAssignableFrom(type) }

    private fun constructorOf(type: Class<*>): Constructor<*>? = try {
        type.getDeclaredConstructor(Scenario::class.java, SuiteContext::class.java).also { it.trySetAccessible() }
    } catch (e: NoSuchMethodException) {
        null
    }

    private companion object {
        val BASES = listOf(SuiteParticipant::class.java, RestDriver::class.java, RestStub::class.java, KafkaDriver::class.java, KafkaStub::class.java)
    }
}
