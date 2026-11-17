package dev.testingsuite.demo.orders;

import dev.testingsuite.demo.orders.Messages.OrderRequest;
import dev.testingsuite.demo.orders.Messages.OrderView;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class OrderRepository {
    private final JdbcClient jdbc;

    OrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    long nextId() {
        return jdbc.sql("select next value for order_seq").query(Long.class).single();
    }

    void insert(long id, OrderRequest request) {
        jdbc.sql("insert into orders (id, customer_id, sku, quantity, amount, status) values (?, ?, ?, ?, ?, 'NEW')")
                .params(id, request.customerId(), request.sku(), request.quantity(), request.amount())
                .update();
    }

    void setStatus(long id, String status) {
        jdbc.sql("update orders set status = ? where id = ?").params(status, id).update();
    }

    Optional<OrderView> find(long id) {
        return jdbc.sql("select id, customer_id, sku, quantity, amount, status from orders where id = ?")
                .param(id)
                .query((rs, row) -> new OrderView(
                        rs.getLong("id"),
                        rs.getLong("customer_id"),
                        rs.getString("sku"),
                        rs.getInt("quantity"),
                        rs.getLong("amount"),
                        rs.getString("status")))
                .optional();
    }

    // --- the outbox: records that must be published, written in the transaction of the change that caused them ---

    void addToOutbox(String topic, String key, String payload, String traceparent) {
        jdbc.sql("insert into outbox (topic, msg_key, payload, traceparent, sent) values (?, ?, ?, ?, false)")
                .params(topic, key, payload, traceparent)
                .update();
    }

    List<OutboxRow> unsent() {
        return jdbc.sql("select id, topic, msg_key, payload, traceparent from outbox where sent = false order by id")
                .query((rs, row) -> new OutboxRow(
                        rs.getLong("id"),
                        rs.getString("topic"),
                        rs.getString("msg_key"),
                        rs.getString("payload"),
                        rs.getString("traceparent")))
                .list();
    }

    void markSent(long outboxId) {
        jdbc.sql("update outbox set sent = true where id = ?").param(outboxId).update();
    }

    record OutboxRow(long id, String topic, String key, String payload, String traceparent) {
    }
}
