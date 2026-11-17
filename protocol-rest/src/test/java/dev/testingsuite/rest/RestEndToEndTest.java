package dev.testingsuite.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.testingsuite.core.EntryHandle;
import dev.testingsuite.core.Problem;
import dev.testingsuite.core.ProblemKind;
import dev.testingsuite.core.Scenario;
import dev.testingsuite.core.ScenarioConfig;
import dev.testingsuite.core.ScenarioFailure;
import dev.testingsuite.core.ScenarioRegistry;
import dev.testingsuite.core.TestId;
import dev.testingsuite.core.TraceCarriers;
import dev.testingsuite.rest.Dto.ChargeRequest;
import dev.testingsuite.rest.Dto.ChargeResponse;
import dev.testingsuite.rest.Dto.Order;
import dev.testingsuite.rest.Dto.OrderCreated;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The whole path from Java, the way a test is written: a real HTTP request into the application,
 * the application's call to another service answered by the test, the application's answer checked.
 */
@Timeout(60)
class RestEndToEndTest {
    private static final String CHARGE = RestExitRoute.exitPoint("exit:rest:payment", "POST /charge");
    private static final String CHARGES = RestExitRoute.exitPoint("exit:rest:payment", "GET /charges/{orderId}");

    private final ScenarioRegistry registry = new ScenarioRegistry();
    private final ObjectMapper mapper = new ObjectMapper();
    private FakeShopApp app;
    private RestTransport transport;

    @BeforeEach
    void startApp() throws Exception {
        RestExits exits = new RestExits(registry, TraceCarriers.w3c(), mapper)
                .addRoute(new RestExitRoute(CHARGE, "POST", FakeShopApp.PAYMENT, "/charge"))
                .addRoute(new RestExitRoute(CHARGES, "GET", FakeShopApp.PAYMENT, "/charges/{orderId}"));
        app = new FakeShopApp(exits, mapper);
        transport = new RestTransport(app::baseUri, TraceCarriers.w3c(), mapper);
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

    @Test
    void the_application_calls_the_stubbed_service_and_the_test_checks_the_answer() {
        try (Scenario scenario = scenario()) {
            OrdersDriver orders = new OrdersDriver(scenario, transport);
            new RestStub(scenario, CHARGE)
                    .receive(ChargeRequest.class, charge -> charge.orderId() == 7L && charge.amount() == 200)
                    .respond(charge -> RestReply.ok(new ChargeResponse("PAID", "r-" + charge.orderId())));

            OrderCreated created = orders.create(new Order(7L, "book", 2)).expect(Responses.created()).execute().body();

            assertThat(created).isEqualTo(new OrderCreated(7L, "PAID", "r-7"));
            scenario.awaitExpectations();
        }
    }

    @Test
    void a_call_the_test_did_not_expect_fails_the_scenario_and_shows_what_was_sent() {
        try (Scenario scenario = scenario()) {
            OrdersDriver orders = new OrdersDriver(scenario, transport);
            new RestStub(scenario, CHARGE).receive(ChargeRequest.class, charge -> charge.amount() == 999);

            assertThatThrownBy(() -> orders.create(new Order(7L, "book", 2)).expect(Responses.created()).execute())
                    .isInstanceOfSatisfying(ScenarioFailure.class, failure -> {
                        assertThat(failure.getProblems()).extracting(Problem::getKind).contains(ProblemKind.UNEXPECTED_CALL);
                        assertThat(failure.getMessage())
                                .contains("exit:rest:payment POST /charge", "\"orderId\":7", "\"amount\":200");
                    });
        }
    }

    @Test
    void an_error_answer_of_the_stub_reaches_the_application_and_a_wrong_status_shows_the_response_body() {
        try (Scenario scenario = scenario()) {
            OrdersDriver orders = new OrdersDriver(scenario, transport);
            new RestStub(scenario, CHARGE).receive(ChargeRequest.class).respond(charge -> RestReply.status(402, "declined"));

            assertThatThrownBy(() -> orders.create(new Order(7L, "book", 2)).expect(Responses.created()).execute())
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("Expected HTTP status 201 but got 502")
                    .hasMessageContaining("payment answered 402: declined");
        }
    }

    @Test
    void path_variables_and_query_of_the_application_call_are_available_to_the_expectation() {
        try (Scenario scenario = scenario()) {
            OrdersDriver orders = new OrdersDriver(scenario, transport);
            new RestStub(scenario, CHARGES)
                    .receiveRequest(request -> "7".equals(request.getPathVariables().get("orderId"))
                            && "EUR".equals(request.query("currency")))
                    .returns(new ChargeResponse("PAID", "r-7"));

            OrderCreated found = orders.get(7L).expect(Responses.ok()).execute().body();

            assertThat(found).isEqualTo(new OrderCreated(7L, "PAID", "r-7"));
            scenario.awaitExpectations();
        }
    }

    @Test
    void a_call_can_be_fired_and_awaited_separately() {
        try (Scenario scenario = scenario()) {
            OrdersDriver orders = new OrdersDriver(scenario, transport);
            new RestStub(scenario, CHARGE).receive(ChargeRequest.class).returns(new ChargeResponse("PAID", "r-1"));

            EntryHandle<RestResponse<OrderCreated>> handle = orders.create(new Order(1L, "book", 1)).fire();
            RestResponse<OrderCreated> response = scenario.await(handle);

            assertThat(response.getStatus()).isEqualTo(201);
            assertThat(response.body().receipt()).isEqualTo("r-1");
        }
    }

    @Test
    void scenarios_that_run_in_parallel_each_get_the_answer_meant_for_them() {
        int scenarios = 24;
        ExecutorService testThreads = Executors.newFixedThreadPool(scenarios);
        try {
            List<CompletableFuture<Void>> runs = new ArrayList<>();
            for (long id = 1; id <= scenarios; id++) {
                long orderId = id;
                runs.add(CompletableFuture.runAsync(() -> {
                    try (Scenario scenario = scenario()) {
                        OrdersDriver orders = new OrdersDriver(scenario, transport);
                        new RestStub(scenario, CHARGE)
                                .receive(ChargeRequest.class, charge -> charge.orderId() == orderId)
                                .respond(charge -> RestReply.ok(new ChargeResponse("PAID", "receipt-" + charge.orderId())));

                        OrderCreated created = orders.create(new Order(orderId, "book", 1)).expect(Responses.created()).execute().body();

                        assertThat(created.receipt()).isEqualTo("receipt-" + orderId);
                        scenario.awaitExpectations();
                    }
                }, testThreads));
            }
            runs.forEach(CompletableFuture::join);
        } finally {
            testThreads.shutdownNow();
        }

        assertThat(registry.orphans()).isEmpty();
    }
}
