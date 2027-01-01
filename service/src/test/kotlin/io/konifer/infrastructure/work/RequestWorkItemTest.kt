package io.konifer.infrastructure.work

import io.konifer.common.image.ImageFormat
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import java.nio.file.Path

class RequestWorkItemTest {
    @Test
    fun `cancelled queued evaluation is discarded`() =
        runTest {
            val queue = Channel<WorkItem<*>>(Channel.UNLIMITED)
            val item = evaluation()
            val caller = launch(start = CoroutineStart.UNDISPATCHED) { queue.submit(item) }
            caller.cancelAndJoin()

            queue.receive() shouldBe item
            item.runInWorker { error("Cancelled work must not start") }
            item.deferredResult.isCancelled shouldBe true
        }

    @Test
    fun `caller waits for worker cleanup and the worker processes the next item`() =
        runTest {
            val queue = Channel<WorkItem<*>>(Channel.UNLIMITED)
            val started = CompletableDeferred<Unit>()
            val cleaningUp = CompletableDeferred<Unit>()
            val allowCleanup = CompletableDeferred<Unit>()
            val first = evaluation()
            val second = evaluation()
            val worker =
                launch {
                    (queue.receive() as EvaluateRuleDefinitionsWorkItem).runInWorker {
                        started.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            withContext(NonCancellable) {
                                cleaningUp.complete(Unit)
                                allowCleanup.await()
                            }
                        }
                    }
                    (queue.receive() as EvaluateRuleDefinitionsWorkItem).runInWorker { RuleDefinitionsEvaluationResult.none }
                }
            val caller = launch { queue.submit(first) }
            started.await()
            caller.cancel()
            cleaningUp.await()
            caller.isCompleted shouldBe false
            allowCleanup.complete(Unit)
            caller.join()

            async { queue.submit(second) }.await() shouldBe RuleDefinitionsEvaluationResult.none
            worker.join()
        }

    private fun evaluation() =
        EvaluateRuleDefinitionsWorkItem(
            sourceFormat = ImageFormat.JPEG,
            source = Path.of("unused.jpg"),
            ruleDefinitions = emptyList(),
        )
}
