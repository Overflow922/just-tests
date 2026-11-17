package dev.testingsuite.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.testingsuite.core.EntryCallException;
import dev.testingsuite.core.ExitCall;
import dev.testingsuite.core.Matchers;
import dev.testingsuite.core.Problem;
import dev.testingsuite.core.ProblemKind;
import dev.testingsuite.core.Scenario;
import dev.testingsuite.core.ScenarioConfig;
import dev.testingsuite.core.ScenarioFailure;
import dev.testingsuite.core.ScenarioRegistry;
import dev.testingsuite.core.TestId;
import dev.testingsuite.core.TraceCarriers;
import dev.testingsuite.rest.Dto.Echo;
import dev.testingsuite.rest.Dto.Order;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** What the driver puts on the wire and how it reads the answer, looked at through an echo endpoint. */
@Timeout(60)
class RestCallTest {
    private final ScenarioRegistry registry = new ScenarioRegistry();
    private final ObjectMapper mapper = new ObjectMapper();
    private FakeShopApp app;
    private Scenario scenario;
    private RestDriver driver;

    @BeforeEach
    void start() throws Exception {
        app = new FakeShopApp(new RestExits(registry, TraceCarriers.w3c(), mapper), mapper);
        scenario = new Scenario(
                ScenarioConfig.defaults().withTimeout(Duration.ofSeconds(10)).withSettle(Duration.ofMillis(50)),
                TestId.random(),
                registry);
        driver = new RestDriver(scenario, new RestTransport(app::baseUri, TraceCarriers.w3c(), mapper));
    }

    @AfterEach
    void stop() {
        scenario.close();
        app.close();
    }

    @Test
    void the_request_carries_path_query_headers_body_and_the_test_id() {
        Echo echo = driver.call(HttpMethod.POST, "/echo/users/{name}/orders/{id}", Echo.class)
                .path("name", "a b/c")
                .path("id", 42)
                .query("q", "x y")
                .query("skipped", null)
                .header("X-Custom", "1")
                .body(new Order(7L, "book", 2))
                .expect(Responses.ok())
                .execute()
                .body();

        assertThat(echo.method()).isEqualTo("POST");
        assertThat(echo.path()).isEqualTo("/echo/users/a%20b%2Fc/orders/42");
        assertThat(echo.query()).isEqualTo("q=x+y");
        assertThat(echo.headers()).containsEntry("x-custom", "1")
                .containsEntry("content-type", "application/json")
                .containsEntry("accept", "application/json");
        assertThat(echo.body()).isEqualTo("{\"id\":7,\"sku\":\"book\",\"quantity\":2}");
        assertThat(TraceCarriers.w3c().extract(echo.headers())).isEqualTo(scenario.getId());
    }

    @Test
    void a_request_without_a_body_sends_none_and_no_content_type() {
        Echo echo = driver.call(HttpMethod.GET, "/echo/ping", Echo.class).execute().body();

        assertThat(echo.body()).isEmpty();
        assertThat(echo.headers()).doesNotContainKey("content-type");
    }

    @Test
    void the_request_body_is_available_to_validators_as_the_request_of_the_scenario() {
        Order order = new Order(7L, "book", 2);

        driver.call(HttpMethod.POST, "/echo/x", Echo.class).body(order).execute();

        assertThat(scenario.input(Order.class)).isEqualTo(order);
    }

    @Test
    void an_unset_path_variable_is_reported_by_name() {
        assertThatThrownBy(() -> driver.call(HttpMethod.GET, "/echo/{missing}/x", Echo.class).execute())
                .isInstanceOf(EntryCallException.class)
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("Path variable(s) [{missing}] of 'GET /echo/{missing}/x' were not set");
    }

    @Test
    void a_status_other_than_expected_fails_with_the_status_and_the_response_body() {
        assertThat(driver.call(HttpMethod.GET, "/echo/x?status=404", Echo.class).expect(Responses.notFound()).execute().getStatus())
                .isEqualTo(404);

        assertThatThrownBy(() -> driver.call(HttpMethod.GET, "/echo/x?status=404", Echo.class).expect(Responses.ok()).execute())
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Expected HTTP status 200 but got 404")
                .hasMessageContaining("\"path\":\"/echo/x\"");
    }

    @Test
    void checks_can_be_combined_and_look_at_the_converted_body() {
        List<String> seen = new java.util.ArrayList<>();

        driver.call(HttpMethod.GET, "/echo/x", Echo.class)
                .expect(Responses.<Echo>ok().and(Responses.body(echo -> seen.add(echo.method()))))
                .execute();

        assertThat(seen).containsExactly("GET");
        assertThatThrownBy(() -> driver.call(HttpMethod.GET, "/echo/x", Echo.class)
                        .expect(Responses.<Echo>created().and(Responses.body(echo -> seen.add("not reached"))))
                        .execute())
                .isInstanceOf(AssertionError.class);
        assertThat(seen).hasSize(1);
    }

    @Test
    void a_generic_response_type_is_converted_through_a_type_reference() {
        List<Order> orders = driver.call(HttpMethod.GET, "/echo/list", new TypeReference<List<Order>>() { })
                .execute()
                .body();

        assertThat(orders).extracting(Order::id).containsExactly(1L, 2L);
    }

    @Test
    void a_call_fired_by_a_reaction_carries_its_checks_with_it() throws Exception {
        List<String> seen = new java.util.ArrayList<>();
        scenario.expect("trigger", String.class, Matchers.any())
                .then(driver.call(HttpMethod.GET, "/echo/x", Echo.class)
                        .expect(Responses.<Echo>ok().and(Responses.body(echo -> seen.add(echo.method()))))
                        .expect(Responses.created()));
        Thread application = new Thread(() -> registry.dispatch(scenario.getId(), new ExitCall("trigger", "go")));
        application.start();
        application.join();

        assertThatThrownBy(scenario::awaitExpectations)
                .isInstanceOfSatisfying(ScenarioFailure.class, failure -> {
                    // the first check passed and saw the body, the second one is the rejection
                    assertThat(failure.getProblems()).extracting(Problem::getKind).containsExactly(ProblemKind.RESPONSE_REJECTED);
                    assertThat(failure.getMessage()).contains("Expected HTTP status 201 but got 200", "GET /echo/x");
                });
        assertThat(seen).containsExactly("GET");
    }

    @Test
    void a_call_without_a_response_type_checks_the_status_of_an_empty_answer() {
        RestResponse<Void> response = driver.call(HttpMethod.GET, "/echo/empty").expect(Responses.noContent()).execute();

        assertThat(response.getRawBody()).isEmpty();
        assertThat(response.isSuccessful()).isTrue();
        assertThatThrownBy(response::body).isInstanceOf(IllegalStateException.class).hasMessageContaining("No response type");
    }

    @Test
    void a_body_that_is_not_of_the_declared_type_is_reported_with_the_body() {
        RestResponse<Order> response = driver.call(HttpMethod.GET, "/echo/x", Order.class).execute();

        assertThatThrownBy(response::body)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("is not a")
                .hasMessageContaining("\"path\":\"/echo/x\"");
    }

    @Test
    void response_header_names_are_case_insensitive() {
        RestResponse<Echo> response = driver.call(HttpMethod.GET, "/echo/x", Echo.class).execute();

        assertThat(response.header("content-TYPE")).isEqualTo("application/json");
    }
}
