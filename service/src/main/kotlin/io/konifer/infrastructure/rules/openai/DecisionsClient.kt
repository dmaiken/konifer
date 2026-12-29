package io.konifer.infrastructure.rules.openai

import com.openai.client.OpenAIClientAsync
import com.openai.client.okhttp.OpenAIOkHttpClientAsync
import com.openai.core.http.HttpResponseFor
import com.openai.models.decisions.Decision
import com.openai.models.decisions.DecisionCreateParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.asDeferred
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

internal val decisionsRequestTimeout = 30.seconds

class DecisionsClient internal constructor(
    private val client: OpenAIClientAsync,
    private val cancellation: DecisionsCallCancellation = DecisionsCallCancellation(),
) : AutoCloseable {
    companion object {
        fun create(
            apiKey: String,
            baseUrl: String? = null,
        ): DecisionsClient {
            val cancellation = DecisionsCallCancellation()
            val builder =
                OpenAIOkHttpClientAsync
                    .builder()
                    .apiKey(apiKey)
                    .timeout(decisionsRequestTimeout.toJavaDuration())
                    .maxRetries(0)
                    .addInterceptor(cancellation)
            if (baseUrl != null) builder.baseUrl(baseUrl)
            return DecisionsClient(builder.build(), cancellation)
        }
    }

    private val decisions = client.decisions().withRawResponse()

    internal suspend fun <T> create(
        request: DecisionCreateParams,
        parse: (HttpResponseFor<Decision>) -> T,
    ): T =
        cancellation.withCall { id ->
            // Keep response cleanup attached even if the caller stops waiting.
            decisions
                .create(request.toBuilder().putAdditionalHeader(DECISIONS_CALL_ID, id).build())
                .thenApply { response -> response.use(parse) }
                .asDeferred()
                .await()
        }

    override fun close() = client.close()
}

internal const val DECISIONS_CALL_ID = "X-Konifer-Decisions-Call"

internal class DecisionsCallCancellation : Interceptor {
    private val calls = ConcurrentHashMap<String, CompletableFuture<Call>>()

    suspend fun <T> withCall(action: suspend (String) -> T): T {
        currentCoroutineContext().ensureActive()
        val id = UUID.randomUUID().toString()
        val pending = CompletableFuture<Call>()
        calls[id] = pending
        try {
            return action(id)
        } catch (e: CancellationException) {
            calls.remove(id)
            // Also cancel if the interceptor has already looked up the registration
            // but has yet to publish the call.
            pending.thenAccept(Call::cancel)
            throw e
        } finally {
            calls.remove(id)
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val id = request.header(DECISIONS_CALL_ID)
        val pending = id?.let(calls::get) ?: throw IOException("Decisions call is no longer active")
        pending.complete(chain.call())

        return chain.proceed(request.newBuilder().removeHeader(DECISIONS_CALL_ID).build())
    }
}
