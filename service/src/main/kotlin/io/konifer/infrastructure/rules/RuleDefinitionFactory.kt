package io.konifer.infrastructure.rules

import io.konifer.common.http.EvaluateRuleDefinitionsRequest
import io.konifer.common.http.RuleProvider
import io.konifer.domain.rules.InvalidRuleDefinitionException
import io.konifer.domain.rules.LocalRuleModel
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionThreshold
import io.konifer.domain.rules.RuleDefinitions
import io.konifer.domain.rules.RuleModel
import io.konifer.domain.rules.RuleName
import io.konifer.domain.rules.RulePrompt

object RuleDefinitionFactory {
    fun create(
        name: String,
        provider: RuleProvider?,
        model: String?,
        prompts: List<String>,
        threshold: RuleDefinitionThreshold,
    ): RuleDefinition {
        val ruleName = RuleName(name)
        return when (provider ?: RuleProvider.default) {
            RuleProvider.LOCAL -> {
                val localModel =
                    if (model == null) {
                        LocalRuleModel.SIGLIP2_BASE_PATCH16_224
                    } else {
                        LocalRuleModel.entries.firstOrNull { it.value == model }
                            ?: throw InvalidRuleDefinitionException("Unsupported local model '$model' for rule '$name'")
                    }
                RuleDefinition(
                    model = RuleModel.Local(localModel),
                    name = ruleName,
                    prompts = prompts.map { RulePrompt(it.lowercase()) },
                    threshold = threshold,
                )
            }

            RuleProvider.OPEN_AI -> {
                if (model.isNullOrBlank()) {
                    throw InvalidRuleDefinitionException("OpenAI model must be specified for rule '$name'")
                }
                if (prompts.size != 1) {
                    throw InvalidRuleDefinitionException("OpenAI rule '$name' requires exactly one prompt")
                }
                RuleDefinition(
                    model = RuleModel.OpenAi(model),
                    name = ruleName,
                    prompts = listOf(RulePrompt(prompts.single())),
                    threshold = threshold,
                )
            }
        }
    }
}

fun EvaluateRuleDefinitionsRequest.toRuleDefinitions(): RuleDefinitions =
    RuleDefinitions(
        definitions.map { (val name, val prompts, val threshold, val provider, val model) ->
            RuleDefinitionFactory.create(
                name = name,
                provider = provider,
                model = model,
                prompts = prompts,
                threshold = RuleDefinitionThreshold(threshold),
            )
        },
    )
