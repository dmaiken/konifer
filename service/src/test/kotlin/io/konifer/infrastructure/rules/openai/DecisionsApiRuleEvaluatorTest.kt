package io.konifer.infrastructure.rules.openai

import com.openai.client.OpenAIClientAsync
import com.openai.core.http.HttpResponseFor
import com.openai.models.decisions.Decision
import io.konifer.common.image.ImageFormat
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionThreshold
import io.konifer.domain.rules.RuleEvaluationTimeoutException
import io.konifer.domain.rules.RuleModel
import io.konifer.domain.rules.RuleName
import io.konifer.domain.rules.RulePrompt
import io.konifer.infrastructure.vips.processor.ModelTransformedInput
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration.Companion.seconds

class DecisionsApiRuleEvaluatorTest {
    private val pending = CompletableFuture<HttpResponseFor<Decision>>()
    private val client =
        mockk<OpenAIClientAsync> {
            every { decisions().withRawResponse().create(any()) } returns pending
        }
    private val evaluator = DecisionsApiRuleEvaluator(DecisionsClient(client))
    private val rule =
        RuleDefinition(
            RuleModel.OpenAi("model"),
            RuleName("tree"),
            listOf(RulePrompt("a tree")),
            RuleDefinitionThreshold(0.5),
        )
    private val subject = ModelTransformedInput.Encoded(byteArrayOf(1), ImageFormat.JPEG)

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun `the provider deadline expires after 30 seconds`() =
        runTest {
            val start = testScheduler.currentTime
            shouldThrow<RuleEvaluationTimeoutException> { evaluator.evaluate(listOf(rule), subject) }
            testScheduler.currentTime - start shouldBe 30000L
        }

    @Test
    fun `caller cancellation propagates and late responses are closed`() =
        runTest {
            shouldThrow<TimeoutCancellationException> {
                withTimeout(1.seconds) { evaluator.evaluate(listOf(rule), subject) }
            }
            val response = mockk<HttpResponseFor<Decision>>(relaxed = true)
            pending.complete(response)
            verify(exactly = 1) { response.close() }
        }
}
