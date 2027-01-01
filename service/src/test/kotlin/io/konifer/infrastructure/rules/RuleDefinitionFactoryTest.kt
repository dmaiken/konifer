package io.konifer.infrastructure.rules

import io.konifer.common.http.EvaluateRuleDefinitionsRequest
import io.konifer.common.http.RuleDefinitionRequest
import io.konifer.common.http.RuleProvider
import io.konifer.domain.rules.InvalidRuleDefinitionException
import io.konifer.domain.rules.LocalRuleModel
import io.konifer.domain.rules.RuleModel
import io.konifer.domain.rules.RulePrompt
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class RuleDefinitionFactoryTest {
    private val local = RuleDefinitionRequest("fruit", listOf(" Apple ", "PEAR"), 0.5)
    private val remote = local.copy(provider = RuleProvider.OPEN_AI, model = "Custom-Model", prompts = listOf(" Apple "))

    private fun RuleDefinitionRequest.convert() =
        EvaluateRuleDefinitionsRequest(definitions = listOf(this)).toRuleDefinitions().definitions.single()

    @Test
    fun `implicit and explicit local models normalize prompts before checking uniqueness`() {
        val model = LocalRuleModel.SIGLIP2_BASE_PATCH16_224
        val definition = local.convert()
        definition.model shouldBe RuleModel.Local(model)
        definition.prompts shouldBe listOf(RulePrompt("apple"), RulePrompt("pear"))
        local.copy(provider = RuleProvider.LOCAL, model = model.value).convert() shouldBe definition
        shouldThrow<InvalidRuleDefinitionException> { local.copy(prompts = listOf("Apple", " apple ")).convert() }
    }

    @Test
    fun `explicit local model must be supported`() {
        for (model in listOf("", " ", "unknown")) {
            shouldThrow<InvalidRuleDefinitionException> { local.copy(model = model).convert() }
        }
    }

    @Test
    fun `OpenAI preserves model and prompt case`() {
        (val model, val prompts) = remote.convert()
        model shouldBe RuleModel.OpenAi("Custom-Model")
        prompts shouldBe listOf(RulePrompt("Apple"))
    }

    @Test
    fun `OpenAI requires a nonblank model and exactly one prompt`() {
        for (model in listOf(null, "", " ")) {
            shouldThrow<InvalidRuleDefinitionException> { remote.copy(model = model).convert() }
        }
        for (prompts in listOf(emptyList(), listOf(" "), local.prompts)) {
            shouldThrow<InvalidRuleDefinitionException> { remote.copy(prompts = prompts).convert() }
        }
    }
}
