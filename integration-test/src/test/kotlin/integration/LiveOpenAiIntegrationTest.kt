package integration

import io.konifer.client.KoniferClient
import io.konifer.client.KoniferResult
import io.konifer.common.http.ErrorCode
import io.konifer.common.http.RuleDefinitionRequest
import io.konifer.common.http.RuleProvider
import io.konifer.common.image.ImageFormat
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.UUID
import javax.imageio.ImageIO

@Tag("live-openai")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LiveOpenAiIntegrationTest {
    private companion object {
        const val MODEL = "gpt-6-luna"
    }

    private lateinit var deployment: KoniferIntegrationFixture
    private lateinit var client: KoniferClient

    // The original Joshua Tree fixture contains GPS metadata.
    private val photo: ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/images/joshua-tree/joshua-tree-live.jpeg")).use { it.readBytes() }

    @BeforeAll
    fun startDeployment() {
        val apiKey = System.getenv("OPENAI_API_KEY")
        check(!apiKey.isNullOrBlank()) { "Set OPENAI_API_KEY to run live Decisions API integration tests." }
        deployment = KoniferIntegrationFixture(configurationOverlay = "live-openai.conf", openAiApiKey = apiKey)
        deployment.start()
        client = deployment.createClient()
    }

    @AfterAll
    fun stopDeployment() {
        try {
            if (::client.isInitialized) client.close()
        } finally {
            if (::deployment.isInitialized) deployment.close()
        }
    }

    @Test
    fun `evaluates a photograph with SigLIP2 and live OpenAI`() {
        runBlocking {
            val definitions =
                listOf(
                    RuleDefinitionRequest("remote-tree", listOf("Does this photo show a Joshua tree?"), 0.5, RuleProvider.OPEN_AI, MODEL),
                    RuleDefinitionRequest("local-tree", listOf("a joshua tree"), 0.7, RuleProvider.LOCAL),
                )
            val results =
                client
                    .ruleEvaluation()
                    .fromBytes(photo, ImageFormat.JPEG)
                    .withDefinitions(definitions)
                    .evaluate()
                    .valueOrThrow()
                    .results

            results.map { it.name } shouldBe definitions.map { it.name }
            results.zip(definitions).forEach { (result, definition) ->
                result.threshold shouldBe definition.threshold
                (result.score in 0.0..1.0) shouldBe true
                result.matched shouldBe (result.score >= definition.threshold)
                val promptScore = result.promptScores.single()
                promptScore.prompt shouldBe definition.prompts.single()
                promptScore.score shouldBe result.score
            }
        }
    }

    @Test
    fun `stores a photograph accepted by a live OpenAI rule in Postgres and S3`() {
        runBlocking {
            val asset = client.assets("/live-openai/accept/${UUID.randomUUID()}")
            asset
                .newAsset()
                .fromBytes(photo, ImageFormat.JPEG)
                .store()
                .valueOrThrow()

            asset.fetchInfo().valueOrThrow().labels shouldBe mapOf("evaluated-by" to "openai")
            val content = asset.originalVariant().fetchContent().valueOrThrow()
            val stored = checkNotNull(content.bytes.inputStream().use(ImageIO::read))
            val original = checkNotNull(photo.inputStream().use(ImageIO::read))
            stored.width shouldBe original.width
            stored.height shouldBe original.height
        }
    }

    @Test
    fun `rejects a photograph when the configured live OpenAI rejection rule matches`() {
        runBlocking {
            val asset = client.assets("/live-openai/reject/${UUID.randomUUID()}")
            val rejected =
                asset
                    .newAsset()
                    .fromBytes(photo, ImageFormat.JPEG)
                    .store()
                    .shouldBeInstanceOf<KoniferResult.Failure.Http>()

            rejected.statusCode shouldBe 400
            rejected.code shouldBe ErrorCode.ASSET_REJECTED
            asset.fetchInfo().shouldBeInstanceOf<KoniferResult.Failure.Http>().statusCode shouldBe 404
        }
    }
}
