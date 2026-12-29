package io.konifer.infrastructure.variant

import io.konifer.common.image.ImageFormat
import io.konifer.domain.transformation.Transformation

data class ModelTransformation(
    val transformation: Transformation,
    val modelFormat: ModelFormat,
)

sealed interface ModelFormat {
    data class Encoded(
        val format: ImageFormat,
    ) : ModelFormat

    data class Tensor(
        val layout: LongArray,
    ) : ModelFormat
}
