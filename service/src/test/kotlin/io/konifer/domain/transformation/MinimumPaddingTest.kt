package io.konifer.domain.transformation

import io.konifer.common.image.Fit
import io.konifer.common.image.ImageFormat
import io.konifer.common.image.Rotate
import io.konifer.common.image.pixel.PixelDataType
import io.konifer.common.image.pixel.PixelLayout
import io.konifer.domain.image.ColorSpace
import io.konifer.domain.transformation.pixel.toPixelChannels
import io.konifer.domain.variant.TransformationLimitProperties
import io.konifer.domain.variant.attribute.Attributes
import io.konifer.domain.variant.attribute.PixelAttributes
import io.konifer.domain.variant.toPixelCount
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class MinimumPaddingTest {
    private val normalizer = TransformationNormalizer()
    private val original = Attributes(800.toDimension(), 600.toDimension(), ImageFormat.JPEG, orientation = 6, colorSpace = ColorSpace.SRGB)

    @Test
    fun `redundant dimensions and colors match original including planar pixels`() {
        val pixels =
            original.copy(
                format = ImageFormat.PIXELS,
                pixels = PixelAttributes("BGRA".toPixelChannels(), PixelLayout.PLANAR, PixelDataType.UINT8),
            )
        val request = RequestedTransformation(padToHeight = 200.toDimension(), padToWidth = 800.toDimension(), padColor = "#FF0000")
        for (source in listOf(original, pixels)) {
            val resolved = normalizer.resolve(request, source)
            resolved shouldBe Transformation.fromAttributes(source)
            normalizer.resolve(request.forDelivery(resolved), source) shouldBe resolved
        }
    }

    @Test
    fun `padding compares each axis with fitted content plus the fixed border`() {
        val request = RequestedTransformation(width = 400.toDimension(), height = 400.toDimension(), pad = 10.toPaddingAmount())
        val fixed = normalizer.resolve(request, original)
        normalizer.resolve(request.copy(padToHeight = 320.toDimension()), original) shouldBe fixed
        val padded = request.copy(padToHeight = 400.toDimension(), padToWidth = 420.toDimension(), padColor = "#123456")
        val resolved = normalizer.resolve(padded, original)
        resolved.padding shouldBe PaddingTransformation(10.toPaddingAmount(), listOf(18, 52, 86, 255), minimumHeight = 400.toDimension())
        val equivalent = normalizer.resolve(padded.copy(padToWidth = null), original)
        resolved shouldBe equivalent
        resolved.hashCode() shouldBe equivalent.hashCode()
        normalizer.resolve(padded.forDelivery(resolved), original) shouldBe resolved
    }

    @ParameterizedTest
    @EnumSource(Fit::class)
    fun `minimum dimensions use the oriented rendered content`(fit: Fit) {
        val request =
            RequestedTransformation(
                width = 400.toDimension(),
                height = 400.toDimension(),
                rotate = Rotate.AUTO,
                fit = fit,
                padToWidth = 400.toDimension(),
                padToHeight = 400.toDimension(),
            )
        val resolved = normalizer.resolve(request, original)
        resolved.padding.minimumWidth shouldBe (if (fit == Fit.FIT) 400.toDimension() else null)
        resolved.padding.minimumHeight shouldBe null
    }

    @Test
    fun `clamped preprocessing preserves a minimum beyond the source width`() {
        val request = PreProcessingProperties(clampWidth = 1200, padToWidth = 900).requestedImageTransformation
        normalizer.resolve(request, original).padding.minimumWidth shouldBe 900.toDimension()
    }

    @Test
    fun `limits apply to the fitted and padded canvas without overflowing`() {
        val limits = TransformationLimitProperties(maxPixels = 128000L.toPixelCount())
        val request = RequestedTransformation(width = 400.toDimension(), height = 400.toDimension(), padToHeight = 320.toDimension())
        normalizer.normalize(request, original, limits).padding.minimumHeight shouldBe 320.toDimension()
        shouldThrow<InvalidTransformationException> {
            normalizer.normalize(request.copy(padToHeight = 321.toDimension()), original, limits)
        }
        shouldThrow<InvalidTransformationException> {
            normalizer.normalize(request.copy(pad = Int.MAX_VALUE.toPaddingAmount()), original, limits)
        }
        shouldThrow<InvalidTransformationException> {
            TransformationValidator
                .validateRequestedTransformation(limits, RequestedTransformation(padToWidth = Int.MAX_VALUE.toDimension()))
        }
    }
}
