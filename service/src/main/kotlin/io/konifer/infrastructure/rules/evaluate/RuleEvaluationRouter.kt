package io.konifer.infrastructure.rules.evaluate

import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.domain.rules.RuleModel
import io.konifer.infrastructure.rules.inference.InferenceRuleEvaluator
import io.konifer.infrastructure.rules.openai.DecisionsApiRuleEvaluator
import io.konifer.infrastructure.vips.processor.ModelTransformedInput

class RuleEvaluationRouter(
    private val inferenceRuleEvaluator: Lazy<InferenceRuleEvaluator>?,
    private val decisionsApiRuleEvaluator: DecisionsApiRuleEvaluator?,
) {
    suspend fun evaluate(
        model: RuleModel,
        ruleDefinitions: List<RuleDefinition>,
        subject: ModelTransformedInput,
    ): RuleDefinitionsEvaluationResult =
        when (model) {
            is RuleModel.Local -> {
                check(subject is ModelTransformedInput.Tensor) { "Local evaluation requires a tensor" }
                checkNotNull(inferenceRuleEvaluator).value.evaluate(ruleDefinitions, subject)
            }

            is RuleModel.OpenAi -> {
                check(subject is ModelTransformedInput.Encoded) { "OpenAI evaluation requires an encoded image" }
                checkNotNull(decisionsApiRuleEvaluator).evaluate(ruleDefinitions, subject)
            }

            RuleModel.Unspecified -> {
                throw IllegalArgumentException("Rule model must be specified")
            }
        }
}
