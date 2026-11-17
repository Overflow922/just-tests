package dev.testingsuite.core.copy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Written in Java on purpose: the DTOs below are written the ways Java DTOs are written in practice, and the
 * calls to {@link Changes} are the ones a generated copy facade makes.
 */
class CopyTest {

    // ---------------------------------------------------------------- DTOs, one per way of writing them

    /** A record: the canonical immutable DTO. */
    record Address(String city, String zip) {
    }

    /** An OpenAPI Generator model: a mutable bean with fluent setters and classic setters. */
    static class Pet {
        private String name;
        private Integer age;
        private List<String> tags = new ArrayList<>();

        public Pet name(String name) {
            this.name = name;
            return this;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }

        public Pet age(Integer age) {
            this.age = age;
            return this;
        }

        public Integer getAge() {
            return age;
        }

        public List<String> getTags() {
            return tags;
        }

        public void setTags(List<String> tags) {
            this.tags = tags;
        }
    }

    /** What Lombok {@code @Value @Builder} generates: final fields, a private constructor, a builder. */
    static final class Invoice {
        private final String number;
        private final BigDecimal total;
        private final Address billing;
        private final List<Pet> pets;

        private Invoice(String number, BigDecimal total, Address billing, List<Pet> pets) {
            this.number = number;
            this.total = total;
            this.billing = billing;
            this.pets = pets;
        }

        static Builder builder() {
            return new Builder();
        }

        String number() {
            return number;
        }

        BigDecimal total() {
            return total;
        }

        Address billing() {
            return billing;
        }

        List<Pet> pets() {
            return pets;
        }

        public static final class Builder {
            private String number;
            private BigDecimal total;
            private Address billing;
            private List<Pet> pets;

            public Builder number(String number) {
                this.number = number;
                return this;
            }

            public Builder total(BigDecimal total) {
                this.total = total;
                return this;
            }

            public Builder billing(Address billing) {
                this.billing = billing;
                return this;
            }

            public Builder pets(List<Pet> pets) {
                this.pets = pets;
                return this;
            }

            public Invoice build() {
                return new Invoice(number, total, billing, pets);
            }
        }
    }

    /** A hand-written immutable class: final fields and a constructor that takes them all (compiled with -parameters). */
    static final class Money {
        private final long amount;
        private final String currency;

        Money(long amount, String currency) {
            this.amount = amount;
            this.currency = currency;
        }

        long amount() {
            return amount;
        }

        String currency() {
            return currency;
        }
    }

    /** Public fields, no setters: jsonschema2pojo without accessors, or a plain message class. */
    static class Plain {
        public String a;
        public int count;
        public LocalDate day;
    }

    static class Animal {
        private String species;

        public void setSpecies(String species) {
            this.species = species;
        }

        public String getSpecies() {
            return species;
        }
    }

    /** A bean whose fields are partly in its superclass. */
    static class Dog extends Animal {
        private String breed;

        public void setBreed(String breed) {
            this.breed = breed;
        }

        public String getBreed() {
            return breed;
        }
    }

    /** Immutable, but its constructor's parameters are not named like its fields: nothing can make it. */
    static final class Opaque {
        private final String value;

        Opaque(String other) {
            this.value = other;
        }

        String value() {
            return value;
        }
    }

    /** Like {@link Opaque}, for the test that registers its own mapper: registrations are global. */
    static final class Unusual {
        private final String value;

        Unusual(String other) {
            this.value = other;
        }

        String value() {
            return value;
        }
    }

    record Order(Long id, String sku, int quantity, Address delivery, List<Pet> pets, Map<String, Address> addresses, Status status) {
    }

    enum Status { NEW, PAID }

    private static Pet pet(String name) {
        return new Pet().name(name).age(3);
    }

    private static final Order ORDER = new Order(
            17L, "SKU-1", 2, new Address("Paris", "75001"),
            List.of(pet("rex")), Map.of("home", new Address("Lyon", "69002")), Status.NEW);

    // ---------------------------------------------------------------- which mapper is chosen

    @Test
    void every_way_of_writing_a_dto_gets_its_mapper() {
        assertThat(DtoMappers.of(Address.class)).isSameAs(DtoMappers.RECORD);
        assertThat(DtoMappers.of(Invoice.class)).isSameAs(DtoMappers.BUILDER);
        assertThat(DtoMappers.of(Pet.class)).isSameAs(DtoMappers.SETTERS);
        assertThat(DtoMappers.of(Plain.class)).isSameAs(DtoMappers.SETTERS);
        assertThat(DtoMappers.of(Dog.class)).isSameAs(DtoMappers.SETTERS);
        assertThat(DtoMappers.of(Money.class)).isSameAs(DtoMappers.CONSTRUCTOR);
    }

    @Test
    void properties_are_named_and_typed_for_the_generated_setters() {
        assertThat(DtoMappers.of(Order.class).properties(Order.class)).extracting(DtoProperty::getName)
                .containsExactly("id", "sku", "quantity", "delivery", "pets", "addresses", "status");
        assertThat(DtoMappers.of(Order.class).properties(Order.class).get(4).getType().getTypeName())
                .isEqualTo("java.util.List<dev.testingsuite.core.copy.CopyTest$Pet>");
        assertThat(DtoMappers.of(Dog.class).properties(Dog.class)).extracting(DtoProperty::getName)
                .containsExactly("species", "breed");
    }

    @Test
    void a_class_that_nothing_can_make_is_refused_with_what_it_would_need() {
        assertThatThrownBy(() -> DtoMappers.of(Opaque.class))
                .hasMessageContaining("Opaque cannot be copied")
                .hasMessageContaining("-parameters")
                .hasMessageContaining("DtoMappers.register");
        assertThat(DtoMappers.find(String.class)).isNull();
        assertThat(DtoMappers.find(Status.class)).isNull();
    }

    // ---------------------------------------------------------------- copies with changes

    @Test
    void a_record_is_copied_with_the_changed_components_and_every_other_one_kept() {
        Changes changes = new Changes(Order.class);
        changes.set("sku", "SKU-9");
        changes.set("quantity", 0);

        Order copy = changes.applyTo(ORDER);

        assertThat(copy.sku()).isEqualTo("SKU-9");
        assertThat(copy.quantity()).isZero();
        assertThat(copy.id()).isEqualTo(17L);
        assertThat(copy.delivery()).isEqualTo(new Address("Paris", "75001"));
        assertThat(copy.status()).isEqualTo(Status.NEW);
        assertThat(ORDER.sku()).isEqualTo("SKU-1");
    }

    @Test
    void a_class_with_a_builder_is_copied_through_its_builder() {
        Invoice invoice = Invoice.builder().number("A-1").total(new BigDecimal("10.00")).billing(new Address("Paris", "75001"))
                .pets(List.of(pet("rex"))).build();
        Changes changes = new Changes(Invoice.class);
        changes.set("number", "A-2");

        Invoice copy = changes.applyTo(invoice);

        assertThat(copy.number()).isEqualTo("A-2");
        assertThat(copy.total()).isEqualByComparingTo("10");
        assertThat(copy.billing()).isEqualTo(invoice.billing());
        assertThat(copy.pets()).hasSize(1).first().isNotSameAs(invoice.pets().get(0));
        assertThat(invoice.number()).isEqualTo("A-1");
    }

    @Test
    void a_bean_is_copied_through_its_setters_and_a_field_without_setter_is_written_directly() {
        Pet rex = pet("rex");
        rex.getTags().add("good");
        Changes changes = new Changes(Pet.class);
        changes.set("name", "max");

        Pet copy = changes.applyTo(rex);

        assertThat(copy.getName()).isEqualTo("max");
        assertThat(copy.getAge()).isEqualTo(3); // age has only a fluent setter
        assertThat(copy.getTags()).containsExactly("good").isNotSameAs(rex.getTags());
        assertThat(rex.getName()).isEqualTo("rex");
    }

    @Test
    void public_fields_and_inherited_fields_are_copied_too() {
        Plain plain = new Plain();
        plain.a = "x";
        plain.count = 5;
        plain.day = LocalDate.of(2026, 1, 2);
        Changes changes = new Changes(Plain.class);
        changes.set("a", "y");
        Plain copy = changes.applyTo(plain);
        assertThat(copy.a).isEqualTo("y");
        assertThat(copy.count).isEqualTo(5);
        assertThat(copy.day).isSameAs(plain.day);

        Dog dog = new Dog();
        dog.setSpecies("canis");
        dog.setBreed("husky");
        Changes dogChanges = new Changes(Dog.class);
        dogChanges.set("breed", "beagle");
        Dog copiedDog = dogChanges.applyTo(dog);
        assertThat(copiedDog.getSpecies()).isEqualTo("canis");
        assertThat(copiedDog.getBreed()).isEqualTo("beagle");
    }

    @Test
    void an_immutable_class_is_copied_through_the_constructor_that_takes_every_field() {
        Changes changes = new Changes(Money.class);
        changes.set("currency", "USD");

        Money copy = changes.applyTo(new Money(900L, "EUR"));

        assertThat(copy.amount()).isEqualTo(900L);
        assertThat(copy.currency()).isEqualTo("USD");
    }

    @Test
    void the_copy_is_deep_so_a_test_that_changes_a_nested_mutable_object_does_not_change_the_default() {
        Order copy = new Changes(Order.class).applyTo(ORDER);

        copy.pets().get(0).setName("changed");

        assertThat(ORDER.pets().get(0).getName()).isEqualTo("rex");
        assertThat(copy.pets()).isNotSameAs(ORDER.pets());
        assertThat(copy.addresses()).isEqualTo(ORDER.addresses()).isNotSameAs(ORDER.addresses());
    }

    @Test
    void jdk_values_and_enums_are_shared_because_nobody_can_change_them() {
        LocalDate day = LocalDate.of(2026, 1, 2);
        assertThat(Copies.copy(day)).isSameAs(day);
        assertThat(Copies.copy("text")).isSameAs("text");
        assertThat(Copies.copy(Status.PAID)).isSameAs(Status.PAID);
        assertThat(Copies.copy(Set.of(1, 2))).isEqualTo(Set.of(1, 2));
        int[] numbers = {1, 2};
        assertThat(Copies.copy(numbers)).containsExactly(1, 2).isNotSameAs(numbers);
    }

    @Test
    void current_gives_the_value_the_copy_will_have_for_changing_a_nested_object() {
        Changes changes = new Changes(Order.class);
        assertThat(changes.current(ORDER, "delivery")).isEqualTo(new Address("Paris", "75001"));

        changes.set("delivery", new Address("Rome", "00100"));
        assertThat(changes.current(ORDER, "delivery")).isEqualTo(new Address("Rome", "00100"));
    }

    @Test
    void a_property_the_class_does_not_have_says_the_facade_is_out_of_date() {
        Changes changes = new Changes(Order.class);

        assertThatThrownBy(() -> changes.set("colour", "red"))
                .hasMessageContaining("Order has no property 'colour'")
                .hasMessageContaining("run the generate tool again");
    }

    @Test
    void an_exception_of_the_dto_itself_is_reported_as_its_own() {
        record Positive(int value) {
            Positive {
                if (value < 0) throw new IllegalArgumentException("value must not be negative");
            }
        }
        Changes changes = new Changes(Positive.class);
        changes.set("value", -1);

        assertThatThrownBy(() -> changes.applyTo(new Positive(1)))
                .hasMessageContaining("new Positive(...) failed")
                .hasRootCauseMessage("value must not be negative");
    }

    @Test
    void a_registered_mapper_comes_before_the_built_in_ones() {
        DtoMappers.register(new DtoMapper() {
            @Override
            public boolean supports(Class<?> type) {
                return type == Unusual.class;
            }

            @Override
            public List<DtoProperty> properties(Class<?> type) {
                return List.of(new DtoProperty("value", String.class));
            }

            @Override
            public Map<String, Object> read(Object source) {
                return Map.of("value", ((Unusual) source).value());
            }

            @Override
            public <T> T create(Class<T> type, Map<String, ?> values) {
                return type.cast(new Unusual((String) values.get("value")));
            }
        });
        Changes changes = new Changes(Unusual.class);
        changes.set("value", "new");

        assertThat(changes.applyTo(new Unusual("old")).value()).isEqualTo("new");
    }

    @Test
    void copies_made_at_the_same_time_by_parallel_tests_do_not_mix() throws InterruptedException {
        Set<String> wrong = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        for (int i = 0; i < 2_000; i++) {
            int n = i;
            pool.execute(() -> {
                Changes changes = new Changes(Order.class);
                changes.set("quantity", n);
                Order copy = changes.applyTo(ORDER);
                if (copy.quantity() != n || !copy.sku().equals("SKU-1") || copy.pets().get(0) == ORDER.pets().get(0)) {
                    wrong.add(String.valueOf(n));
                }
            });
        }
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        assertThat(wrong).isEmpty();
    }
}
