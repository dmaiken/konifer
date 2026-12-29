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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.io.encoding.Base64
import kotlin.time.Duration

class DecisionsApiRuleEvaluator(
    private val client: DecisionsClient,
    private val timeout: Duration = decisionsRequestTimeout,
) : RuleEvaluator<ModelTransformedInput.Encoded> {
    private val logger = KtorSimpleLogger(this::class.qualifiedName!!)

    override suspend fun evaluate(
        ruleDefinitions: List<RuleDefinition>,
        subject: ModelTransformedInput.Encoded,
    ): RuleDefinitionsEvaluationResult {
        val model = ruleDefinitions.firstOrNull()?.model ?: return RuleDefinitionsEvaluationResult.none
        require(model is RuleModel.OpenAi) { "The model must be an OpenAI model" }
        require(ruleDefinitions.all { it.model == model }) {
            "All rule definitions must use the requested OpenAI model"
        }
        currentCoroutineContext().ensureActive()
        val request = createDecisionsRequest(subject, ruleDefinitions, model.modelId)
        return RuleDefinitionsEvaluationResult(evaluateBatch(request, ruleDefinitions))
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

    private fun createDecisionsRequest(
        subject: ModelTransformedInput.Encoded,
        definitions: List<RuleDefinition>,
        model: String,
    ): DecisionCreateParams {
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
        var builder =
            DecisionCreateParams
                .builder()
                .model(model)
                .inputOfDecisionInputItems(
                    listOf(DecisionInputItem.ofDecisionInputMessage(DecisionInputMessage.ofUser(message))),
                )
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
