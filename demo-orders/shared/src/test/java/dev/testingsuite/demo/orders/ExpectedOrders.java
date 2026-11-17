package dev.testingsuite.demo.orders;

import dev.testingsuite.demo.orders.Messages.ChargeRequest;
import dev.testingsuite.demo.orders.Messages.OrderPlaced;
import dev.testingsuite.demo.orders.Messages.OrderRequest;

/**
 * What the application is supposed to make of an order, said once, so every test compares dozens of fields in one
 * expression ({@code Matchers.like}). What the application makes up itself (the order id, the description) is left
 * null, and so it is not compared.
 */
final class ExpectedOrders {
    private ExpectedOrders() {
    }

    /** What the payment service is asked for. */
    static ChargeRequest chargeFor(OrderRequest request) {
        return new ChargeRequest(
                null, // the order id is the application's
                request.amount(),
                request.currency(),
                request.contact(),
                // the invoice goes to the delivery address unless the customer gave another one
                request.billing() != null ? request.billing() : request.delivery(),
                null); // so is the description
    }

    /** The event published when the order is paid. */
    static OrderPlaced placedFor(OrderRequest request) {
        return new OrderPlaced(
                null, // the order id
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
    }
}
