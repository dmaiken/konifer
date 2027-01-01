package io.konifer.domain.rules

import kotlinx.serialization.Serializable

data class RuleDefinition(
    val model: RuleModel,
    val name: RuleName,
    val prompts: List<RulePrompt>,
    val threshold: RuleDefinitionThreshold,
) {
    init {
        if (prompts.isEmpty()) {
            throw InvalidRuleDefinitionException("Rule prompts cannot be empty")
        }
        if (prompts.size > 100) {
            throw InvalidRuleDefinitionException("Cannot have more than 100 prompts per rule definition")
        }
        if (prompts.distinct().size != prompts.size) {
            throw InvalidRuleDefinitionException("Rule prompts must be distinct")
        }
    }
}

@JvmInline
value class RuleDefinitions(
    val definitions: List<RuleDefinition>,
) {
    init {
        if (definitions.isEmpty()) {
            throw InvalidRuleDefinitionException("At least one rule request is required")
        }
        if (definitions.size > 10) {
            throw InvalidRuleDefinitionException("Maximum of 10 rule definitions allowed per request")
        }
        val names = mutableSetOf<RuleName>()
        definitions.forEach { definition ->
            if (!names.add(definition.name)) {
                throw InvalidRuleDefinitionException("Duplicate rule name '${definition.name.value}'")
            }
        }
    }
}

@JvmInline
@Serializable
value class RuleDefinitionThreshold(
    val value: Double,
) {
    init {
        if (value !in 0.0..1.0) {
            throw InvalidRuleDefinitionException("Rule threshold must be between 0.0 and 1.0")
        }
    }
}
