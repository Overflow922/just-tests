package dev.testingsuite.core;

/** Test DTO standing in for an immutable event class of the application: no setters at all. */
public record OrderEvent(Long orderId, int quantity, String status) {
}
