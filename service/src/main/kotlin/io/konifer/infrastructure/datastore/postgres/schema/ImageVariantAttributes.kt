package io.konifer.infrastructure.datastore.postgres.schema

import io.konifer.common.image.ImageFormat
import io.konifer.common.image.pixel.PixelDataType
import io.konifer.common.image.pixel.PixelLayout
import io.konifer.domain.image.ColorSpace
import io.konifer.domain.transformation.pixel.PixelChannels
import io.konifer.domain.transformation.toDimension
import io.konifer.domain.variant.attribute.Attributes
import io.konifer.domain.variant.attribute.PixelAttributes
import io.konifer.infrastructure.datastore.postgres.ColorSpaceSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer

@Serializable
data class ImageVariantAttributes(
    val width: Int,
    val height: Int,
    val format: ImageFormat,
    val orientation: Int,
    /**
     * Unknown is the default because existing images may not have this persisted
     */
    @Serializable(with = ColorSpaceSerializer::class)
    val colorSpace: ColorSpace = ColorSpace.Unknown,
    val pageCount: Int? = null,
    val loop: Int? = null,
    val pixels: ImageVariantPixelAttributes? = null,
) {
    companion object Factory {
        fun from(attributes: Attributes) =
            ImageVariantAttributes(
                width = attributes.width.value,
                height = attributes.height.value,
                format = attributes.format,
                orientation = attributes.orientation,
                colorSpace = attributes.colorSpace,
                pageCount = attributes.pageCount,
                loop = attributes.loop,
                pixels =
                    attributes.pixels?.let {
                        ImageVariantPixelAttributes(
                            channels = it.channels,
                            layout = it.layout,
                            dataType = it.dataType,
                        )
                    },
            )
    }

    fun toAttributes(): Attributes =
        Attributes(
            width = this.width.toDimension(),
            height = this.height.toDimension(),
            format = this.format,
            orientation = this.orientation,
            pageCount = this.pageCount ?: 1,
            loop = this.loop,
            colorSpace = this.colorSpace,
            pixels = this.pixels?.toPixelAttributes(),
        )
}

/**
 * v0.14.0 and below didn't serialize orientation, so this adds a default that prevents the asset from being
 * read from the data store
 */
object StoredImageVariantAttributesReader :
    JsonTransformingSerializer<ImageVariantAttributes>(ImageVariantAttributes.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement {
        if (element !is JsonObject || "orientation" in element) return element
        return JsonObject(element + ("orientation" to JsonPrimitive(1)))
    }
}

@Serializable
data class ImageVariantPixelAttributes(
    val channels: PixelChannels,
    val layout: PixelLayout,
    val dataType: PixelDataType,
) {
    fun toPixelAttributes(): PixelAttributes =
        PixelAttributes(
            channels = channels,
            layout = layout,
            dataType = dataType,
        )
}
