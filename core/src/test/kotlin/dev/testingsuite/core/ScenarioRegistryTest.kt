package dev.testingsuite.core

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class ScenarioRegistryTest {
    private val registry = ScenarioRegistry()

    @Test
    fun `a call without a test id is an orphan with its call site`() {
        val reply = registry.dispatch(null, ExitCall("alerts", "boom"))

        assertThat(reply).isNull()
        val orphan = registry.orphans().single()
        assertThat(orphan.kind).isEqualTo(OrphanKind.NO_CONTEXT)
        assertThat(orphan.call.callSite).isNotEmpty()
        assertThatThrownBy { registry.assertNoOrphans() }
            .isInstanceOf(OrphanCallsFailure::class.java)
            .hasMessageContaining("NO_CONTEXT")
            .hasMessageContaining("alerts")
    }

    @Test
    fun `a call that arrives after its scenario finished is a late orphan`() {
        val scenario = Scenario(id = TestId.random(), registry = registry)
        scenario.close()

        registry.dispatch(scenario.id, ExitCall("a", "late"))

        assertThat(registry.orphans().single().kind).isEqualTo(OrphanKind.LATE)
    }

    @Test
    fun `an id nobody owns is reported as unknown`() {
        registry.dispatch(TestId.random(), ExitCall("a", "x"))

        assertThat(registry.orphans().single().kind).isEqualTo(OrphanKind.UNKNOWN_ID)
    }

    @Test
    fun `allowed background traffic is not reported`() {
        registry.allowOrphans { it.exitPoint == "heartbeat" }

        registry.dispatch(null, ExitCall("heartbeat", "ping"))
        registry.dispatch(null, ExitCall("alerts", "boom"))

        assertThat(registry.orphans().map { it.call.exitPoint }).containsExactly("alerts")
    }

    @Test
    fun `clearOrphans empties the list`() {
        registry.dispatch(null, ExitCall("a", "x"))
        registry.clearOrphans()

        registry.assertNoOrphans()
    }

    @Test
    fun `two running scenarios cannot share an id`() {
        val id = TestId.random()
        Scenario(id = id, registry = registry).use {
            assertThatThrownBy { Scenario(id = id, registry = registry) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining(id.value)
        }
    }

    @Test
    fun `test ids are 128-bit hex values`() {
        assertThat(TestId.random().value).matches("[0-9a-f]{32}")
    }
}
