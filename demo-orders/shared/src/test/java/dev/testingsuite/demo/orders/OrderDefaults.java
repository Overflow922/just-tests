package dev.testingsuite.demo.orders;

import dev.testingsuite.demo.orders.Messages.Address;
import dev.testingsuite.demo.orders.Messages.Contact;
import dev.testingsuite.demo.orders.Messages.OrderRequest;
import dev.testingsuite.demo.orders.generated.Defaults;

/**
 * The default objects of the order tests, all in one place: ordinary DTOs. A test takes one and changes only what it
 * is about, through the generated copy facade:
 *
 * <pre>{@code
 * OrderRequest empty = Defaults.from(ORDER).quantity(0).build();
 * OrderRequest toRome = Defaults.from(ORDER).withDelivery(a -> a.city("Rome").zip("00100")).build();
 * }</pre>
 *
 * Every {@code build()} makes a new deep copy, so a change made by one test is never seen by another, also when they
 * run at the same time. A value that must differ between tests (an id with a unique constraint, say) is set by the
 * test: {@code Defaults.from(ORDER).customerId(UniqueIds.nextLong()).build()}.
 */
final class OrderDefaults {
    private OrderDefaults() {
    }

    static final Contact CONTACT = new Contact("Ann Lee", "ann.lee@example.com", "+33 1 23 45 67 89");

    static final Address DELIVERY = new Address("1 Main Street", "Paris", "75001", "FR");

    static final Address BILLING = new Address("8 Office Park", "Lyon", "69002", "FR");

    /** A paid order: everything filled in, the way a real client sends it. */
    static final OrderRequest ORDER = new OrderRequest(
            1_001L, // customerId
            "SKU-1",
            2, // quantity
            4_500L, // amount, in cents
            "EUR",
            CONTACT,
            DELIVERY,
            BILLING,
            "leave at the door", // note
            true, // giftWrap
            "SPRING"); // promoCode

    /** The smallest order the API takes: no note, no gift wrap, no promo code, the invoice to the delivery address. */
    static final OrderRequest PLAIN_ORDER = Defaults.from(ORDER).note(null).giftWrap(false).promoCode(null).billing(null).build();
}
