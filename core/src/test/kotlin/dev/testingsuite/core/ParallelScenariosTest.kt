package dev.testingsuite.core

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit

class ParallelScenariosTest {
    private data class Event(val owner: Int, val seq: Int)

    /**
     * Many scenarios share one registry and one pool of "application" threads. Each scenario must see
     * exactly its own calls, whatever the interleaving, and no call may end up as an orphan.
     */
    @Test
    @Timeout(60)
    fun `parallel scenarios receive only their own calls`() {
        val scenarios = 300
        val callsPerScenario = 5
        val registry = ScenarioRegistry()
        val config = ScenarioConfig.defaults().withTimeout(Duration.ofSeconds(20)).withSettle(Duration.ofMillis(30))
        val application = Executors.newFixedThreadPool(8)
        val tests = Executors.newFixedThreadPool(64)

        try {
            val results = (0 until scenarios).map { owner ->
                tests.submit(Callable {
                    Scenario(config, TestId.random(), registry).use { sc ->
                        val sequences = CopyOnWriteArrayList<Int>()
                        sc.expect("orders", Event::class.java, Matchers.of("owner=$owner") { it.owner == owner })
                            .times(callsPerScenario)
                            .validate { event, _ ->
                                check(event.owner == owner) { "scenario $owner received a call of scenario ${event.owner}" }
                                sequences += event.seq
                            }
                        repeat(callsPerScenario) { seq ->
                            application.execute {
                                Thread.sleep(ThreadLocalRandom.current().nextLong(0, 5))
                                registry.dispatch(sc.id, ExitCall("orders", Event(owner, seq)))
                            }
                        }
                        sc.awaitExpectations()
                        sequences.sorted()
                    }
                })
            }

            results.forEach { assertThat(it.get()).containsExactly(0, 1, 2, 3, 4) }
            assertThat(registry.orphans()).isEmpty()
        } finally {
            tests.shutdownNow()
            application.shutdownNow()
            tests.awaitTermination(5, TimeUnit.SECONDS)
        }
    }
}
