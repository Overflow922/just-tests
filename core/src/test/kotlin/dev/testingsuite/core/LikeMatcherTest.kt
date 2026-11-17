package dev.testingsuite.core

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.math.BigDecimal
import java.time.Duration
import kotlin.concurrent.thread

/** DTOs as the application has them: everything optional, so a test sets only what it cares about. */
data class Address(val street: String? = null, val city: String? = null, val zip: String? = null)

data class Item(val sku: String? = null, val quantity: Int? = null, val price: BigDecimal? = null)

data class Order(
    val id: Long? = null,
    val customer: String? = null,
    val note: String? = null,
    val delivery: Address? = null,
    val items: List<Item>? = null,
    val tags: List<String>? = null,
)

@Timeout(30)
class LikeMatcherTest {
    private val full = Order(
        id = 17,
        customer = "ann",
        note = "leave at the door",
        delivery = Address("Main 1", "Paris", "75001"),
        items = listOf(Item("a", 1, BigDecimal("10.00")), Item("b", 2, BigDecimal("5.50"))),
        tags = listOf("gift", "express"),
    )

    private fun explain(expected: Order, actual: Order = full): String? = Matchers.like(expected).explain(actual)

    @Test
    fun `fields the expected object does not set are not compared`() {
        assertThat(Matchers.like(Order(customer = "ann")).matches(full)).isTrue()
        assertThat(Matchers.like(Order()).matches(full)).isTrue()
    }

    @Test
    fun `a set field that differs is reported with its path, expected value and actual value`() {
        assertThat(Matchers.like(Order(customer = "bob")).matches(full)).isFalse()
        assertThat(explain(Order(customer = "bob"))).isEqualTo("customer: expected \"bob\" but was \"ann\"")
    }

    @Test
    fun `nested objects are compared the same way, and the path leads to the field`() {
        assertThat(Matchers.like(Order(delivery = Address(city = "Paris"))).matches(full)).isTrue()
        assertThat(explain(Order(delivery = Address(city = "Rome", zip = "75001")))).isEqualTo("delivery.city: expected \"Rome\" but was \"Paris\"")
    }

    @Test
    fun `a whole nested object or list taken from the request is compared in one expression`() {
        val sent = full.copy(id = null) // what the test sent: everything but the id the application assigned

        assertThat(Matchers.like(sent).matches(full.copy(id = 99))).isTrue()
    }

    @Test
    fun `lists need the same size and are compared element by element, each one the same way`() {
        assertThat(Matchers.like(Order(items = listOf(Item(sku = "a"), Item(sku = "b")))).matches(full)).isTrue()
        assertThat(explain(Order(items = listOf(Item(sku = "a"), Item(sku = "x"), Item())))).isEqualTo("items: expected 3 element(s) but was 2")
        assertThat(explain(Order(items = listOf(Item(sku = "a"), Item(sku = "x"))))).isEqualTo("items[1].sku: expected \"x\" but was \"b\"")
    }

    @Test
    fun `numbers are equal by value, not by scale`() {
        assertThat(Matchers.like(Order(items = listOf(Item(price = BigDecimal("10.0")), Item(price = BigDecimal("5.5"))))).matches(full)).isTrue()
        assertThat(explain(Order(items = listOf(Item(price = BigDecimal("10.01")), Item(price = BigDecimal("5.5"))))))
            .isEqualTo("items[0].price: expected 10.01 but was 10")
    }

    @Test
    fun `every difference is reported, not only the first, and a long list is cut`() {
        val expected = Order(id = 1, customer = "bob", delivery = Address("Side 2", "Rome", "00100"), tags = listOf("gift", "slow"))

        assertThat(explain(expected)!!.lines()).containsExactly(
            "id: expected 1 but was 17",
            "customer: expected \"bob\" but was \"ann\"",
            "delivery.street: expected \"Side 2\" but was \"Main 1\"",
            "delivery.city: expected \"Rome\" but was \"Paris\"",
            "delivery.zip: expected \"00100\" but was \"75001\"",
            "tags[1]: expected \"slow\" but was \"express\"",
        )

        val many = Order(items = (1..30).map { Item(sku = "x$it") })
        val actual = Order(items = (1..30).map { Item(sku = "y$it") })
        val lines = explain(many, actual)!!.lines()
        assertThat(lines).hasSize(21)
        assertThat(lines.last()).isEqualTo("... and 10 more")
    }

    @Test
    fun `a field that is set in the expectation but missing or null in the actual object is a difference`() {
        assertThat(explain(Order(note = "x"), full.copy(note = null))).isEqualTo("note: expected \"x\" but was null")
        assertThat(explain(Order(delivery = Address(city = "Paris")), full.copy(delivery = null))).isEqualTo("delivery: expected {\"city\":\"Paris\"} but was null")
    }

    @Test
    fun `describe shows only what is compared`() {
        assertThat(Matchers.like(Order(customer = "ann", delivery = Address(city = "Paris"))).describe())
            .isEqualTo("like Order {\"customer\":\"ann\",\"delivery\":{\"city\":\"Paris\"}}")
    }

    @Test
    fun `an unset field cannot be asserted to be null, which is the limit of this matcher`() {
        assertThat(Matchers.like(Order(note = null)).matches(full)).isTrue()
    }

    @Test
    fun `an unexpected call reports which fields of the registered expectation differ`() {
        val registry = ScenarioRegistry()
        Scenario(
            ScenarioConfig.defaults().withTimeout(Duration.ofSeconds(5)).withSettle(Duration.ofMillis(30)),
            TestId.random(),
            registry,
        ).use { sc ->
            sc.expect("orders", Order::class.java, Matchers.like(Order(customer = "ann", delivery = Address(city = "Rome", zip = "75001"))))
            thread { registry.dispatch(sc.id, ExitCall("orders", full)) }

            val failure = runCatching { sc.awaitExpectations() }.exceptionOrNull()

            assertThat(failure).isInstanceOf(ScenarioFailure::class.java)
            assertThat(failure!!.message)
                .contains("exit 'orders' received an unexpected call")
                .contains("not taken by orders like Order")
                .contains("delivery.city: expected \"Rome\" but was \"Paris\"")
                .doesNotContain("customer: expected")
        }
    }
}
