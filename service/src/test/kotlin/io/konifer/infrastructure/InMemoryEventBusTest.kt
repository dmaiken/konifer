package io.konifer.infrastructure

import io.konifer.application.listener.AssetEventListener
import io.konifer.common.image.ImageFormat
import io.konifer.domain.asset.AssetId
import io.konifer.domain.event.AssetReadyEvent
import io.konifer.domain.image.ColorSpace
import io.konifer.domain.path.PathConfiguration
import io.konifer.domain.transformation.toDimension
import io.konifer.domain.variant.LQIPs
import io.konifer.domain.variant.Variant
import io.konifer.domain.variant.attribute.Attributes
import io.konifer.infrastructure.event.InMemoryEventBus
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class InMemoryEventBusTest {
    private val bus = InMemoryEventBus()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `when event is published it can be consumed`() =
        runTest {
            val counter = AtomicInteger(0)

            // Pass UnconfinedTestDispatcher to launch eagerly
            val consumer =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    bus.events.collect {
                        counter.incrementAndGet()
                    }
                }

            bus.publish(readyEvent(null))

            counter.get() shouldBe 1
            consumer.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the listener receives an upload published before the dispatcher runs`(
        @TempDir directory: Path,
    ) = runTest {
        val file = Files.createFile(directory.resolve("original.jpg"))
        AssetEventListener(
            bus = bus,
            variantService = mockk(),
            variantProfileRepository = mockk(),
            variantMetricsRepository = mockk(),
            applicationScope = backgroundScope,
        )

        bus.publish(readyEvent(file))
        Files.exists(file) shouldBe true
        runCurrent()
        Files.exists(file) shouldBe false
    }

    private fun readyEvent(file: Path?) =
        AssetReadyEvent(
            pathConfiguration = PathConfiguration.default,
            originalVariantFile = file,
            originalVariant =
                Variant.Pending.originalVariant(
                    assetId = AssetId(UUID.randomUUID()),
                    attributes =
                        Attributes(
                            width = 100.toDimension(),
                            height = 100.toDimension(),
                            format = ImageFormat.JPEG,
                            colorSpace = ColorSpace.SRGB,
                        ),
                    objectStoreBucket = "bucket",
                    objectStoreKey = "key",
                    lqip = LQIPs.NONE,
                ),
        )
}
