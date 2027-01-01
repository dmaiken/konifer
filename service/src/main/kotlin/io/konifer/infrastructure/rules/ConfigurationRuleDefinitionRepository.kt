package io.konifer.infrastructure.rules

import io.konifer.domain.ports.RuleDefinitionRepository
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleName
import io.ktor.server.config.ApplicationConfigurationException

class ConfigurationRuleDefinitionRepository(
    ruleDefinitions: List<RuleDefinition>,
) : RuleDefinitionRepository {
    private val definitionsByName =
        buildMap {
            ruleDefinitions.forEach { definition ->
                if (put(definition.name, definition) != null) {
                    throw ApplicationConfigurationException(
                        "Duplicate rule definition '${definition.name.value}'. Rule names are case-insensitive.",
                    )
                }
            }
        }

    val definitions: Collection<RuleDefinition>
        get() = definitionsByName.values

    operator fun contains(name: RuleName): Boolean = name in definitionsByName

    override fun fetch(ruleName: RuleName): RuleDefinition =
        definitionsByName[ruleName]
            ?: throw IllegalArgumentException("Rule with name: '${ruleName.value}' not found")
}
