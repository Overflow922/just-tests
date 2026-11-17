package dev.testingsuite.tooling.sample;

import java.util.List;
import java.util.Map;

/** DTOs of an application the generator is tested with: written the ways real ones are. */
public final class Shop {
    private Shop() {
    }

    public record Address(String street, String city) {
    }

    public record Item(String sku, int quantity) {
    }

    public record Order(Long id, String customer, Address delivery, List<Item> items, Map<String, String> tags, boolean express) {
    }

    public record Created(Long id, String status) {
    }

    /** An OpenAPI Generator style bean. */
    public static class Payment {
        private Long orderId;
        private Address billing;

        public Long getOrderId() {
            return orderId;
        }

        public void setOrderId(Long orderId) {
            this.orderId = orderId;
        }

        public Address getBilling() {
            return billing;
        }

        public void setBilling(Address billing) {
            this.billing = billing;
        }
    }

    public record Placed(Long orderId) {
    }

    /** Two classes of one simple name: the copy facade must tell them apart. */
    public static final class Legacy {
        private Legacy() {
        }

        public record Address(String line) {
        }
    }

    public record Migration(Address current, Legacy.Address old) {
    }
}
