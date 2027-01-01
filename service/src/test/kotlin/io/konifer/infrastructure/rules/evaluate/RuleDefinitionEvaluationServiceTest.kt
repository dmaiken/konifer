package io.konifer.infrastructure.rules.evaluate

import io.konifer.common.image.ImageFormat
import io.konifer.domain.rules.EvaluationScore
import io.konifer.domain.rules.InvalidRuleDefinitionException
import io.konifer.domain.rules.LocalRuleModel
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionThreshold
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.domain.rules.RuleEvaluationRefusedException
import io.konifer.domain.rules.RuleEvaluationResult
import io.konifer.domain.rules.RuleEvaluationTimeoutException
import io.konifer.domain.rules.RuleModel
import io.konifer.domain.rules.RuleName
import io.konifer.domain.rules.RulePrompt
import io.konifer.infrastructure.rules.openai.DecisionsRequestLimiter
import io.konifer.infrastructure.vips.processor.VipsModelProcessor
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds

class RuleDefinitionEvaluationServiceTest {
    @TempDir
    lateinit var temporaryDirectory: Path

    private val router = mockk<RuleEvaluationRouter>(relaxUnitFun = true)
    private val processor = spyk(VipsModelProcessor())

    @Test
    fun `reuses identical inputs for distinct models within each request`() =
        runTest {
            val source = image()
            val service = service()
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
            val limiters = mutableListOf<DecisionsRequestLimiter>()
            repeat(2) {
                val started = definitions.map { it.model }.distinct().associateWith { CompletableDeferred<Unit>() }
                coEvery { router.evaluate(any(), any(), any(), capture(limiters)) } coAnswers {
                    started.getValue(firstArg()).complete(Unit)
                    started.values.forEach { it.await() }
                    results(secondArg())
                }
                val evaluated = service.evaluate(source, ImageFormat.PNG, definitions)
                evaluated.results.map { it.ruleDefinition } shouldBe
                    listOf(definitions[0], definitions[3], definitions[1], definitions[2])
            }

            limiters.size shouldBe 6
            limiters.chunked(3).map { it.distinct().size } shouldBe listOf(1, 1)
            limiters.distinct().size shouldBe 2

            verify(exactly = 2) {
                processor.process(any(), source, ImageFormat.PNG, ModelTransformationFactory.create(localModel, ImageFormat.PNG))
            }
            verify(exactly = 2) {
                processor.process(any(), source, ImageFormat.PNG, ModelTransformationFactory.create(firstRemoteModel, ImageFormat.PNG))
            }
            verify(exactly = 4) { processor.process(any(), any(), any(), any()) }
            coVerify(exactly = 2) {
                router.evaluate(firstRemoteModel, listOf(definitions[0], definitions[3]), any(), any())
                router.evaluate(secondRemoteModel, listOf(definitions[2]), any(), any())
                router.evaluate(localModel, listOf(definitions[1]), any(), any())
            }
        }

    @Test
    fun `empty definitions skip preprocessing and evaluation`() =
        runTest {
            service().evaluate(temporaryDirectory.resolve("missing.png"), ImageFormat.PNG, emptyList()) shouldBe
                RuleDefinitionsEvaluationResult.none

            verify(exactly = 0) { processor.process(any(), any(), any(), any()) }
            coVerify(exactly = 0) { router.evaluate(any(), any(), any(), any()) }
        }

    @Test
    fun `an unavailable provider fails before preprocessing or dispatch`() =
        runTest {
            val local = RuleModel.Local(LocalRuleModel.SIGLIP2_BASE_PATCH16_224)
            every { router.requireAvailable(local) } throws InvalidRuleDefinitionException("Unavailable")
            val rules = listOf(definition("remote", RuleModel.OpenAi("model")), definition("local", local))

            shouldThrow<InvalidRuleDefinitionException> {
                service().evaluate(temporaryDirectory.resolve("missing.png"), ImageFormat.PNG, rules)
            }
            verify(exactly = 0) { processor.process(any(), any(), any(), any()) }
            coVerify(exactly = 0) { router.evaluate(any(), any(), any(), any()) }
        }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `preprocessing and all model batches share one deadline`() =
        runTest {
            val rules = listOf(definition("first", RuleModel.OpenAi("first")), definition("second", RuleModel.OpenAi("second")))
            val started = mutableListOf<Long>()
            val cancelled = mutableListOf<RuleModel>()
            val slowPreprocessing =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        backgroundScope.launch {
                            delay(20.seconds)
                            block.run()
                        }
                    }
                }
            coEvery { router.evaluate(any(), any(), any(), any()) } coAnswers {
                val model = firstArg<RuleModel>()
                started.add(testScheduler.currentTime)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.add(model)
                }
            }

            shouldThrow<RuleEvaluationTimeoutException> {
                RuleDefinitionEvaluationService(router, processor, preprocessingDispatcher = slowPreprocessing)
                    .evaluate(image(), ImageFormat.PNG, rules)
            }
            started shouldBe listOf(20_000L, 20_000L)
            cancelled.toSet() shouldBe rules.map { it.model }.toSet()
            testScheduler.currentTime shouldBe 30_000L
        }

    @Test
    fun `one refusal cancels another model batch and preserves the failure`() =
        runTest {
            val slow = RuleModel.OpenAi("slow")
            val refuses = RuleModel.OpenAi("refuses")
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            coEvery { router.evaluate(slow, any(), any(), any()) } coAnswers {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            coEvery { router.evaluate(refuses, any(), any(), any()) } coAnswers {
                started.await()
                throw RuleEvaluationRefusedException()
            }
            val rules = listOf(definition("slow", slow), definition("refuses", refuses))

            shouldThrow<RuleEvaluationRefusedException> { service().evaluate(image(), ImageFormat.PNG, rules) }
            cancelled.isCompleted shouldBe true
        }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `local only evaluation can exceed the OpenAI evaluation deadline`() =
        runTest {
            val rules = listOf(definition("local", RuleModel.Local(LocalRuleModel.SIGLIP2_BASE_PATCH16_224)))
            coEvery { router.evaluate(any(), any(), any(), any()) } coAnswers {
                delay(31.seconds)
                results(secondArg())
            }
            service().evaluate(image(), ImageFormat.PNG, rules) shouldBe results(rules)
            testScheduler.currentTime shouldBe 31_000L
        }

    private fun TestScope.service() =
        RuleDefinitionEvaluationService(router, processor, preprocessingDispatcher = StandardTestDispatcher(testScheduler))

    private fun image(): Path =
        temporaryDirectory.resolve("source.png").also {
            ImageIO.write(BufferedImage(224, 224, BufferedImage.TYPE_INT_RGB), "png", it.toFile()) shouldBe true
        }

    private fun results(definitions: List<RuleDefinition>) =
        RuleDefinitionsEvaluationResult(
            definitions.map { definition ->
                RuleEvaluationResult(definition, EvaluationScore(1.0, true), mapOf(definition.prompts.single() to 1.0))
            },
        )

    private fun definition(
        name: String,
        model: RuleModel,
    ): RuleDefinition = RuleDefinition(model, RuleName(name), listOf(RulePrompt("a tree")), RuleDefinitionThreshold(0.5))
}
