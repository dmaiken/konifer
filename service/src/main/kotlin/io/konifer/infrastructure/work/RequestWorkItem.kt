package io.konifer.infrastructure.work

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

sealed interface RequestWorkItem<T> : WorkItem<T> {
    override val deferredResult: CompletableDeferred<T>
    val lifecycle: RequestWorkLifecycle
}

class RequestWorkLifecycle {
    private val claimed = AtomicBoolean()
    internal val finished = CompletableDeferred<Unit>()

    // Either the worker owns cleanup or the caller prevents the item from starting.
    internal fun claim(): Boolean = claimed.compareAndSet(false, true)
}

internal suspend fun <T> SendChannel<WorkItem<*>>.submit(
    item: RequestWorkItem<T>,
    onCancellation: (CancellationException) -> Unit = {},
): T =
    try {
        currentCoroutineContext().ensureActive()
        send(item)
        item.deferredResult.await()
    } catch (e: CancellationException) {
        item.deferredResult.cancel(e)
        onCancellation(e)
        if (!item.lifecycle.claim()) {
            withContext(NonCancellable) { item.lifecycle.finished.await() }
        }
        throw e
    }

internal suspend fun <T> RequestWorkItem<T>.runInWorker(process: suspend () -> T) {
    if (!lifecycle.claim()) return

    try {
        supervisorScope {
            val task = async(start = CoroutineStart.LAZY) { process() }
            val cancellation =
                deferredResult.invokeOnCompletion { cause ->
                    if (cause is CancellationException) task.cancel(cause)
                }
            try {
                deferredResult.complete(task.await())
            } catch (e: CancellationException) {
                deferredResult.cancel(e)
                currentCoroutineContext().ensureActive()
            } finally {
                cancellation.dispose()
                withContext(NonCancellable) { task.cancelAndJoin() }
            }
        }
    } finally {
        lifecycle.finished.complete(Unit)
    }
}
