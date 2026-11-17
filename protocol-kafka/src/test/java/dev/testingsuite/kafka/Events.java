package dev.testingsuite.kafka;

/** DTOs standing in for the application's message classes. */
public final class Events {
    private Events() {
    }

    public record CreateOrder(Long id, int quantity) {
    }

    public record OrderEvent(Long orderId, String status) {
    }

    public record PaymentEvent(String paymentId) {
    }

    public record StockReserved(Long orderId) {
    }

    public record OrderConfirmed(Long orderId) {
    }
}
