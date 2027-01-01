package io.konifer

import com.atlassian.oai.validator.report.ValidationReport
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2
import com.github.tomakehurst.wiremock.http.ResponseDefinition
import com.github.tomakehurst.wiremock.stubbing.ServeEvent
import io.konifer.infrastructure.rules.openai.DecisionsClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.koin.core.module.dsl.onClose
import org.koin.core.module.dsl.withOptions
import org.koin.dsl.module
import java.util.concurrent.atomic.AtomicInteger

class DecisionsStub(
    private val respond: ((JsonObject) -> Reply)? = null,
) : AutoCloseable {
    class Reply private constructor(
        val status: Int,
        val body: String,
        val delayMillis: Int,
        val validateResponse: Boolean,
    ) {
        companion object {
            fun success(
                model: String,
                answers: String,
                delayMillis: Int = 0,
            ): Reply = Reply(200, successBody(model, answers), delayMillis, true)

            fun invalidResponse(
                status: Int,
                body: String,
            ): Reply = Reply(status, body, 0, false)
        }
    }

    @Volatile
    var reply: Reply? = null
    val requests: List<JsonObject>
        get() = server.allServeEvents.asReversed().map { Json.parseToJsonElement(it.request.bodyAsString).jsonObject }
    val clientCreations = AtomicInteger()
    private val server = WireMockServer(options().bindAddress("127.0.0.1").dynamicPort().extensions(DecisionsResponse()))

    init {
        server.start()
        server.stubFor(post(urlEqualTo(DecisionsContract.PATH)).willReturn(aResponse().withTransformers("decisions-response")))
    }

    private inner class DecisionsResponse : ResponseDefinitionTransformerV2 {
        override fun getName(): String = "decisions-response"

        override fun applyGlobally(): Boolean = false

        override fun transform(serveEvent: ServeEvent): ResponseDefinition {
            val request = Json.parseToJsonElement(serveEvent.request.bodyAsString).jsonObject
            val response = reply ?: respond?.invoke(request) ?: success(request)
            return aResponse()
                .withStatus(response.status)
                .withBody(response.body)
                .withFixedDelay(response.delayMillis)
                .withHeader("Content-Type", "application/json")
                .withHeader("x-request-id", "req-test")
                .withTransformerParameter("validateResponse", response.validateResponse)
                .build()
        }
    }

    private fun success(request: JsonObject): Reply {
        val answers =
            request.getValue("questions").jsonArray.reversed().joinToString { question ->
                val name = question.jsonObject.getValue("name")
                """{"name":$name,"type":"predicate","probability":0.9}"""
            }
        return Reply.success(request.getValue("model").jsonPrimitive.content, "[$answers]")
    }

    val clientModule =
        module {
            single<DecisionsClient> {
                clientCreations.incrementAndGet()
                DecisionsClient.create("test-key", "${server.baseUrl()}/v1")
            } withOptions {
                onClose { client -> client?.close() }
            }
        }

    override fun close() {
        try {
            server.allServeEvents.forEach { event ->
                val request = event.request
                check(event.getWasMatched()) { "Unexpected request to Decisions stub: ${request.method} ${request.url}" }
                val validationRequest =
                    DecisionsContract.request(request.bodyAsString, request.getHeader("Content-Type"), request.getHeader("Authorization"))
                DecisionsContract.validateRequest(validationRequest).assertValid("request")
                val validateResponse = checkNotNull(event.responseDefinition.transformerParameters.getBoolean("validateResponse"))
                if (validateResponse) {
                    val response = event.response
                    DecisionsContract.validateResponse(response.status, response.bodyAsString, response.mimeType).assertValid("response")
                }
            }
        } finally {
            server.stop()
        }
    }

    private fun ValidationReport.assertValid(direction: String) {
        check(!hasErrors()) {
            "POST ${DecisionsContract.PATH} $direction violates the OpenAI contract: ${messages.joinToString()}"
        }
    }

    companion object {
        internal fun successBody(
            model: String,
            answers: String,
        ): String =
            """
            {
              "model": ${JsonPrimitive(model)},
              "answers": $answers,
              "usage": {
                "input_tokens": 2,
                "input_tokens_details": {"cached_tokens": 0, "cache_write_tokens": 0},
                "output_tokens": 1,
                "output_tokens_details": {"reasoning_tokens": 0},
                "total_tokens": 3
              }
            }
            """.trimIndent()
    }
}
