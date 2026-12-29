package io.konifer.infrastructure.rules.openai

import com.openai.models.decisions.Decision.Answer
import io.konifer.domain.rules.InvalidRuleEvaluationResponseException
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionThreshold
import io.konifer.domain.rules.RuleEvaluationRefusedException
import io.konifer.domain.rules.RuleModel
import io.konifer.domain.rules.RuleName
import io.konifer.domain.rules.RulePrompt
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DecisionResponseTest {
    private val rules =
        listOf("a", "b").map {
            RuleDefinition(RuleModel.OpenAi("model"), RuleName(it), listOf(RulePrompt(it)), RuleDefinitionThreshold(0.5))
        }

    private fun predicate(
        name: String,
        probability: Double = 0.5,
    ) = Answer.ofPredicate(
        Answer.Predicate
            .builder()
            .name(name)
            .probability(probability)
            .build(),
    )

    @Test
    fun `answers are matched to definitions by name`() {
        val results = listOf(predicate("b", 0.0), predicate("a", 1.0)).toRuleResults(rules)
        results.map { it.ruleDefinition } shouldBe rules.reversed()
        results.map { it.evaluationScore.matched } shouldBe listOf(false, true)
    }

    @Test
    fun `one refusal fails the whole batch`() {
        val refusal =
            Answer.ofRefusal(
                Answer.Refusal
                    .builder()
                    .name("a")
                    .build(),
            )
        shouldThrow<RuleEvaluationRefusedException> { listOf(refusal).toRuleResults(rules.take(1)) }
        shouldThrow<RuleEvaluationRefusedException> { listOf(predicate("b"), refusal).toRuleResults(rules) }
    }

    @Test
    fun `answers must cover the batch exactly once`() {
        val a = predicate("a")
        for (answers in listOf(listOf(a), listOf(a, a), listOf(a, predicate("other")), listOf(a, predicate("b"), a))) {
            shouldThrow<InvalidRuleEvaluationResponseException> { answers.toRuleResults(rules) }
        }
    }

    @Test
    fun `probabilities must be finite and within the unit interval`() {
        for (value in listOf(-0.01, 1.01, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            shouldThrow<InvalidRuleEvaluationResponseException> { listOf(predicate("a", value), predicate("b")).toRuleResults(rules) }
        }
    }
}
