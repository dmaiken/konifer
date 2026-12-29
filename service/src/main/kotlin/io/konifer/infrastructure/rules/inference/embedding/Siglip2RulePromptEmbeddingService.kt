package io.konifer.infrastructure.rules.inference.embedding

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RulePrompt
import io.konifer.infrastructure.rules.inference.EmbeddingModel
import io.konifer.infrastructure.rules.inference.OnnxSessionFactory
import io.konifer.infrastructure.rules.inference.Siglip2Tokenizer
import io.konifer.infrastructure.rules.inference.embedding.OnnxEmbeddingExtractor.extractPooledEmbeddings
import io.konifer.infrastructure.rules.l2Normalize
import io.ktor.util.logging.KtorSimpleLogger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.LongBuffer
import kotlin.time.measureTimedValue

class Siglip2RulePromptEmbeddingService(
    private val ortEnvironment: OrtEnvironment,
    private val onnxSessionFactory: OnnxSessionFactory,
    ruleDefinitions: List<RuleDefinition>,
    private val embeddingCacheRepository: EmbeddingCacheRepository,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val tokenizerFactory: () -> Siglip2Tokenizer = ::Siglip2Tokenizer,
    private val allowEmbeddingCacheMiss: Boolean = true,
) : RulePromptEmbeddingService,
    AutoCloseable {
    companion object {
        private const val INPUT_IDS = "input_ids"
        private const val ATTENTION_MASK = "attention_mask"
        private const val TEXT_EMBEDS = "text_embeds"
        private const val PROMPT_PREFIX = "this is a photo of "
        private const val EMBEDDING_BATCH_SIZE = 32
    }

    private val logger = KtorSimpleLogger(this::class.qualifiedName!!)

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val resources = lazy(::createResources)
    private val embeddingGenerationMutex = Mutex()

    @Volatile
    private var closed = false

    private val warmupJob =
        scope.async {
            val promptKeys =
                ruleDefinitions
                    .flatMap { it.prompts }
                    .map(::toPromptEmbeddingKey)
                    .distinctBy { it.cacheKey }

            if (promptKeys.isEmpty()) return@async

            // fetch cached embeddings and see if we even need the session/tokenizer
            val cached =
                embeddingCacheRepository.fetch(
                    embeddingModel = EmbeddingModel.SIGLIP2_BASE_PATCH16_224_TEXT,
                    prompts = promptKeys.map { it.cacheKey },
                )
            val promptsRequiringGeneration = promptKeys.filterNot { cached.containsKey(it.cacheKey) }
            if (promptsRequiringGeneration.isNotEmpty()) {
                ensureActive()
                val prompts = promptsRequiringGeneration.map { it.cacheKey }
                if (allowEmbeddingCacheMiss) {
                    generateAndCacheEmbeddings(prompts, resources.value)
                } else {
                    createResources().use { generateAndCacheEmbeddings(prompts, it) }
                }
            } else {
                logger.info("All prompts found in embedding cache, skipping siglip2 text model initialization")
            }
        }

    override suspend fun generateEmbeddings(prompts: List<RulePrompt>): Map<RulePrompt, FloatArray> {
        checkOpen()
        val promptKeys = prompts.map(::toPromptEmbeddingKey)
        if (promptKeys.isEmpty()) return emptyMap()

        warmupJob.await()
        checkOpen()

        val distinctCacheKeys = promptKeys.map { it.cacheKey }.distinct()
        val cachedPrompts =
            embeddingCacheRepository.fetch(
                prompts = distinctCacheKeys,
                embeddingModel = EmbeddingModel.SIGLIP2_BASE_PATCH16_224_TEXT,
            )

        val missingPrompts =
            distinctCacheKeys
                .filterNot { cachedPrompts.containsKey(it) }

        val generatedPrompts =
            if (missingPrompts.isEmpty()) {
                emptyMap()
            } else {
                if (!allowEmbeddingCacheMiss) {
                    throw IllegalArgumentException(
                        "Embeddings for prompts were not configured: ${missingPrompts.joinToString()}",
                    )
                }
                embeddingGenerationMutex.withLock {
                    checkOpen()
                    val refreshedPrompts =
                        embeddingCacheRepository.fetch(
                            prompts = missingPrompts,
                            embeddingModel = EmbeddingModel.SIGLIP2_BASE_PATCH16_224_TEXT,
                        )
                    val stillMissingPrompts = missingPrompts.filterNot { refreshedPrompts.containsKey(it) }
                    if (stillMissingPrompts.isEmpty()) {
                        return@withLock refreshedPrompts
                    }

                    checkOpen()
                    currentCoroutineContext().ensureActive()
                    refreshedPrompts + generateAndCacheEmbeddings(stillMissingPrompts, resources.value)
                }
            }

        val embeddingsByCacheKey = cachedPrompts + generatedPrompts

        return promptKeys.associate { (val rulePrompt, val cacheKey) ->
            rulePrompt to
                checkNotNull(embeddingsByCacheKey[cacheKey]) {
                    "Embeddings for prompt '${rulePrompt.prompt}' were not generated"
                }
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        runBlocking {
            // Cancellation alone cannot interrupt native session creation or inference.
            warmupJob.join()
            embeddingGenerationMutex.withLock {
                if (resources.isInitialized()) resources.value.close()
            }
        }
    }

    private fun checkOpen() = check(!closed) { "SigLIP2 text embedding service is closed" }

    private fun createResources(): TextResources {
        checkOpen()
        val tokenizer = tokenizerFactory()
        try {
            checkOpen()
            val session = onnxSessionFactory.create(EmbeddingModel.SIGLIP2_BASE_PATCH16_224_TEXT)
            return TextResources(session, tokenizer)
        } catch (failure: Throwable) {
            runCatching { tokenizer.close() }.onFailure { cleanupFailure ->
                if (cleanupFailure !== failure) failure.addSuppressed(cleanupFailure)
            }
            throw failure
        }
    }

    private class TextResources(
        val session: OrtSession,
        val tokenizer: Siglip2Tokenizer,
    ) : AutoCloseable {
        override fun close() = tokenizer.use { session.close() }
    }

    private suspend fun generateAndCacheEmbeddings(
        prompts: List<String>,
        resources: TextResources,
    ): Map<String, FloatArray> {
        logger.info("Generating embeddings for ${prompts.size} prompts")
        val promptEmbeddings = mutableMapOf<String, FloatArray>()
        prompts
            .chunked(EMBEDDING_BATCH_SIZE)
            .forEach { batch ->
                currentCoroutineContext().ensureActive()
                (val value, val duration) =
                    measureTimedValue {
                        generateBatch(
                            ortEnvironment = ortEnvironment,
                            ortSession = resources.session,
                            tokenizer = resources.tokenizer,
                            prompts = batch,
                        )
                    }

                embeddingCacheRepository.storeAll(
                    embeddingModel = EmbeddingModel.SIGLIP2_BASE_PATCH16_224_TEXT,
                    prompts = value,
                )
                promptEmbeddings.putAll(value)

                logger.info(
                    "Generated embeddings for ${batch.size} prompts in ${duration.inWholeMilliseconds}ms",
                )
            }

        return promptEmbeddings
    }

    private fun generateBatch(
        ortEnvironment: OrtEnvironment,
        ortSession: OrtSession,
        tokenizer: Siglip2Tokenizer,
        prompts: List<String>,
    ): Map<String, FloatArray> {
        val encoded = prompts.zip(tokenizer.encodeBatch(prompts))
        val sequenceLength =
            encoded
                .first()
                .second.inputIds.size

        encoded.forEach { [prompt, tokens] ->
            require(tokens.inputIds.size == sequenceLength) {
                "Prompt '$prompt' tokenized to ${tokens.inputIds.size} tokens, expected $sequenceLength"
            }
            require(tokens.attentionMask.size == sequenceLength) {
                "Prompt '$prompt' attention mask had ${tokens.attentionMask.size} tokens, expected $sequenceLength"
            }
        }

        val inputIds = LongArray(encoded.size * sequenceLength)
        val attentionMask = LongArray(encoded.size * sequenceLength)

        encoded.forEachIndexed { row, [_, tokens] ->
            tokens.inputIds.copyInto(
                destination = inputIds,
                destinationOffset = row * sequenceLength,
            )
            tokens.attentionMask.copyInto(
                destination = attentionMask,
                destinationOffset = row * sequenceLength,
            )
        }

        val inputIdsTensor =
            OnnxTensor.createTensor(
                ortEnvironment,
                LongBuffer.wrap(inputIds),
                longArrayOf(encoded.size.toLong(), sequenceLength.toLong()),
            )
        val attentionMaskTensor =
            OnnxTensor.createTensor(
                ortEnvironment,
                LongBuffer.wrap(attentionMask),
                longArrayOf(encoded.size.toLong(), sequenceLength.toLong()),
            )

        inputIdsTensor.use {
            attentionMaskTensor.use {
                val inputs =
                    buildMap {
                        put(INPUT_IDS, inputIdsTensor)
                        if (ortSession.inputNames.contains(ATTENTION_MASK)) {
                            put(ATTENTION_MASK, attentionMaskTensor)
                        }
                    }

                ortSession.run(inputs).use { outputs ->
                    val embeddings =
                        extractPooledEmbeddings(
                            outputs = outputs,
                            primaryOutputName = TEXT_EMBEDS,
                            modelDescription = "Text model",
                        )

                    check(embeddings.size == prompts.size) {
                        "Text model returned ${embeddings.size} embeddings for ${prompts.size} prompts"
                    }

                    return prompts
                        .zip(embeddings)
                        .associate { [prompt, embedding] ->
                            prompt to embedding.l2Normalize()
                        }
                }
            }
        }
    }

    private fun toPromptEmbeddingKey(rulePrompt: RulePrompt): PromptEmbeddingKey =
        PromptEmbeddingKey(
            rulePrompt = rulePrompt,
            cacheKey = preprocessPrompt(rulePrompt.prompt),
        )

    private fun preprocessPrompt(prompt: String): String = prompt.trim().lowercase().prependIfMissing(PROMPT_PREFIX)

    private fun String.prependIfMissing(prefix: String): String = if (startsWith(prefix)) this else prefix + this

    private data class PromptEmbeddingKey(
        val rulePrompt: RulePrompt,
        val cacheKey: String,
    )
}
