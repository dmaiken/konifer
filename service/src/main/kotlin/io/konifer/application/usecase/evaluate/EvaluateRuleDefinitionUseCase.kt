package io.konifer.application.usecase.evaluate

import io.konifer.common.http.EvaluateRuleDefinitionsRequest
import io.konifer.common.http.EvaluateRuleDefinitionsResponse
import io.konifer.common.http.EvaluatedPromptResponse
import io.konifer.common.http.EvaluatedRuleDefinitionResponse
import io.konifer.common.image.ImageFormat
import io.konifer.domain.asset.AssetDataContainer
import io.konifer.domain.image.fromMimeType
import io.konifer.domain.ports.AssetContainerFactory
import io.konifer.domain.ports.MimeTypeDetector
import io.konifer.domain.ports.RuleEvaluationProcessor
import io.konifer.domain.rules.RuleDefinitions
import io.konifer.domain.rules.RuleEvaluationResult
import io.konifer.infrastructure.asset.ExternalSourceResolver
import io.konifer.infrastructure.rules.RuleEvaluationApiProperties
import io.konifer.infrastructure.rules.toRuleDefinitions
import io.ktor.util.logging.KtorSimpleLogger
import kotlinx.coroutines.CompletableDeferred

class EvaluateRuleDefinitionUseCase(
    private val assetStreamContainerFactory: AssetContainerFactory,
    private val mimeTypeDetector: MimeTypeDetector,
    private val evaluationApi: RuleEvaluationApiProperties,
    private val ruleEvaluationProcessor: RuleEvaluationProcessor,
) {
    private val logger = KtorSimpleLogger(this::class.qualifiedName!!)

    suspend fun handleFromUpload(
        deferredRequest: CompletableDeferred<EvaluateRuleDefinitionsRequest>,
        multiPartContainer: AssetDataContainer,
    ): EvaluateRuleDefinitionsResponse =
        handle(
            rules = deferredRequest.await().toRuleDefinitions().also(evaluationApi::requireAllowed),
            assetDataContainer = multiPartContainer,
        )

    suspend fun handleFromExternalSource(request: EvaluateRuleDefinitionsRequest): EvaluateRuleDefinitionsResponse {
        val rules = request.toRuleDefinitions().also(evaluationApi::requireAllowed)
        val externalSource = ExternalSourceResolver.resolve(request.source)

        return handle(
            rules = rules,
            assetDataContainer = assetStreamContainerFactory.fromSource(externalSource),
        )
    }

    private suspend fun handle(
        assetDataContainer: AssetDataContainer,
        rules: RuleDefinitions,
    ): EvaluateRuleDefinitionsResponse {
        assetDataContainer.use { container ->
            logger.info("Evaluating rules: ${rules.definitions.map { it.name.value }}")

            // Ensure content is a supported content type
            val contentType = mimeTypeDetector.detect(assetDataContainer.peek(1024))
            val sourceFormat = ImageFormat.fromMimeType(contentType)

            assetDataContainer.toTemporaryFile(sourceFormat.extension)
            val result =
                ruleEvaluationProcessor
                    .evaluate(
                        sourceFormat = sourceFormat,
                        ruleDefinitions = rules.definitions,
                        source = container.getTemporaryFile(),
                    )

            val resultsByName = result.results.associateBy { it.ruleDefinition.name }
            return EvaluateRuleDefinitionsResponse(
                results = rules.definitions.map { resultsByName.getValue(it.name).toEvaluatedResponse() },
            )
        }
    }

    private fun RuleEvaluationResult.toEvaluatedResponse(): EvaluatedRuleDefinitionResponse =
        EvaluatedRuleDefinitionResponse(
            name = ruleDefinition.name.value,
            threshold = ruleDefinition.threshold.value,
            score = evaluationScore.score,
            matched = evaluationScore.matched,
            promptScores =
                ruleDefinition.prompts.map { prompt ->
                    EvaluatedPromptResponse(
                        prompt = prompt.prompt,
                        score =
                            checkNotNull(promptScores[prompt]) {
                                "Missing prompt score for '${prompt.prompt}' in rule '${ruleDefinition.name.value}'"
                            },
                    )
                },
        )
}
