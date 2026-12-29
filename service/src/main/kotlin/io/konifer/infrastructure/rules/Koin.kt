package io.konifer.infrastructure.rules

import ai.onnxruntime.OrtEnvironment
import com.openai.client.OpenAIClientAsync
import io.konifer.application.usecase.evaluate.EvaluateRuleDefinitionUseCase
import io.konifer.domain.ports.RuleDefinitionRepository
import io.konifer.domain.ports.RuleEvaluationProcessor
import io.konifer.domain.rules.RuleDefinition
import io.konifer.domain.rules.RuleModel
import io.konifer.infrastructure.EnvironmentVariable
import io.konifer.infrastructure.datastore.DataStoreProvider
import io.konifer.infrastructure.rules.evaluate.ChannelRuleEvaluationProcessor
import io.konifer.infrastructure.rules.evaluate.RuleDefinitionEvaluationService
import io.konifer.infrastructure.rules.evaluate.RuleEvaluationRouter
import io.konifer.infrastructure.rules.inference.InferenceRuleEvaluator
import io.konifer.infrastructure.rules.inference.OnnxSessionFactory
import io.konifer.infrastructure.rules.inference.Siglip2LogitSimilarityScorer
import io.konifer.infrastructure.rules.inference.Siglip2ModelFiles
import io.konifer.infrastructure.rules.inference.SimilarityScorer
import io.konifer.infrastructure.rules.inference.embedding.ContentEmbeddingService
import io.konifer.infrastructure.rules.inference.embedding.EmbeddingCacheRepository
import io.konifer.infrastructure.rules.inference.embedding.InMemoryEmbeddingCacheRepository
import io.konifer.infrastructure.rules.inference.embedding.PostgresEmbeddingCacheRepository
import io.konifer.infrastructure.rules.inference.embedding.RulePromptEmbeddingService
import io.konifer.infrastructure.rules.inference.embedding.Siglip2ContentEmbeddingService
import io.konifer.infrastructure.rules.inference.embedding.Siglip2RulePromptEmbeddingService
import io.konifer.infrastructure.rules.openai.DecisionsApiRuleEvaluator
import io.konifer.infrastructure.rules.openai.decisionsClientBuilder
import io.konifer.infrastructure.work.synchronousChannel
import io.ktor.server.config.ApplicationConfigurationException
import io.ktor.util.logging.KtorSimpleLogger
import org.koin.core.module.Module
import org.koin.core.module.dsl.createdAtStart
import org.koin.core.module.dsl.onClose
import org.koin.core.module.dsl.withOptions
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.plugin.module.dsl.single
import org.koin.core.module.dsl.bind as bindType

private val logger = KtorSimpleLogger("io.konifer.infrastructure.rules")

fun rulesModule(
    ruleDefinitions: List<RuleDefinition>,
    dataStoreProvider: DataStoreProvider,
    shouldEnableEvaluationApi: Boolean,
): Module =
    module {
        val hasConfiguredOpenAiRules = ruleDefinitions.any { it.model is RuleModel.OpenAi }
        val openAiApiKey =
            if (hasConfiguredOpenAiRules || shouldEnableEvaluationApi) {
                System.getenv(EnvironmentVariable.OPENAI_API_KEY.name)?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        if (hasConfiguredOpenAiRules && openAiApiKey == null) {
            throw ApplicationConfigurationException(
                "${EnvironmentVariable.OPENAI_API_KEY.name} is required when OpenAI rules are configured",
            )
        }

        single<RuleDefinitionRepository> {
            ConfigurationRuleDefinitionRepository(ruleDefinitions)
        }
        val localDefinitions = ruleDefinitions.filter { it.model is RuleModel.Local }
        val supportsLocalEvaluation = (localDefinitions.isNotEmpty() || shouldEnableEvaluationApi) && Siglip2ModelFiles.isAvailable()
        if (localDefinitions.isNotEmpty() && !supportsLocalEvaluation) {
            throw ApplicationConfigurationException(
                "Local rules require a complete, readable SigLIP2 model pack in ${Siglip2ModelFiles.modelDir()}",
            )
        }
        if (shouldEnableEvaluationApi && !supportsLocalEvaluation && openAiApiKey == null) {
            throw ApplicationConfigurationException(
                "Rule evaluation API requires a readable SigLIP2 model pack or ${EnvironmentVariable.OPENAI_API_KEY.name}",
            )
        }

        if (supportsLocalEvaluation) {
            includes(localRulesModule(localDefinitions, dataStoreProvider, shouldEnableEvaluationApi))
        }
        if (openAiApiKey != null) {
            includes(openAiRulesModule(openAiApiKey))
        }
        logger.info("Rule evaluation enabled providers: local=$supportsLocalEvaluation, openai=${openAiApiKey != null}")

        single<RuleEvaluationRouter> {
            RuleEvaluationRouter(
                inferenceRuleEvaluator = if (supportsLocalEvaluation) lazy { get() } else null,
                decisionsApiRuleEvaluator = if (openAiApiKey != null) lazy { get() } else null,
            )
        }
        single<RuleDefinitionEvaluationService>()
        if (shouldEnableEvaluationApi) {
            single<EvaluateRuleDefinitionUseCase>()
            single<ChannelRuleEvaluationProcessor> {
                ChannelRuleEvaluationProcessor(
                    highPriorityChannel = get(synchronousChannel),
                )
            } bind RuleEvaluationProcessor::class
        }
    }

private fun localRulesModule(
    localDefinitions: List<RuleDefinition>,
    dataStoreProvider: DataStoreProvider,
    shouldEnableEvaluationApi: Boolean,
): Module =
    module {
        when (dataStoreProvider) {
            DataStoreProvider.IN_MEMORY -> single<InMemoryEmbeddingCacheRepository>() bind EmbeddingCacheRepository::class
            DataStoreProvider.POSTGRES -> single<PostgresEmbeddingCacheRepository>() bind EmbeddingCacheRepository::class
        }
        single<Siglip2LogitSimilarityScorer>() bind SimilarityScorer::class
        single<InferenceRuleEvaluator>()
        single<OrtEnvironment> { OrtEnvironment.getEnvironment() }
        single<OnnxSessionFactory> {
            OnnxSessionFactory(get())
        }
        single<Siglip2ContentEmbeddingService> {
            Siglip2ContentEmbeddingService(
                ortEnvironment = get(),
                onnxSessionFactory = get(),
            )
        } withOptions {
            bindType<ContentEmbeddingService>()
            if (localDefinitions.isNotEmpty()) createdAtStart()
            onClose { service -> service?.close() }
        }
        single<RulePromptEmbeddingService> {
            Siglip2RulePromptEmbeddingService(
                ortEnvironment = get(),
                onnxSessionFactory = get(),
                ruleDefinitions = localDefinitions,
                embeddingCacheRepository = get(),
                allowEmbeddingCacheMiss = shouldEnableEvaluationApi,
            )
        } withOptions {
            if (localDefinitions.isNotEmpty()) createdAtStart()
            onClose { service -> (service as? AutoCloseable)?.close() }
        }
    }

private fun openAiRulesModule(openAiApiKey: String): Module =
    module {
        single<OpenAIClientAsync> {
            decisionsClientBuilder(openAiApiKey).build()
        } withOptions {
            onClose { client -> client?.close() }
        }
        single<DecisionsApiRuleEvaluator> { DecisionsApiRuleEvaluator(get()) }
    }
