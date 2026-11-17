package dev.testingsuite.demo.orders;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * A small order service written the way such services usually are, with nothing in it for the sake of testing:
 * <pre>
 *   POST /orders ──► charges the payment service (REST) ──► order + outbox row in one transaction
 *   outbox relay ──► Kafka "orders.events"
 *   Kafka "inventory.events" ──► marks the order confirmed ──► outbox ──► Kafka "orders.confirmed"
 * </pre>
 * The one thing it does that the framework relies on is to pass the {@code traceparent} on: from the request to the
 * payment call, into the outbox row, and from a consumed record into the next one it produces. See {@link Trace}.
 */
@SpringBootApplication
@EnableScheduling
public class OrdersApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrdersApplication.class, args);
    }
}
