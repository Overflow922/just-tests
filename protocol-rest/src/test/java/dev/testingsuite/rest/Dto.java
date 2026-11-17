package dev.testingsuite.rest;

import java.util.Map;

/** DTOs standing in for the application's classes. */
public final class Dto {
    private Dto() {
    }

    public record Order(Long id, String sku, int quantity) {
    }

    public record OrderCreated(Long id, String status, String receipt) {
    }

    public record ChargeRequest(Long orderId, int amount) {
    }

    public record ChargeResponse(String status, String receipt) {
    }

    /** What the echo endpoint saw of the request it received. */
    public record Echo(String method, String path, String query, Map<String, String> headers, String body) {
    }
}
