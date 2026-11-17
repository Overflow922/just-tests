package dev.testingsuite.rest;

import dev.testingsuite.core.Scenario;
import dev.testingsuite.rest.Dto.Order;
import dev.testingsuite.rest.Dto.OrderCreated;

/** What a generated driver looks like: one method per endpoint of the application. */
final class OrdersDriver extends RestDriver {
    OrdersDriver(Scenario scenario, RestTransport transport) {
        super(scenario, transport);
    }

    RestCall<OrderCreated> create(Order order) {
        return call(HttpMethod.POST, "/orders", OrderCreated.class).body(order);
    }

    RestCall<OrderCreated> get(long id) {
        return call(HttpMethod.GET, "/orders/{id}", OrderCreated.class).path("id", id);
    }
}
