package integration

import io.konifer.client.KoniferClient
import io.konifer.common.http.RuleDefinitionRequest
import io.konifer.common.http.RuleProvider
import io.konifer.common.image.ImageFormat
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.DockerImageName
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

@Tag("live-openai")
class LiveOpenAiIntegrationTest {
    private companion object {
        const val IMAGE_SIZE = 128
        const val MODEL = "gpt-6-luna"
        const val PROMPT = "Is the image mostly blue?"
        const val RULE_NAME = "blue-square"
    }

    @Test
    fun `evaluates an image through the live Decisions API without local models`() {
        withKonifer("api.rule-evaluation.enabled = true") { client ->
            val expectedThreshold = 0.5
            (val name, val threshold, val score, val matched, val promptScores) =
                client
                    .ruleEvaluation()
                    .fromBytes(syntheticJpeg(), ImageFormat.JPEG)
                    .withDefinition(RuleDefinitionRequest(RULE_NAME, listOf(PROMPT), expectedThreshold, RuleProvider.OPEN_AI, MODEL))
                    .evaluate()
                    .valueOrThrow()
                    .results
                    .single()

            name shouldBe RULE_NAME
            threshold shouldBe expectedThreshold
            (score in 0.0..1.0) shouldBe true
            matched shouldBe (score >= expectedThreshold)
            (val prompt, val score1 = score) = promptScores.single()
            prompt shouldBe PROMPT
            score1 shouldBe score
        }
    }

    @Test
    fun `accepts and stores an image through a configured live Decisions upload rule`() {
        val configuration =
            """
            api.rule-evaluation.enabled = false
            rule-definitions {
                $RULE_NAME {
                    provider = openai
                    model = "$MODEL"
                    prompts = ["$PROMPT"]
                    threshold = 0.0
                }
            }
            paths {
                "/live-openai/**" {
                    upload-ruleset {
                        default = reject
                        accept-rules = [{ rule = $RULE_NAME }]
                    }
                }
            }
            """.trimIndent()

        withKonifer(configuration) { client ->
            val asset = client.assets("/live-openai/blue-square")
            asset
                .newAsset()
                .fromBytes(syntheticJpeg(), ImageFormat.JPEG)
                .store()
                .valueOrThrow()

            val content = asset.originalVariant().fetchContent().valueOrThrow()
            val image = checkNotNull(content.bytes.inputStream().use(ImageIO::read))
            image.width shouldBe IMAGE_SIZE
            image.height shouldBe IMAGE_SIZE
        }
    }

    private fun withKonifer(
        configuration: String,
        test: suspend (KoniferClient) -> Unit,
    ) {
        val apiKey = System.getenv("OPENAI_API_KEY")
        check(!apiKey.isNullOrBlank()) { "Set OPENAI_API_KEY to run live Decisions API integration tests." }
        GenericContainer(DockerImageName.parse("ghcr.io/dmaiken/konifer:latest"))
            .withExposedPorts(8080)
            .withEnv("IN_MEMORY", "true")
            .withEnv("OPENAI_API_KEY", apiKey)
            .withCopyToContainer(Transferable.of(configuration), "/app/config/konifer.conf")
            .waitingFor(Wait.forHttp("/health/live").forStatusCode(200))
            .use { container ->
                container.start()
                runBlocking {
                    val client = KoniferClient.build("http://${container.host}:${container.getMappedPort(8080)}")
                    try {
                        test(client)
                    } finally {
                        client.close()
                    }
                }
            }
    }

    private fun syntheticJpeg(): ByteArray {
        val image = BufferedImage(IMAGE_SIZE, IMAGE_SIZE, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            graphics.color = Color.BLUE
            graphics.fillRect(0, 0, IMAGE_SIZE, IMAGE_SIZE)
        } finally {
            graphics.dispose()
        }
        return ByteArrayOutputStream().use { output ->
            check(ImageIO.write(image, "jpeg", output))
            output.toByteArray()
        }
    }
}
