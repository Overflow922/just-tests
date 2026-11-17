package dev.testingsuite.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;

class PathTemplateTest {

    @Test
    void variables_are_taken_from_the_path_and_decoded() {
        PathTemplate template = new PathTemplate("/users/{id}/orders/{orderId}");

        assertThat(template.match("/users/7/orders/a%20b")).containsEntry("id", "7").containsEntry("orderId", "a b");
    }

    @Test
    void a_plus_in_a_path_is_a_plus() {
        assertThat(new PathTemplate("/tags/{tag}").match("/tags/c++")).containsEntry("tag", "c++");
    }

    @Test
    void a_trailing_slash_does_not_matter() {
        assertThat(new PathTemplate("/charge").match("/charge/")).isNotNull();
    }

    @Test
    void a_path_with_other_segments_does_not_match() {
        PathTemplate template = new PathTemplate("/users/{id}");

        assertThat(template.match("/users")).isNull();
        assertThat(template.match("/users/7/orders")).isNull();
        assertThat(template.match("/people/7")).isNull();
    }

    @Test
    void characters_that_mean_something_in_a_pattern_are_taken_literally() {
        PathTemplate template = new PathTemplate("/v1.0/items(special)");

        assertThat(template.match("/v1.0/items(special)")).isNotNull();
        assertThat(template.match("/v1x0/items(special)")).isNull();
    }

    @Test
    void a_route_matches_by_method_host_port_and_base_path() {
        RestExitRoute route = new RestExitRoute("p", "POST", URI.create("http://payment.local:9000/api/"), "/charge");

        assertThat(route.match("POST", URI.create("http://payment.local:9000/api/charge?x=1"))).isNotNull();
        assertThat(route.match("post", URI.create("http://PAYMENT.local:9000/api/charge"))).isNotNull();
        assertThat(route.match("GET", URI.create("http://payment.local:9000/api/charge"))).isNull();
        assertThat(route.match("POST", URI.create("http://payment.local:9001/api/charge"))).isNull();
        assertThat(route.match("POST", URI.create("http://other.local:9000/api/charge"))).isNull();
        assertThat(route.match("POST", URI.create("http://payment.local:9000/charge"))).isNull();
        assertThat(route.match("POST", URI.create("http://payment.local:9000/apiv2/charge"))).isNull();
    }

    @Test
    void default_ports_are_understood() {
        RestExitRoute https = new RestExitRoute("p", "GET", URI.create("https://payment.local/api"), "/ping");
        RestExitRoute http = new RestExitRoute("p", "GET", URI.create("http://payment.local:80"), "/ping");

        assertThat(https.match("GET", URI.create("https://payment.local:443/api/ping"))).isNotNull();
        assertThat(http.match("GET", URI.create("http://payment.local/ping"))).isNotNull();
        assertThat(https.match("GET", URI.create("http://payment.local/api/ping"))).isNull();
    }
}
