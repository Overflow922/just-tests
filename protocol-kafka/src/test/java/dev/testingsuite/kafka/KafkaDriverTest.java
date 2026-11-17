package dev.testingsuite.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.testingsuite.core.EntryCallException;
import dev.testingsuite.core.Scenario;
import dev.testingsuite.core.ScenarioConfig;
import dev.testingsuite.core.ScenarioRegistry;
import dev.testingsuite.core.TestId;
import dev.testingsuite.core.TraceCarriers;
import dev.testingsuite.kafka.Events.CreateOrder;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class KafkaDriverTest {
    private final ScenarioRegistry registry = new ScenarioRegistry();
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<KafkaMessage> delivered = new CopyOnWriteArrayList<>();

    private Scenario scenario() {
        return new Scenario(
                ScenarioConfig.defaults().withTimeout(Duration.ofSeconds(2)).withSettle(Duration.ofMillis(30)),
                TestId.random(),
                registry);
    }

    private KafkaDriver driver(Scenario scenario, KafkaEntry entry) {
        return new KafkaDriver(scenario, "orders.commands", entry, TraceCarriers.w3c(), mapper);
    }

    @Test
    void a_sent_record_reaches_the_entry_with_the_test_id_in_its_trace_header() {
        try (Scenario scenario = scenario()) {
            KafkaDriver driver = driver(scenario, message -> {
                delivered.add(message);
                return CompletableFuture.completedFuture(null);
            });

            driver.send("key-1", new CreateOrder(7L, 2), Map.of("source", "test"));

            assertThat(delivered).singleElement().satisfies(message -> {
                assertThat(message.getTopic()).isEqualTo("orders.commands");
                assertThat(message.getKey()).isEqualTo("key-1");
                assertThat(message.getValue()).isEqualTo(new CreateOrder(7L, 2));
                assertThat(message.getHeaders()).containsEntry("source", "test");
                assertThat(TraceCarriers.w3c().extract(message.getHeaders())).isEqualTo(scenario.getId());
            });
        }
    }

    @Test
    void the_sent_value_is_available_to_validators_as_a_request_of_the_scenario() {
        try (Scenario scenario = scenario()) {
            KafkaDriver driver = driver(scenario, message -> CompletableFuture.completedFuture(null));

            driver.send(new CreateOrder(7L, 2));

            assertThat(scenario.input(CreateOrder.class)).isEqualTo(new CreateOrder(7L, 2));
        }
    }

    @Test
    void a_prepared_call_sends_nothing_until_it_is_fired() {
        try (Scenario scenario = scenario()) {
            KafkaDriver driver = driver(scenario, message -> {
                delivered.add(message);
                return CompletableFuture.completedFuture(null);
            });

            var call = driver.prepare(new CreateOrder(7L, 2));

            assertThat(delivered).isEmpty();
            scenario.execute(call);
            assertThat(delivered).hasSize(1);
        }
    }

    @Test
    void a_failing_delivery_is_an_entry_call_failure() {
        try (Scenario scenario = scenario()) {
            KafkaDriver driver = driver(scenario,
                    message -> CompletableFuture.failedFuture(new IllegalStateException("listener rejected the record")));

            assertThatThrownBy(() -> driver.send(new CreateOrder(7L, 2)))
                    .isInstanceOf(EntryCallException.class)
                    .hasRootCauseMessage("listener rejected the record");
        }
    }

    @Test
    void a_delivery_that_throws_instead_of_failing_the_future_is_also_an_entry_call_failure() {
        try (Scenario scenario = scenario()) {
            KafkaDriver driver = driver(scenario, message -> {
                throw new IllegalStateException("no such listener");
            });

            assertThatThrownBy(() -> driver.send(new CreateOrder(7L, 2)))
                    .isInstanceOf(EntryCallException.class)
                    .hasRootCauseMessage("no such listener");
        }
    }
}
