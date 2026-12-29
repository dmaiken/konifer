package io.konifer.infrastructure.rules.evaluate

import app.photofox.vipsffm.Vips
import io.konifer.common.image.ImageFormat
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.infrastructure.variant.ModelTransformation
import io.konifer.infrastructure.vips.processor.ModelTransformedInput
import io.konifer.infrastructure.vips.processor.VipsModelProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.file.Path

class RuleDefinitionEvaluationService(
    private val ruleEvaluationRouter: RuleEvaluationRouter,
    private val vipsModelProcessor: VipsModelProcessor,
) {
    suspend fun evaluate(
        sourceFile: Path,
        sourceFormat: ImageFormat,
        ruleDefinitions: List<RuleDefinition>,
    ): RuleDefinitionsEvaluationResult {
        if (ruleDefinitions.isEmpty()) return RuleDefinitionsEvaluationResult.none

        val definitionsByModel = ruleDefinitions.groupBy { it.model }
        definitionsByModel.keys.forEach(ruleEvaluationRouter::requireAvailable)
        val transformedInputs = mutableMapOf<ModelTransformation, ModelTransformedInput>()

        val evaluations =
            definitionsByModel.flatMap { entry ->
                currentCoroutineContext().ensureActive()
                val model = entry.key
                val modelTransformation =
                    ModelTransformationFactory.create(
                        model = model,
                        sourceFormat = sourceFormat,
                    )
                val subject =
                    transformedInputs.getOrPut(modelTransformation) {
                        preprocess(sourceFile, sourceFormat, modelTransformation)
                    }

                currentCoroutineContext().ensureActive()
                ruleEvaluationRouter
                    .evaluate(
                        model = model,
                        ruleDefinitions = entry.value,
                        subject = subject,
                    ).results
            }

        return RuleDefinitionsEvaluationResult(evaluations)
    }

    private suspend fun preprocess(
        sourceFile: Path,
        sourceFormat: ImageFormat,
        modelTransformation: ModelTransformation,
    ): ModelTransformedInput =
        withContext(Dispatchers.IO) {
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
