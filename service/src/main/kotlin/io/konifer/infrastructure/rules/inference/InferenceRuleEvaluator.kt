package io.konifer.infrastructure.rules.inference

import io.konifer.domain.rules.EvaluationScore
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleDefinitionsEvaluationResult
import io.konifer.domain.rules.RuleEvaluationResult
import io.konifer.domain.rules.RulePrompt
import io.konifer.infrastructure.rules.RuleEvaluator
import io.konifer.infrastructure.rules.inference.embedding.ContentEmbeddingService
import io.konifer.infrastructure.rules.inference.embedding.RulePromptEmbeddingService
import io.konifer.infrastructure.vips.processor.ImageTensor
import io.konifer.infrastructure.vips.processor.ModelTransformedInput
import io.ktor.util.logging.KtorSimpleLogger
import kotlin.math.max

class InferenceRuleEvaluator(
    private val rulePromptEmbeddingService: RulePromptEmbeddingService,
    private val contentEmbeddingService: ContentEmbeddingService,
    private val similarityScorer: SimilarityScorer,
) : RuleEvaluator<ModelTransformedInput.Tensor> {
    private val logger = KtorSimpleLogger(this::class.qualifiedName!!)

    override suspend fun evaluate(
        ruleDefinitions: List<RuleDefinition>,
        subject: ModelTransformedInput.Tensor,
    ): RuleDefinitionsEvaluationResult {
        if (ruleDefinitions.isEmpty()) return RuleDefinitionsEvaluationResult.none

        val contentEmbedding = contentEmbeddingService.generateEmbeddings(subject.tensor)

        return ruleDefinitions
            .map { ruleDefinition ->
                val promptScores = mutableMapOf<RulePrompt, Double>()
                var score: Double = -1.0
                val embeddedDefinitionPrompts = rulePromptEmbeddingService.generateEmbeddings(ruleDefinition.prompts)
                embeddedDefinitionPrompts.forEach { (prompt, embedding) ->
                    val promptScore =
                        similarityScorer.score(
                            promptEmbedding = embedding,
                            contentEmbedding = contentEmbedding,
                        )
                    promptScores[prompt] = promptScore
                    score = max(score, promptScore)
                }

                RuleEvaluationResult(
                    ruleDefinition = ruleDefinition,
                    evaluationScore =
                        EvaluationScore(
                            score = score,
                            matched = score >= ruleDefinition.threshold.value,
                        ),
                    promptScores = promptScores,
                )
            }.let {
                logger.info("Evaluating rules resulted in: $it")
                RuleDefinitionsEvaluationResult(it)
            }
    }
}
