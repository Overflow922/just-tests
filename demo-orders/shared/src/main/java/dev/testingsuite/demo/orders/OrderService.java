package dev.testingsuite.demo.orders;

import dev.testingsuite.demo.orders.Messages.ChargeRequest;
import dev.testingsuite.demo.orders.Messages.ChargeResponse;
import dev.testingsuite.demo.orders.Messages.OrderConfirmed;
import dev.testingsuite.demo.orders.Messages.OrderPlaced;
import dev.testingsuite.demo.orders.Messages.OrderRequest;
import dev.testingsuite.demo.orders.Messages.OrderView;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class OrderService {
    private final OrderRepository orders;
    private final PaymentClient payments;
    private final TransactionTemplate transaction;
    private final String ordersTopic;
    private final String confirmedTopic;

    OrderService(
            OrderRepository orders,
            PaymentClient payments,
            TransactionTemplate transaction,
            @Value("${orders.events.topic}") String ordersTopic,
            @Value("${orders.confirmed.topic}") String confirmedTopic) {
        this.orders = orders;
        this.payments = payments;
        this.transaction = transaction;
        this.ordersTopic = ordersTopic;
        this.confirmedTopic = confirmedTopic;
    }

    OrderView place(OrderRequest request) {
        long id = orders.nextId();
        orders.insert(id, request);

        ChargeResponse charge = payments.charge(new ChargeRequest(
                id,
                request.amount(),
                request.currency(),
                request.contact(),
                // the invoice goes to the delivery address unless the customer gave another one
                request.billing() != null ? request.billing() : request.delivery(),
                "Order " + id));
        if (charge == null || !"PAID".equals(charge.status())) {
            orders.setStatus(id, "REJECTED");
            return orders.find(id).orElseThrow();
        }

        OrderPlaced placed = new OrderPlaced(
                id,
                request.customerId(),
                request.sku(),
                request.quantity(),
                request.amount(),
                request.currency(),
                request.contact(),
                request.delivery(),
                request.note(),
                request.giftWrap(),
                request.promoCode());
        transaction.executeWithoutResult(status -> {
            orders.setStatus(id, "PAID");
            orders.addToOutbox(ordersTopic, String.valueOf(id), Json.write(placed), Trace.current());
        });
        return orders.find(id).orElseThrow();
    }

    /** The inventory reserved the goods: the order is confirmed, and the rest of the system is told. */
    void confirm(long id, String traceparent) {
        transaction.executeWithoutResult(status -> {
            orders.setStatus(id, "CONFIRMED");
            orders.addToOutbox(confirmedTopic, String.valueOf(id), Json.write(new OrderConfirmed(id)), traceparent);
        });
    }

    Optional<OrderView> find(long id) {
        return orders.find(id);
    }
}
