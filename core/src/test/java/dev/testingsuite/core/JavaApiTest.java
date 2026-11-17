package dev.testingsuite.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Compiles and runs the core API the way a Java user writes it. Fails if Kotlin-isms leak into the public API. */
class JavaApiTest {

    @Test
    void scenarioFromJava() throws Exception {
        ScenarioRegistry registry = new ScenarioRegistry();
        ScenarioConfig config = ScenarioConfig.defaults().withTimeout(Duration.ofSeconds(5)).withSettle(Duration.ofMillis(50));
        List<String> log = new CopyOnWriteArrayList<>();
        AtomicReference<Object> reply = new AtomicReference<>();

        try (Scenario scenario = new Scenario(config, TestId.random(), registry)) {
            scenario.expect("kafka:orders", OrderEvent.class, Matchers.of("quantity is 1", e -> e.quantity() == 1))
                    .validate((payload, view) -> log.add("validated " + payload.orderId()))
                    .then((payload, sc) -> log.add("reacted in " + Thread.currentThread().getName()))
                    .then(new EntryCall<String>("reply", "request-body", id -> {
                        log.add("entry started with " + (id != null));
                        return CompletableFuture.completedFuture("ok");
                    }))
                    .returns("ack");

            Thread app = new Thread(() ->
                    reply.set(registry.dispatch(scenario.getId(), new ExitCall("kafka:orders", new OrderEvent(1L, 1, "NEW")))));
            app.start();
            scenario.awaitExpectations();
            app.join();

            assertThat(scenario.input(String.class)).isEqualTo("request-body");
        }

        assertThat(reply.get()).isEqualTo("ack");
        assertThat(log).contains("validated 1", "reacted in " + Thread.currentThread().getName(), "entry started with true");
    }

    @Test
    void failureIsAnAssertionErrorWithReadableMessage() {
        ScenarioRegistry registry = new ScenarioRegistry();
        ScenarioConfig config = ScenarioConfig.defaults().withTimeout(Duration.ofMillis(100)).withSettle(Duration.ZERO);

        try (Scenario scenario = new Scenario(config, TestId.random(), registry)) {
            scenario.expect("kafka:orders", OrderEvent.class, Matchers.of("quantity is 1", e -> e.quantity() == 1));

            org.assertj.core.api.Assertions.assertThatThrownBy(scenario::awaitExpectations)
                    .isInstanceOf(AssertionError.class)
                    .isInstanceOf(ScenarioFailure.class)
                    .hasMessageContaining("MISSING_CALLS")
                    .hasMessageContaining("kafka:orders quantity is 1 x1");
        }
    }
}
