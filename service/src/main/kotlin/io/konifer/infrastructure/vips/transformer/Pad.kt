package io.konifer.infrastructure.vips.transformer

import app.photofox.vipsffm.VImage
import app.photofox.vipsffm.VipsOption
import app.photofox.vipsffm.enums.VipsExtend
import app.photofox.vipsffm.enums.VipsInterpretation
import io.konifer.domain.image.ColorSpace
import io.konifer.domain.image.vipsProperties
import io.konifer.domain.transformation.Transformation
import io.konifer.infrastructure.vips.VipsOptionNames.OPTION_ACROSS
import io.konifer.infrastructure.vips.VipsOptionNames.OPTION_BACKGROUND
import io.konifer.infrastructure.vips.VipsOptionNames.OPTION_BANDS
import io.konifer.infrastructure.vips.VipsOptionNames.OPTION_EXTEND
import io.konifer.infrastructure.vips.VipsOptionNames.OPTION_PAGE_HEIGHT
import io.konifer.infrastructure.vips.pageSafeHeight
import io.konifer.infrastructure.vips.pipeline.VipsTransformationResult
import io.ktor.util.logging.KtorSimpleLogger
import io.ktor.util.logging.debug
import java.lang.foreign.Arena

/**
 * Pads an image with a specified background. Ignores the alpha band in the [Transformation.padding] if
 * the [Transformation.format] does not support alpha.
 */
object Pad : VipsTransformer {
    override val name: String = "Pad"

    override fun decide(context: TransformationContext): TransformationDecision {
        (val amount, val color) = context.transformation.padding
        return if (amount.value > 0 && color.isNotEmpty()) {
            TransformationDecision.Apply(
                requiredAlpha = AlphaRequirement.UN_PREMULTIPLIED,
                requiredPixelAccess = PixelAccess.SEQUENTIAL,
            )
        } else {
            TransformationDecision.Skip
        }
    }

    override fun transform(
        arena: Arena,
        source: VImage,
        transformation: Transformation,
    ): VipsTransformationResult {
        val border = Math.multiplyExact(2, transformation.padding.amount.value)
        return PaddingCanvas.embed(
            arena,
            source,
            transformation,
            Math.addExact(source.width, border),
            Math.addExact(source.pageSafeHeight(), border),
        )
    }
}

object PadToMinimumSize : VipsTransformer {
    override val name = "PadToMinimumSize"

    override fun decide(context: TransformationContext): TransformationDecision {
        (val minimumWidth, val minimumHeight) = context.transformation.padding
        if ((minimumWidth?.value ?: 0) <= context.source.width &&
            (minimumHeight?.value ?: 0) <= context.source.pageSafeHeight()
        ) {
            return TransformationDecision.Skip
        }
        return TransformationDecision.Apply(
            requiredAlpha = AlphaRequirement.UN_PREMULTIPLIED,
            requiredPixelAccess = PixelAccess.SEQUENTIAL,
        )
    }

    override fun transform(
        arena: Arena,
        source: VImage,
        transformation: Transformation,
    ): VipsTransformationResult =
        PaddingCanvas.embed(
            arena,
            source,
            transformation,
            maxOf(source.width, transformation.padding.minimumWidth?.value ?: 0),
            maxOf(source.pageSafeHeight(), transformation.padding.minimumHeight?.value ?: 0),
        )
}

private object PaddingCanvas {
    private val alphaBand = listOf(255.0)
    private val logger = KtorSimpleLogger(this::class.qualifiedName!!)

    fun embed(
        arena: Arena,
        source: VImage,
        transformation: Transformation,
        width: Int,
        height: Int,
    ): VipsTransformationResult {
        val color = transformation.padding.color
        if (color.size !in 3..4) {
            throw IllegalArgumentException("Illegal background definition: ${transformation.padding.color}")
        }

        // Check canvas state and padding intent
        val bands = source.getInt(OPTION_BANDS)
        val isGrayscaleCanvas = bands == 1 || (bands == 2 && source.hasAlpha())
        val isColorfulPadding = color[0] != color[1] || color[1] != color[2]

        val isGrayscaleRequested = transformation.colorSpace == ColorSpace.Grayscale && transformation.isColorSpaceLocked

        // Only inflate to 3-band if they asked for color padding AND didn't explicitly lock the space to Grayscale
        val workingSource =
            if (isGrayscaleCanvas && isColorfulPadding && !isGrayscaleRequested) {
                logger.debug { "Grayscale canvas but colorful padding requested. Re-inflating canvas to sRGB." }
                source.colourspace(VipsInterpretation.INTERPRETATION_sRGB)
            } else {
                source
            }

        val preprocessedBackground = addOrRemoveAlphaIfNeeded(workingSource, transformation)
        val preprocessedSource =
            addAlphaBandToImageIfNeeded(
                source = workingSource,
                requiresAlpha = preprocessedBackground.size == 4 || preprocessedBackground.size == 2,
            )

        val frameHeight = preprocessedSource.pageSafeHeight()
        val left = (width - preprocessedSource.width) / 2
        val top = (height - frameHeight) / 2

        fun padFrame(frame: VImage) =
            frame.embed(
                left,
                top,
                width,
                height,
                VipsOption.Enum(OPTION_EXTEND, VipsExtend.EXTEND_BACKGROUND),
                VipsOption.ArrayDouble(OPTION_BACKGROUND, preprocessedBackground),
            )

        // libvips represents animations as vertically stacked frames.
        val processed =
            if (frameHeight == preprocessedSource.height) {
                padFrame(preprocessedSource)
            } else {
                val frameCount = preprocessedSource.height / frameHeight
                val frames =
                    List(frameCount) { index ->
                        padFrame(preprocessedSource.extractArea(0, index * frameHeight, preprocessedSource.width, frameHeight))
                    }
                VImage.arrayjoin(arena, frames, VipsOption.Int(OPTION_ACROSS, 1)).apply {
                    set(OPTION_PAGE_HEIGHT, height)
                }
            }

        return VipsTransformationResult(
            processed = processed,
            requiresLqipRegeneration = true,
        )
    }

    private fun addOrRemoveAlphaIfNeeded(
        source: VImage,
        transformation: Transformation,
    ): List<Double> {
        val color = transformation.padding.color
        val formatSupportsAlpha = transformation.format.vipsProperties.supportsAlpha
        val bands = source.getInt(OPTION_BANDS)

        // Determine Base Color (Luminance vs RGB)
        // Grayscale images are 1 band (or 2 if they already have alpha)
        val isGrayscale = bands == 1 || (bands == 2 && source.hasAlpha())

        val baseColor =
            if (isGrayscale) {
                logger.debug { "Source is grayscale. Crushing RGB padding color to luminance." }
                listOf(calculateLuminance(color))
            } else {
                color.take(3).map { it.toDouble() }
            }

        if (!formatSupportsAlpha) {
            logger.debug { "Format ${transformation.format} does not support alpha, stripping alpha from background" }
            return if (source.hasAlpha()) baseColor + alphaBand else baseColor
        }

        // The image needs an alpha channel if it already has one,
        // OR if the user explicitly requested a transparent padding color.
        val requestedAlpha = if (color.size == 4) color[3].toDouble() else 255.0
        val needsAlpha = source.hasAlpha() || requestedAlpha < 255.0

        return if (needsAlpha) {
            baseColor + requestedAlpha // Returns 2 or 4 bands
        } else {
            baseColor // Returns 1 or 3 bands
        }
    }

    private fun addAlphaBandToImageIfNeeded(
        source: VImage,
        requiresAlpha: Boolean,
    ): VImage {
        if (requiresAlpha && source.hasAlpha()) {
            return source
        }
        if (requiresAlpha) {
            logger.debug { "Source lacks alpha but padding requires it. Adding opaque alpha band." }
            return source.bandjoinConst(alphaBand)
        }
        return source
    }

    private fun calculateLuminance(color: List<Int>): Double {
        // Standard Rec. 709 luminance matching the Grayscale matrix
        return (color[0] * 0.2126) + (color[1] * 0.7152) + (color[2] * 0.0722)
    }
}
