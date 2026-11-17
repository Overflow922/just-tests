package dev.testingsuite.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.testingsuite.rest.Dto.ChargeRequest;
import dev.testingsuite.rest.Dto.ChargeResponse;
import dev.testingsuite.rest.Dto.Echo;
import dev.testingsuite.rest.Dto.Order;
import dev.testingsuite.rest.Dto.OrderCreated;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A tiny stand-in for the application under test: a real HTTP server, no framework.
 *
 * <ul>
 *   <li>{@code POST /orders} charges the payment service ({@code POST /charge}) and answers 201;
 *   <li>{@code GET /orders/{id}} asks the payment service ({@code GET /charges/{id}?currency=EUR});
 *   <li>{@code /echo/...} answers with what it received, to look at what the driver sent.
 * </ul>
 *
 * It does what the framework asks of every application: it carries the trace context of the incoming
 * request into the calls it makes.
 */
final class FakeShopApp implements AutoCloseable {
    static final URI PAYMENT = URI.create("http://payment.local:9000/api");

    private final ObjectMapper mapper;
    private final RestExits exits;
    private final ExecutorService threads = Executors.newFixedThreadPool(16);
    private final HttpServer server;

    FakeShopApp(RestExits exits, ObjectMapper mapper) throws IOException {
        this.exits = exits;
        this.mapper = mapper;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(threads);
        server.createContext("/orders", this::orders);
        server.createContext("/echo", this::echo);
        server.start();
    }

    URI baseUri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private void orders(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getRawPath();
            if (exchange.getRequestMethod().equals("POST") && path.equals("/orders")) {
                create(exchange);
            } else if (exchange.getRequestMethod().equals("GET") && path.startsWith("/orders/")) {
                get(exchange, path.substring("/orders/".length()));
            } else {
                reply(exchange, 404, "");
            }
        } catch (Exception e) {
            reply(exchange, 500, "application error: " + e);
        }
    }

    private void create(HttpExchange exchange) throws IOException {
        Order order = mapper.readValue(exchange.getRequestBody(), Order.class);
        String charge = mapper.writeValueAsString(new ChargeRequest(order.id(), order.quantity() * 100));

        RestRawResponse payment = exits.handle("POST", URI.create(PAYMENT + "/charge"), trace(exchange), charge);

        if (payment.getStatus() != 200) {
            reply(exchange, 502, "payment answered " + payment.getStatus() + ": " + payment.getBody());
            return;
        }
        ChargeResponse paid = mapper.readValue(payment.getBody(), ChargeResponse.class);
        reply(exchange, 201, mapper.writeValueAsString(new OrderCreated(order.id(), paid.status(), paid.receipt())));
    }

    private void get(HttpExchange exchange, String id) throws IOException {
        RestRawResponse payment =
                exits.handle("GET", URI.create(PAYMENT + "/charges/" + id + "?currency=EUR"), trace(exchange), null);

        if (payment.getStatus() != 200) {
            reply(exchange, 502, "payment answered " + payment.getStatus() + ": " + payment.getBody());
            return;
        }
        ChargeResponse paid = mapper.readValue(payment.getBody(), ChargeResponse.class);
        reply(exchange, 200, mapper.writeValueAsString(new OrderCreated(Long.parseLong(id), paid.status(), paid.receipt())));
    }

    private void echo(HttpExchange exchange) throws IOException {
        URI uri = exchange.getRequestURI();
        String path = uri.getRawPath();
        if (path.endsWith("/empty")) {
            reply(exchange, 204, "");
            return;
        }
        if (path.endsWith("/list")) {
            reply(exchange, 200, mapper.writeValueAsString(List.of(new Order(1L, "a", 1), new Order(2L, "b", 2))));
            return;
        }
        Map<String, String> headers = new TreeMap<>();
        exchange.getRequestHeaders().forEach((name, values) -> headers.put(name.toLowerCase(Locale.ROOT), values.get(0)));
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Echo echo = new Echo(exchange.getRequestMethod(), path, uri.getRawQuery(), headers, body);
        reply(exchange, statusRequestedBy(uri.getRawQuery()), mapper.writeValueAsString(echo));
    }

    private static int statusRequestedBy(String rawQuery) {
        if (rawQuery != null) {
            for (String pair : rawQuery.split("&")) {
                if (pair.startsWith("status=")) {
                    return Integer.parseInt(pair.substring("status=".length()));
                }
            }
        }
        return 200;
    }

    /** What every application has to do: carry the trace context into outgoing calls. */
    private static Map<String, String> trace(HttpExchange exchange) {
        String traceparent = exchange.getRequestHeaders().getFirst("traceparent");
        return traceparent == null ? Map.of() : Map.of("traceparent", traceparent);
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        if (bytes.length == 0) {
            exchange.sendResponseHeaders(status, -1);
        } else {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }
}
