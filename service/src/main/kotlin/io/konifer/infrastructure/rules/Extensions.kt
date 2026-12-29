package io.konifer.infrastructure.rules

import com.typesafe.config.Config
import com.typesafe.config.ConfigObject
import io.konifer.common.http.RuleProvider
import io.konifer.domain.rules.LocalRuleModels
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionThreshold
import io.konifer.domain.rules.RuleModel
import io.konifer.domain.rules.RuleName
import io.konifer.domain.rules.RulePrompt
import io.konifer.domain.rules.toLocalRuleModel
import io.konifer.infrastructure.property.ConfigurationPropertyKeys
import io.ktor.server.config.ApplicationConfigurationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.hocon.Hocon
import kotlinx.serialization.hocon.decodeFromConfig
import kotlin.math.sqrt

fun FloatArray.l2Normalize(): FloatArray {
    var sum = 0.0
    for (value in this) {
        sum += value * value
    }

    val norm = sqrt(sum).toFloat()
    require(norm > 0f) { "Cannot normalize zero-length embedding" }

    return FloatArray(size) { index -> this[index] / norm }
}

@OptIn(ExperimentalSerializationApi::class)
fun Config.getRuleDefinitions(): List<RuleDefinition> =
    try {
        this@getRuleDefinitions
            .takeIf { it.hasPath(ConfigurationPropertyKeys.RULE_DEFINITIONS) }
            ?.getConfig(ConfigurationPropertyKeys.RULE_DEFINITIONS)
            ?.root()
            ?.map { [ruleName, ruleDefinition] ->
                val rootNodeConfig =
                    (ruleDefinition as? ConfigObject)?.toConfig()
                        ?: throw IllegalArgumentException("Configuration for rule '$ruleName' must be an object")
                (val provider, val model, val prompts, val threshold) = Hocon.decodeFromConfig<ConfiguredRuleDefinition>(rootNodeConfig)
                val ruleModel =
                    when (provider) {
                        RuleProvider.LOCAL -> {
                            RuleModel.Local((model ?: LocalRuleModels.SIGLIP2_BASE_PATCH16_224).toLocalRuleModel())
                        }

                        RuleProvider.OPEN_AI -> {
                            val model =
                                model?.takeIf { it.isNotBlank() }
                                    ?: throw IllegalArgumentException("OpenAI model must be specified for rule '$ruleName'")
                            RuleModel.OpenAi(model)
                        }
                    }

                RuleDefinition(
                    name = RuleName(ruleName),
                    prompts = prompts.map { RulePrompt(it) },
                    threshold = threshold,
                    model = ruleModel,
                )
            } ?: emptyList()
    } catch (e: ApplicationConfigurationException) {
        throw IllegalArgumentException("Failed to populate rules: ${e.message}", e)
    }

@Serializable
private data class ConfiguredRuleDefinition(
    @SerialName(ConfigurationPropertyKeys.RuleDefinitionPropertyKeys.PROVIDER)
    val provider: RuleProvider = RuleProvider.default,
    @SerialName(ConfigurationPropertyKeys.RuleDefinitionPropertyKeys.MODEL)
    val model: String? = null,
    @SerialName(ConfigurationPropertyKeys.RuleDefinitionPropertyKeys.PROMPTS)
    val prompts: List<String>,
    @SerialName(ConfigurationPropertyKeys.RuleDefinitionPropertyKeys.THRESHOLD)
    val threshold: RuleDefinitionThreshold,
)
