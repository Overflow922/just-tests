package dev.testingsuite.spring

import org.junit.jupiter.api.extension.ExtendWith
import kotlin.reflect.KClass

/**
 * Runs the Spring Boot application [application] inside the test JVM, once per test run, and connects
 * it to the framework. Put it on a test class (or a base class) next to `@TestingSuite`.
 *
 * ```java
 * @SpringSuite(application = OrdersApplication.class)
 * @TestingSuite
 * abstract class OrdersSuiteTest { ... }
 * ```
 *
 * - The endpoints come from `testing-suite/endpoints.yaml` on the test classpath, the settings from
 *   `testing-suite/config.yaml` (see docs/schema). At the start the application's entry points are compared with
 *   endpoints.yaml: a difference fails the run (or warns, with `drift: warn`).
 * - The server listens on a random port, and the tests reach it over HTTP.
 * - Calls to other services go to a local stub server: each REST exit of endpoints.yaml names the application
 *   property that holds the service's URL (`baseUrl: ${payment.url}`), and the application is started with the
 *   address of the stub server in it.
 * - A Kafka producer of the application publishes to the tests instead of a broker, and
 *   `@KafkaListener` methods are called directly, without a broker.
 * - The application's own configuration is used, so the database is the one it is configured with.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@java.lang.annotation.Inherited
@ExtendWith(SpringSuiteExtension::class)
public annotation class SpringSuite(
    public val application: KClass<*>,
    /** Extra properties for the application as `name=value`. They win over its own configuration. */
    public val properties: Array<String> = [],
)
