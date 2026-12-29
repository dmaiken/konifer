package io.konifer.infrastructure.rules.evaluate

import io.konifer.domain.rules.InvalidRuleDefinitionException
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.domain.rules.RuleModel
import io.konifer.infrastructure.rules.inference.InferenceRuleEvaluator
import io.konifer.infrastructure.rules.openai.DecisionsApiRuleEvaluator
import io.konifer.infrastructure.rules.openai.DecisionsRequestLimiter
import io.konifer.infrastructure.vips.processor.ModelTransformedInput

class RuleEvaluationRouter(
    private val inferenceRuleEvaluator: Lazy<InferenceRuleEvaluator>?,
    private val decisionsApiRuleEvaluator: Lazy<DecisionsApiRuleEvaluator>?,
) {
    fun requireAvailable(model: RuleModel) {
        when (model) {
            is RuleModel.Local -> requireLocalEvaluator()
            is RuleModel.OpenAi -> requireDecisionsEvaluator()
        }
    }

    internal suspend fun evaluate(
        model: RuleModel,
        ruleDefinitions: List<RuleDefinition>,
        subject: ModelTransformedInput,
        decisionsLimiter: DecisionsRequestLimiter,
    ): RuleDefinitionsEvaluationResult =
        when (model) {
            is RuleModel.Local -> {
                check(subject is ModelTransformedInput.Tensor) { "Local evaluation requires a tensor" }
                requireLocalEvaluator().value.evaluate(ruleDefinitions, subject)
            }

            is RuleModel.OpenAi -> {
                check(subject is ModelTransformedInput.Encoded) { "OpenAI evaluation requires an encoded image" }
                requireDecisionsEvaluator().value.evaluate(ruleDefinitions, subject, decisionsLimiter)
            }
        }

    private fun requireLocalEvaluator(): Lazy<InferenceRuleEvaluator> =
        inferenceRuleEvaluator ?: throw InvalidRuleDefinitionException("Local rule evaluation is not configured")

    private fun requireDecisionsEvaluator(): Lazy<DecisionsApiRuleEvaluator> =
        decisionsApiRuleEvaluator ?: throw InvalidRuleDefinitionException("OpenAI rule evaluation is not configured")
}
