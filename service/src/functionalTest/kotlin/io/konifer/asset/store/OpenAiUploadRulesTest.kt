package io.konifer.asset.store

import com.openai.client.OpenAIClientAsync
import com.openai.client.okhttp.OpenAIOkHttpClientAsync
import com.sun.net.httpserver.HttpServer
import io.konifer.BaseFunctionalTest
import io.konifer.ImageFactory
import io.konifer.common.http.ErrorCode
import io.konifer.common.http.EvaluateRuleDefinitionsRequest
import io.konifer.common.http.RuleDefinitionRequest
import io.konifer.common.http.StoreAssetRequest
import io.konifer.common.image.ImageFormat
import io.konifer.infrastructure.vips.processor.VipsImageProcessor
import io.konifer.matchers.shouldBeSuccessful
import io.konifer.matchers.shouldHaveHttpError
import io.konifer.testInMemory
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.mockk.spyk
import io.mockk.verify
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.koin.core.module.dsl.onClose
import org.koin.core.module.dsl.withOptions
import org.koin.dsl.module
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue

class OpenAiUploadRulesTest : BaseFunctionalTest() {
    @Test
    fun `OpenAI upload rules accept or reject images with the evaluation endpoint disabled`() {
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
                val (image, attributes) = ImageFactory.testImage(format = ImageFormat.JPEG)
                val client = konifer()
                val accepted =
                    client
                        .storeAsset("allowed/tree", attributes.format, StoreAssetRequest(), image)
                        .shouldBeSuccessful()
                        .body
                accepted.labels shouldBe mapOf("kind" to "tree")
                accepted.variants
                    .single()
                    .attributes.width shouldBe 200

                val rejected =
                    client
                        .storeAsset("blocked/tree", attributes.format, StoreAssetRequest(), image)
                        .shouldHaveHttpError(400)
                rejected.code shouldBe ErrorCode.ASSET_REJECTED
                rejected.message shouldBe "Tree uploads are blocked"

                client
                    .evaluateRules(
                        format = attributes.format,
                        bytes = image,
                        request =
                            EvaluateRuleDefinitionsRequest(
                                definitions = listOf(RuleDefinitionRequest("remote-tree", listOf("a tree"), 0.5)),
                            ),
                    ).shouldHaveHttpError(404)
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
            image.getValue("image_url").jsonPrimitive.content shouldStartWith "data:image/jpeg;base64,/9j/"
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
