package dev.testingsuite.core

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.function.Function
import kotlin.concurrent.thread

@Timeout(30)
class ScenarioTest {
    private val registry = ScenarioRegistry()

    private fun scenario(timeoutMs: Long = 5_000, settleMs: Long = 50): Scenario = Scenario(
        ScenarioConfig.defaults().withTimeout(Duration.ofMillis(timeoutMs)).withSettle(Duration.ofMillis(settleMs)),
        TestId.random(),
        registry,
    )

    /** Plays the application: a different thread that calls an exit point. */
    private fun application(block: () -> Unit): Thread = thread(name = "app-thread", block = block)

    private fun failureOf(block: () -> Unit): ScenarioFailure {
        val error = runCatching(block).exceptionOrNull()
        assertThat(error).isInstanceOf(ScenarioFailure::class.java)
        return error as ScenarioFailure
    }

    @Test
    fun `validators and reactions run in the test thread, not in the application thread`() {
        scenario().use { sc ->
            val seen = CopyOnWriteArrayList<String>()
            sc.expect("topic", String::class.java, Matchers.any())
                .validate { _, _ -> seen += "validator:" + Thread.currentThread().name }
                .then { _, _ -> seen += "reaction:" + Thread.currentThread().name }

            val app = application { registry.dispatch(sc.id, ExitCall("topic", "hello")) }
            sc.awaitExpectations()
            app.join()

            val testThread = Thread.currentThread().name
            assertThat(seen).containsExactly("validator:$testThread", "reaction:$testThread")
        }
    }

    @Test
    fun `dispatch returns the configured reply to the application thread`() {
        scenario().use { sc ->
            sc.expect("sync-exit", String::class.java, Matchers.any()).respond { it.length }

            val reply = registry.dispatch(sc.id, ExitCall("sync-exit", "four"))
            sc.awaitExpectations()

            assertThat(reply).isEqualTo(4)
        }
    }

    @Test
    fun `an unexpected call fails the scenario and names the exit point and the registered expectations`() {
        scenario().use { sc ->
            sc.expect("a", String::class.java, Matchers.any())
            application { registry.dispatch(sc.id, ExitCall("b", "oops")) }

            val failure = failureOf { sc.awaitExpectations() }

            assertThat(failure.problems.map { it.kind }).containsExactly(ProblemKind.UNEXPECTED_CALL)
            assertThat(failure.message).contains("exit 'b'", "oops", "no expectations are registered")
        }
    }

    @Test
    fun `a call beyond times(n) is reported as exceeding the expectation`() {
        scenario().use { sc ->
            sc.expect("a", String::class.java, Matchers.any()).times(1)
            application {
                registry.dispatch(sc.id, ExitCall("a", "first"))
                registry.dispatch(sc.id, ExitCall("a", "second"))
            }

            val failure = failureOf { sc.awaitExpectations() }

            assertThat(failure.problems.map { it.kind }).containsExactly(ProblemKind.EXCEEDED_EXPECTATION)
        }
    }

    @Test
    fun `never() is violated by a call that arrives within the settle window`() {
        scenario(settleMs = 400).use { sc ->
            sc.expect("a", String::class.java, Matchers.any())
            sc.expect("alerts", String::class.java, Matchers.any()).never()
            application {
                registry.dispatch(sc.id, ExitCall("a", "fine"))
                Thread.sleep(30)
                registry.dispatch(sc.id, ExitCall("alerts", "boom"))
            }

            val failure = failureOf { sc.awaitExpectations() }

            assertThat(failure.problems.map { it.kind }).containsExactly(ProblemKind.EXCEEDED_EXPECTATION)
            assertThat(failure.message).contains("alerts")
        }
    }

    @Test
    fun `never() passes when nothing arrives`() {
        scenario().use { sc ->
            sc.expect("a", String::class.java, Matchers.any())
            sc.expect("alerts", String::class.java, Matchers.any()).never()
            application { registry.dispatch(sc.id, ExitCall("a", "fine")) }

            sc.awaitExpectations()
        }
    }

    @Test
    fun `a call that never comes fails with MISSING_CALLS and a timeout`() {
        scenario(timeoutMs = 200).use { sc ->
            sc.expect("a", String::class.java, Matchers.of("starts with x") { it.startsWith("x") }).times(2)
            application { registry.dispatch(sc.id, ExitCall("a", "xx")) }

            val failure = failureOf { sc.awaitExpectations() }

            assertThat(failure.problems.map { it.kind }).containsExactly(ProblemKind.MISSING_CALLS, ProblemKind.TIMEOUT)
            assertThat(failure.message).contains("a starts with x x2", "matched 1 time(s)")
        }
    }

    @Test
    fun `an entry call built from the payload answers what the application actually sent`() {
        scenario().use { sc ->
            val answered = CopyOnWriteArrayList<String>()
            sc.expect("question", String::class.java, Matchers.any())
                .then(
                    Function<String, EntryCallable> { question ->
                        EntryCall<Void>("answer", null, Function { _ ->
                            answered += "answer to $question"
                            CompletableFuture<Void>().also { it.complete(null) }
                        })
                    },
                )

            application { registry.dispatch(sc.id, ExitCall("question", "which id?")) }
            sc.awaitExpectations()

            assertThat(answered).containsExactly("answer to which id?")
        }
    }

    // ---------------------------------------------------------------- checks on the answer of an entry call

    /** An entry call the application answers from another thread, as a real one does. */
    private fun answering(name: String, answer: String, delayMs: Long = 0): EntryCall<String> =
        EntryCall(name, null, Function { _ ->
            CompletableFuture.supplyAsync {
                if (delayMs > 0) Thread.sleep(delayMs)
                answer
            }
        })

    @Test
    fun `a check on the call sees the answer, and execute returns it`() {
        scenario().use { sc ->
            val seen = CopyOnWriteArrayList<String>()

            val answer = sc.execute(answering("get", "ok").expect { seen += "checked $it in ${Thread.currentThread().name}" })

            assertThat(answer).isEqualTo("ok")
            assertThat(seen).containsExactly("checked ok in ${Thread.currentThread().name}")
        }
    }

    @Test
    fun `a rejected answer fails the awaiting call with a problem that carries the rejection`() {
        scenario().use { sc ->
            val failure = failureOf {
                sc.execute(answering("get", "bad").expect { throw AssertionError("status 500, not 201") })
            }

            assertThat(failure.problems.map { it.kind }).containsExactly(ProblemKind.RESPONSE_REJECTED)
            assertThat(failure.cause).hasMessage("status 500, not 201")
            assertThat(failure.message).contains("'get'")
        }
    }

    @Test
    fun `every failing check is reported, so one wrong answer does not hide another`() {
        scenario().use { sc ->
            val failure = failureOf {
                sc.execute(
                    answering("get", "bad")
                        .expect { throw AssertionError("first") }
                        .expect { }
                        .expect { throw AssertionError("third") },
                )
            }

            assertThat(failure.problems.map { it.cause?.message }).containsExactly("first", "third")
        }
    }

    @Test
    fun `the checks of a call fired by a reaction run before the verdict, and a rejected answer fails it`() {
        scenario().use { sc ->
            sc.expect("question", String::class.java, Matchers.any())
                .then(answering("answer", "no").expect { throw AssertionError("wrong answer: $it") })
            application { registry.dispatch(sc.id, ExitCall("question", "q?")) }

            val failure = failureOf { sc.awaitExpectations() }

            assertThat(failure.problems.map { it.kind }).containsExactly(ProblemKind.RESPONSE_REJECTED)
            assertThat(failure.cause).hasMessage("wrong answer: no")
        }
    }

    @Test
    fun `the verdict waits for a slow answer of a reaction's call, and its passing check runs`() {
        scenario().use { sc ->
            val seen = CopyOnWriteArrayList<String>()
            sc.expect("question", String::class.java, Matchers.any())
                .then(answering("answer", "late", delayMs = 200).expect { seen += it })
            application { registry.dispatch(sc.id, ExitCall("question", "q?")) }

            sc.awaitExpectations()

            assertThat(seen).containsExactly("late")
        }
    }

    @Test
    fun `a call that was fired and not awaited still has its answer checked before the verdict`() {
        scenario().use { sc ->
            sc.fire(answering("get", "bad", delayMs = 100).expect { throw AssertionError("not what I wanted") })

            val failure = failureOf { sc.awaitExpectations() }

            assertThat(failure.problems.map { it.kind }).containsExactly(ProblemKind.RESPONSE_REJECTED)
        }
    }

    @Test
    fun `a call that failed is reported as that failure and its checks do not run`() {
        scenario().use { sc ->
            val seen = CopyOnWriteArrayList<String>()
            val broken = EntryCall<String>("get", null, Function { _ -> CompletableFuture.failedFuture(IllegalStateException("connection refused")) })
                .expect { seen += "ran" }

            assertThatThrownBy { sc.execute(broken) }
                .isInstanceOf(EntryCallException::class.java)
                .hasMessageContaining("connection refused")
            assertThat(seen).isEmpty()
        }
    }

    @Test
    fun `execute returns only after the checks have run, however fast the answer completed`() {
        // An answer that completes before the test thread looks at it must not let execute return early.
        repeat(300) { round ->
            scenario().use { sc ->
                val checked = CopyOnWriteArrayList<Int>()

                sc.execute(answering("get", "x").expect { checked += round })

                assertThat(checked).`as`("round $round").containsExactly(round)
            }
        }
    }

    @Test
    fun `an exception in a validator or a reaction becomes a problem with its cause`() {
        scenario().use { sc ->
            sc.expect("a", String::class.java, Matchers.any())
                .validate { _, _ -> throw AssertionError("bad payload") }
                .then { _, _ -> error("reaction blew up") }
            application { registry.dispatch(sc.id, ExitCall("a", "x")) }

            val failure = failureOf { sc.awaitExpectations() }

            assertThat(failure.problems.map { it.kind })
                .containsExactly(ProblemKind.VALIDATION_FAILED, ProblemKind.REACTION_FAILED)
            assertThat(failure.problems[0].cause).hasMessage("bad payload")
            assertThat(failure.cause).hasMessage("bad payload")
        }
    }

    @Test
    fun `a throwing matcher is reported and the call counts as unmatched`() {
        scenario().use { sc ->
            sc.expect("a", String::class.java, Matchers.of("broken") { error("matcher bug") })
            application { registry.dispatch(sc.id, ExitCall("a", "x")) }

            val failure = failureOf { sc.awaitExpectations() }

            assertThat(failure.problems.map { it.kind })
                .containsExactly(ProblemKind.MATCHER_FAILED, ProblemKind.UNEXPECTED_CALL)
        }
    }

    @Test
    fun `a payload of another type does not match and is unexpected`() {
        scenario().use { sc ->
            sc.expect("a", String::class.java, Matchers.any())
            application { registry.dispatch(sc.id, ExitCall("a", 42)) }

            val failure = failureOf { sc.awaitExpectations() }

            assertThat(failure.problems.map { it.kind }).containsExactly(ProblemKind.UNEXPECTED_CALL)
        }
    }

    @Test
    fun `an entry call that waits for the test's own reaction does not deadlock`() {
        // The application answers the request only after the simulated service has been told something,
        // and the test tells it from a reaction. A blocking entry call would hang here.
        scenario().use { sc ->
            val serviceNotified = CountDownLatch(1)
            val response = CompletableFuture<String>()

            sc.expect("question", String::class.java, Matchers.any())
                .then(EntryCall<String>("answer", null, Function { _ ->
                    serviceNotified.countDown()
                    CompletableFuture.completedFuture("ok")
                }))

            val result = sc.execute(
                EntryCall<String>("request", "req", Function { _ ->
                    application {
                        registry.dispatch(sc.id, ExitCall("question", "q?"))
                        serviceNotified.await()
                        response.complete("done")
                    }
                    response
                }),
            )

            assertThat(result).isEqualTo("done")
            sc.awaitExpectations()
        }
    }

    @Test
    fun `an entry call fired by a reaction is awaited, and its failure fails the scenario`() {
        scenario().use { sc ->
            sc.expect("a", String::class.java, Matchers.any())
                .then(EntryCall<String>("broken", null, Function { _ -> CompletableFuture.failedFuture(IllegalStateException("down")) }))
            application { registry.dispatch(sc.id, ExitCall("a", "x")) }

            val failure = failureOf { sc.awaitExpectations() }

            assertThat(failure.problems.map { it.kind }).containsExactly(ProblemKind.ENTRY_FAILED)
            assertThat(failure.cause).hasMessage("down")
        }
    }

    @Test
    fun `execute throws EntryCallException when the call itself fails`() {
        scenario().use { sc ->
            val call = EntryCall<String>("create", null, Function { _ -> CompletableFuture.failedFuture(IllegalStateException("refused")) })

            assertThatThrownBy { sc.execute(call) }
                .isInstanceOf(EntryCallException::class.java)
                .hasMessageContaining("create")
                .hasRootCauseMessage("refused")
        }
    }

    @Test
    fun `validators can read the requests the scenario sent`() {
        scenario().use { sc ->
            val seen = CopyOnWriteArrayList<Int>()
            sc.expect("a", String::class.java, Matchers.any())
                .validate { _, view -> seen += view.input(Int::class.javaObjectType) }

            val result = sc.execute(
                EntryCall<String>("req", 42, Function { _ ->
                    application { registry.dispatch(sc.id, ExitCall("a", "x")) }
                    CompletableFuture.completedFuture("done")
                }),
            )
            sc.awaitExpectations()

            assertThat(result).isEqualTo("done")
            assertThat(seen).containsExactly(42)
        }
    }

    @Test
    fun `events that arrive while an entry call is awaited are processed before it returns`() {
        scenario().use { sc ->
            val seen = CopyOnWriteArrayList<String>()
            sc.expect("a", String::class.java, Matchers.any()).validate { p, _ -> seen += p }

            sc.execute(
                EntryCall<String>("req", null, Function { _ ->
                    registry.dispatch(sc.id, ExitCall("a", "before-response"))
                    CompletableFuture.completedFuture("done")
                }),
            )

            assertThat(seen).containsExactly("before-response")
        }
    }
}
