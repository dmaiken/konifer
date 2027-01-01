package io.konifer.infrastructure.rules.openai

import com.openai.core.http.HttpResponseFor
import com.openai.errors.OpenAIException
import com.openai.errors.OpenAIServiceException
import com.openai.models.decisions.Decision
import com.openai.models.decisions.DecisionCreateParams
import com.openai.models.decisions.DecisionInputImage
import com.openai.models.decisions.DecisionInputItem
import com.openai.models.decisions.DecisionInputMessage
import com.openai.models.decisions.DecisionInputPart
import io.konifer.domain.rules.InvalidRuleEvaluationResponseException
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.domain.rules.RuleEvaluationException
import io.konifer.domain.rules.RuleEvaluationResult
import io.konifer.domain.rules.RuleEvaluationTimeoutException
import io.konifer.domain.rules.RuleModel
import io.konifer.infrastructure.rules.RuleEvaluator
import io.konifer.infrastructure.vips.processor.ModelTransformedInput
import io.ktor.util.logging.KtorSimpleLogger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.io.encoding.Base64
import kotlin.time.Duration

class DecisionsApiRuleEvaluator(
    private val client: DecisionsClient,
    private val timeout: Duration = decisionsRequestTimeout,
) : RuleEvaluator<ModelTransformedInput.Encoded> {
    companion object {
        private const val MAX_QUESTIONS_PER_REQUEST = 400
    }

    private val logger = KtorSimpleLogger(this::class.qualifiedName!!)

    override suspend fun evaluate(
        ruleDefinitions: List<RuleDefinition>,
        subject: ModelTransformedInput.Encoded,
    ): RuleDefinitionsEvaluationResult = evaluate(ruleDefinitions, subject, DecisionsRequestLimiter())

    internal suspend fun evaluate(
        ruleDefinitions: List<RuleDefinition>,
        subject: ModelTransformedInput.Encoded,
        limiter: DecisionsRequestLimiter,
    ): RuleDefinitionsEvaluationResult {
        val model = ruleDefinitions.firstOrNull()?.model ?: return RuleDefinitionsEvaluationResult.none
        require(model is RuleModel.OpenAi) { "The model must be an OpenAI model" }
        require(ruleDefinitions.all { it.model == model }) {
            "All rule definitions must use the requested OpenAI model"
        }
        currentCoroutineContext().ensureActive()
        val input = createImageInput(subject)
        return coroutineScope {
            val results =
                ruleDefinitions
                    .chunked(MAX_QUESTIONS_PER_REQUEST)
                    .map { batch ->
                        async {
                            limiter.run {
                                val request = createDecisionsRequest(input, batch, model.modelId)
                                val resultsByName = evaluateBatch(request, batch).associateBy { it.ruleDefinition.name }
                                batch.map { resultsByName.getValue(it.name) }
                            }
                        }
                    }.awaitAll()
                    .flatten()
            RuleDefinitionsEvaluationResult(results)
        }
    }

    private suspend fun evaluateBatch(
        request: DecisionCreateParams,
        definitions: List<RuleDefinition>,
    ): List<RuleEvaluationResult> =
        try {
            withTimeoutOrNull(timeout) {
                client.create(request) { it.evaluateAnswers(definitions) }
            } ?: throw logFailure(RuleEvaluationTimeoutException())
        } catch (e: OpenAIException) {
            throw translateFailure(e)
        }

    private fun HttpResponseFor<Decision>.evaluateAnswers(definitions: List<RuleDefinition>): List<RuleEvaluationResult> =
        try {
            // The SDK can decode a JSON null despite the non-null response type.
            val decision: Decision? = parse()
            val answers = decision?.answersOrThrow() ?: throw InvalidRuleEvaluationResponseException()
            answers.toRuleResults(definitions)
        } catch (e: OpenAIException) {
            throw translateFailure(e, statusCode(), requestId().orElse(null))
        } catch (e: RuleEvaluationException) {
            logFailure(e, statusCode(), requestId().orElse(null))
            throw e
        }

    // SDK exceptions can contain upstream response bodies. Only propagate the safe category.
    private fun translateFailure(
        error: OpenAIException,
        status: Int? = (error as? OpenAIServiceException)?.statusCode(),
        requestId: String? =
            error
                .headers()
                .orElse(null)
                ?.values("x-request-id")
                ?.firstOrNull(),
    ): RuleEvaluationException = logFailure(error.toRuleEvaluationException(), status, requestId)

    private fun logFailure(
        failure: RuleEvaluationException,
        status: Int? = null,
        requestId: String? = null,
    ): RuleEvaluationException {
        logger.warn("Decisions failure category={} status={} requestId={}", failure::class.simpleName, status, requestId)
        return failure
    }

    private fun createImageInput(subject: ModelTransformedInput.Encoded): DecisionInputItem {
        val base64 = Base64.encode(subject.bytes)
        val mimeType = subject.format.mimeType
        val image =
            DecisionInputImage
                .builder()
                .imageUrl("data:$mimeType;base64,$base64")
                .build()

        val message =
            DecisionInputMessage.User
                .builder()
                .contentOfParts(listOf(DecisionInputPart.ofInputImage(image)))
                .build()
        return DecisionInputItem.ofDecisionInputMessage(DecisionInputMessage.ofUser(message))
    }

    private fun createDecisionsRequest(
        input: DecisionInputItem,
        definitions: List<RuleDefinition>,
        model: String,
    ): DecisionCreateParams {
        var builder =
            DecisionCreateParams
                .builder()
                .model(model)
                .inputOfDecisionInputItems(listOf(input))
        definitions.forEach { (val name, val prompts) ->
            builder =
                builder.addQuestion(
                    DecisionCreateParams.Question.Predicate
                        .builder()
                        .name(name.value)
                        .instructions(prompts.single().prompt)
                        .build(),
                )
        }

        return builder.build()
    }
}
