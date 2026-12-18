package io.konifer.infrastructure.rules

import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.infrastructure.vips.processor.ModelTransformedInput

interface RuleEvaluator<T : ModelTransformedInput> {
    suspend fun evaluate(
        ruleDefinitions: List<RuleDefinition>,
        subject: T,
    ): RuleDefinitionsEvaluationResult
}
