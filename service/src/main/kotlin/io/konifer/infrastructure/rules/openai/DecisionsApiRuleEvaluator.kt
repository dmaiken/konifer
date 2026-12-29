package io.konifer.infrastructure.rules.openai

import com.openai.client.OpenAIClientAsync
import com.openai.client.okhttp.OpenAIOkHttpClientAsync
import com.openai.models.decisions.Decision
import com.openai.models.decisions.DecisionCreateParams
import com.openai.models.decisions.DecisionInputImage
import com.openai.models.decisions.DecisionInputItem
import com.openai.models.decisions.DecisionInputMessage
import com.openai.models.decisions.DecisionInputPart
import io.konifer.domain.rules.EvaluationScore
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.domain.rules.RuleEvaluationResult
import io.konifer.domain.rules.RuleModel
import io.konifer.infrastructure.rules.RuleEvaluator
import io.konifer.infrastructure.vips.processor.ModelTransformedInput
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.future.await
import kotlin.io.encoding.Base64

class DecisionsApiRuleEvaluator(
    // TODO: Move this into Koin
    client: OpenAIClientAsync = OpenAIOkHttpClientAsync.fromEnv(),
) : RuleEvaluator<ModelTransformedInput.Encoded> {
    private val decisions = client.decisions()

    override suspend fun evaluate(
        ruleDefinitions: List<RuleDefinition>,
        subject: ModelTransformedInput.Encoded,
    ): RuleDefinitionsEvaluationResult =
        coroutineScope {
            require(ruleDefinitions.all { it.model is RuleModel.OpenAi }) {
                "All rule definitions must be OpenAi"
            }

            val evaluations =
                ruleDefinitions
                    .groupBy { (it.model as RuleModel.OpenAi).modelId }
                    .map { [model, definitions] ->
                        async {
                            val response =
                                decisions
                                    .create(
                                        createDecisionsRequest(
                                            definitions = definitions,
                                            subject = subject,
                                            model = model,
                                        ),
                                    ).await()

                            val definitionsByName = ruleDefinitions.associateBy { it.name.value }

                            val answers = response.answersOrThrow()
                            check(answers.size == definitions.size) {
                                "Number of answers (${answers.size}) does not match number of questions (${definitions.size})"
                            }
                            answers.map { answer ->
                                processAnswer(
                                    answer = answer,
                                    definitionsByName = definitionsByName,
                                )
                            }
                        }
                    }.awaitAll()

            RuleDefinitionsEvaluationResult(evaluations.flatten())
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
                        .instructions(prompts.single().prompt) // TODO enforce this earlier
                        .build(),
                )
        }

        return builder.build()
    }

    private fun processAnswer(
        answer: Decision.Answer,
        definitionsByName: Map<String, RuleDefinition>,
    ): RuleEvaluationResult {
        val predicateAnswer = answer.asPredicate()
        val definition = checkNotNull(definitionsByName[predicateAnswer.nameOrThrow()])
        val probability = predicateAnswer.probabilityOrThrow()

        return RuleEvaluationResult(
            ruleDefinition = definition,
            evaluationScore =
                EvaluationScore(
                    score = probability,
                    matched = probability >= definition.threshold.value,
                ),
            promptScores = mapOf(definition.prompts.single() to probability),
        )
    }
}
