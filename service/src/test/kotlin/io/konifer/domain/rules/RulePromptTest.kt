package io.konifer.domain.rules

import io.konifer.domain.rules.InvalidRuleDefinitionException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test

class RulePromptTest {
    @Test
    fun `constructor trims prompt and preserves capitalization`() {
        RulePrompt("  A Joshua Tree  ").prompt shouldBe "A Joshua Tree"
    }

    @Test
    fun `constructor rejects blank prompt after trimming`() {
        shouldThrow<InvalidRuleDefinitionException> {
            RulePrompt("   ")
        }.message shouldBe "Prompt must not be empty."
    }

    @Test
    fun `prompt equality ignores surrounding whitespace but preserves case`() {
        RulePrompt("DOG") shouldBe RulePrompt(" DOG ")
        RulePrompt("DOG") shouldNotBe RulePrompt("dog")
    }

    @Test
    fun `prompts cannot exceed maximum character limit`() {
        shouldThrow<InvalidRuleDefinitionException> {
            RulePrompt("a".repeat(257))
        }.message shouldBe "Prompt must not exceed 256 characters."
    }
}
