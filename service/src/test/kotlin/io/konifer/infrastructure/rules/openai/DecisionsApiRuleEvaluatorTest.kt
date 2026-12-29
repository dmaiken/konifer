package io.konifer.infrastructure.rules.openai

import com.openai.client.OpenAIClientAsync
import com.openai.core.http.HttpResponseFor
import com.openai.models.decisions.Decision
import com.openai.models.decisions.DecisionCreateParams
import com.openai.services.async.DecisionServiceAsync
import io.konifer.common.image.ImageFormat
import io.konifer.domain.rules.LocalRuleModel
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionThreshold
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.domain.rules.RuleEvaluationTimeoutException
import io.konifer.domain.rules.RuleModel
import io.konifer.domain.rules.RuleName
import io.konifer.domain.rules.RulePrompt
import io.konifer.infrastructure.rules.RuleEvaluator
import io.konifer.infrastructure.vips.processor.ModelTransformedInput
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration.Companion.seconds

class DecisionsApiRuleEvaluatorTest {
    private val pending = CompletableFuture<HttpResponseFor<Decision>>()
    private val decisions =
        mockk<DecisionServiceAsync.WithRawResponse> {
            every { create(any()) } returns pending
        }
    private val client =
        mockk<OpenAIClientAsync> {
            every { decisions().withRawResponse() } returns this@DecisionsApiRuleEvaluatorTest.decisions
        }
    private val evaluator: RuleEvaluator<ModelTransformedInput.Encoded> = DecisionsApiRuleEvaluator(DecisionsClient(client))
    private val model = RuleModel.OpenAi("model")
    private val rule =
        RuleDefinition(
            model,
            RuleName("tree"),
            listOf(RulePrompt("a tree")),
            RuleDefinitionThreshold(0.5),
        )
    private val subject = ModelTransformedInput.Encoded(byteArrayOf(1), ImageFormat.JPEG)

    @Test
    fun `a single model batch sends one request for that model`() =
        runTest {
            val definitions = listOf(rule, rule.copy(name = RuleName("other")))
            val answers =
                definitions.map {
                    Decision.Answer.ofPredicate(
                        Decision.Answer.Predicate
                            .builder()
                            .name(it.name.value)
                            .probability(0.9)
                            .build(),
                    )
                }
            val response =
                mockk<HttpResponseFor<Decision>>(relaxUnitFun = true) {
                    every { parse().answersOrThrow() } returns answers
                }
            pending.complete(response)

            evaluator.evaluate(definitions, subject).results.map { it.ruleDefinition } shouldBe definitions
            val request = slot<DecisionCreateParams>()
            verify(exactly = 1) { decisions.create(capture(request)) }
            request.captured.model().orElseThrow() shouldBe model.modelId
            request.captured
                .questions()
                .orElseThrow()
                .map { it.asPredicate().name().orElseThrow() } shouldBe definitions.map { it.name.value }
        }

    @Test
    fun `an empty batch sends no request`() =
        runTest {
            evaluator.evaluate(emptyList(), subject) shouldBe RuleDefinitionsEvaluationResult.none
            verify(exactly = 0) { decisions.create(any()) }
        }

    @Test
    fun `batches with different models or a local model send no request`() =
        runTest {
            val otherModel = rule.copy(name = RuleName("other"), model = RuleModel.OpenAi("other-model"))
            val local = rule.copy(name = RuleName("local"), model = RuleModel.Local(LocalRuleModel.SIGLIP2_BASE_PATCH16_224))
            shouldThrow<IllegalArgumentException> { evaluator.evaluate(listOf(rule, otherModel), subject) }
            shouldThrow<IllegalArgumentException> { evaluator.evaluate(listOf(local), subject) }
            verify(exactly = 0) { decisions.create(any()) }
        }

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
