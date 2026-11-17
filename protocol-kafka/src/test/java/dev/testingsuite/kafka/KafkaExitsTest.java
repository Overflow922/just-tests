package dev.testingsuite.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.testingsuite.core.OrphanKind;
import dev.testingsuite.core.Problem;
import dev.testingsuite.core.ProblemKind;
import dev.testingsuite.core.Scenario;
import dev.testingsuite.core.ScenarioConfig;
import dev.testingsuite.core.ScenarioFailure;
import dev.testingsuite.core.ScenarioRegistry;
import dev.testingsuite.core.TestId;
import dev.testingsuite.core.TraceCarriers;
import dev.testingsuite.kafka.Events.OrderEvent;
import dev.testingsuite.kafka.Events.PaymentEvent;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class KafkaExitsTest {
    private final ScenarioRegistry registry = new ScenarioRegistry();
    private final ObjectMapper mapper = new ObjectMapper();
    private final KafkaExits exits = new KafkaExits(registry, TraceCarriers.w3c(), mapper);

    private Scenario scenario() {
        return new Scenario(
                ScenarioConfig.defaults().withTimeout(Duration.ofSeconds(2)).withSettle(Duration.ofMillis(30)),
                TestId.random(),
                registry);
    }

    /** What the application must do: carry the trace context from the incoming message into the record it publishes. */
    private Map<String, String> traceOf(Scenario scenario) {
        Map<String, String> headers = new HashMap<>();
        TraceCarriers.w3c().inject(scenario.getId(), headers);
        return headers;
    }

    /** Plays the application: a thread that publishes a record. */
    private void appPublishes(Scenario scenario, String topic, Object key, Object value) throws InterruptedException {
        appPublishes(topic, key, value, traceOf(scenario));
    }

    private void appPublishes(String topic, Object key, Object value, Map<String, String> headers) throws InterruptedException {
        Thread app = new Thread(() -> exits.publish(topic, key, value, headers), "app-thread");
        app.start();
        app.join();
    }

    @Test
    void a_value_the_application_published_as_an_object_is_matched_and_validated_as_that_type() throws Exception {
        try (Scenario scenario = scenario()) {
            List<OrderEvent> seen = new CopyOnWriteArrayList<>();
            new KafkaStub(scenario, "orders.events")
                    .receive(OrderEvent.class, e -> e.orderId() == 7L)
                    .validate((event, view) -> seen.add(event));

            appPublishes(scenario, "orders.events", "k", new OrderEvent(7L, "CREATED"));
            scenario.awaitExpectations();

            assertThat(seen).containsExactly(new OrderEvent(7L, "CREATED"));
        }
    }

    @Test
    void a_value_serialized_to_json_text_is_converted_to_the_expected_type() throws Exception {
        try (Scenario scenario = scenario()) {
            List<OrderEvent> seen = new CopyOnWriteArrayList<>();
            new KafkaStub(scenario, "orders.events").receive(OrderEvent.class).validate((e, v) -> seen.add(e));

            appPublishes(scenario, "orders.events", null, "{\"orderId\":7,\"status\":\"CREATED\"}");
            scenario.awaitExpectations();

            assertThat(seen).containsExactly(new OrderEvent(7L, "CREATED"));
        }
    }

    @Test
    void a_value_serialized_to_bytes_is_converted_to_the_expected_type() throws Exception {
        try (Scenario scenario = scenario()) {
            List<OrderEvent> seen = new CopyOnWriteArrayList<>();
            new KafkaStub(scenario, "orders.events").receive(OrderEvent.class).validate((e, v) -> seen.add(e));

            appPublishes(scenario, "orders.events", null,
                    "{\"orderId\":7,\"status\":\"CREATED\"}".getBytes(StandardCharsets.UTF_8));
            scenario.awaitExpectations();

            assertThat(seen).containsExactly(new OrderEvent(7L, "CREATED"));
        }
    }

    @Test
    void a_value_published_as_a_map_is_converted_to_the_expected_type() throws Exception {
        try (Scenario scenario = scenario()) {
            List<OrderEvent> seen = new CopyOnWriteArrayList<>();
            new KafkaStub(scenario, "orders.events").receive(OrderEvent.class).validate((e, v) -> seen.add(e));

            appPublishes(scenario, "orders.events", null, Map.of("orderId", 7, "status", "CREATED"));
            scenario.awaitExpectations();

            assertThat(seen).containsExactly(new OrderEvent(7L, "CREATED"));
        }
    }

    @Test
    void one_topic_may_carry_several_event_types_each_goes_to_its_own_expectation() throws Exception {
        try (Scenario scenario = scenario()) {
            List<String> seen = new CopyOnWriteArrayList<>();
            KafkaStub stub = new KafkaStub(scenario, "events");
            stub.receive(OrderEvent.class).validate((e, v) -> seen.add("order " + e.orderId()));
            stub.receive(PaymentEvent.class).validate((e, v) -> seen.add("payment " + e.paymentId()));

            appPublishes(scenario, "events", null, "{\"paymentId\":\"p-1\"}");
            appPublishes(scenario, "events", null, "{\"orderId\":7,\"status\":\"CREATED\"}");
            scenario.awaitExpectations();

            assertThat(seen).containsExactlyInAnyOrder("payment p-1", "order 7");
        }
    }

    @Test
    void a_value_of_no_expected_shape_is_an_unexpected_call_that_shows_the_value() throws Exception {
        try (Scenario scenario = scenario()) {
            new KafkaStub(scenario, "events").receive(OrderEvent.class);

            appPublishes(scenario, "events", null, "{\"something\":\"else\"}");

            assertThatThrownBy(scenario::awaitExpectations)
                    .isInstanceOfSatisfying(ScenarioFailure.class, failure -> {
                        assertThat(failure.getProblems()).extracting(Problem::getKind).contains(ProblemKind.UNEXPECTED_CALL);
                        assertThat(failure.getMessage()).contains("kafka:events", "something");
                    });
        }
    }

    @Test
    void key_and_headers_are_checked_on_the_raw_message() throws Exception {
        try (Scenario scenario = scenario()) {
            new KafkaStub(scenario, "orders.events").receiveMessage(m ->
                    "k1".equals(m.getKey()) && "x".equals(m.getHeaders().get("source")));

            Map<String, String> headers = traceOf(scenario);
            headers.put("source", "x");
            appPublishes("orders.events", "k1", new OrderEvent(1L, "NEW"), headers);
            scenario.awaitExpectations();
        }
    }

    @Test
    void a_record_without_trace_context_belongs_to_no_scenario_and_is_kept_as_an_orphan() throws Exception {
        appPublishes("orders.events", null, "value", Map.of());

        assertThat(registry.orphans()).singleElement().satisfies(orphan -> {
            assertThat(orphan.getKind()).isEqualTo(OrphanKind.NO_CONTEXT);
            assertThat(orphan.getCall().getExitPoint()).isEqualTo("kafka:orders.events");
        });
    }

    @Test
    void the_wire_form_of_a_value_is_text_for_objects_and_unchanged_for_strings_and_bytes() {
        KafkaMessage object = new KafkaMessage("t", null, new OrderEvent(1L, "X"), Map.of(), mapper);
        KafkaMessage text = new KafkaMessage("t", null, "plain", Map.of(), mapper);
        KafkaMessage bytes = new KafkaMessage("t", null, "raw".getBytes(StandardCharsets.UTF_8), Map.of(), mapper);
        KafkaMessage nothing = new KafkaMessage("t", null, null, Map.of(), mapper);

        assertThat(object.valueAsText()).isEqualTo("{\"orderId\":1,\"status\":\"X\"}");
        assertThat(text.valueAsText()).isEqualTo("plain");
        assertThat(bytes.valueAsText()).isEqualTo("raw");
        assertThat(bytes.valueAsBytes()).isEqualTo("raw".getBytes(StandardCharsets.UTF_8));
        assertThat(object.valueAsBytes()).isEqualTo("{\"orderId\":1,\"status\":\"X\"}".getBytes(StandardCharsets.UTF_8));
        assertThat(nothing.valueAsText()).isNull();
        assertThat(nothing.valueAsBytes()).isNull();
    }

    @Test
    void a_long_value_is_shortened_in_failure_messages() {
        KafkaMessage message = new KafkaMessage("t", null, "x".repeat(5_000), Map.of(), mapper);

        assertThat(message.toString()).hasSizeLessThan(700).contains("5000 chars");
    }
}
