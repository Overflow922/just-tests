---
name: testing-suite-integration
description: Integrate a JVM application with testing-suite and write black-box tests for it (init, scan, manual exits in endpoints.yaml, generate, tests on the generated drivers, stubs and Defaults). Use when asked to cover a service with testing-suite tests or to update its endpoints.yaml.
---

# Integrating an application with testing-suite

Schemas and ownership rules: `docs/schema/README.md`. Never edit the application's code and never edit generated files.

## Steps

1. **Precondition.** The application propagates a trace header end to end (request → outgoing calls, consumed record → produced records, outbox rows). If it does not, stop and say so: the framework cannot correlate calls without it.
2. **Plugin.** Add `testing-suite-maven-plugin` with an execution of goal `check` to the test project's pom (see the README of the framework).
3. **`mvn testing-suite:init`.** Writes `src/test/resources/testing-suite/config.yaml` (defaults as comments), scans the application, writes `endpoints.yaml`, generates classes into `<test package>.generated`.
4. **Edit `endpoints.yaml`** (you own only these):
   - `javaName` of groups and points: domain names (`OrdersDriver.create`, `PaymentStub.charge`), not class names of the application;
   - `payloadType` on a Kafka point whose listener takes `String`/`byte[]` but the tests should send the event type;
   - `note` for anything a reader must know (YAML comments are lost on the next scan);
   - `ignore: true` for endpoints the tests must not touch;
   - **exits**, which scan does not find: one `origin: manual` group per external system. REST: `id: exit:rest:<system>`, `baseUrl: "${<property holding the URL>}"` (must start with a placeholder), points `METHOD path` with `params` and `response`. Kafka: `id: exit:kafka:<name>`, points `kafka:${<topic property>}` with `payload` (and `key`). Find them in the application: `RestClient`/`RestTemplate`/`WebClient`/Feign usages and their base URL properties, `KafkaTemplate.send` and their topic properties.
   - Do not change `binding`, `source` or the presence of `origin: scan` entries: scan owns them. If a manual entry has the id of a scanned one, delete the manual entry.
5. **`mvn testing-suite:generate`**, then `mvn test-compile`. Commit `endpoints.yaml`, `config.yaml` and the generated directory.
6. **config.yaml** only when the defaults do not fit: `trace.<protocol>` (format `w3c`/`b3`/`raw` + header, or own `class`), `timeouts`, `backgroundAllowlist` (globs over `<groupId>#<pointId>` of exits called outside any test: cron, heartbeats), `scan.packages`/`scan.exclude`, `generate.package`.

## Tests

- A base class `@SpringSuite(application = App.class) @TestingSuite abstract class XSuiteTest` with fields of the generated types and `Scenario scenario`; test classes extend it.
- Default objects: ordinary DTO constants in one `XDefaults` class, complete and valid. A test changes only what it is about: `Defaults.from(ORDER).quantity(0).build()`, nested: `.withDelivery(a -> a.city("Rome"))`. Values with unique constraints are set by the test (`UniqueIds.nextLong()`).
- Expected values: one factory per message (`chargeFor(request)`, `placedFor(request)`) that leaves what the application makes up `null`, compared with `Matchers.like(...)`.
- Every exit the scenario causes needs an expectation (`stub.point(matcher)`, `.respond(...)`, `.returns(...)`, `.never()`), otherwise the call is unexpected and the test fails. Reactions: `.then(x -> driver.pointCall(...))`.
- The database is real: assert on it with a plain JDBC helper in the tests.
- Tests run in parallel against one application: never rely on global state or on the order of tests.

## When the build fails

- `check`: "X is out of date" → `testing-suite:generate`; "the type 'X' needs 'Y', which is not on the test classpath" → add the dependency or fix the type.
- At test start, drift: "the application has X, endpoints.yaml does not" or "X changed" → `testing-suite:scan` then `testing-suite:generate`.
- Calls without a test id (orphans) → the application lost the trace context, or the call is background traffic for `backgroundAllowlist`.
