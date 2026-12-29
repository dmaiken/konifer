package io.konifer.infrastructure.rules.evaluate

import io.konifer.common.image.Fit
import io.konifer.common.image.Gravity
import io.konifer.common.image.ImageFormat
import io.konifer.common.image.MetadataType
import io.konifer.domain.image.ColorSpace
import io.konifer.domain.rules.RuleModel
import io.konifer.domain.transformation.MetadataTransformation
import io.konifer.domain.transformation.Transformation
import io.konifer.domain.transformation.toDimension
import io.konifer.infrastructure.variant.ModelFormat
import io.konifer.infrastructure.variant.ModelTransformation

object ModelTransformationFactory {
    private val MAX_OPENAI_EDGE = 1536.toDimension()
    private val STRIP_ALL_NON_ICCS_METADATA = MetadataTransformation(strip = setOf(MetadataType.EXIF, MetadataType.XMP, MetadataType.IPTC))

    private val siglip2ModelTransformation =
        ModelTransformation(
            transformation =
                Transformation(
                    height = 224.toDimension(),
                    width = 224.toDimension(),
                    fit = Fit.FILL,
                    gravity = Gravity.CENTER,
                    colorSpace = ColorSpace.SRGB,
                    format = ImageFormat.PIXELS,
                ),
            modelFormat = ModelFormat.Tensor(layout = longArrayOf(1, 3, 224, 224)),
        )

    fun create(
        model: RuleModel,
        sourceFormat: ImageFormat,
    ): ModelTransformation =
        when (model) {
            is RuleModel.Local -> siglip2ModelTransformation
            is RuleModel.OpenAi -> createOpenAiTransformation(sourceFormat)
            RuleModel.Unspecified -> throw IllegalArgumentException("Rule model must be specified")
        }

    private fun createOpenAiTransformation(sourceFormat: ImageFormat): ModelTransformation {
        val destinationFormat =
            when (sourceFormat) {
                ImageFormat.JPEG -> ImageFormat.JPEG
                ImageFormat.WEBP -> ImageFormat.WEBP
                else -> ImageFormat.PNG
            }
        val transformation =
            Transformation(
                width = MAX_OPENAI_EDGE,
                height = MAX_OPENAI_EDGE,
                fit = Fit.FIT,
                canUpscale = false,
                format = destinationFormat,
                colorSpace = ColorSpace.SRGB,
                isAutoRotate = true,
                metadata = STRIP_ALL_NON_ICCS_METADATA,
            )

        return ModelTransformation(
            transformation = transformation,
            modelFormat = ModelFormat.Encoded(destinationFormat),
        )
    }
}
