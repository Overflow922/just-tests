package dev.testingsuite.rest

import com.fasterxml.jackson.core.type.TypeReference
import dev.testingsuite.core.Scenario

/**
 * An entry point: the REST API of the application. Generated drivers extend it, one method per endpoint:
 *
 * ```java
 * public RestCall<OrderCreated> create(Order order) {
 *     return call(HttpMethod.POST, "/orders", OrderCreated.class).body(order);
 * }
 * ```
 */
public open class RestDriver(
    protected val scenario: Scenario,
    protected val transport: RestTransport,
) {
    /** A call whose response body is converted to [responseType]. */
    public fun <R> call(method: HttpMethod, pathTemplate: String, responseType: Class<R>): RestCall<R> =
        RestCall(scenario, transport, method, pathTemplate, responseType)

    /** For generic response types such as `List<Order>`. */
    public fun <R> call(method: HttpMethod, pathTemplate: String, responseType: TypeReference<R>): RestCall<R> =
        RestCall(scenario, transport, method, pathTemplate, responseType.type)

    /** A call whose response body is not used. */
    public fun call(method: HttpMethod, pathTemplate: String): RestCall<Void> =
        RestCall(scenario, transport, method, pathTemplate, null)
}
