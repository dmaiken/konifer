package io.konifer.infrastructure.vips.processor

import app.photofox.vipsffm.VImage
import app.photofox.vipsffm.Vips
import app.photofox.vipsffm.enums.VipsBandFormat
import io.konifer.common.image.ImageFormat
import io.konifer.domain.transformation.Transformation
import io.konifer.infrastructure.variant.ModelFormat
import io.konifer.infrastructure.variant.ModelTransformation
import io.konifer.infrastructure.variant.TensorTransformation
import io.konifer.infrastructure.vips.VipsOptionNames.OPTION_BANDS
import io.konifer.infrastructure.vips.decode.VipsThumbnailDecoder
import io.konifer.infrastructure.vips.encode.StandardVipsEncoder
import io.konifer.infrastructure.vips.format
import io.konifer.infrastructure.vips.pipeline.VipsPipelines.tensorProcessingPipeline
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.toByteArray
import kotlinx.coroutines.runBlocking
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.file.Path

class VipsModelProcessor {
    init {
        // Not necessary since this will be a long-running service
        Vips.disableOperationCache()
    }

    private companion object {
        const val RGB_BANDS = 3
        const val BYTE_MASK = 0xff
        const val SIGLIP2_SCALE = 127.5f
    }

    fun process(
        arena: Arena,
        sourceFile: Path,
        sourceFormat: ImageFormat,
        modelTransformation: ModelTransformation,
    ): ModelTransformedInput {
        // Note: You cannot use coroutines in here unless we change up the way the arena is defined
        // FFM requires that only one thread access the native memory arena
        val transformation = modelTransformation.transformation
        val source =
            VipsThumbnailDecoder.decode(
                arena = arena,
                transformation = transformation,
                sourceFormat = sourceFormat,
                sourceFile = sourceFile,
            )
        val result = tensorProcessingPipeline.run(arena, source, transformation)

        return when (modelTransformation.modelFormat) {
            is ModelFormat.Encoded -> {
                val outputChannel = ByteChannel()
                StandardVipsEncoder.writeToStream(
                    arena = arena,
                    source = result.processed,
                    transformation = transformation,
                    outputChannel = outputChannel,
                )
                ModelTransformedInput.Encoded(
                    runBlocking { outputChannel.toByteArray() },
                )
            }

            is ModelFormat.Tensor -> {
                ModelTransformedInput.Tensor(
                    ImageTensor(
                        values = normalizePixels(result.processed),
                        shape = modelTransformation.modelFormat.layout,
                    ),
                )
            }
        }
    }

    private fun normalizePixels(output: VImage): FloatBuffer {
        val width = output.width
        val height = output.height
        val bands =
            output.getInt(OPTION_BANDS)
                ?: throw IllegalStateException("Unable to determine image band count")

        require(bands == RGB_BANDS) {
            "Expected $RGB_BANDS RGB bands when normalizing image tensor but found $bands"
        }

        val image =
            if (output.format() == VipsBandFormat.FORMAT_UCHAR) {
                output
            } else {
                output.cast(VipsBandFormat.FORMAT_UCHAR)
            }

        val pixels = image.writeToMemory().asByteBuffer()
        val planeSize = width * height
        val tensorBuffer =
            ByteBuffer
                .allocateDirect(RGB_BANDS * planeSize * Float.SIZE_BYTES)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()

        for (y in 0 until height) {
            for (x in 0 until width) {
                val pixelOffset = y * width + x
                val memoryOffset = pixelOffset * RGB_BANDS

                val red = pixels.get(memoryOffset).toInt() and BYTE_MASK
                val green = pixels.get(memoryOffset + 1).toInt() and BYTE_MASK
                val blue = pixels.get(memoryOffset + 2).toInt() and BYTE_MASK

                tensorBuffer.put(pixelOffset, normalizeChannel(red))
                tensorBuffer.put(planeSize + pixelOffset, normalizeChannel(green))
                tensorBuffer.put((2 * planeSize) + pixelOffset, normalizeChannel(blue))
            }
        }

        return tensorBuffer
    }

    private fun normalizeChannel(value: Int): Float = (value / SIGLIP2_SCALE) - 1.0f

    private fun TensorTransformation.toTransformation(): Transformation =
        Transformation(
            height = height,
            width = width,
            fit = fit,
            gravity = gravity,
            colorSpace = colorSpace,
            format = ImageFormat.PNG, // Ignored for tensor processing
        )
}
