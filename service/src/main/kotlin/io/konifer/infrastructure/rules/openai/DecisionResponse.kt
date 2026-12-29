package io.konifer.infrastructure.rules.openai

import com.openai.models.decisions.Decision
import io.konifer.domain.rules.EvaluationScore
import io.konifer.domain.rules.InvalidRuleEvaluationResponseException
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleEvaluationRefusedException
import io.konifer.domain.rules.RuleEvaluationResult

internal fun List<Decision.Answer?>.toRuleResults(definitions: List<RuleDefinition>): List<RuleEvaluationResult> {
    if (any { it?.isRefusal() == true }) throw RuleEvaluationRefusedException()
    if (size != definitions.size) throw InvalidRuleEvaluationResponseException()

    val remaining = definitions.associateBy { it.name.value }.toMutableMap()
    return map { answer ->
        if (answer == null || !answer.isPredicate()) throw InvalidRuleEvaluationResponseException()
        val predicate = answer.asPredicate()
        val definition = remaining.remove(predicate.nameOrThrow()) ?: throw InvalidRuleEvaluationResponseException()
        val probability = predicate.probabilityOrThrow()
        if (probability !in 0.0..1.0) throw InvalidRuleEvaluationResponseException()

        RuleEvaluationResult(
            ruleDefinition = definition,
            evaluationScore = EvaluationScore(score = probability, matched = probability >= definition.threshold.value),
            promptScores = mapOf(definition.prompts.single() to probability),
        )
    }
}
