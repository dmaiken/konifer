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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @ParameterizedTest
    @ValueSource(ints = [400, 401, 801])
    fun `questions are split into bounded requests and results preserve rule order`(count: Int) =
        runTest {
            val requests = mutableListOf<DecisionCreateParams>()
            val responses = mutableListOf<CompletableFuture<HttpResponseFor<Decision>>>()
            every { decisions.create(capture(requests)) } answers {
                CompletableFuture<HttpResponseFor<Decision>>().also(responses::add)
            }
            val definitions = List(count) { rule.copy(name = RuleName("tree-$it")) }
            val evaluation = async { evaluator.evaluate(definitions, subject) }
            runCurrent()
            requests.size shouldBe minOf(2, (count + 399) / 400)
            responses.indices.reversed().forEach { index ->
                responses[index].complete(responseFor(requests[index]))
                runCurrent()
            }
            if (count == 801) {
                requests.size shouldBe 3
                responses[2].complete(responseFor(requests[2]))
            }
            evaluation.await().results.map { it.ruleDefinition } shouldBe definitions
            requests.map { it.questions().orElseThrow().size } shouldBe definitions.chunked(400).map { it.size }
            requests.map { it.input().orElseThrow() }.distinct().size shouldBe 1
        }

    private fun responseFor(request: DecisionCreateParams): HttpResponseFor<Decision> {
        val answers =
            request.questions().orElseThrow().reversed().map {
                Decision.Answer.ofPredicate(
                    Decision.Answer.Predicate
                        .builder()
                        .name(it.asPredicate().name().orElseThrow())
                        .probability(0.9)
                        .build(),
                )
            }
        return mockk(relaxUnitFun = true) {
            every { parse().answersOrThrow() } returns answers
        }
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
