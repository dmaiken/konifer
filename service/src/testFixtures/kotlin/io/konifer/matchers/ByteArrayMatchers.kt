package io.konifer.matchers

import app.photofox.vipsffm.VImage
import app.photofox.vipsffm.Vips
import io.konifer.common.image.ImageFormat
import io.konifer.infrastructure.tika.TikaMimeTypeDetector
import io.kotest.matchers.Matcher
import io.kotest.matchers.MatcherResult
import io.kotest.matchers.should

infix fun ByteArray.shouldBeFormat(format: ImageFormat) = this should beFormat(format)

fun ByteArray.shouldHaveNoEmbeddedMetadata() = this should haveNoEmbeddedMetadata()

fun haveNoEmbeddedMetadata(): Matcher<ByteArray> =
    object : Matcher<ByteArray> {
        override fun test(value: ByteArray): MatcherResult {
            val metadataFields = mutableListOf<String>()
            Vips.run { arena ->
                VImage.newFromBytes(arena, value).fields.filterTo(metadataFields) { field ->
                    field.startsWith("exif-") ||
                        field == "jpeg-thumbnail-data" ||
                        field == "xmp-data" ||
                        field == "iptc-data" ||
                        field == "icc-profile-data"
                }
            }
            return MatcherResult(
                metadataFields.isEmpty(),
                { "Expected no embedded metadata but found ${metadataFields.joinToString()}" },
                { "Expected embedded metadata but found none" },
            )
        }
    }

fun beFormat(expected: ImageFormat): Matcher<ByteArray> =
    object : Matcher<ByteArray> {
        override fun test(value: ByteArray): MatcherResult {
            val mimeType = TikaMimeTypeDetector().detect(value)
            return MatcherResult(
                mimeType == expected.mimeType,
                { "Expected ${value.contentHashCode()} to be ${expected.mimeType} but was $mimeType" },
                { "Expected ${value.contentHashCode()} not to be ${expected.mimeType} but was $mimeType" },
            )
        }
    }
