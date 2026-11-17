package dev.testingsuite.demo.orders;

import static dev.testingsuite.demo.orders.ExpectedOrders.chargeFor;
import static dev.testingsuite.demo.orders.ExpectedOrders.placedFor;
import static dev.testingsuite.demo.orders.OrderDefaults.DELIVERY;
import static dev.testingsuite.demo.orders.OrderDefaults.ORDER;
import static dev.testingsuite.demo.orders.OrderDefaults.PLAIN_ORDER;
import static org.assertj.core.api.Assertions.assertThat;

import dev.testingsuite.core.Matchers;
import dev.testingsuite.core.UniqueIds;
import dev.testingsuite.demo.orders.Messages.ChargeResponse;
import dev.testingsuite.demo.orders.Messages.InventoryReserved;
import dev.testingsuite.demo.orders.Messages.OrderRequest;
import dev.testingsuite.demo.orders.Messages.OrderView;
import dev.testingsuite.demo.orders.generated.Defaults;
import dev.testingsuite.rest.Responses;
import dev.testingsuite.rest.RestReply;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

/** The order service from the outside: HTTP in, the payment service and Kafka out, the database as the result. */
class OrderFlowTest extends OrdersSuiteTest {

    @Test
    void a_paid_order_is_published_and_then_confirmed_when_the_inventory_reserves_it() {
        placeAndConfirm(ORDER);
    }

    /**
     * Every repetition is its own scenario, and they all run at the same time against the one running application.
     * Each has a customer of its own, so a call that reached the wrong scenario would not look like what it expects.
     */
    @RepeatedTest(16)
    void orders_placed_at_the_same_time_do_not_see_each_others_calls_and_records() {
        placeAndConfirm(Defaults.from(ORDER).customerId(UniqueIds.nextLong()).build());
    }

    @Test
    void an_order_to_another_city_is_published_with_that_city() {
        placeAndConfirm(Defaults.from(ORDER).withDelivery(a -> a.city("Rome").zip("00100").country("IT")).build());
    }

    private void placeAndConfirm(OrderRequest request) {
        List<Long> confirmed = new CopyOnWriteArrayList<>();

        // what the application asks the payment service: a dozen fields, compared in one expression
        payment.charge(Matchers.like(chargeFor(request)))
                .respond(charge -> RestReply.ok(new ChargeResponse("PAID", "receipt-" + charge.orderId())));
        // what it publishes: sixteen fields
        ordersEvents
                .placed(Matchers.like(placedFor(request)))
                .then(placed -> inventory.reservedCall(new InventoryReserved(placed.orderId())))
                // a call fired by a reaction answers too, and its answer is checked like any other
                .then(placed -> orders.get(placed.orderId())
                        .expect(Responses.ok())
                        .expect(Responses.body(order -> assertThat(order.status()).isIn("PAID", "CONFIRMED"))));
        confirmedEvents.confirmed().validate((event, view) -> confirmed.add(event.orderId()));

        OrderView created = orders.create(request)
                .expect(Responses.created())
                // what it answers: the order as it was asked for, with the id and the status of the application's making
                .expect(Responses.bodyLike(new OrderView(null, request.customerId(), request.sku(), request.quantity(), request.amount(), "PAID")))
                .execute()
                .body();
        scenario.awaitExpectations();

        assertThat(confirmed).containsExactly(created.id());
        assertThat(OrdersDb.statusOf(created.id())).contains("CONFIRMED");
        assertThat(OrdersDb.outboxRows("orders.confirmed", created.id())).isEqualTo(1);
    }

    @Test
    void the_invoice_goes_to_the_delivery_address_when_no_billing_address_is_given() {
        OrderRequest request = PLAIN_ORDER;
        payment.charge(Matchers.like(Defaults.from(chargeFor(request)).billing(DELIVERY).build()))
                .respond(charge -> RestReply.ok(new ChargeResponse("PAID", "receipt")));
        ordersEvents.placed(Matchers.like(placedFor(request)));

        orders.create(request).expect(Responses.created()).execute();
        scenario.awaitExpectations();
    }

    @Test
    void a_declined_payment_rejects_the_order_and_publishes_nothing() {
        payment.charge().respond(charge -> RestReply.ok(new ChargeResponse("DECLINED", null)));
        ordersEvents.placed().never();

        OrderView rejected = orders.create(Defaults.from(ORDER).sku("SKU-2").quantity(1).amount(900L).build())
                .expect(Responses.status(402))
                .execute()
                .body();
        scenario.awaitExpectations();

        assertThat(rejected.status()).isEqualTo("REJECTED");
        assertThat(OrdersDb.statusOf(rejected.id())).contains("REJECTED");
        assertThat(OrdersDb.outboxRows("orders.events", rejected.id())).isZero();
    }

    @Test
    void an_order_without_items_is_refused_before_the_payment_service_is_asked() {
        payment.charge().never();

        orders.create(Defaults.from(ORDER).quantity(0).build()).expect(Responses.badRequest()).execute();
        scenario.awaitExpectations();
    }

    @Test
    void an_unknown_order_is_not_found() {
        orders.get(UniqueIds.nextLong()).expect(Responses.notFound()).execute();
    }
}
