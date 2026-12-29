package io.konifer.infrastructure.rules.evaluate

import app.photofox.vipsffm.Vips
import io.konifer.common.image.ImageFormat
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.infrastructure.vips.processor.ModelTransformedInput
import io.konifer.infrastructure.vips.processor.VipsModelProcessor
import kotlinx.coroutines.Dispatchers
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
        val definitionsByModel = ruleDefinitions.groupBy { it.model }

        val evaluations =
            definitionsByModel.flatMap { entry ->
                val model = entry.key
                var transformedImage: ModelTransformedInput? = null
                val modelTransformation =
                    ModelTransformationFactory.create(
                        model = model,
                        sourceFormat = sourceFormat,
                    )
                withContext(Dispatchers.IO) {
                    Vips.run { arena ->
                        transformedImage =
                            vipsModelProcessor.process(
                                sourceFile = sourceFile,
                                arena = arena,
                                sourceFormat = sourceFormat,
                                modelTransformation = modelTransformation,
                            )
                    }
                }

                ruleEvaluationRouter
                    .evaluate(
                        model = model,
                        ruleDefinitions = entry.value,
                        subject = checkNotNull(transformedImage),
                    ).results
            }

        return RuleDefinitionsEvaluationResult(evaluations)
    }
}
