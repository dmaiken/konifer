package io.konifer.infrastructure.vips.processor

import app.photofox.vipsffm.VImage
import app.photofox.vipsffm.Vips
import io.konifer.common.image.Fit
import io.konifer.common.image.Gravity
import io.konifer.common.image.ImageFormat
import io.konifer.domain.image.ColorSpace
import io.konifer.domain.image.LQIPImplementation
import io.konifer.domain.ports.TransformationDataContainer
import io.konifer.domain.transformation.Transformation
import io.konifer.domain.transformation.toDimension
import io.konifer.domain.variant.LQIPs
import io.konifer.domain.variant.attribute.Attributes
import io.konifer.infrastructure.vips.ImagePreviewGenerator
import io.konifer.infrastructure.vips.decode.DecodedVipsImage
import io.konifer.infrastructure.vips.decode.VipsThumbnailDecoder
import io.konifer.infrastructure.vips.encode.VipsEncoderSelector
import io.konifer.infrastructure.vips.pipeline.VipsPipelines.lqipVariantPipeline
import io.konifer.infrastructure.vips.pipeline.VipsPipelines.preProcessingPipeline
import io.konifer.infrastructure.vips.pipeline.VipsPipelines.variantGenerationPipeline
import io.konifer.infrastructure.vips.transformer.PixelAccess
import io.ktor.util.logging.KtorSimpleLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.lang.foreign.Arena
import java.nio.file.Path

class VipsImageProcessor {
    private val logger = KtorSimpleLogger(this::class.qualifiedName!!)

    init {
        // Not necessary since this will be a long-running service
        Vips.disableOperationCache()
    }

    companion object {
        val lqipTransformation =
            Transformation(
                width = 32.toDimension(),
                height = 32.toDimension(),
                format = ImageFormat.PNG,
                fit = Fit.FIT,
                gravity = Gravity.CENTER,
                colorSpace = ColorSpace.SRGB,
            )
    }

    /**
     * Preprocesses the image based on application configuration. Make sure to use the returned properties
     * since they reflect any changes performed on the image.
     */
    fun preprocess(
        arena: Arena,
        source: DecodedVipsImage,
        sourceFormat: ImageFormat,
        transformationDataContainer: TransformationDataContainer,
        lqipImplementations: Set<LQIPImplementation>,
    ): PreprocessOutput {
        // Note: You cannot use coroutines in here unless we change up the way the arena is defined
        // FFM requires that only one thread access the native memory arena
        val transformation = transformationDataContainer.transformation
        (val successful, val processed, val appliedTransformations, val processedPixelAccess) =
            preProcessingPipeline.run(
                arena = arena,
                source = source,
                transformation = transformation,
            )
        check(successful || !transformation.padding.hasMinimumSize) { "Image preprocessing failed" }
        val shouldEncode = appliedTransformations.isNotEmpty() || sourceFormat != transformation.format
        val shouldGeneratePreview = lqipImplementations.isNotEmpty()
        val outputSource =
            if (shouldEncode && shouldGeneratePreview) {
                when (processedPixelAccess) {
                    PixelAccess.RANDOM -> processed.copy()
                    PixelAccess.SEQUENTIAL -> processed.copyMemory()
                }
            } else {
                processed
            }

        transformationDataContainer.attributes.complete(
            Attributes.createAttributes(
                image = outputSource,
                sourceFormat = sourceFormat,
                destinationFormat = transformation.format,
                pixelTransformation = transformation.pixels,
            ),
        )
        // we always want to generate lqips if configured when preprocessing even if the pipeline
        // says we don't need to
        if (shouldGeneratePreview) {
            generatePreviewVariant(
                arena = arena,
                sourceImage = outputSource,
                lqipImplementations = lqipImplementations,
                deferred = transformationDataContainer.lqips,
            )
        } else {
            transformationDataContainer.lqips.complete(null)
        }
        return if (shouldEncode) {
            VipsEncoderSelector
                .getEncoder(transformation.format)
                .writeToStream(
                    arena = arena,
                    source = outputSource,
                    transformation = transformation,
                    outputChannel = transformationDataContainer.output,
                )
            PreprocessOutput.SourceTransformed
        } else {
            // Encoding is where all the work is done - don't bother if the image was not transformed
            logger.info("No applied transformations for image, bypassing libvips encoding")
            PreprocessOutput.SourceNotTransformed
        }
    }

    suspend fun generateVariants(
        sourceFile: Path,
        sourceAttributes: Attributes,
        transformationDataContainers: List<TransformationDataContainer>,
        lqipImplementations: Set<LQIPImplementation>,
    ) = withContext(Dispatchers.IO) {
        Vips.run { arena ->
            val sourceFormat = sourceAttributes.format
            for ((transformation, output, lqips, attributes) in transformationDataContainers) {
                runCatching {
                    val source =
                        VipsThumbnailDecoder.decode(
                            arena = arena,
                            transformation = transformation,
                            sourceFormat = sourceFormat,
                            sourceFile = sourceFile,
                            sourceAttributes = sourceAttributes,
                        )

                    (val successful, val processed, val requiresLqipRegeneration, val processedPixelAccess) =
                        variantGenerationPipeline.run(arena, source, transformation)
                    check(successful || !transformation.padding.hasMinimumSize) { "Variant transformation failed" }
                    val shouldGeneratePreview =
                        requiresLqipRegeneration && lqipImplementations.isNotEmpty()
                    val outputSource =
                        if (shouldGeneratePreview) {
                            when (processedPixelAccess) {
                                PixelAccess.RANDOM -> processed.copy()
                                PixelAccess.SEQUENTIAL -> processed.copyMemory()
                            }
                        } else {
                            processed
                        }

                    if (shouldGeneratePreview) {
                        generatePreviewVariant(
                            arena = arena,
                            sourceImage = outputSource,
                            lqipImplementations = lqipImplementations,
                            deferred = lqips,
                        )
                    } else {
                        lqips.complete(null)
                    }
                    attributes.complete(
                        Attributes.createAttributes(
                            image = outputSource,
                            sourceFormat = sourceFormat,
                            destinationFormat = transformation.format,
                            pixelTransformation = transformation.pixels,
                        ),
                    )

                    VipsEncoderSelector
                        .getEncoder(transformation.format)
                        .writeToStream(
                            arena = arena,
                            source = outputSource,
                            transformation = transformation,
                            outputChannel = output,
                        )
                }.onFailure {
                    output.cancel(it)
                }.getOrThrow()
            }
        }
    }

    private fun generatePreviewVariant(
        arena: Arena,
        sourceImage: VImage,
        lqipImplementations: Set<LQIPImplementation>,
        deferred: CompletableDeferred<LQIPs?>,
    ) {
        val previewVariantStream = ByteArrayOutputStream()
        val source =
            DecodedVipsImage(
                image = sourceImage,
            )
        val previewResult = lqipVariantPipeline.run(arena, source.copy(), lqipTransformation)
        previewResult.processed.writeToStream(previewVariantStream, ImageFormat.PNG.extension)

        deferred.complete(
            ImagePreviewGenerator.generatePreviews(
                source = previewVariantStream.toByteArray(),
                lqipImplementations = lqipImplementations,
            ),
        )
    }
}
