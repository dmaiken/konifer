package io.konifer.infrastructure.rules

import ai.onnxruntime.OrtEnvironment
import io.konifer.application.usecase.evaluate.EvaluateRuleDefinitionUseCase
import io.konifer.common.http.RuleProvider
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
import io.konifer.infrastructure.rules.openai.DecisionsClient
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
    ruleRepository: ConfigurationRuleDefinitionRepository,
    dataStoreProvider: DataStoreProvider,
    evaluationApi: RuleEvaluationApiProperties,
): Module =
    module {
        if (ruleRepository.definitions.isEmpty() && !evaluationApi.enabled) return@module

        val configuredProviders = ruleRepository.definitions.mapTo(mutableSetOf()) { it.model.provider }
        val requiredProviders = configuredProviders + evaluationApi.enabledProviders
        val openAiApiKey =
            if (RuleProvider.OPEN_AI in requiredProviders) {
                System.getenv(EnvironmentVariable.OPENAI_API_KEY.name)?.takeIf { it.isNotBlank() }
                    ?: throw ApplicationConfigurationException(
                        "${EnvironmentVariable.OPENAI_API_KEY.name} is required when OpenAI rules are configured",
                    )
            } else {
                null
            }

        single<RuleDefinitionRepository> { ruleRepository }
        val supportsLocalEvaluation = RuleProvider.LOCAL in requiredProviders
        if (supportsLocalEvaluation) {
            if (!Siglip2ModelFiles.isAvailable()) {
                throw ApplicationConfigurationException(
                    "Local rules require a complete, readable SigLIP2 model pack in ${Siglip2ModelFiles.modelDir()}",
                )
            }
            includes(
                localRulesModule(
                    localDefinitions = ruleRepository.definitions.filter { it.model is RuleModel.Local },
                    dataStoreProvider = dataStoreProvider,
                    allowEmbeddingCacheMiss = RuleProvider.LOCAL in evaluationApi.enabledProviders,
                ),
            )
        }
        if (openAiApiKey != null) {
            includes(openAiRulesModule(openAiApiKey))
        }
        logger.info("Rule providers for configured rules: $configuredProviders, evaluation API: ${evaluationApi.enabledProviders}")

        single<RuleEvaluationRouter> {
            RuleEvaluationRouter(
                inferenceRuleEvaluator = if (supportsLocalEvaluation) lazy { get() } else null,
                decisionsApiRuleEvaluator = if (openAiApiKey != null) lazy { get() } else null,
            )
        }
        single<RuleDefinitionEvaluationService>()
        if (evaluationApi.enabled) {
            single { evaluationApi }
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
    allowEmbeddingCacheMiss: Boolean,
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
                allowEmbeddingCacheMiss = allowEmbeddingCacheMiss,
            )
        } withOptions {
            if (localDefinitions.isNotEmpty()) createdAtStart()
            onClose { service -> (service as? AutoCloseable)?.close() }
        }
    }

private fun openAiRulesModule(openAiApiKey: String): Module =
    module {
        single<DecisionsClient> {
            DecisionsClient.create(openAiApiKey)
        } withOptions {
            onClose { client -> client?.close() }
        }
        single<DecisionsApiRuleEvaluator> { DecisionsApiRuleEvaluator(get()) }
    }
