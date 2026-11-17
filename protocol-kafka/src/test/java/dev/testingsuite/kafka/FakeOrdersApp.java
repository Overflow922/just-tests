package dev.testingsuite.kafka;

import dev.testingsuite.kafka.Events.CreateOrder;
import dev.testingsuite.kafka.Events.OrderConfirmed;
import dev.testingsuite.kafka.Events.OrderEvent;
import dev.testingsuite.kafka.Events.StockReserved;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A tiny stand-in for the application under test, without any framework.
 *
 * <ul>
 *   <li>a new order is acknowledged at once, and the "outbox" publishes the event 20 ms later from another thread;
 *   <li>a stock reservation confirms the order.
 * </ul>
 *
 * It does what the framework asks of every application: it carries the trace context of the incoming
 * message into everything it publishes.
 */
final class FakeOrdersApp implements AutoCloseable {
    private final AtomicInteger threadNumber = new AtomicInteger();
    private final ExecutorService threads =
            Executors.newFixedThreadPool(4, r -> new Thread(r, "app-" + threadNumber.incrementAndGet()));
    private final KafkaExits exits;

    FakeOrdersApp(KafkaExits exits) {
        this.exits = exits;
    }

    /** The adapter side of the entry: hands the record to the application on one of its own threads. */
    KafkaEntry listener() {
        return message -> {
            CompletableFuture<Void> processed = new CompletableFuture<>();
            threads.execute(() -> {
                try {
                    handle(message);
                    processed.complete(null);
                } catch (Throwable t) {
                    processed.completeExceptionally(t);
                }
            });
            return processed;
        };
    }

    private void handle(KafkaMessage message) {
        Map<String, String> trace = message.getHeaders();
        switch (message.getTopic()) {
            case "orders.commands" -> {
                CreateOrder command = (CreateOrder) message.getValue();
                threads.execute(() -> {
                    sleep(20);
                    exits.publish("orders.events", command.id(), new OrderEvent(command.id(), "CREATED"), trace);
                });
            }
            case "inventory.replies" -> {
                StockReserved reserved = (StockReserved) message.getValue();
                exits.publish("orders.confirmed", reserved.orderId(), new OrderConfirmed(reserved.orderId()), trace);
            }
            default -> throw new IllegalStateException("no listener for " + message.getTopic());
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        threads.shutdownNow();
    }
}
