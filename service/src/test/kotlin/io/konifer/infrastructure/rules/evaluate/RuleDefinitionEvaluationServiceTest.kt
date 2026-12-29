package io.konifer.infrastructure.rules.evaluate

import io.konifer.common.image.ImageFormat
import io.konifer.domain.rules.EvaluationScore
import io.konifer.domain.rules.LocalRuleModel
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionThreshold
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.domain.rules.RuleEvaluationResult
import io.konifer.domain.rules.RuleModel
import io.konifer.domain.rules.RuleName
import io.konifer.domain.rules.RulePrompt
import io.konifer.infrastructure.vips.processor.VipsModelProcessor
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO

class RuleDefinitionEvaluationServiceTest {
    @TempDir
    lateinit var temporaryDirectory: Path

    private val router = mockk<RuleEvaluationRouter>(relaxUnitFun = true)
    private val processor = spyk(VipsModelProcessor())
    private val service = RuleDefinitionEvaluationService(router, processor)

    @Test
    fun `reuses identical inputs for distinct models within each request`() =
        runTest {
            val source = temporaryDirectory.resolve("source.png")
            ImageIO.write(BufferedImage(224, 224, BufferedImage.TYPE_INT_RGB), "png", source.toFile()) shouldBe true
            val localModel = RuleModel.Local(LocalRuleModel.SIGLIP2_BASE_PATCH16_224)
            val firstRemoteModel = RuleModel.OpenAi("first-model")
            val secondRemoteModel = RuleModel.OpenAi("second-model")
            val definitions =
                listOf(
                    definition("first-remote", firstRemoteModel),
                    definition("local", localModel),
                    definition("second-remote", secondRemoteModel),
                    definition("another-first-remote", firstRemoteModel),
                )
            coEvery { router.evaluate(any(), any(), any()) } answers {
                RuleDefinitionsEvaluationResult(
                    secondArg<List<RuleDefinition>>().map { definition ->
                        RuleEvaluationResult(definition, EvaluationScore(1.0, true), mapOf(definition.prompts.single() to 1.0))
                    },
                )
            }

            repeat(2) {
                val evaluated = service.evaluate(source, ImageFormat.PNG, definitions)
                evaluated.results.map { it.ruleDefinition } shouldBe
                    listOf(definitions[0], definitions[3], definitions[1], definitions[2])
            }

            verify(exactly = 2) {
                processor.process(any(), source, ImageFormat.PNG, ModelTransformationFactory.create(localModel, ImageFormat.PNG))
            }
            verify(exactly = 2) {
                processor.process(any(), source, ImageFormat.PNG, ModelTransformationFactory.create(firstRemoteModel, ImageFormat.PNG))
            }
            verify(exactly = 4) { processor.process(any(), any(), any(), any()) }
            coVerify(exactly = 2) {
                router.evaluate(firstRemoteModel, listOf(definitions[0], definitions[3]), any())
                router.evaluate(secondRemoteModel, listOf(definitions[2]), any())
                router.evaluate(localModel, listOf(definitions[1]), any())
            }
        }

    @Test
    fun `empty definitions skip preprocessing and evaluation`() =
        runTest {
            service.evaluate(temporaryDirectory.resolve("missing.png"), ImageFormat.PNG, emptyList()) shouldBe
                RuleDefinitionsEvaluationResult.none

            verify(exactly = 0) { processor.process(any(), any(), any(), any()) }
            coVerify(exactly = 0) { router.evaluate(any(), any(), any()) }
        }

    private fun definition(
        name: String,
        model: RuleModel,
    ): RuleDefinition = RuleDefinition(model, RuleName(name), listOf(RulePrompt("a tree")), RuleDefinitionThreshold(0.5))
}
