package io.konifer

import com.openai.client.OpenAIClientAsync
import com.sun.net.httpserver.HttpServer
import io.konifer.infrastructure.rules.openai.decisionsClientBuilder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.koin.core.module.dsl.onClose
import org.koin.core.module.dsl.withOptions
import org.koin.dsl.module
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class DecisionsStub : AutoCloseable {
    data class Reply(
        val status: Int,
        val body: String,
        val delayMillis: Long = 0,
    )

    @Volatile
    var reply: Reply? = null
    val requests = ConcurrentLinkedQueue<JsonObject>()
    val clientCreations = AtomicInteger()
    private val executor = Executors.newVirtualThreadPerTaskExecutor()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    init {
        server.executor = executor
        server.createContext("/v1/decisions") { exchange ->
            exchange.use {
                val request = Json.parseToJsonElement(exchange.requestBody.reader().readText()).jsonObject
                requests.add(request)
                (val status, val body, val delayMillis) = reply ?: success(request)
                if (delayMillis > 0) Thread.sleep(delayMillis)
                val bytes = body.encodeToByteArray()
                exchange.responseHeaders.set("Content-Type", "application/json")
                exchange.responseHeaders.set("x-request-id", "req-test")
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
        }
        server.start()
    }

    private fun success(request: JsonObject): Reply {
        val answers =
            request.getValue("questions").jsonArray.reversed().joinToString { question ->
                val name = question.jsonObject.getValue("name")
                """{"name":$name,"type":"predicate","probability":0.9}"""
            }
        return Reply(200, """{"answers":[$answers]}""")
    }

    val clientModule =
        module {
            single<OpenAIClientAsync> {
                clientCreations.incrementAndGet()
                decisionsClientBuilder("test-key").baseUrl("http://127.0.0.1:${server.address.port}/v1").build()
            } withOptions {
                onClose { client -> client?.close() }
            }
        }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }
}
