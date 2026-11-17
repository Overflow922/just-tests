package dev.testingsuite.rest;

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
import dev.testingsuite.rest.Dto.ChargeRequest;
import dev.testingsuite.rest.Dto.ChargeResponse;
import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** The seam the adapters call, without HTTP: routes, the answers the application gets, calls nobody wants. */
class RestExitsTest {
    private static final String CHARGE = RestExitRoute.exitPoint("exit:rest:payment", "POST /charge");
    private static final URI PAYMENT = URI.create("http://payment.local:9000/api");

    private final ScenarioRegistry registry = new ScenarioRegistry();
    private final RestExits exits = new RestExits(registry, TraceCarriers.w3c(), new ObjectMapper())
            .addRoute(new RestExitRoute(CHARGE, "POST", PAYMENT, "/charge"))
            .addRoute(new RestExitRoute("exit:rest:payment GET /charges/{orderId}", "GET", PAYMENT, "/charges/{orderId}"));

    private Scenario scenario() {
        return new Scenario(
                ScenarioConfig.defaults().withTimeout(Duration.ofSeconds(2)).withSettle(Duration.ofMillis(30)),
                TestId.random(),
                registry);
    }

    private Map<String, String> trace(Scenario scenario) {
        Map<String, String> headers = new HashMap<>();
        TraceCarriers.w3c().inject(scenario.getId(), headers);
        return headers;
    }

    private static URI charge() {
        return URI.create("http://payment.local:9000/api/charge");
    }

    @Test
    void a_request_to_a_declared_route_reaches_the_expectation_and_the_answer_goes_back_as_json() {
        try (Scenario scenario = scenario()) {
            new RestStub(scenario, CHARGE)
                    .receive(ChargeRequest.class, charge -> charge.amount() == 100)
                    .returns(new ChargeResponse("PAID", "r1"));

            RestRawResponse response = exits.handle("post", charge(), trace(scenario), "{\"orderId\":1,\"amount\":100}");
            scenario.awaitExpectations();

            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.getBody()).isEqualTo("{\"status\":\"PAID\",\"receipt\":\"r1\"}");
            assertThat(response.getHeaders()).containsEntry("Content-Type", "application/json");
        }
    }

    @Test
    void a_matched_expectation_without_an_answer_gives_an_empty_200() {
        try (Scenario scenario = scenario()) {
            new RestStub(scenario, CHARGE).receive(ChargeRequest.class);

            RestRawResponse response = exits.handle("POST", charge(), trace(scenario), "{\"orderId\":1,\"amount\":100}");
            scenario.awaitExpectations();

            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.getBody()).isNull();
        }
    }

    @Test
    void a_reply_with_status_headers_and_a_text_body_is_sent_as_is() {
        try (Scenario scenario = scenario()) {
            new RestStub(scenario, CHARGE).receive(ChargeRequest.class)
                    .respond(charge -> RestReply.status(404, "{\"error\":\"gone\"}").withHeader("X-Reason", "none"));

            RestRawResponse response = exits.handle("POST", charge(), trace(scenario), "{\"orderId\":1,\"amount\":100}");
            scenario.awaitExpectations();

            assertThat(response.getStatus()).isEqualTo(404);
            assertThat(response.getBody()).isEqualTo("{\"error\":\"gone\"}");
            assertThat(response.getHeaders()).containsEntry("X-Reason", "none").doesNotContainKey("Content-Type");
        }
    }

    @Test
    void a_request_no_expectation_wants_gets_a_501_and_fails_the_scenario() {
        try (Scenario scenario = scenario()) {
            new RestStub(scenario, CHARGE).receive(ChargeRequest.class, charge -> charge.amount() == 999);

            RestRawResponse response = exits.handle("POST", charge(), trace(scenario), "{\"orderId\":1,\"amount\":100}");

            assertThat(response.getStatus()).isEqualTo(501);
            assertThatThrownBy(scenario::awaitExpectations).isInstanceOfSatisfying(ScenarioFailure.class, failure ->
                    assertThat(failure.getProblems()).extracting(Problem::getKind).contains(ProblemKind.UNEXPECTED_CALL));
        }
    }

    @Test
    void a_request_to_a_place_no_route_declares_is_reported_by_method_and_url() {
        try (Scenario scenario = scenario()) {
            RestRawResponse response = exits.handle(
                    "DELETE", URI.create("http://other.local/things/1"), trace(scenario), null);

            assertThat(response.getStatus()).isEqualTo(501);
            assertThatThrownBy(scenario::awaitExpectations)
                    .hasMessageContaining("DELETE http://other.local/things/1");
        }
    }

    @Test
    void a_request_without_trace_context_belongs_to_no_scenario_and_is_kept_as_an_orphan() {
        RestRawResponse response = exits.handle("POST", charge(), Map.of(), "{}");

        assertThat(response.getStatus()).isEqualTo(501);
        assertThat(registry.orphans()).singleElement().satisfies(orphan -> {
            assertThat(orphan.getKind()).isEqualTo(OrphanKind.NO_CONTEXT);
            assertThat(orphan.getCall().getExitPoint()).isEqualTo(CHARGE);
        });
    }

    @Test
    void the_whole_request_is_available_with_path_variables_query_headers_and_body() {
        try (Scenario scenario = scenario()) {
            List<RestRequest> seen = new CopyOnWriteArrayList<>();
            new RestStub(scenario, "exit:rest:payment GET /charges/{orderId}")
                    .receiveRequest(request -> true)
                    .validate((request, view) -> seen.add(request));
            Map<String, String> headers = trace(scenario);
            headers.put("X-Source", "shop");

            exits.handle("GET", URI.create("http://payment.local:9000/api/charges/a%20b?x=1&x=2&y=p%20q"), headers, null);
            scenario.awaitExpectations();

            RestRequest request = seen.get(0);
            assertThat(request.getMethod()).isEqualTo("GET");
            assertThat(request.getPathVariables()).containsEntry("orderId", "a b");
            assertThat(request.query()).containsEntry("x", List.of("1", "2")).containsEntry("y", List.of("p q"));
            assertThat(request.query("x")).isEqualTo("1");
            assertThat(request.header("x-source")).isEqualTo("shop");
            assertThat(request.getBody()).isNull();
        }
    }

    @Test
    void the_body_can_be_taken_as_text() {
        try (Scenario scenario = scenario()) {
            List<String> seen = new CopyOnWriteArrayList<>();
            new RestStub(scenario, CHARGE).receive(String.class).validate((body, view) -> seen.add(body));

            exits.handle("POST", charge(), trace(scenario), "not json at all");
            scenario.awaitExpectations();

            assertThat(seen).containsExactly("not json at all");
        }
    }

    @Test
    void a_body_that_is_not_of_the_expected_shape_does_not_match() {
        try (Scenario scenario = scenario()) {
            new RestStub(scenario, CHARGE).receive(ChargeRequest.class);

            RestRawResponse response = exits.handle("POST", charge(), trace(scenario), "not json at all");

            assertThat(response.getStatus()).isEqualTo(501);
            assertThatThrownBy(scenario::awaitExpectations)
                    .hasMessageContaining("not json at all");
        }
    }
}
