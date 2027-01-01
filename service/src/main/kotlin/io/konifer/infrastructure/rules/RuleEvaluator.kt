package io.konifer.infrastructure.rules

import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.infrastructure.vips.processor.ModelTransformedInput

/** Evaluates a batch of rule definitions for a single model. */
interface RuleEvaluator<T : ModelTransformedInput> {
    suspend fun evaluate(
        ruleDefinitions: List<RuleDefinition>,
        subject: T,
    ): RuleDefinitionsEvaluationResult
}
