package io.konifer.asset.store

import com.typesafe.config.ConfigFactory
import io.konifer.BaseFunctionalTest
import io.konifer.ImageFactory
import io.konifer.application.usecase.store.StoreNewAssetUseCase
import io.konifer.client.KoniferClient
import io.konifer.client.KoniferResult
import io.konifer.common.http.RuleDefinitionRequest
import io.konifer.common.http.RuleProvider
import io.konifer.common.http.StoreAssetRequest
import io.konifer.domain.asset.AssetDataContainer
import io.konifer.infrastructure.TemporaryFileFactory
import io.konifer.infrastructure.rules.openai.DecisionsClient
import io.konifer.serviceModule
import io.kotest.matchers.shouldBe
import io.ktor.server.application.serverConfig
import io.ktor.server.config.HoconApplicationConfig
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junitpioneer.jupiter.SetEnvironmentVariable
import org.koin.core.module.dsl.onClose
import org.koin.core.module.dsl.withOptions
import org.koin.dsl.module
import org.koin.ktor.ext.getKoin
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

@SetEnvironmentVariable(key = "OPENAI_API_KEY", value = "test-key")
class OpenAiCancellationTest : BaseFunctionalTest() {
    @Test
    fun `closing the evaluation connection cancels all in flight Decisions calls`() =
        withServer { client, _, upstream ->
            val (bytes, attributes) = ImageFactory.testImage()
            val firstRule = RuleDefinitionRequest("tree", listOf("a tree"), 0.5, RuleProvider.OPEN_AI, "first-model")
            coroutineScope {
                val request =
                    launch {
                        client
                            .ruleEvaluation()
                            .fromBytes(bytes, attributes.format)
                            .withDefinitions(listOf(firstRule, firstRule.copy(name = "other", model = "second-model")))
                            .evaluate()
                    }
                upstream.verifyCancellation("first-model", "second-model") { request.cancelAndJoin() }

                val next =
                    async {
                        client
                            .ruleEvaluation()
                            .fromBytes(bytes, attributes.format)
                            .withDefinition(firstRule.copy(model = "next-model"))
                            .evaluate()
                    }
                withContext(Dispatchers.IO) {
                    upstream.accept().use { socket ->
                        socket.soTimeout = 10_000
                        val body = Json.parseToJsonElement(socket.getInputStream().buffered().readDecisionsRequest()).jsonObject
                        body.getValue("model").jsonPrimitive.content shouldBe "next-model"
                        socket.getOutputStream().write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    }
                }
                (next.await() as KoniferResult.Failure.Http).statusCode shouldBe 503
            }
        }

    @Test
    fun `cancelled upload evaluation releases its source without persisting an asset`() =
        withServer { client, store, upstream ->
            val (bytes, _) = ImageFactory.testImage()
            val container = AssetDataContainer(ByteReadChannel(bytes))
            coroutineScope {
                val request =
                    launch {
                        store.handleFromUpload(CompletableDeferred(StoreAssetRequest()), container, "/assets/cancellation/tree")
                    }
                upstream.verifyCancellation("test-decisions-model") {
                    Files.exists(container.getTemporaryFile()) shouldBe true
                    request.cancelAndJoin()
                }
            }
            // Both the upload and its eager variant source must be gone when cancellation completes.
            Files.list(TemporaryFileFactory.tempDir).use { files ->
                files.filter { Files.isRegularFile(it) }.count() shouldBe 0L
            }
            val missing = client.assets("/cancellation/tree").fetchInfo() as KoniferResult.Failure.Http
            missing.statusCode shouldBe 404
        }

    private fun withServer(test: suspend (KoniferClient, StoreNewAssetUseCase, ServerSocket) -> Unit) =
        runBlocking {
            ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { upstream ->
                upstream.soTimeout = 10_000
                val upstreamModule =
                    module {
                        single { DecisionsClient.create("test-key", "http://127.0.0.1:${upstream.localPort}/v1") } withOptions {
                            onClose { client -> client?.close() }
                        }
                    }
                val environment =
                    applicationEnvironment {
                        config =
                            HoconApplicationConfig(
                                ConfigFactory
                                    .parseString(
                                        """
                                        ktor.application.modules = []
                                        object-store.provider = in-memory
                                        data-store.provider = in-memory
                                        variant-generation.workers = 1
                                        api.rule-evaluation { enabled = true, providers = [openai] }
                                        rule-definitions.tree {
                                            provider = openai
                                            model = test-decisions-model
                                            prompts = ["a tree"]
                                            threshold = 0.5
                                        }
                                        variant-profiles.thumb {
                                            width = 64
                                            format = png
                                        }
                                        paths."/cancellation/**" {
                                            transform.eager-variants = [thumb]
                                            upload-ruleset {
                                                default = reject
                                                accept-rules = [{ rule = tree }]
                                            }
                                        }
                                        """.trimIndent(),
                                    ).withFallback(ConfigFactory.load()),
                            )
                    }
                val server =
                    embeddedServer(
                        Netty,
                        serverConfig(environment) { module { serviceModule { modules(upstreamModule) } } },
                    ) {
                        connector {
                            host = "127.0.0.1"
                            port = 0
                        }
                    }.start()
                try {
                    val port =
                        server.engine
                            .resolvedConnectors()
                            .single()
                            .port
                    val client = KoniferClient.build("http://127.0.0.1:$port")
                    try {
                        test(client, server.application.getKoin().get<StoreNewAssetUseCase>(), upstream)
                    } finally {
                        client.close()
                    }
                } finally {
                    server.stop(0, 2_000)
                }
            }
        }

    // Leave the requests unanswered so EOF can only come from closing the in-flight calls.
    private suspend fun ServerSocket.verifyCancellation(
        vararg expectedModels: String,
        cancel: suspend () -> Unit,
    ) {
        withContext(Dispatchers.IO) {
            val sockets = mutableListOf<Socket>()
            try {
                val inputs =
                    expectedModels.map {
                        val socket = accept()
                        sockets.add(socket)
                        socket.soTimeout = 10_000
                        socket.getInputStream().buffered()
                    }
                inputs
                    .map { input ->
                        val body = Json.parseToJsonElement(input.readDecisionsRequest()).jsonObject
                        body.getValue("model").jsonPrimitive.content
                    }.toSet() shouldBe expectedModels.toSet()
                cancel()
                inputs.forEach { it.read() shouldBe -1 }
            } finally {
                sockets.forEach { it.close() }
            }
        }
    }

    private fun InputStream.readDecisionsRequest(): String {
        readHttpLine() shouldBe "POST /v1/decisions HTTP/1.1"
        val headers =
            generateSequence { readHttpLine().takeIf(String::isNotEmpty) }
                .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        headers.containsKey("x-konifer-decisions-call") shouldBe false
        val contentLength = headers.getValue("content-length").toInt()
        val body = readNBytes(contentLength)
        body.size shouldBe contentLength
        return body.decodeToString()
    }

    private fun InputStream.readHttpLine(): String =
        generateSequence { read().takeIf { it != -1 && it != '\n'.code } }
            .map(Int::toChar)
            .joinToString("")
            .trimEnd('\r')
}
