package io.konifer.asset.store

import com.openai.client.OpenAIClientAsync
import com.openai.client.okhttp.OpenAIOkHttpClientAsync
import com.sun.net.httpserver.HttpServer
import io.konifer.BaseFunctionalTest
import io.konifer.ImageFactory
import io.konifer.common.http.ErrorCode
import io.konifer.common.http.EvaluateRuleDefinitionsRequest
import io.konifer.common.http.RuleDefinitionRequest
import io.konifer.common.http.RuleProvider
import io.konifer.common.http.StoreAssetRequest
import io.konifer.common.image.ImageFormat
import io.konifer.infrastructure.vips.processor.VipsImageProcessor
import io.konifer.infrastructure.vips.processor.VipsModelProcessor
import io.konifer.matchers.shouldBeSuccessful
import io.konifer.matchers.shouldHaveHttpError
import io.konifer.matchers.shouldHaveNoEmbeddedMetadata
import io.konifer.testInMemory
import io.konifer.testInMemoryHandle
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.ktor.server.config.ApplicationConfigurationException
import io.mockk.spyk
import io.mockk.verify
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.junitpioneer.jupiter.ClearEnvironmentVariable
import org.junitpioneer.jupiter.SetEnvironmentVariable
import org.koin.core.module.dsl.onClose
import org.koin.core.module.dsl.withOptions
import org.koin.dsl.module
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.encoding.Base64

class OpenAiUploadRulesTest : BaseFunctionalTest() {
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    @ClearEnvironmentVariable(key = "OPENAI_API_KEY")
    fun `deployments without OpenAI rules can start without an API key`(configureLocalRule: Boolean) {
        val localConfiguration =
            if (configureLocalRule) {
                """
                rule-definitions.tree {
                    prompts = ["a tree"]
                    threshold = 0.5
                }
                """.trimIndent()
            } else {
                null
            }

        testInMemoryHandle(configuration = localConfiguration).use { it.start() }
    }

    @Test
    @ClearEnvironmentVariable(key = "OPENAI_API_KEY")
    fun `configured OpenAI upload rules require an API key at startup`() {
        testInMemoryHandle(configuration = configuration).use { handle ->
            shouldThrow<ApplicationConfigurationException> { handle.start() }.message shouldBe
                "OPENAI_API_KEY is required when OpenAI rules are configured"
        }
    }

    @Test
    @ClearEnvironmentVariable(key = "OPENAI_API_KEY")
    fun `ad hoc OpenAI rules without an API key fail before any model preprocessing`() {
        val modelProcessor = spyk(VipsModelProcessor())
        testInMemory(
            configuration = "api.rule-evaluation.enabled = true",
            modules = listOf(module { single<VipsModelProcessor> { modelProcessor } }),
        ) {
            val (image, attributes) = ImageFactory.testImage()
            val error =
                konifer()
                    .evaluateRules(
                        format = attributes.format,
                        bytes = image,
                        request =
                            EvaluateRuleDefinitionsRequest(
                                definitions =
                                    listOf(
                                        RuleDefinitionRequest("local-tree", listOf("a tree"), 0.5),
                                        RuleDefinitionRequest(
                                            "remote-tree",
                                            listOf("a tree"),
                                            0.5,
                                            RuleProvider.OPEN_AI,
                                            "test-decisions-model",
                                        ),
                                    ),
                            ),
                    ).shouldHaveHttpError(400)
            error.code shouldBe ErrorCode.INVALID_REQUEST
            error.message shouldBe "OpenAI rule evaluation is not configured"
        }
        verify(exactly = 0) { modelProcessor.process(any(), any(), any(), any()) }
    }

    @Test
    @SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
    fun `OpenAI upload rules accept or reject images with the evaluation endpoint disabled`() {
        val clientCreations = AtomicInteger()
        val requests = ConcurrentLinkedQueue<JsonObject>()
        val decisions = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        decisions.createContext("/v1/decisions") { exchange ->
            exchange.use {
                val request = Json.parseToJsonElement(exchange.requestBody.reader().readText()).jsonObject
                requests.add(request)
                val response = """{"answers":[{"name":"remote-tree","type":"predicate","probability":0.9}]}""".encodeToByteArray()
                exchange.responseHeaders.set("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, response.size.toLong())
                exchange.responseBody.write(response)
            }
        }
        decisions.start()
        val imageProcessor = spyk(VipsImageProcessor())
        try {
            testInMemory(
                configuration = configuration,
                modules =
                    listOf(
                        module {
                            single<OpenAIClientAsync> {
                                clientCreations.incrementAndGet()
                                OpenAIOkHttpClientAsync
                                    .builder()
                                    .apiKey("test-key")
                                    .baseUrl("http://127.0.0.1:${decisions.address.port}/v1")
                                    .maxRetries(0)
                                    .build()
                            } withOptions {
                                onClose { client -> client?.close() }
                            }
                            single<VipsImageProcessor> { imageProcessor }
                        },
                    ),
            ) {
                val image = javaClass.getResourceAsStream("/images/metadata/exif-xmp-iptc.jpg")!!.use { it.readBytes() }
                val client = konifer()
                client
                    .evaluateRules(
                        format = ImageFormat.JPEG,
                        bytes = image,
                        request =
                            EvaluateRuleDefinitionsRequest(
                                definitions = listOf(RuleDefinitionRequest("remote-tree", listOf("a tree"), 0.5)),
                            ),
                    ).shouldHaveHttpError(404)
                clientCreations.get() shouldBe 0

                val accepted =
                    client
                        .storeAsset("allowed/tree", ImageFormat.JPEG, StoreAssetRequest(), image)
                        .shouldBeSuccessful()
                        .body
                accepted.labels shouldBe mapOf("kind" to "tree")
                accepted.variants
                    .single()
                    .attributes.width shouldBe 200

                val rejected =
                    client
                        .storeAsset("blocked/tree", ImageFormat.JPEG, StoreAssetRequest(), image)
                        .shouldHaveHttpError(400)
                rejected.code shouldBe ErrorCode.ASSET_REJECTED
                rejected.message shouldBe "Tree uploads are blocked"

                clientCreations.get() shouldBe 1
            }
        } finally {
            decisions.stop(0)
        }

        verify(exactly = 1) { imageProcessor.preprocess(any(), any(), any(), any(), any()) }
        requests.size shouldBe 2
        requests.forEach { request ->
            request.getValue("model").jsonPrimitive.content shouldBe "test-decisions-model"
            val input =
                request
                    .getValue("input")
                    .jsonArray
                    .single()
                    .jsonObject
            val image =
                input
                    .getValue("content")
                    .jsonArray
                    .single()
                    .jsonObject
            val imageUrl = image.getValue("image_url").jsonPrimitive.content
            imageUrl shouldStartWith "data:image/jpeg;base64,/9j/"
            Base64.decode(imageUrl.substringAfter(',')).shouldHaveNoEmbeddedMetadata()
        }
    }

    private val configuration =
        """
        api.rule-evaluation.enabled = false
        rule-definitions {
            remote-tree {
                provider = openai
                model = test-decisions-model
                prompts = ["a tree"]
                threshold = 0.5
            }
        }
        paths {
            "/allowed/**" {
                transform.preprocessing {
                    enabled = true
                    width = 200
                }
                upload-ruleset {
                    default = reject
                    accept-rules = [{ rule = remote-tree }]
                    modify-rules = [{ rule = remote-tree, labels = { kind = tree } }]
                }
            }
            "/blocked/**" {
                upload-ruleset {
                    default = accept
                    reject-rules = [{ rule = remote-tree, violation-response = "Tree uploads are blocked" }]
                }
            }
        }
        """.trimIndent()
}
