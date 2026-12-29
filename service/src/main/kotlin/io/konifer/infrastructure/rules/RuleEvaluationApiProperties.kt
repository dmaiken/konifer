package io.konifer.infrastructure.rules

import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import io.konifer.common.http.RuleProvider
import io.konifer.domain.rules.InvalidRuleDefinitionException
import io.konifer.domain.rules.RuleDefinitions
import io.konifer.domain.rules.RuleModel
import io.konifer.infrastructure.property.ConfigurationPropertyKeys
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.ApiPropertyKeys
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.ApiPropertyKeys.RuleEvaluationPropertyKeys
import io.ktor.server.config.ApplicationConfigurationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.hocon.Hocon
import kotlinx.serialization.hocon.decodeFromConfig

private const val API_PATH = "${ConfigurationPropertyKeys.API}.${ApiPropertyKeys.RULE_EVALUATION}"

@Serializable
data class RuleEvaluationApiProperties(
    @SerialName(RuleEvaluationPropertyKeys.ENABLED)
    val enabled: Boolean = false,
    @SerialName(RuleEvaluationPropertyKeys.PROVIDERS)
    val providers: Set<RuleProvider> = setOf(RuleProvider.LOCAL),
) {
    init {
        if (enabled && providers.isEmpty()) {
            throw ApplicationConfigurationException("$API_PATH.providers must include at least one provider when enabled")
        }
    }

    val enabledProviders: Set<RuleProvider>
        get() = if (enabled) providers else emptySet()

    fun requireAllowed(rules: RuleDefinitions) {
        rules.definitions.forEach { definition ->
            val provider = definition.model.provider
            if (provider !in enabledProviders) {
                val name =
                    when (provider) {
                        RuleProvider.LOCAL -> "Local"
                        RuleProvider.OPEN_AI -> "OpenAI"
                    }
                throw InvalidRuleDefinitionException("$name rule evaluation is not enabled for the Rule Evaluation API")
            }
        }
    }
}

internal val RuleModel.provider: RuleProvider
    get() =
        when (this) {
            is RuleModel.Local -> RuleProvider.LOCAL
            is RuleModel.OpenAi -> RuleProvider.OPEN_AI
        }

@OptIn(ExperimentalSerializationApi::class)
fun Config.getRuleEvaluationApiProperties(): RuleEvaluationApiProperties =
    try {
        if (hasPathOrNull(API_PATH)) {
            Hocon.decodeFromConfig<RuleEvaluationApiProperties>(getConfig(API_PATH))
        } else {
            RuleEvaluationApiProperties()
        }
    } catch (e: ConfigException) {
        throw ApplicationConfigurationException("Invalid $API_PATH configuration: ${e.message}", e)
    } catch (e: SerializationException) {
        throw ApplicationConfigurationException("Invalid $API_PATH configuration: ${e.message}", e)
    }
