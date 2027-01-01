package io.konifer.infrastructure.objectstore

import io.konifer.domain.ports.ObjectStore
import io.konifer.infrastructure.EnvironmentVariable
import io.konifer.infrastructure.health.HealthIndicator
import io.konifer.infrastructure.objectstore.filesystem.FileSystemObjectStore
import io.konifer.infrastructure.objectstore.filesystem.FileSystemProperties
import io.konifer.infrastructure.objectstore.filesystem.FilesystemObjectStoreHealthIndicator
import io.konifer.infrastructure.objectstore.inmemory.InMemoryObjectStore
import io.konifer.infrastructure.objectstore.inmemory.InMemoryObjectStoreHealthIndicator
import io.konifer.infrastructure.objectstore.s3.S3ClientProperties
import io.konifer.infrastructure.objectstore.s3.S3ObjectStore
import io.konifer.infrastructure.objectstore.s3.S3ObjectStoreHealthIndicator
import io.konifer.infrastructure.objectstore.s3.s3Client
import io.konifer.infrastructure.objectstore.s3.s3Presigner
import io.konifer.infrastructure.objectstore.s3.s3TransferManager
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.OBJECT_STORE
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.ObjectRepositoryPropertyKeys.FILESYSTEM
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.ObjectRepositoryPropertyKeys.FileSystemPropertyKeys.MOUNT_PATH
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.ObjectRepositoryPropertyKeys.S3
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.ObjectRepositoryPropertyKeys.S3PropertyKeys.ACCESS_KEY
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.ObjectRepositoryPropertyKeys.S3PropertyKeys.ENDPOINT_URL
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.ObjectRepositoryPropertyKeys.S3PropertyKeys.FORCE_PATH_STYLE
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.ObjectRepositoryPropertyKeys.S3PropertyKeys.REGION
import io.konifer.infrastructure.property.ConfigurationPropertyKeys.ObjectRepositoryPropertyKeys.S3PropertyKeys.SECRET_KEY
import io.konifer.infrastructure.tryGetConfig
import io.konifer.infrastructure.tryGetStringWithEnvironmentVariableOverride
import io.ktor.server.config.ApplicationConfig
import io.ktor.server.config.tryGetString
import io.ktor.util.logging.KtorSimpleLogger
import org.koin.core.module.Module
import org.koin.core.module.dsl.createdAtStart
import org.koin.core.module.dsl.withOptions
import org.koin.dsl.bind
import org.koin.dsl.module
import org.koin.plugin.module.dsl.single
import software.amazon.awssdk.services.s3.S3AsyncClient
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.transfer.s3.S3TransferManager

fun objectStoreModule(
    config: ApplicationConfig,
    provider: ObjectStoreProvider,
): Module =
    module {
        val logger = KtorSimpleLogger("io.konifer.infrastructure.objectstore")
        val objectStoreConfig =
            config
                .tryGetConfig(OBJECT_STORE)
        logger.info("Using object store provider: $provider")
        when (provider) {
            ObjectStoreProvider.IN_MEMORY -> {
                single<InMemoryObjectStore>() bind ObjectStore::class
                single<InMemoryObjectStoreHealthIndicator>() bind HealthIndicator::class
            }

            ObjectStoreProvider.S3 -> {
                val s3ConfigurationProperties = objectStoreConfig?.tryGetConfig(S3)
                val s3ClientProperties =
                    S3ClientProperties(
                        endpointUrl = s3ConfigurationProperties?.tryGetString(ENDPOINT_URL),
                        accessKey = s3ConfigurationProperties?.tryGetString(ACCESS_KEY),
                        secretKey =
                            s3ConfigurationProperties?.tryGetStringWithEnvironmentVariableOverride(
                                key = SECRET_KEY,
                                environmentVariable = EnvironmentVariable.S3_SECRET_KEY,
                            ),
                        region = s3ConfigurationProperties?.tryGetString(REGION),
                        forcePathStyle = s3ConfigurationProperties?.tryGetString(FORCE_PATH_STYLE)?.toBoolean() ?: false,
                    )
                single<S3AsyncClient> {
                    s3Client(s3ClientProperties)
                } withOptions {
                    createdAtStart()
                }
                single<S3TransferManager> {
                    s3TransferManager(get())
                } withOptions {
                    createdAtStart()
                }
                single<S3Presigner> {
                    s3Presigner(s3ClientProperties)
                }
                single<S3ObjectStore>() bind ObjectStore::class
                single<S3ObjectStoreHealthIndicator>() bind HealthIndicator::class
            }

            ObjectStoreProvider.FILESYSTEM -> {
                val fileSystemProperties = objectStoreConfig?.tryGetConfig(FILESYSTEM)
                val properties =
                    FileSystemProperties(
                        mountPath =
                            fileSystemProperties
                                ?.tryGetString(MOUNT_PATH)
                                ?.removeSuffix("/")
                                ?: throw IllegalArgumentException(
                                    "Must supply ${OBJECT_STORE}.$FILESYSTEM.$MOUNT_PATH",
                                ),
                    )
                single<ObjectStore> {
                    FileSystemObjectStore(properties)
                }
                single<FilesystemObjectStoreHealthIndicator> {
                    FilesystemObjectStoreHealthIndicator(
                        scope = get(),
                        fileSystemProperties = properties,
                    )
                } bind HealthIndicator::class
            }
        }
    }
