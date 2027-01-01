package io.konifer.infrastructure.rules.openai

import io.konifer.domain.rules.RuleEvaluationRefusedException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DecisionsRequestLimiterTest {
    @Test
    fun `a later batch failure does not admit another request`() =
        runTest {
            val limiter = DecisionsRequestLimiter()
            val started = mutableListOf<Int>()
            var firstCancelled = false
            shouldThrow<RuleEvaluationRefusedException> {
                coroutineScope {
                    val reject = CompletableDeferred<Unit>()
                    async {
                        limiter.run {
                            started += 1
                            try {
                                awaitCancellation()
                            } finally {
                                firstCancelled = true
                            }
                        }
                    }
                    async {
                        limiter.run {
                            started += 2
                            reject.await()
                            throw RuleEvaluationRefusedException()
                        }
                    }
                    async { limiter.run { started += 3 } }
                    runCurrent()
                    started shouldBe listOf(1, 2)
                    reject.complete(Unit)
                    Unit
                }
            }
            started shouldBe listOf(1, 2)
            firstCancelled shouldBe true
        }

    @Test
    fun `cancellation stops two active requests and a waiting request`() =
        runTest {
            var started = 0
            var stopped = 0
            val evaluation =
                async {
                    coroutineScope {
                        val limiter = DecisionsRequestLimiter()
                        repeat(3) {
                            async {
                                limiter.run {
                                    started++
                                    try {
                                        awaitCancellation()
                                    } finally {
                                        stopped++
                                    }
                                }
                            }
                        }
                    }
                }
            runCurrent()
            started shouldBe 2
            evaluation.cancelAndJoin()
            started shouldBe 2
            stopped shouldBe 2
        }

    @Test
    fun `waiting for a permit counts against the enclosing deadline`() =
        runTest {
            var started = 0
            shouldThrow<TimeoutCancellationException> {
                withTimeout(1000) {
                    val limiter = DecisionsRequestLimiter()
                    repeat(3) {
                        async {
                            limiter.run {
                                started++
                                awaitCancellation()
                            }
                        }
                    }
                }
            }
            started shouldBe 2
        }
}
