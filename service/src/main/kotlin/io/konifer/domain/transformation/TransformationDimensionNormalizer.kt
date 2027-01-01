package io.konifer.domain.transformation

import io.konifer.common.image.Fit
import io.konifer.common.image.Rotate
import io.konifer.domain.variant.attribute.Attributes
import kotlin.math.roundToInt

object TransformationDimensionNormalizer {
    /** Predicts the content before padding, using the oriented source and resolved resize box. */
    fun contentDimensions(
        source: Attributes,
        transformation: Transformation,
    ): Pair<Int, Int> {
        val [width, height] = orientHeightAndWidth(transformation.rotate, source)
        val box = resizeBox(width, height, transformation)
        // The thumbnail operation fits the source inside the rounded resize box again.
        // For example, 800x602 in a 75x75 box plans 75x56 but renders 74x56.
        return if (transformation.fit == Fit.FIT) {
            fitInside(width, height, box.first, box.second)
        } else {
            box
        }
    }

    private fun fitInside(
        sourceWidth: Int,
        sourceHeight: Int,
        width: Int,
        height: Int,
    ): Pair<Int, Int> {
        val scale = minOf(width.toDouble() / sourceWidth, height.toDouble() / sourceHeight)
        return (sourceWidth * scale).roundToInt().coerceAtLeast(1) to (sourceHeight * scale).roundToInt().coerceAtLeast(1)
    }

    fun resizeBox(
        sourceWidth: Int,
        sourceHeight: Int,
        transformation: Transformation,
    ): Pair<Int, Int> {
        val width = transformation.width.value
        val height = transformation.height.value
        return when (transformation.fit) {
            Fit.FIT -> {
                if (!transformation.canUpscale && width >= sourceWidth && height >= sourceHeight) {
                    sourceWidth to sourceHeight
                } else {
                    fitInside(sourceWidth, sourceHeight, width, height)
                }
            }

            Fit.FILL, Fit.STRETCH -> {
                if (transformation.canUpscale) width to height else minOf(width, sourceWidth) to minOf(height, sourceHeight)
            }

            Fit.CROP -> {
                width to height
            }
        }
    }

    fun normalizeDimensions(
        requested: RequestedTransformation,
        normalizedRotate: Rotate,
        originalVariantAttributes: Attributes,
    ): Pair<Dimension, Dimension> =
        when (requested.fit) {
            Fit.FIT -> {
                if (requested.width == null || requested.height == null) {
                    // Requested dimensions describe the oriented output, not the source before rotation.
                    val [orientedWidth, orientedHeight] =
                        orientHeightAndWidth(
                            originalVariantAttributes = originalVariantAttributes,
                            normalizedRotate = normalizedRotate,
                        )

                    when {
                        requested.width != null -> {
                            Pair(
                                requested.width,
                                ((orientedHeight.toDouble() * requested.width.value) / orientedWidth)
                                    .roundToInt()
                                    .coerceAtLeast(1)
                                    .toDimension(),
                            )
                        }

                        requested.height != null -> {
                            Pair(
                                ((orientedWidth.toDouble() * requested.height.value) / orientedHeight)
                                    .roundToInt()
                                    .coerceAtLeast(1)
                                    .toDimension(),
                                requested.height,
                            )
                        }

                        else -> {
                            Pair(orientedWidth.toDimension(), orientedHeight.toDimension())
                        }
                    }
                } else {
                    Pair(requested.width, requested.height)
                }
            }

            Fit.FILL, Fit.STRETCH, Fit.CROP -> {
                Pair(requireNotNull(requested.width), requireNotNull(requested.height))
            }
        }

    private fun orientHeightAndWidth(
        normalizedRotate: Rotate,
        originalVariantAttributes: Attributes,
    ): Pair<Int, Int> =
        if (normalizedRotate == Rotate.NINETY || normalizedRotate == Rotate.TWO_HUNDRED_SEVENTY) {
            Pair(originalVariantAttributes.height.value, originalVariantAttributes.width.value)
        } else {
            Pair(originalVariantAttributes.width.value, originalVariantAttributes.height.value)
        }
}
