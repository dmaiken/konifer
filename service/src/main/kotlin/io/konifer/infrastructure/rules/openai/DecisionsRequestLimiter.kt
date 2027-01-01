package io.konifer.infrastructure.rules.openai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicBoolean

internal class DecisionsRequestLimiter {
    companion object {
        // Bound the paid requests one evaluation can start concurrently before a failure is known.
        // Two is a tuning choice. OpenAI's 400-question limit applies to each request.
        private const val MAX_CONCURRENT_REQUESTS = 2
    }

    private val permits = Semaphore(MAX_CONCURRENT_REQUESTS)
    private val failed = AtomicBoolean()

    suspend fun <T> run(request: suspend () -> T): T =
        permits.withPermit {
            currentCoroutineContext().ensureActive()
            // A failed sibling may release its permit before structured cancellation reaches us.
            if (failed.get()) awaitCancellation()

            try {
                request()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed.set(true)
                throw e
            }
        }
}
