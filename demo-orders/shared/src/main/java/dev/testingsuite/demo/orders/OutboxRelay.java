package dev.testingsuite.demo.orders;

import dev.testingsuite.demo.orders.OrderRepository.OutboxRow;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Publishes the outbox rows, on a thread of its own, some time after the request that wrote them has returned.
 * The trace context cannot travel on the thread here, so it travels in the row.
 */
@Component
class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OrderRepository outbox;
    private final KafkaTemplate<String, String> kafka;

    OutboxRelay(OrderRepository outbox, KafkaTemplate<String, String> kafka) {
        this.outbox = outbox;
        this.kafka = kafka;
    }

    @Scheduled(fixedDelay = 20)
    void relay() {
        for (OutboxRow row : outbox.unsent()) {
            try {
                ProducerRecord<String, String> record = new ProducerRecord<>(row.topic(), row.key(), row.payload());
                if (row.traceparent() != null) {
                    record.headers().add(Trace.HEADER, row.traceparent().getBytes(StandardCharsets.UTF_8));
                }
                kafka.send(record).get(10, TimeUnit.SECONDS);
                outbox.markSent(row.id());
            } catch (Exception e) {
                log.warn("Outbox row {} was not published, it will be retried", row.id(), e);
            }
        }
    }
}
