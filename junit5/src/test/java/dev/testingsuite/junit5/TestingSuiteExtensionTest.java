package dev.testingsuite.junit5;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

import dev.testingsuite.core.ExitCall;
import dev.testingsuite.core.Matchers;
import dev.testingsuite.core.OrphanCallsFailure;
import dev.testingsuite.core.OrphanKind;
import dev.testingsuite.core.ParticipantFactory;
import dev.testingsuite.core.Participants;
import dev.testingsuite.core.Problem;
import dev.testingsuite.core.ProblemKind;
import dev.testingsuite.core.Scenario;
import dev.testingsuite.core.ScenarioConfig;
import dev.testingsuite.core.ScenarioFailure;
import dev.testingsuite.core.ScenarioRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.junit.platform.testkit.engine.EngineTestKit;

/**
 * Tests the extension the way its users meet it: from Java, by running fixture test classes
 * (the static nested classes below) in a nested JUnit engine and looking at the outcome.
 * Surefire does not run the fixtures on its own: it skips nested classes.
 */
class TestingSuiteExtensionTest {

    // Shared with the fixtures. Their extensions are instance fields, so each run reads the current values.
    static ScenarioRegistry registry;
    static Participants participants;
    static final List<Object> seen = new CopyOnWriteArrayList<>();

    static TestingSuiteExtension extension() {
        ScenarioConfig config = ScenarioConfig.defaults()
                .withTimeout(Duration.ofMillis(400))
                .withSettle(Duration.ofMillis(30));
        return new TestingSuiteExtension(config, registry, participants);
    }

    @BeforeEach
    void reset() {
        registry = new ScenarioRegistry();
        participants = new Participants();
        seen.clear();
    }

    private static EngineExecutionResults run(Class<?> fixture) {
        return EngineTestKit.engine("junit-jupiter").selectors(selectClass(fixture)).execute();
    }

    private static List<Throwable> failures(EngineExecutionResults results) {
        return results.allEvents().failed().stream()
                .map(e -> e.getRequiredPayload(TestExecutionResult.class).getThrowable().orElseThrow())
                .toList();
    }

    /** Plays the application: another thread calls an exit point with the scenario's test id. */
    static void applicationCalls(Scenario scenario, String exitPoint, Object payload) throws InterruptedException {
        Thread app = new Thread(() -> registry.dispatch(scenario.getId(), new ExitCall(exitPoint, payload)), "app-thread");
        app.start();
        app.join();
    }

    // ------------------------------------------------------------------ the scenario of a test

    static class Injection {
        @RegisterExtension
        TestingSuiteExtension suite = extension();

        Scenario field;

        @BeforeEach
        void before(Scenario scenario) {
            seen.add(scenario);
        }

        @Test
        void test(Scenario scenario) {
            seen.add(field);
            seen.add(scenario);
        }
    }

    @Test
    void the_scenario_is_injected_into_a_field_and_into_parameters_and_is_the_same_object() {
        EngineExecutionResults results = run(Injection.class);

        results.testEvents().assertStatistics(s -> s.succeeded(1));
        assertThat(seen).hasSize(3).doesNotContainNull();
        assertThat(seen.get(1)).isSameAs(seen.get(0));
        assertThat(seen.get(2)).isSameAs(seen.get(0));
    }

    @Test
    void the_scenario_is_closed_after_the_test_so_later_calls_are_orphans() {
        run(Injection.class);
        Scenario finished = (Scenario) seen.get(0);

        registry.dispatch(finished.getId(), new ExitCall("topic", "too late"));

        assertThat(registry.orphans()).hasSize(1);
        assertThat(registry.orphans().get(0).getKind()).isEqualTo(OrphanKind.LATE);
    }

    // ------------------------------------------------------------------ the verdict after the test body

    static class Met {
        @RegisterExtension
        TestingSuiteExtension suite = extension();

        @Test
        void test(Scenario scenario) throws Exception {
            scenario.expect("topic", String.class, Matchers.any());
            applicationCalls(scenario, "topic", "hello");
        }
    }

    static class Unmet {
        @RegisterExtension
        TestingSuiteExtension suite = extension();

        @Test
        void test(Scenario scenario) {
            scenario.expect("topic", String.class, Matchers.any());
        }
    }

    static class Unexpected {
        @RegisterExtension
        TestingSuiteExtension suite = extension();

        @Test
        void test(Scenario scenario) throws Exception {
            applicationCalls(scenario, "other", "surprise");
        }
    }

    @Test
    void a_test_whose_expectations_are_met_passes() {
        run(Met.class).testEvents().assertStatistics(s -> s.succeeded(1));
    }

    @Test
    void an_expectation_that_is_not_met_fails_the_test_after_its_body() {
        EngineExecutionResults results = run(Unmet.class);

        results.testEvents().assertStatistics(s -> s.failed(1));
        assertThat(failures(results)).singleElement().isInstanceOfSatisfying(ScenarioFailure.class, f ->
                assertThat(f.getProblems()).extracting(Problem::getKind)
                        .containsExactly(ProblemKind.MISSING_CALLS, ProblemKind.TIMEOUT));
    }

    @Test
    void an_unexpected_call_fails_the_test_even_though_the_body_did_not_notice() {
        EngineExecutionResults results = run(Unexpected.class);

        assertThat(failures(results)).singleElement().isInstanceOfSatisfying(ScenarioFailure.class, f ->
                assertThat(f.getProblems()).extracting(Problem::getKind).containsExactly(ProblemKind.UNEXPECTED_CALL));
    }

    // ------------------------------------------------------------------ a test that fails on its own

    static class FailingBody {
        @RegisterExtension
        TestingSuiteExtension suite = extension();

        @Test
        void test(Scenario scenario) throws Exception {
            scenario.expect("never-comes", String.class, Matchers.any());
            applicationCalls(scenario, "other", "surprise");
            throw new IllegalStateException("boom");
        }
    }

    @Test
    void a_failing_test_keeps_its_own_error_and_gets_what_the_scenario_knows_as_suppressed_without_waiting() {
        long started = System.nanoTime();
        EngineExecutionResults results = run(FailingBody.class);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

        assertThat(failures(results)).singleElement().satisfies(error -> {
            assertThat(error).isInstanceOf(IllegalStateException.class).hasMessage("boom");
            assertThat(error.getSuppressed()).singleElement().isInstanceOfSatisfying(ScenarioFailure.class, f ->
                    // no MISSING_CALLS and no TIMEOUT: the extension did not wait for "never-comes"
                    assertThat(f.getProblems()).extracting(Problem::getKind).containsExactly(ProblemKind.UNEXPECTED_CALL));
        });
        assertThat(elapsed).isLessThan(Duration.ofMillis(400)); // the scenario timeout
    }

    // ------------------------------------------------------------------ drivers and stubs

    static final class FakeDriver {
        final Scenario scenario;

        FakeDriver(Scenario scenario) {
            this.scenario = scenario;
        }
    }

    static final FakeDriver PRESET = new FakeDriver(null);

    static class Base {
        FakeDriver inherited;
    }

    static class Injected extends Base {
        @RegisterExtension
        TestingSuiteExtension suite = extension();

        FakeDriver driver;
        FakeDriver alreadySet = PRESET;
        static FakeDriver staticField;

        @Test
        void test(FakeDriver parameter, Scenario scenario) {
            seen.add(driver);
            seen.add(parameter);
            seen.add(inherited);
            seen.add(scenario);
            seen.add(alreadySet);
            seen.add(staticField == null ? "static field untouched" : staticField);
        }
    }

    @Test
    void drivers_are_created_per_scenario_and_injected_once_into_fields_including_inherited_ones_and_parameters() {
        participants.register(new ParticipantFactory() {
            @Override
            public boolean supports(Class<?> type) {
                return type == FakeDriver.class;
            }

            @Override
            public Object create(Class<?> type, Scenario scenario) {
                return new FakeDriver(scenario);
            }
        });

        EngineExecutionResults results = run(Injected.class);

        results.testEvents().assertStatistics(s -> s.succeeded(1));
        FakeDriver driver = (FakeDriver) seen.get(0);
        assertThat(driver.scenario).isSameAs(seen.get(3));
        assertThat(seen.get(1)).as("parameter").isSameAs(driver);
        assertThat(seen.get(2)).as("field of the superclass").isSameAs(driver);
        assertThat(seen.get(4)).as("field that the test set itself").isSameAs(PRESET);
        assertThat(seen.get(5)).as("static field").isEqualTo("static field untouched");
    }

    // ------------------------------------------------------------------ implicit expectations

    static class Alerts {
        @RegisterExtension
        TestingSuiteExtension suite = extension();

        @Test
        void quiet(Scenario scenario) throws Exception {
            scenario.expect("topic", String.class, Matchers.any());
            applicationCalls(scenario, "topic", "fine");
        }

        @Test
        void noisy(Scenario scenario) throws Exception {
            scenario.expect("topic", String.class, Matchers.any());
            applicationCalls(scenario, "topic", "fine");
            applicationCalls(scenario, "alerts", "boom");
        }
    }

    @Test
    void a_customizer_adds_an_implicit_expectation_to_every_scenario() {
        participants.register(scenario -> scenario.expect("alerts", Object.class, Matchers.any()).never());

        EngineExecutionResults results = run(Alerts.class);

        results.testEvents().assertStatistics(s -> s.succeeded(1).failed(1));
        assertThat(failures(results)).singleElement().isInstanceOfSatisfying(ScenarioFailure.class, f ->
                assertThat(f.getProblems()).extracting(Problem::getKind).containsExactly(ProblemKind.EXCEEDED_EXPECTATION));
    }

    // ------------------------------------------------------------------ parallel execution

    static final Set<String> parallelIds = ConcurrentHashMap.newKeySet();
    static final Set<String> parallelThreads = ConcurrentHashMap.newKeySet();

    static class Parallel {
        @RegisterExtension
        TestingSuiteExtension suite = extension();

        @RepeatedTest(40)
        void test(Scenario scenario) throws Exception {
            String own = scenario.getId().toString();
            parallelIds.add(own);
            parallelThreads.add(Thread.currentThread().getName());
            scenario.expect("topic", String.class, Matchers.equalTo(own));
            Thread app = new Thread(() -> {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                registry.dispatch(scenario.getId(), new ExitCall("topic", own));
            }, "app-thread");
            app.start();
            app.join();
        }
    }

    @Test
    void tests_that_run_in_parallel_each_get_their_own_scenario() {
        parallelIds.clear();
        parallelThreads.clear();

        EngineExecutionResults results = EngineTestKit.engine("junit-jupiter")
                .selectors(selectClass(Parallel.class))
                .configurationParameter("junit.jupiter.execution.parallel.enabled", "true")
                .configurationParameter("junit.jupiter.execution.parallel.mode.default", "concurrent")
                .configurationParameter("junit.jupiter.execution.parallel.config.strategy", "fixed")
                .configurationParameter("junit.jupiter.execution.parallel.config.fixed.parallelism", "8")
                .execute();

        results.testEvents().assertStatistics(s -> s.succeeded(40));
        assertThat(parallelIds).hasSize(40);
        assertThat(parallelThreads.size()).as("test threads").isGreaterThan(1);
        assertThat(registry.orphans()).isEmpty();
    }

    // ------------------------------------------------------------------ meta annotation

    @TestingSuite
    static class Meta {
        @Test
        void test(Scenario scenario) {
            seen.add(scenario);
        }
    }

    @Test
    void the_meta_annotation_applies_the_default_configuration() {
        run(Meta.class).testEvents().assertStatistics(s -> s.succeeded(1));
        assertThat(seen).singleElement().isInstanceOf(Scenario.class);
    }

    // ------------------------------------------------------------------ orphans at the end of the run

    static class Heartbeat {
        @RegisterExtension
        TestingSuiteExtension suite = extension();

        @Test
        void test() {
            registry.dispatch(null, new ExitCall("heartbeat", "tick"));
        }
    }

    @Test
    void a_call_that_belongs_to_no_scenario_fails_the_run_at_its_end() {
        EngineExecutionResults results = run(Heartbeat.class);

        results.testEvents().assertStatistics(s -> s.succeeded(1));
        assertThat(failures(results)).singleElement().satisfies(error ->
                assertThat(error.getMessage()).contains("NO_CONTEXT", "heartbeat"));
    }

    static class LostTraceContext {
        @RegisterExtension
        TestingSuiteExtension suite = extension();

        @Test
        void the_expected_call_never_comes_because_the_application_dropped_the_test_id(Scenario scenario) {
            scenario.expect("kafka:orders.events", String.class, Matchers.any());
            registry.dispatch(null, new ExitCall("kafka:orders.events", "{\"orderId\":1}"));
        }
    }

    static class LostTraceContextAndBodyFails {
        @RegisterExtension
        TestingSuiteExtension suite = extension();

        @Test
        void test() {
            registry.dispatch(null, new ExitCall("exit:rest:payment POST /charge", "{}"));
            throw new IllegalStateException("Expected HTTP status 201 but got 500");
        }
    }

    /** The failure of the test itself, not the one of the whole run that the guard adds when calls stay unattributed. */
    private static List<Throwable> testFailures(EngineExecutionResults results) {
        return results.testEvents().failed().stream()
                .map(e -> e.getRequiredPayload(TestExecutionResult.class).getThrowable().orElseThrow())
                .toList();
    }

    @Test
    void an_unmet_expectation_carries_the_calls_without_test_id_as_the_likely_reason() {
        EngineExecutionResults results = run(LostTraceContext.class);

        assertThat(failures(results)).as("the test and, at the end of the run, the guard").hasSize(2);
        assertThat(testFailures(results)).singleElement().satisfies(error -> {
            assertThat(error).isInstanceOfSatisfying(ScenarioFailure.class, f ->
                    assertThat(f.getProblems()).extracting(Problem::getKind)
                            .containsExactly(ProblemKind.MISSING_CALLS, ProblemKind.TIMEOUT));
            assertThat(error.getSuppressed()).singleElement().isInstanceOfSatisfying(OrphanCallsFailure.class, o ->
                    assertThat(o.getMessage()).contains("NO_CONTEXT", "kafka:orders.events"));
        });
    }

    @Test
    void a_failing_test_body_carries_the_calls_without_test_id_as_the_likely_reason() {
        EngineExecutionResults results = run(LostTraceContextAndBodyFails.class);

        assertThat(testFailures(results)).singleElement().satisfies(error -> {
            assertThat(error).isInstanceOf(IllegalStateException.class);
            assertThat(error.getSuppressed()).singleElement().isInstanceOfSatisfying(OrphanCallsFailure.class, o ->
                    assertThat(o.getMessage()).contains("NO_CONTEXT", "exit:rest:payment POST /charge"));
        });
    }

    @Test
    void a_call_that_is_allowed_as_background_traffic_does_not_fail_the_run() {
        registry.allowOrphans(call -> call.getExitPoint().equals("heartbeat"));

        EngineExecutionResults results = run(Heartbeat.class);

        assertThat(failures(results)).isEmpty();
    }
}
