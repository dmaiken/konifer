package io.konifer.infrastructure.rules

import com.typesafe.config.ConfigFactory
import io.konifer.domain.rules.InvalidRuleDefinitionException
import io.konifer.domain.rules.RuleDefinitionThreshold
import io.konifer.domain.rules.RuleName
import io.konifer.domain.rules.RulePrompt
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class RuleExtensionsTest {
    @Test
    fun `getRuleDefinitions returns empty list when rule definitions are not configured`() {
        ConfigFactory.parseString("").getRuleDefinitions().shouldBeEmpty()
    }

    @Test
    fun `getRuleDefinitions requires an explicit model for OpenAI rules`() {
        val config =
            ConfigFactory.parseString(
                """
                rule-definitions.tree {
                  provider = openai
                  prompts = ["a tree"]
                  threshold = 0.5
                }
                """.trimIndent(),
            )

        shouldThrow<InvalidRuleDefinitionException> {
            config.getRuleDefinitions()
        }.message shouldBe "OpenAI model must be specified for rule 'tree'"
    }

    @Test
    fun `configured OpenAI prompts preserve capitalization`() {
        val config =
            ConfigFactory.parseString(
                """rule-definitions.fruit { provider = openai, model = test, prompts = ["  Apple  "], threshold = 0.5 }""",
            )
        config.getRuleDefinitions().single().prompts shouldBe listOf(RulePrompt("Apple"))
    }

    @Test
    fun `invalid models and multiple OpenAI prompts fail during configuration parsing`() {
        for (properties in listOf(
            """provider = openai, model = " ", prompts = ["a"]""",
            """provider = openai, model = test, prompts = ["a", "b"]""",
            """provider = local, model = unknown, prompts = ["a"]""",
        )) {
            val config = ConfigFactory.parseString("rule-definitions.tree { $properties, threshold = 0.5 }")
            shouldThrow<InvalidRuleDefinitionException> { config.getRuleDefinitions() }
        }
    }

    @Test
    fun `getRuleDefinitions returns named definitions from hocon map keys`() {
        val config =
            ConfigFactory.parseString(
                """
                rule-definitions {
                  joshua-tree {
                    prompts = [
                      "a joshua tree",
                      "joshua tree national park"
                    ]
                    threshold = 0.7
                  }
                }
                """.trimIndent(),
            )

        val ruleDefinitions = config.getRuleDefinitions()

        ruleDefinitions shouldHaveSize 1
        with(ruleDefinitions.single()) {
            name shouldBe RuleName("joshua-tree")
            prompts shouldContainExactly listOf(RulePrompt("a joshua tree"), RulePrompt("joshua tree national park"))
            threshold shouldBe RuleDefinitionThreshold(0.7)
        }
    }

    @Test
    fun `getRuleDefinitions returns multiple named definitions from hocon map keys`() {
        val config =
            ConfigFactory.parseString(
                """
                rule-definitions {
                  joshua-tree {
                    prompts = ["a joshua tree"]
                    threshold = 0.7
                  }
                  kermit-the-frog {
                    prompts = ["Kermit the frog"]
                    threshold = 0.8
                  }
                }
                """.trimIndent(),
            )

        val ruleDefinitionsByName = config.getRuleDefinitions().associateBy { it.name }

        ruleDefinitionsByName.keys shouldBe setOf(RuleName("joshua-tree"), RuleName("kermit-the-frog"))
        with(ruleDefinitionsByName.getValue(RuleName("joshua-tree"))) {
            prompts shouldContainExactly listOf(RulePrompt("a joshua tree"))
            threshold shouldBe RuleDefinitionThreshold(0.7)
        }
        with(ruleDefinitionsByName.getValue(RuleName("kermit-the-frog"))) {
            prompts shouldContainExactly listOf(RulePrompt("kermit the frog"))
            threshold shouldBe RuleDefinitionThreshold(0.8)
        }
    }

    @Test
    fun `getRuleDefinitions rejects rule definitions that are not objects`() {
        val config =
            ConfigFactory.parseString(
                """
                rule-definitions {
                  joshua-tree = "not an object"
                }
                """.trimIndent(),
            )

        shouldThrow<IllegalArgumentException> {
            config.getRuleDefinitions()
        }.message shouldBe "Configuration for rule 'joshua-tree' must be an object"
    }

    @Test
    fun `getRuleDefinitions rejects invalid rule names from hocon map keys`() {
        val config =
            ConfigFactory.parseString(
                """
                rule-definitions {
                  "this-rule-name-is-far-too-long-for-konifer" {
                    prompts = ["a joshua tree"]
                    threshold = 0.7
                  }
                }
                """.trimIndent(),
            )

        shouldThrow<InvalidRuleDefinitionException> {
            config.getRuleDefinitions()
        }.message shouldBe "Rule name cannot be longer than 32 characters"
    }
}
