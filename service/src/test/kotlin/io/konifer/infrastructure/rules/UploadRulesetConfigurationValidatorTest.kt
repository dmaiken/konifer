package io.konifer.infrastructure.rules

import com.typesafe.config.ConfigFactory
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.ktor.server.config.ApplicationConfigurationException
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class UploadRulesetConfigurationValidatorTest {
    @ParameterizedTest
    @CsvSource(
        "accept-rules, reject",
        "accept-rules, accept",
        "reject-rules, accept",
        "reject-rules, reject",
        "modify-rules, accept",
    )
    fun `missing references identify the declaring path and list index regardless of default`(
        list: String,
        action: String,
    ) {
        val config =
            ConfigFactory.parseString(
                """
                rule-definitions.tree { prompts = ["tree"], threshold = 0.5 }
                paths."/photos.v2/*/**".upload-ruleset {
                    default = $action
                    $list = [{ rule = tree }, { rule = missing }]
                }
                """.trimIndent(),
            )
        val validator = UploadRulesetConfigurationValidator(ConfigurationRuleDefinitionRepository(config.getRuleDefinitions()))
        shouldThrow<ApplicationConfigurationException> { validator.validate(config) }.message shouldBe
            """Undefined rule 'missing' referenced by paths."/photos.v2/*/**".upload-ruleset.$list[1]"""
    }

    @Test
    fun `multiple paths and actions can reuse the same definition with different capitalization`() {
        val config =
            ConfigFactory.parseString(
                """
                rule-definitions {
                    Tree { prompts = ["tree"], threshold = 0.5 }
                    unused { prompts = ["sky"], threshold = 0.5 }
                }
                paths {
                    "/**".upload-ruleset {
                        default = reject
                        accept-rules = [{ rule = TREE }]
                        modify-rules = [{ rule = tree, labels = { kind = tree } }]
                    }
                    "/photos/*".upload-ruleset.accept-rules = [{ rule = Tree }]
                    "/photos/cover".upload-ruleset.default = accept
                }
                """.trimIndent(),
            )
        UploadRulesetConfigurationValidator(ConfigurationRuleDefinitionRepository(config.getRuleDefinitions())).validate(config)
    }

    @Test
    fun `paths without references require no definitions`() {
        val validator = UploadRulesetConfigurationValidator(ConfigurationRuleDefinitionRepository(emptyList()))
        validator.validate(ConfigFactory.empty())
        validator.validate(ConfigFactory.parseString("""paths { "/**".upload-ruleset.default = reject, "/photos/**" = {} }"""))
    }
}
