package io.konifer.domain.rules

import io.konifer.domain.rules.InvalidRuleDefinitionException
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class RuleDefinitionsTest {
    @Test
    fun `cannot have more than 10 rule definitions`() {
        val definitions =
            List(11) {
                RuleDefinition(
                    model = RuleModel.Local(LocalRuleModel.SIGLIP2_BASE_PATCH16_224),
                    name = RuleName("test-rule-$it"),
                    prompts = listOf(RulePrompt("prompt-$it")),
                    threshold = RuleDefinitionThreshold(0.5),
                )
            }

        shouldThrow<InvalidRuleDefinitionException> {
            RuleDefinitions(definitions)
        }.message shouldBe "Maximum of 10 rule definitions allowed per request"
    }

    @Test
    fun `cannot have empty rule definitions`() {
        shouldThrow<InvalidRuleDefinitionException> {
            RuleDefinitions(emptyList())
        }.message shouldBe "At least one rule request is required"
    }

    @Test
    fun `rejects case insensitive duplicate names across providers`() {
        val local =
            RuleDefinition(
                model = RuleModel.Local(LocalRuleModel.SIGLIP2_BASE_PATCH16_224),
                name = RuleName("tree"),
                prompts = listOf(RulePrompt("tree")),
                threshold = RuleDefinitionThreshold(0.5),
            )
        val remote = local.copy(name = RuleName("TREE"), model = RuleModel.OpenAi("test-model"))
        shouldThrow<InvalidRuleDefinitionException> {
            RuleDefinitions(listOf(local, remote))
        }.message shouldBe "Duplicate rule name 'tree'"
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 9])
    fun `can have definitions between min and max`(definitionAmount: Int) {
        val definitions =
            List(definitionAmount) {
                RuleDefinition(
                    model = RuleModel.Local(LocalRuleModel.SIGLIP2_BASE_PATCH16_224),
                    name = RuleName("test-rule-$it"),
                    prompts = listOf(RulePrompt("prompt-$it")),
                    threshold = RuleDefinitionThreshold(0.5),
                )
            }

        shouldNotThrowAny {
            RuleDefinitions(definitions)
        }
    }
}
