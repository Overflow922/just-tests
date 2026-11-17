package dev.testingsuite.demo.orders;

import dev.testingsuite.core.Scenario;
import dev.testingsuite.demo.orders.generated.ConfirmedEventsStub;
import dev.testingsuite.demo.orders.generated.InventoryDriver;
import dev.testingsuite.demo.orders.generated.OrdersDriver;
import dev.testingsuite.demo.orders.generated.OrdersEventsStub;
import dev.testingsuite.demo.orders.generated.PaymentStub;
import dev.testingsuite.junit5.TestingSuite;
import dev.testingsuite.spring.SpringSuite;

/**
 * What all tests of the order service share: the application and the participants that are put into the fields of
 * a test. The application starts once for the whole run. Its endpoints are in testing-suite/endpoints.yaml, and the
 * drivers and stubs below are generated from it (testing-suite:generate).
 */
@SpringSuite(application = OrdersApplication.class)
@TestingSuite
abstract class OrdersSuiteTest {
    Scenario scenario;

    // entry points
    OrdersDriver orders;
    InventoryDriver inventory;

    // exit points
    PaymentStub payment;
    OrdersEventsStub ordersEvents;
    ConfirmedEventsStub confirmedEvents;
}
