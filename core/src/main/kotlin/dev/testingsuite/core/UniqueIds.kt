package dev.testingsuite.core

import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

/**
 * Random values for keys and other unique fields, so parallel scenarios and reruns against a
 * persistent database do not collide: `Order.builder().id(UniqueIds.nextLong()).build()`.
 */
public object UniqueIds {
    /** For `long` keys: positive, 63 random bits, so a collision is not a practical concern. */
    @JvmStatic
    public fun nextLong(): Long = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)

    /** For string keys. */
    @JvmStatic
    public fun uuid(): String = UUID.randomUUID().toString()
}
