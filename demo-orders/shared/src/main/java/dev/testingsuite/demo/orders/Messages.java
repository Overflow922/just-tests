package dev.testingsuite.demo.orders;

/**
 * What goes over the wire: the REST API, the payment service and the Kafka topics. Amounts are in minor units.
 *
 * <p>Immutable records, the canonical DTO: wrapper types (a field nobody sets is {@code null}, not a zero that looks
 * like a value) and nested objects. The tests copy them through the generated {@code Defaults} facade; nothing here
 * is written for the tests.
 */
public final class Messages {
    private Messages() {
    }

    public record Contact(String name, String email, String phone) {
    }

    public record Address(String street, String city, String zip, String country) {
    }

    /** {@code POST /orders} */
    public record OrderRequest(
            Long customerId,
            String sku,
            Integer quantity,
            Long amount,
            String currency,
            Contact contact,
            Address delivery,
            /* the invoice address, the delivery address if it is not given */ Address billing,
            String note,
            Boolean giftWrap,
            String promoCode) {
    }

    /** The order as the API returns it. */
    public record OrderView(Long id, Long customerId, String sku, Integer quantity, Long amount, String status) {
    }

    /** {@code POST /charge} of the payment service */
    public record ChargeRequest(
            Long orderId, Long amount, String currency, Contact payer, Address billing, String description) {
    }

    public record ChargeResponse(String status, String receipt) {
    }

    /** Published to {@code orders.events} once the order is paid. */
    public record OrderPlaced(
            Long orderId,
            Long customerId,
            String sku,
            Integer quantity,
            Long amount,
            String currency,
            Contact contact,
            Address delivery,
            String note,
            Boolean giftWrap,
            String promoCode) {
    }

    /** Consumed from {@code inventory.events}. */
    public record InventoryReserved(Long orderId) {
    }

    /** Published to {@code orders.confirmed}. */
    public record OrderConfirmed(Long orderId) {
    }
}
