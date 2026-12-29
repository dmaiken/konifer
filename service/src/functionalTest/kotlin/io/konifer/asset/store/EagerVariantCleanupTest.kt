package io.konifer.asset.store

import io.konifer.BaseFunctionalTest
import io.konifer.ImageFactory
import io.konifer.common.http.ErrorCode
import io.konifer.common.http.StoreAssetRequest
import io.konifer.domain.asset.Asset
import io.konifer.domain.event.AssetReadyEvent
import io.konifer.domain.event.DomainEvent
import io.konifer.domain.ports.AssetRepository
import io.konifer.domain.ports.EventPublisher
import io.konifer.domain.ports.ObjectStore
import io.konifer.domain.ports.PersistObjectStoreRequest
import io.konifer.infrastructure.TemporaryFileFactory
import io.konifer.infrastructure.datastore.inmemory.InMemoryAssetRepository
import io.konifer.infrastructure.objectstore.inmemory.InMemoryObjectStore
import io.konifer.matchers.shouldHaveHttpError
import io.konifer.testInMemory
import io.kotest.matchers.shouldBe
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.discard
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.koin.dsl.module
import java.io.IOException
import java.nio.file.Files
import java.time.Instant

class EagerVariantCleanupTest : BaseFunctionalTest() {
    enum class Failure {
        OBJECT_STORE,
        DATABASE,
        PUBLICATION,
    }

    @ParameterizedTest
    @EnumSource(Failure::class)
    fun `failed uploads release both processed files and passthrough links`(failure: Failure) {
        var failures = 0

        fun failUpload(): Nothing {
            failures++
            throw IOException("Simulated $failure failure")
        }

        val overrides =
            module {
                when (failure) {
                    Failure.OBJECT_STORE -> {
                        single<ObjectStore> {
                            object : ObjectStore by InMemoryObjectStore() {
                                override suspend fun persist(
                                    request: PersistObjectStoreRequest,
                                    channel: ByteChannel,
                                ): Instant {
                                    channel.discard()
                                    failUpload()
                                }
                            }
                        }
                    }

                    Failure.DATABASE -> {
                        single<AssetRepository> {
                            object : AssetRepository by get<InMemoryAssetRepository>() {
                                override suspend fun markReady(asset: Asset.Ready) = failUpload()
                            }
                        }
                    }

                    Failure.PUBLICATION -> {
                        single<EventPublisher> {
                            object : EventPublisher {
                                override suspend fun publish(event: DomainEvent) {
                                    val source = checkNotNull((event as AssetReadyEvent).originalVariantFile)
                                    (Files.size(source) > 0) shouldBe true
                                    failUpload()
                                }
                            }
                        }
                    }
                }
            }
        testInMemory(
            configuration =
                """
                variant-profiles.thumb { width = 64 }
                paths {
                    "/passthrough/**".transform.eager-variants = [thumb]
                    "/processed/**".transform {
                        eager-variants = [thumb]
                        preprocessing { enabled = true, width = 200 }
                    }
                }
                """.trimIndent(),
            modules = listOf(overrides),
        ) {
            val (bytes, attributes) = ImageFactory.testImage()
            for (path in listOf("passthrough/tree", "processed/tree")) {
                val response = konifer().storeAsset(path, attributes.format, StoreAssetRequest(), bytes)
                (response shouldHaveHttpError 500).code shouldBe ErrorCode.INTERNAL_ERROR
                Files.list(TemporaryFileFactory.tempDir).use { files ->
                    files.filter { Files.isRegularFile(it) }.count() shouldBe 0L
                }
            }
            failures shouldBe 2
        }
    }
}
