package integration

import io.konifer.client.KoniferClient
import io.konifer.client.KoniferResult
import io.konifer.common.http.ErrorCode
import io.konifer.common.http.RuleDefinitionRequest
import io.konifer.common.image.ImageFormat
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.DockerImageName

class OpenAiOnlyDeploymentIntegrationTest {
    @Test
    fun `evaluation API starts without a model mount and rejects local requests`() {
        GenericContainer(DockerImageName.parse("ghcr.io/dmaiken/konifer:latest"))
            .withExposedPorts(8080)
            .withEnv("IN_MEMORY", "true")
            .withEnv("OPENAI_API_KEY", "test-key")
            .withCopyToContainer(
                Transferable.of("api.rule-evaluation { enabled = true, providers = [openai] }"),
                "/app/config/konifer.conf",
            ).waitingFor(Wait.forHttp("/health/live").forStatusCode(200))
            .use { container ->
                container.start()
                runBlocking {
                    val client = KoniferClient.build("http://${container.host}:${container.getMappedPort(8080)}")
                    try {
                        val (bytes, _) = ImageFactory.testImage(type = TestImageType.JOSHUA_TREE, format = ImageFormat.JPEG)
                        client
                            .ruleEvaluation()
                            .fromBytes(bytes, ImageFormat.JPEG)
                            .withDefinition(RuleDefinitionRequest("tree", listOf("a tree"), 0.7))
                            .evaluate() shouldBe
                            KoniferResult.Failure.Http(
                                400,
                                "Local rule evaluation is not enabled for the Rule Evaluation API",
                                ErrorCode.INVALID_REQUEST,
                            )
                    } finally {
                        client.close()
                    }
                }
            }
    }
}
