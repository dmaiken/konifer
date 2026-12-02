package io.konifer.infrastructure.datastore

import com.github.f4b6a3.uuid.UuidCreator
import io.konifer.common.http.AssetSourceRequest
import io.konifer.common.http.HttpSource
import io.konifer.common.http.StoreAssetRequest
import io.konifer.common.image.ImageFormat
import io.konifer.domain.asset.Asset
import io.konifer.domain.asset.AssetId
import io.konifer.domain.asset.AssetLabels
import io.konifer.domain.asset.AssetPath
import io.konifer.domain.asset.projection.AssetData
import io.konifer.domain.image.ColorSpace
import io.konifer.domain.transformation.Transformation
import io.konifer.domain.transformation.toDimension
import io.konifer.domain.variant.LQIPs
import io.konifer.domain.variant.Variant
import io.konifer.domain.variant.VariantData
import io.konifer.domain.variant.attribute.Attributes
import io.konifer.domain.variant.projection.VariantDeliveryProjection
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.time.Instant
import java.time.temporal.ChronoUnit

fun createPendingAsset(
    path: String = "/users/123",
    alt: String = "an image",
    labels: Map<String, String> =
        mapOf(
            "phone" to "iphone",
            "customer" to "vip",
        ),
    tags: Set<String> =
        setOf(
            "scary",
            "spooky",
        ),
    url: String? = null,
    attributes: Attributes =
        Attributes(
            width = 100.toDimension(),
            height = 100.toDimension(),
            format = ImageFormat.PNG,
            colorSpace = ColorSpace.SRGB,
        ),
    objectStoreBucket: String = "bucket",
    objectStoreKey: String = "${UuidCreator.getRandomBasedFast()}${attributes.format.extension}",
    lqips: LQIPs = LQIPs.NONE,
): Asset.Pending {
    val source =
        url?.let {
            AssetSourceRequest(
                http = HttpSource(url),
            )
        } ?: AssetSourceRequest()

    return Asset.New
        .fromHttpRequest(
            path = AssetPath(path),
            request =
                StoreAssetRequest(
                    alt = alt,
                    labels = labels,
                    tags = tags,
                    source = source,
                ),
        ).let {
            it.markPending(
                originalVariant =
                    Variant.Pending.originalVariant(
                        attributes = attributes,
                        objectStoreBucket = objectStoreBucket,
                        objectStoreKey = objectStoreKey,
                        lqip = lqips,
                        assetId = it.id,
                    ),
                additionalLabels = AssetLabels.empty,
            )
        }
}

fun createPendingVariant(
    assetId: AssetId,
    attributes: Attributes =
        Attributes(
            width = 150.toDimension(),
            height = 100.toDimension(),
            format = ImageFormat.PNG,
            colorSpace = ColorSpace.SRGB,
        ),
    objectStoreBucket: String = "bucket",
    transformation: Transformation,
    objectStoreKey: String = "${UuidCreator.getRandomBasedFast()}${attributes.format.extension}",
    lqip: LQIPs = LQIPs.NONE,
    expiresAt: Instant? = null,
): Variant.Pending =
    Variant.Pending.newVariant(
        assetId = assetId,
        attributes = attributes,
        objectStoreBucket = objectStoreBucket,
        objectStoreKey = objectStoreKey,
        lqip = lqip,
        transformation = transformation,
        expiresAt = expiresAt,
    )

fun assertFetchedAgainstAggregate(
    fetched: AssetData?,
    asset: Asset,
    validateTransformations: Boolean,
) {
    fetched shouldNotBe null
    fetched!!.id shouldBe asset.id
    fetched.tags shouldBe asset.tags.asSet()
    fetched.labels shouldBe asset.labels.asMap()
    fetched.alt shouldBe asset.alt?.value
    fetched.path shouldBe asset.path
    fetched.entryId shouldBe asset.entryId
    fetched.source shouldBe asset.source
    fetched.externalSourceAddress shouldBe asset.externalSourceAddress
    fetched.createdAt shouldBe asset.createdAt
    fetched.modifiedAt.truncatedTo(ChronoUnit.MILLIS) shouldBe asset.modifiedAt.truncatedTo(ChronoUnit.MILLIS)

    if (validateTransformations) {
        fetched.variants shouldHaveSize asset.variants.size
        fetched.variants.forEachIndexed { index, variant ->
            asset.variants[index].also {
                assertFetchedVariantAgainstAggregate(variant, it)
            }
        }
    }
}

fun assertFetchedVariantAgainstAggregate(
    fetched: VariantData?,
    variant: Variant,
) {
    fetched shouldNotBe null
    fetched!!.id shouldBe variant.id
    fetched.createdAt shouldBe variant.createdAt
    fetched.attributes shouldBe variant.attributes
    fetched.specification shouldBe variant.specification
    fetched.isOriginalVariant shouldBe variant.isOriginalVariant
    fetched.uploadedAt?.truncatedTo(ChronoUnit.MILLIS) shouldBe variant.uploadedAt?.truncatedTo(ChronoUnit.MILLIS)
    fetched.objectStoreKey shouldBe variant.objectStoreKey
    fetched.objectStoreBucket shouldBe variant.objectStoreBucket
    fetched.lqips shouldBe variant.lqips
    fetched.expiresAt shouldBe variant.expiresAt
}

fun assertFetchedVariantAgainstAggregate(
    fetched: VariantDeliveryProjection?,
    variant: Variant,
) {
    fetched shouldNotBe null
    fetched!!.id shouldBe variant.id
    fetched.attributes shouldBe variant.attributes
    fetched.specification shouldBe variant.specification
    fetched.isOriginalVariant shouldBe variant.isOriginalVariant
    fetched.objectStoreKey shouldBe variant.objectStoreKey
    fetched.objectStoreBucket shouldBe variant.objectStoreBucket
    fetched.lqips shouldBe variant.lqips
}
