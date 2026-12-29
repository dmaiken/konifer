package io.konifer.infrastructure.rules.inference.embedding

import ai.onnxruntime.OrtEnvironment
import app.photofox.vipsffm.Vips
import io.konifer.ImageFactory
import io.konifer.TestImageType
import io.konifer.common.image.ImageFormat
import io.konifer.domain.rules.LocalRuleModel
import io.konifer.domain.rules.RuleModel
import io.konifer.infrastructure.rules.evaluate.ModelTransformationFactory
import io.konifer.infrastructure.rules.inference.OnnxSessionFactory
import io.konifer.infrastructure.vips.processor.ImageTensor
import io.konifer.infrastructure.vips.processor.ModelTransformedInput
import io.konifer.infrastructure.vips.processor.VipsModelProcessor
import io.kotest.matchers.collections.shouldHaveAtLeastSize
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.floats.shouldNotBeNaN
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.lang.foreign.Arena
import java.nio.file.Files
import kotlin.math.sqrt

/**
 * Uses a per-class lifecycle because this class is expensive to build. It loads the vision model
 * into memory.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class Siglip2ContentEmbeddingServiceTest {
    private val environment = OrtEnvironment.getEnvironment()
    private val tensorProcessor = VipsModelProcessor()

    private lateinit var service: Siglip2ContentEmbeddingService

    @BeforeAll
    fun beforeAll() {
        service =
            Siglip2ContentEmbeddingService(
                ortEnvironment = environment,
                onnxSessionFactory = OnnxSessionFactory(environment),
            )
    }

    @AfterAll
    fun afterAll() = service.close()

    @Test
    fun `can generate embeddings`() =
        Vips.run { arena ->
            val tensor = createTensor(arena)

            val embeddings = service.generateEmbeddings(tensor)

            embeddings shouldHaveAtLeastSize 1
            embeddings.forEach { it.shouldNotBeNaN() }
            embeddings shouldHaveSize 768

            val norm = sqrt(embeddings.sumOf { (it * it).toDouble() })
            norm shouldBe (1.0 plusOrMinus 0.0001)
        }

    @Test
    fun `returns stable embeddings for same tensors`() =
        Vips.run { arena ->
            val tensor = createTensor(arena)
            val first = service.generateEmbeddings(tensor)
            val second = service.generateEmbeddings(tensor)

            first.contentEquals(second) shouldBe true
        }

    @Test
    fun `returns different embeddings for different tensors`() =
        Vips.run { arena ->
            val tensor = createTensor(arena)
            val differentTensor = createTensor(arena, format = ImageFormat.PNG, type = TestImageType.MOON)
            val first = service.generateEmbeddings(tensor)
            val second = service.generateEmbeddings(differentTensor)

            first.contentEquals(second) shouldBe false
        }

    private fun createTensor(
        arena: Arena,
        format: ImageFormat = ImageFormat.PNG,
        type: TestImageType = TestImageType.JOSHUA_TREE,
    ): ImageTensor {
        val image = ImageFactory.testImage(format = format, type = type)
        val sourceFile = Files.createTempFile("siglip2-content-embedding", format.extension)
        Files.write(sourceFile, image.bytes)
        sourceFile.toFile().deleteOnExit()
        val input =
            tensorProcessor
                .process(
                    arena = arena,
                    sourceFile = sourceFile,
                    sourceFormat = format,
                    modelTransformation =
                        ModelTransformationFactory.create(
                            RuleModel.Local(LocalRuleModel.SIGLIP2_BASE_PATCH16_224),
                            format,
                        ),
                )
        check(input is ModelTransformedInput.Tensor)
        input.tensor.values.isDirect shouldBe true
        return input.tensor
    }
}
