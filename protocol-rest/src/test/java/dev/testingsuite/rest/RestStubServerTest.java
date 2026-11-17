package dev.testingsuite.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.testingsuite.core.Scenario;
import dev.testingsuite.core.ScenarioConfig;
import dev.testingsuite.core.ScenarioRegistry;
import dev.testingsuite.core.TestId;
import dev.testingsuite.core.TraceCarriers;
import dev.testingsuite.rest.Dto.ChargeRequest;
import dev.testingsuite.rest.Dto.ChargeResponse;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** A real HTTP client talks to the stub server the way the application's client would. */
@Timeout(60)
class RestStubServerTest {
    private static final String CHARGE = RestExitRoute.exitPoint("exit:rest:payment", "POST /charge");

    private final ScenarioRegistry registry = new ScenarioRegistry();
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient client = HttpClient.newHttpClient();
    private RestExits exits;
    private RestStubServer server;

    @BeforeEach
    void start() {
        exits = new RestExits(registry, TraceCarriers.w3c(), mapper);
        server = new RestStubServer(exits);
        exits.addRoute(new RestExitRoute(CHARGE, "POST", server.baseUri("/payment"), "/charge"));
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private Scenario scenario() {
        return new Scenario(
                ScenarioConfig.defaults().withTimeout(Duration.ofSeconds(5)).withSettle(Duration.ofMillis(30)),
                TestId.random(),
                registry);
    }

    private HttpRequest.Builder post(String path, Scenario scenario, String body) {
        Map<String, String> trace = new HashMap<>();
        if (scenario != null) {
            TraceCarriers.w3c().inject(scenario.getId(), trace);
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(server.baseUri(path).toString()))
                .POST(HttpRequest.BodyPublishers.ofString(body));
        trace.forEach(request::header);
        return request;
    }

    @Test
    void a_request_from_a_real_client_reaches_the_expectation_and_the_answer_comes_back() throws Exception {
        try (Scenario scenario = scenario()) {
            new RestStub(scenario, CHARGE)
                    .receive(ChargeRequest.class, charge -> charge.amount() == 200)
                    .respond(charge -> RestReply.ok(new ChargeResponse("PAID", "r-" + charge.orderId())));

            HttpResponse<String> response = client.send(
                    post("/payment/charge", scenario, "{\"orderId\":7,\"amount\":200}").build(),
                    HttpResponse.BodyHandlers.ofString());
            scenario.awaitExpectations();

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).isEqualTo("{\"status\":\"PAID\",\"receipt\":\"r-7\"}");
            assertThat(response.headers().firstValue("content-type")).contains("application/json");
        }
    }

    @Test
    void a_reply_without_a_body_is_sent_without_one() throws Exception {
        try (Scenario scenario = scenario()) {
            new RestStub(scenario, CHARGE).receive(ChargeRequest.class).respond(charge -> RestReply.status(204));

            HttpResponse<String> response = client.send(
                    post("/payment/charge", scenario, "{\"orderId\":7,\"amount\":200}").build(),
                    HttpResponse.BodyHandlers.ofString());
            scenario.awaitExpectations();

            assertThat(response.statusCode()).isEqualTo(204);
            assertThat(response.body()).isEmpty();
        }
    }

    @Test
    void a_path_no_route_declares_gets_a_501() throws Exception {
        try (Scenario scenario = scenario()) {
            HttpResponse<String> response = client.send(
                    post("/elsewhere/charge", scenario, "{}").build(), HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode()).isEqualTo(501);
            assertThat(response.body()).contains("/elsewhere/charge");
        }
    }

    @Test
    void a_request_without_trace_context_gets_a_501_and_is_kept_as_an_orphan() throws Exception {
        HttpResponse<String> response = client.send(
                post("/payment/charge", null, "{\"orderId\":7,\"amount\":200}").build(), HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(501);
        assertThat(registry.orphans()).hasSize(1);
    }

    @Test
    void a_large_body_arrives_whole() throws Exception {
        try (Scenario scenario = scenario()) {
            int[] length = new int[1];
            new RestStub(scenario, CHARGE).receive(String.class).validate((body, view) -> length[0] = body.length());
            String big = "{\"orderId\":7,\"note\":\"" + "x".repeat(2_000_000) + "\"}";

            HttpResponse<String> response = client.send(post("/payment/charge", scenario, big).build(), HttpResponse.BodyHandlers.ofString());
            scenario.awaitExpectations();

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(length[0]).isEqualTo(big.length());
        }
    }
}
