package io.konifer.infrastructure.vips.processor

import io.konifer.common.image.ImageFormat

sealed interface ModelTransformedInput {
    data class Encoded(
        val bytes: ByteArray,
        val format: ImageFormat,
    ) : ModelTransformedInput

    @JvmInline
    value class Tensor(
        val tensor: ImageTensor,
    ) : ModelTransformedInput
}
