package dev.testingsuite.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.testingsuite.core.Scenario;
import dev.testingsuite.core.ScenarioConfig;
import dev.testingsuite.core.ScenarioRegistry;
import dev.testingsuite.core.TestId;
import dev.testingsuite.core.TraceCarrier;
import dev.testingsuite.core.TraceCarriers;
import dev.testingsuite.kafka.Events.CreateOrder;
import dev.testingsuite.kafka.Events.OrderConfirmed;
import dev.testingsuite.kafka.Events.OrderEvent;
import dev.testingsuite.kafka.Events.StockReserved;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The whole path from Java, the way a test is written: entry, an asynchronous hop in the application, exit, reaction. */
@Timeout(60)
class KafkaEndToEndTest {
    private final ScenarioRegistry registry = new ScenarioRegistry();
    private final ObjectMapper mapper = new ObjectMapper();
    private final TraceCarrier carrier = TraceCarriers.w3c();
    private FakeOrdersApp app;

    @BeforeEach
    void startApp() {
        app = new FakeOrdersApp(new KafkaExits(registry, carrier, mapper));
    }

    @AfterEach
    void stopApp() {
        app.close();
    }

    private Scenario scenario() {
        return new Scenario(
                ScenarioConfig.defaults().withTimeout(Duration.ofSeconds(10)).withSettle(Duration.ofMillis(100)),
                TestId.random(),
                registry);
    }

    /** The test of one order: what the application publishes, and what the test answers to it. */
    private void orderFlow(long orderId) {
        try (Scenario scenario = scenario()) {
            KafkaDriver commands = new KafkaDriver(scenario, "orders.commands", app.listener(), carrier, mapper);
            KafkaDriver inventory = new KafkaDriver(scenario, "inventory.replies", app.listener(), carrier, mapper);
            KafkaStub events = new KafkaStub(scenario, "orders.events");
            KafkaStub confirmed = new KafkaStub(scenario, "orders.confirmed");

            events.receive(OrderEvent.class, e -> e.orderId() == orderId && "CREATED".equals(e.status()))
                    .then(inventory.prepare(new StockReserved(orderId)));
            confirmed.receive(OrderConfirmed.class, c -> c.orderId() == orderId);

            commands.send(new CreateOrder(orderId, 2));
            scenario.awaitExpectations();
        }
    }

    @Test
    void the_test_waits_for_the_event_published_after_the_entry_call_returned_and_answers_it() {
        orderFlow(7L);

        assertThat(registry.orphans()).isEmpty();
    }

    @Test
    void scenarios_that_run_in_parallel_never_see_each_others_records() {
        int scenarios = 24;
        ExecutorService testThreads = Executors.newFixedThreadPool(scenarios);
        try {
            List<CompletableFuture<Void>> runs = new ArrayList<>();
            for (long id = 1; id <= scenarios; id++) {
                long orderId = id;
                runs.add(CompletableFuture.runAsync(() -> orderFlow(orderId), testThreads));
            }
            // a record that went to the wrong scenario would fail that scenario with an unexpected call
            runs.forEach(CompletableFuture::join);
        } finally {
            testThreads.shutdownNow();
        }

        assertThat(registry.orphans()).isEmpty();
    }
}
