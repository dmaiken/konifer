package io.konifer.infrastructure.rules

import io.konifer.domain.rules.LocalRuleModel
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionThreshold
import io.konifer.domain.rules.RuleModel
import io.konifer.domain.rules.RuleName
import io.konifer.domain.rules.RulePrompt
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.ktor.server.config.ApplicationConfigurationException
import org.junit.jupiter.api.Test

class ConfigurationRuleDefinitionRepositoryTest {
    @Test
    fun `fetch returns configured rule definition`() {
        val ruleDefinition = ruleDefinition(prompts = listOf("an image of a dog"))
        val repository =
            ConfigurationRuleDefinitionRepository(
                listOf(ruleDefinition),
            )

        repository.fetch(RuleName("dogs only")) shouldBe ruleDefinition
    }

    @Test
    fun `fetch uses normalized rule name value`() {
        val ruleDefinition = ruleDefinition(prompts = listOf("an image of a dog"))
        val repository =
            ConfigurationRuleDefinitionRepository(
                listOf(ruleDefinition),
            )

        repository.fetch(RuleName("DOGS ONLY")) shouldBe ruleDefinition
    }

    @Test
    fun `fetch throws when rule is not configured`() {
        val repository =
            ConfigurationRuleDefinitionRepository(
                listOf(ruleDefinition(name = "cats only", prompts = listOf("an image of a cat"))),
            )

        shouldThrow<IllegalArgumentException> {
            repository.fetch(RuleName("dogs only"))
        }.message shouldBe "Rule with name: 'dogs only' not found"
    }

    @Test
    fun `constructor rejects duplicate rule names`() {
        shouldThrow<ApplicationConfigurationException> {
            ConfigurationRuleDefinitionRepository(
                listOf(
                    ruleDefinition(name = "dogs only", prompts = listOf("an image of a dog")),
                    ruleDefinition(name = "DOGS ONLY", prompts = listOf("another image of a dog")),
                ),
            )
        }.message shouldBe "Duplicate rule definition 'dogs only'. Rule names are case-insensitive."
    }

    private fun ruleDefinition(
        name: String = "dogs only",
        prompts: List<String>,
    ): RuleDefinition =
        RuleDefinition(
            model = RuleModel.Local(LocalRuleModel.SIGLIP2_BASE_PATCH16_224),
            name = RuleName(name),
            prompts = prompts.map { RulePrompt(it) },
            threshold = RuleDefinitionThreshold(0.8),
        )
}
