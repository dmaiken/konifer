package io.konifer.infrastructure.rules

import com.typesafe.config.Config
import com.typesafe.config.ConfigException
import com.typesafe.config.ConfigObject
import com.typesafe.config.ConfigUtil
import io.konifer.domain.rules.InvalidRuleDefinitionException
import io.konifer.domain.rules.upload.UploadRule
import io.konifer.domain.rules.upload.UploadRuleset
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.PATH_CONFIGURATION
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.PathPropertyKeys.UPLOAD_RULESET
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.PathPropertyKeys.UploadRulesetPropertyKeys.ACCEPT_RULES
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.PathPropertyKeys.UploadRulesetPropertyKeys.MODIFY_RULES
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.PathPropertyKeys.UploadRulesetPropertyKeys.REJECT_RULES
import io.ktor.server.config.ApplicationConfigurationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.hocon.Hocon
import kotlinx.serialization.hocon.decodeFromConfig

class UploadRulesetConfigurationValidator(
    private val repository: ConfigurationRuleDefinitionRepository,
) {
    fun validate(config: Config) {
        if (!config.hasPath(PATH_CONFIGURATION)) return

        // A more specific path can change the default action and activate an inherited list.
        config.getConfig(PATH_CONFIGURATION).root().forEach { [path, value] ->
            val node = (value as? ConfigObject)?.toConfig() ?: return@forEach
            if (!node.hasPath(UPLOAD_RULESET)) return@forEach

            val location = ConfigUtil.joinPath(PATH_CONFIGURATION, path, UPLOAD_RULESET)
            (val acceptRules, val rejectRules, val editRules) = decodeRuleset(node, location)
            validateReferences(acceptRules, "$location.$ACCEPT_RULES")
            validateReferences(rejectRules, "$location.$REJECT_RULES")
            validateReferences(editRules, "$location.$MODIFY_RULES")
        }
    }

    private fun validateReferences(
        rules: List<UploadRule>,
        location: String,
    ) {
        rules.forEachIndexed { index, reference ->
            if (reference.rule !in repository) {
                throw ApplicationConfigurationException("Undefined rule '${reference.rule.value}' referenced by $location[$index]")
            }
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun decodeRuleset(
        node: Config,
        location: String,
    ): UploadRuleset =
        try {
            Hocon.decodeFromConfig<UploadRuleset>(node.getConfig(UPLOAD_RULESET))
        } catch (e: ConfigException) {
            throw ApplicationConfigurationException("Invalid $location: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw ApplicationConfigurationException("Invalid $location: ${e.message}", e)
        } catch (e: InvalidRuleDefinitionException) {
            throw ApplicationConfigurationException("Invalid $location: ${e.message}", e)
        }
}
