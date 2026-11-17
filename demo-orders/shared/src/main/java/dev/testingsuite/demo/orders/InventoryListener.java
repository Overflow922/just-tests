package dev.testingsuite.demo.orders;

import dev.testingsuite.demo.orders.Messages.InventoryReserved;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class InventoryListener {
    private final OrderService orders;

    InventoryListener(OrderService orders) {
        this.orders = orders;
    }

    @KafkaListener(topics = "${inventory.events.topic}")
    void onInventoryEvent(ConsumerRecord<String, String> record) {
        InventoryReserved event = Json.read(record.value(), InventoryReserved.class);
        Header header = record.headers().lastHeader(Trace.HEADER);
        String traceparent = header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
        orders.confirm(event.orderId(), traceparent);
    }
}
