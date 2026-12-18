package io.konifer.infrastructure.rules.evaluate

import io.konifer.domain.rules.RuleModel
import io.konifer.infrastructure.rules.RuleEvaluator
import io.konifer.infrastructure.rules.inference.InferenceRuleEvaluator
import io.konifer.infrastructure.rules.openai.DecisionsApiRuleEvaluator

class RuleEvaluatorSelector(
    private val inferenceRuleEvaluator: Lazy<InferenceRuleEvaluator>?,
    private val decisionsApiRuleEvaluator: DecisionsApiRuleEvaluator?,
) {
    fun <T : Mode> select(model: RuleModel): RuleEvaluator
}
