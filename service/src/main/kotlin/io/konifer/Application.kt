package io.konifer

import io.konifer.entrypoint.configureAssetRouting
import io.konifer.entrypoint.configureHealthRouting
import io.konifer.entrypoint.configureInMemoryObjectStoreRouting
import io.konifer.entrypoint.configureOpenApiRoutes
import io.konifer.entrypoint.configureRuleEvaluationRouting
import io.konifer.infrastructure.configureKoin
import io.konifer.infrastructure.getObjectStoreProvider
import io.konifer.infrastructure.http.bodylimit.configureRequestBodyLimit
import io.konifer.infrastructure.http.cache.configureConditionalHeaders
import io.konifer.infrastructure.http.configureCompression
import io.konifer.infrastructure.http.exception.configureStatusPages
import io.konifer.infrastructure.http.serialization.configureContentNegotiation
import io.konifer.infrastructure.http.signature.configureSignatureVerification
import io.konifer.infrastructure.objectstore.ObjectStoreProvider
import io.konifer.infrastructure.path.extractRawHocon
import io.konifer.infrastructure.rules.ConfigurationRuleDefinitionRepository
import io.konifer.infrastructure.rules.UploadRulesetConfigurationValidator
import io.konifer.infrastructure.rules.getRuleDefinitions
import io.konifer.infrastructure.rules.getRuleEvaluationApiProperties
import io.ktor.server.application.Application
import io.ktor.server.netty.EngineMain
import io.ktor.util.logging.KtorSimpleLogger
import org.koin.core.module.Module

private val logger = KtorSimpleLogger("io.konifer.Application")

/**
 * Before you think about configuring this using embeddedServer, think again. This will break the ability to use
 * eternalized config through ktor (-config) and you will have to mount any externalized config manually!
 */
fun main(args: Array<String>) {
    logger.info("Starting Konifer...")
    EngineMain.main(args)
}

fun Application.module() {
    serviceModule(additionalModules = emptyList())
}

fun Application.serviceModule(additionalModules: List<Module>) {
    val objectStoreProvider = environment.config.getObjectStoreProvider()
    val config = environment.config.extractRawHocon()
    val ruleRepository = ConfigurationRuleDefinitionRepository(config.getRuleDefinitions())
    UploadRulesetConfigurationValidator(ruleRepository).validate(config)
    val evaluationApi = config.getRuleEvaluationApiProperties()

    configureKoin(
        objectStoreProvider = objectStoreProvider,
        ruleRepository = ruleRepository,
        evaluationApi = evaluationApi,
        additionalModules = additionalModules,
    )
    configureContentNegotiation()
    configureRequestBodyLimit()
    configureRouting(
        objectStoreProvider = objectStoreProvider,
        shouldEnableRuleEvaluationsRoutes = evaluationApi.enabled,
    )
    configureStatusPages()
    configureSignatureVerification()
    configureConditionalHeaders()
    configureCompression()
}

fun Application.configureRouting(
    objectStoreProvider: ObjectStoreProvider,
    shouldEnableRuleEvaluationsRoutes: Boolean,
) {
    configureHealthRouting()
    configureOpenApiRoutes()

    configureAssetRouting()
    if (shouldEnableRuleEvaluationsRoutes) {
        configureRuleEvaluationRouting()
    }
    if (objectStoreProvider == ObjectStoreProvider.IN_MEMORY) {
        configureInMemoryObjectStoreRouting()
    }
}
