package dev.testingsuite.core

import java.util.ServiceLoader
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Creates the objects a test works with for one scenario: generated drivers (entry points)
 * and stubs (exit points). Test runners inject what this factory creates into test fields and parameters.
 */
public interface ParticipantFactory {
    public fun supports(type: Class<*>): Boolean

    /** Called once per scenario and type, so a driver and a stub of one test share the scenario. */
    public fun create(type: Class<*>, scenario: Scenario): Any
}

/** Runs for every new scenario. The place for implicit expectations such as "no alert in any test". */
public fun interface ScenarioCustomizer {
    public fun customize(scenario: Scenario)
}

/**
 * What a test runner needs to prepare a scenario: factories for injectable objects and customizers.
 * [global] also picks up [ParticipantFactory] and [ScenarioCustomizer] implementations that are
 * listed in `META-INF/services`, so generated code can register itself.
 */
public class Participants private constructor(discover: Boolean) {
    private val factories = CopyOnWriteArrayList<ParticipantFactory>()
    private val customizers = CopyOnWriteArrayList<ScenarioCustomizer>()

    @Volatile
    private var config: ScenarioConfig = ScenarioConfig.defaults()

    init {
        if (discover) {
            factories += ServiceLoader.load(ParticipantFactory::class.java)
            customizers += ServiceLoader.load(ScenarioCustomizer::class.java)
        }
    }

    public constructor() : this(false)

    public fun register(factory: ParticipantFactory): Participants = apply { factories += factory }

    public fun register(customizer: ScenarioCustomizer): Participants = apply { customizers += customizer }

    /** The configuration of new scenarios, unless a test runner is given its own. An adapter sets it from config.yaml. */
    public fun scenarioConfig(): ScenarioConfig = config

    public fun configure(config: ScenarioConfig): Participants = apply { this.config = config }

    public fun supports(type: Class<*>): Boolean = factories.any { it.supports(type) }

    public fun create(type: Class<*>, scenario: Scenario): Any {
        val factory = factories.firstOrNull { it.supports(type) }
            ?: throw IllegalArgumentException("No ParticipantFactory supports ${type.name}")
        return factory.create(type, scenario)
    }

    public fun customize(scenario: Scenario) {
        customizers.forEach { it.customize(scenario) }
    }

    public companion object {
        private val GLOBAL = Participants(discover = true)

        @JvmStatic
        public fun global(): Participants = GLOBAL
    }
}
