package io.konifer.asset.store

import io.konifer.BaseFunctionalTest
import io.konifer.DecisionsStub
import io.konifer.ImageFactory
import io.konifer.common.http.StoreAssetRequest
import io.konifer.infrastructure.rules.inference.Siglip2ModelFiles
import io.konifer.matchers.shouldBeSuccessful
import io.konifer.testInMemory
import io.konifer.testInMemoryHandle
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.ktor.server.config.ApplicationConfigurationException
import io.mockk.mockkObject
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.junitpioneer.jupiter.ClearEnvironmentVariable
import org.junitpioneer.jupiter.SetEnvironmentVariable

class UploadRulesetStartupTest : BaseFunctionalTest() {
    @ParameterizedTest
    @ValueSource(strings = ["/**", "/photos/cover", "/photos/*", "/photos/**"])
    fun `missing references prevent startup even without definitions or evaluation API`(path: String) {
        val config = """paths."$path".upload-ruleset.reject-rules = [{ rule = missing }]"""
        testInMemoryHandle(configuration = config).use { handle ->
            shouldThrow<ApplicationConfigurationException> { handle.start() }.message shouldBe
                """Undefined rule 'missing' referenced by paths."$path".upload-ruleset.reject-rules[0]"""
        }
    }

    @Test
    @ClearEnvironmentVariable(key = "OPENAI_API_KEY")
    fun `duplicate identifiers prevent startup before provider configuration`() {
        val config =
            """
            rule-definitions {
                tree { prompts = ["tree"], threshold = 0.5 }
                TREE { provider = openai, model = gpt-6-luna, prompts = ["Tree?"], threshold = 0.5 }
            }
            """.trimIndent()
        testInMemoryHandle(configuration = config).use { handle ->
            shouldThrow<ApplicationConfigurationException> { handle.start() }.message shouldBe
                "Duplicate rule definition 'tree'. Rule names are case-insensitive."
        }
    }

    @Test
    @ClearEnvironmentVariable(key = "OPENAI_API_KEY")
    fun `an inactive inherited reference fails before model or API key checks`() {
        val config =
            """
            rule-definitions.tree { prompts = ["tree"], threshold = 0.5 }
            api.rule-evaluation { enabled = true, providers = [openai] }
            paths {
                "/**".upload-ruleset { default = accept, accept-rules = [{ rule = missing }] }
                "/photos/**".upload-ruleset.default = reject
            }
            """.trimIndent()
        mockkObject(Siglip2ModelFiles) {
            testInMemoryHandle(configuration = config).use { handle ->
                shouldThrow<ApplicationConfigurationException> { handle.start() }.message shouldBe
                    """Undefined rule 'missing' referenced by paths."/**".upload-ruleset.accept-rules[0]"""
            }
            verify(exactly = 0) { Siglip2ModelFiles.modelDir() }
        }
    }

    @Test
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `exact paths inherit validated rules from root and wildcard paths`() {
        val config =
            """
            rule-definitions.tree { provider = openai, model = gpt-6-luna, prompts = ["Tree?"], threshold = 0.5 }
            paths {
                "/**".upload-ruleset.accept-rules = [{ rule = TREE }]
                "/photos/*".upload-ruleset.modify-rules = [{ rule = Tree, labels = { kind = tree } }]
                "/photos/cover".upload-ruleset.default = reject
            }
            """.trimIndent()
        DecisionsStub().use { stub ->
            testInMemory(configuration = config, modules = listOf(stub.clientModule)) {
                stub.clientCreations.get() shouldBe 0
                val (bytes, attributes) = ImageFactory.testImage()
                val result = konifer().storeAsset("photos/cover", attributes.format, StoreAssetRequest(), bytes)
                result.shouldBeSuccessful().body.labels shouldBe mapOf("kind" to "tree")
                stub.requests.size shouldBe 1
            }
        }
    }
}
