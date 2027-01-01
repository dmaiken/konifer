package io.konifer.domain.transformation

import io.konifer.common.image.Filter
import io.konifer.common.image.Fit
import io.konifer.common.image.Flip
import io.konifer.common.image.Gravity
import io.konifer.common.image.ImageFormat
import io.konifer.common.image.ManipulationParameters
import io.konifer.common.image.MetadataType
import io.konifer.common.image.Rotate
import io.konifer.common.image.TransformableColorSpace
import io.konifer.common.image.pixel.PixelLayout
import io.konifer.domain.transformation.pixel.PixelChannels
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
data class RequestedTransformation(
    @SerialName(ManipulationParameters.WIDTH)
    val width: Dimension? = null,
    @SerialName(ManipulationParameters.HEIGHT)
    val height: Dimension? = null,
    @SerialName(ManipulationParameters.FORMAT)
    val format: ImageFormat? = null,
    @SerialName(ManipulationParameters.FIT)
    val fit: Fit = Fit.default,
    @SerialName(ManipulationParameters.GRAVITY)
    val gravity: Gravity = Gravity.default,
    @SerialName(ManipulationParameters.ROTATE)
    val rotate: Rotate = Rotate.default,
    @SerialName(ManipulationParameters.FLIP)
    val flip: Flip = Flip.default,
    @Transient
    val canUpscale: Boolean = true,
    @SerialName(ManipulationParameters.FILTER)
    val filter: Filter = Filter.default,
    @SerialName(ManipulationParameters.BLUR)
    val blur: Blur? = null,
    @SerialName(ManipulationParameters.QUALITY)
    val quality: Quality? = null,
    @SerialName(ManipulationParameters.PAD)
    val pad: PaddingAmount? = null,
    @SerialName(ManipulationParameters.PAD_COLOR)
    val padColor: String? = null,
    @SerialName(ManipulationParameters.STRIP)
    val stripMetadata: String? = null,
    @SerialName(ManipulationParameters.COLOR_SPACE)
    val colorSpace: TransformableColorSpace = TransformableColorSpace.default,
    @SerialName(ManipulationParameters.PIXEL_CHANNELS)
    val pixelChannels: PixelChannels? = null,
    @SerialName(ManipulationParameters.PIXEL_LAYOUT)
    val pixelLayout: PixelLayout? = null,
    @SerialName(ManipulationParameters.PAD_TO_WIDTH)
    val padToWidth: Dimension? = null,
    @SerialName(ManipulationParameters.PAD_TO_HEIGHT)
    val padToHeight: Dimension? = null,
) {
    val hasMinimumPadding: Boolean get() = padToWidth != null || padToHeight != null

    init {
        validate()
    }

    /** Validates relationships and structured values that are not owned by the numeric value classes. */
    private fun validate() {
        if (fit != Fit.FIT && (height == null || width == null)) {
            throw InvalidTransformationException("Height or width must be supplied for fit: $fit")
        }
        if (padColor != null && (!padColor.startsWith('#') || padColor.drop(1).toLongOrNull(16) == null)) {
            throw InvalidTransformationException("Pad color must be a hex value starting with '#'")
        }
        if (stripMetadata != null) {
            val validMetadata = MetadataType.entries.map { it.name }
            stripMetadata
                .split(",")
                .filter { it.isNotBlank() }
                .forEach { value ->
                    if (value.trim().uppercase() !in validMetadata) {
                        throw InvalidTransformationException(
                            "Invalid metadata type: $value. Valid types are: ${validMetadata.joinToString(", ")}",
                        )
                    }
                }
        }
    }
}
