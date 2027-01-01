package io.konifer.domain.transformation

import io.konifer.common.image.Filter
import io.konifer.common.image.ImageFormat
import io.konifer.common.image.MetadataType
import io.konifer.common.image.TransformableColorSpace
import io.konifer.domain.image.vipsProperties
import io.konifer.domain.transformation.pixel.PixelTransformationNormalizer.normalizePixelTransformation
import io.konifer.domain.variant.TransformationLimitProperties
import io.konifer.domain.variant.attribute.Attributes
import io.ktor.util.logging.KtorSimpleLogger
import io.ktor.util.logging.debug
import kotlin.math.min

class TransformationNormalizer {
    private val logger = KtorSimpleLogger(this::class.qualifiedName!!)

    /**
     * Transform the supplied [RequestedTransformation] into a normalized [Transformation] where every transformation
     * attribute is specified, if needed, by deriving missing values using the original variant.
     * Every returned transformation satisfies the supplied [limits]; otherwise [InvalidTransformationException] is thrown.
     */
    fun normalize(
        requested: List<RequestedTransformation>,
        originalVariantAttributes: Attributes,
        limits: TransformationLimitProperties,
    ): List<Transformation> {
        if (requested.isEmpty()) {
            return emptyList()
        }

        return requested.map { request ->
            doNormalize(
                requested = request,
                limits = limits,
                originalVariantAttributes = originalVariantAttributes,
            )
        }
    }

    /** Resolves source-dependent values and validates the result against [limits]. */
    fun normalize(
        requested: RequestedTransformation,
        originalVariantAttributes: Attributes,
        limits: TransformationLimitProperties,
    ): Transformation =
        doNormalize(
            requested = requested,
            limits = limits,
            originalVariantAttributes = originalVariantAttributes,
        )

    private fun doNormalize(
        requested: RequestedTransformation,
        originalVariantAttributes: Attributes,
        limits: TransformationLimitProperties,
    ): Transformation =
        resolve(requested, originalVariantAttributes).also {
            TransformationValidator.validateNormalizedTransformation(limits, it, originalVariantAttributes)
        }

    /** Resolves transformation identity without applying generation limits. */
    fun resolve(
        requested: RequestedTransformation,
        originalVariantAttributes: Attributes,
    ): Transformation {
        // A canvas-only request inherits the original channel order and layout, including planar pixels.
        if (originalVariantAttributes.pixels != null && requested.hasMinimumPadding &&
            requested.copy(padToWidth = null, padToHeight = null, padColor = null) == RequestedTransformation()
        ) {
            return Transformation.fromAttributes(originalVariantAttributes).withPadding(requested, originalVariantAttributes)
        }
        val (rotate, horizontalFlip, isAutoRotate) = RotateFlipNormalizer.normalizeRotateFlip(requested, originalVariantAttributes)
        val [width, height] = TransformationDimensionNormalizer.normalizeDimensions(requested, rotate, originalVariantAttributes)
        val normalizedFormat = normalizeFormat(requested, originalVariantAttributes)
        val colorspace =
            ColorspaceNormalizer.normalizeColorSpace(
                requested = requested,
                normalizedFormat = normalizedFormat,
                originalVariantAttributes = originalVariantAttributes,
            )
        val isColorspaceLocked = requested.colorSpace != TransformableColorSpace.ORIGIN
        return Transformation(
            width = width,
            height = height,
            canUpscale = requested.canUpscale,
            fit = requested.fit,
            gravity = requested.gravity,
            format = normalizedFormat,
            rotate = rotate,
            horizontalFlip = horizontalFlip,
            filter = normalizeFilter(requested),
            blur = requested.blur ?: 0.toBlur(),
            quality = normalizeQuality(requested, normalizedFormat),
            metadata = normalizeMetadata(requested),
            colorSpace = colorspace,
            isColorSpaceLocked = isColorspaceLocked,
            isAutoRotate = isAutoRotate,
            pixels =
                normalizePixelTransformation(
                    requested = requested,
                    normalizedColorSpace = colorspace,
                    normalizedFormat = normalizedFormat,
                    isColorspaceLocked = isColorspaceLocked,
                ),
        ).withPadding(requested, originalVariantAttributes).also {
            logger.debug { "Normalized requested transformation: $requested to: $it" }
        }
    }

    private fun normalizeFormat(
        requested: RequestedTransformation,
        originalVariantAttributes: Attributes,
    ): ImageFormat = requested.format ?: originalVariantAttributes.format

    private fun normalizeQuality(
        requested: RequestedTransformation,
        normalizedFormat: ImageFormat,
    ): Quality {
        if (!normalizedFormat.vipsProperties.supportsQuality) {
            return normalizedFormat.vipsProperties.defaultQuality.toQuality()
        }

        return min(
            requested.quality?.value ?: normalizedFormat.vipsProperties.defaultQuality,
            normalizedFormat.vipsProperties.maxQuality,
        ).toQuality()
    }

    fun normalizeFilter(requested: RequestedTransformation): Filter {
        if ((requested.filter == Filter.GRAYSCALE || requested.filter == Filter.SEPIA) &&
            requested.colorSpace == TransformableColorSpace.GRAYSCALE
        ) {
            // Skip the filter since the color space will make this filter useless
            return Filter.NONE
        }

        return requested.filter
    }

    private fun Transformation.withPadding(
        request: RequestedTransformation,
        source: Attributes,
    ): Transformation {
        val amount = request.pad ?: 0.toPaddingAmount()
        if (!request.hasMinimumPadding && amount.value == 0) return this
        val [contentWidth, contentHeight] = TransformationDimensionNormalizer.contentDimensions(source, this)
        val border = 2L * amount.value
        val minimumWidth = request.padToWidth?.takeIf { it.value > contentWidth + border }
        val minimumHeight = request.padToHeight?.takeIf { it.value > contentHeight + border }
        if (amount.value == 0 && minimumWidth == null && minimumHeight == null) return this

        val color =
            when {
                request.padColor != null -> ColorConverter.toRgba(request.padColor)
                format.vipsProperties.supportsAlpha -> ColorConverter.transparent
                else -> ColorConverter.white
            }
        return copy(padding = PaddingTransformation(amount, color, minimumWidth, minimumHeight))
    }

    private fun normalizeMetadata(requested: RequestedTransformation): MetadataTransformation {
        val parsed =
            requested.stripMetadata
                ?.split(",")
                ?.filter { it.isNotBlank() }
                ?.map { MetadataType.valueOf(it.trim().uppercase()) }
                ?.toSet()
                ?: emptySet()

        return MetadataTransformation(
            strip = parsed,
        )
    }
}
