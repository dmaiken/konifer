package io.konifer.infrastructure.rules.evaluate

import app.photofox.vipsffm.Vips
import io.konifer.common.image.ImageFormat
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.domain.rules.RuleEvaluationTimeoutException
import io.konifer.domain.rules.RuleModel
import io.konifer.infrastructure.rules.openai.DecisionsRequestLimiter
import io.konifer.infrastructure.variant.ModelTransformation
import io.konifer.infrastructure.vips.processor.ModelTransformedInput
import io.konifer.infrastructure.vips.processor.VipsModelProcessor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class RuleDefinitionEvaluationService(
    private val ruleEvaluationRouter: RuleEvaluationRouter,
    private val vipsModelProcessor: VipsModelProcessor,
    private val evaluationTimeout: Duration = 30.seconds,
    private val preprocessingDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun evaluate(
        sourceFile: Path,
        sourceFormat: ImageFormat,
        ruleDefinitions: List<RuleDefinition>,
    ): RuleDefinitionsEvaluationResult {
        if (ruleDefinitions.isEmpty()) return RuleDefinitionsEvaluationResult.none

        val definitionsByModel = ruleDefinitions.groupBy { it.model }
        definitionsByModel.keys.forEach(ruleEvaluationRouter::requireAvailable)
        return if (definitionsByModel.keys.any { it is RuleModel.OpenAi }) {
            withTimeoutOrNull(evaluationTimeout) {
                evaluateBatches(sourceFile, sourceFormat, definitionsByModel)
            } ?: throw RuleEvaluationTimeoutException()
        } else {
            evaluateBatches(sourceFile, sourceFormat, definitionsByModel)
        }
    }

    private suspend fun evaluateBatches(
        sourceFile: Path,
        sourceFormat: ImageFormat,
        definitionsByModel: Map<RuleModel, List<RuleDefinition>>,
    ): RuleDefinitionsEvaluationResult =
        coroutineScope {
            val transformations = definitionsByModel.keys.associateWith { ModelTransformationFactory.create(it, sourceFormat) }
            val inputs =
                transformations.values.distinct().associateWith { transformation ->
                    async { preprocess(sourceFile, sourceFormat, transformation) }
                }
            val decisionsLimiter = DecisionsRequestLimiter()
            val evaluations =
                definitionsByModel
                    .map { [model, definitions] ->
                        async {
                            val subject = inputs.getValue(transformations.getValue(model)).await()
                            ensureActive()
                            ruleEvaluationRouter.evaluate(model, definitions, subject, decisionsLimiter).results
                        }
                    }.awaitAll()
                    .flatten()
            RuleDefinitionsEvaluationResult(evaluations)
        }

    private suspend fun preprocess(
        sourceFile: Path,
        sourceFormat: ImageFormat,
        modelTransformation: ModelTransformation,
    ): ModelTransformedInput =
        withContext(preprocessingDispatcher) {
            var transformedImage: ModelTransformedInput? = null
            Vips.run { arena ->
                transformedImage =
                    vipsModelProcessor.process(
                        sourceFile = sourceFile,
                        arena = arena,
                        sourceFormat = sourceFormat,
                        modelTransformation = modelTransformation,
                    )
            }
            checkNotNull(transformedImage)
        }
}
