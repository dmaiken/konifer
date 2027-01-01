package io.konifer.asset.variant

import io.konifer.BaseFunctionalTest
import io.konifer.ImageFactory.testImage
import io.konifer.common.http.AssetContentHeaders
import io.konifer.common.image.ImageFormat
import io.konifer.infrastructure.http.APP_CACHE_STATUS
import io.konifer.matchers.shouldBeSuccessful
import io.konifer.testInMemory
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.Test

class MinimumPaddingTest : BaseFunctionalTest() {
    @Test
    fun `redundant padding reuses the original and pixel variants use the effective canvas`() =
        testInMemory(
            """
            variant-profiles {
                square {
                    width = 64
                    height = 64
                    pad-to-width = 64
                    pad-to-height = 80
                    pad-color = "#123456"
                }
            }
            """.trimIndent(),
        ) {
            val image = testImage(format = ImageFormat.PNG)
            val assets = konifer().assets("canvas")
            assets
                .newAsset()
                .fromBytes(image.bytes, ImageFormat.PNG)
                .store()
                .shouldBeSuccessful()
            val path = "/assets/canvas/-/content"
            val original = client.get("$path?pad-to-height=200&pad-color=%23FFFFFF")
            original.headers[APP_CACHE_STATUS] shouldBe "hit"
            original.bodyAsBytes().contentEquals(image.bytes) shouldBe true
            val pixels = "format=pixels&pixel-layout=planar&pixel-channels=RGB"
            val generated = client.get("$path?profile=square&pad-to-height=64&$pixels")
            generated.status shouldBe HttpStatusCode.OK
            generated.headers[APP_CACHE_STATUS] shouldBe "miss"
            generated.headers[AssetContentHeaders.WIDTH] shouldBe "64"
            generated.headers[AssetContentHeaders.HEIGHT] shouldBe "64"
            val bytes = generated.bodyAsBytes()
            val plane = 64 * 64
            bytes.size shouldBe plane * 3
            listOf(bytes[0], bytes[plane], bytes[plane * 2]) shouldBe listOf<Byte>(0x12, 0x34, 0x56)

            val cached = client.get("$path?width=64&height=64&pad-to-height=64&pad-color=%23123456&$pixels")
            cached.headers[APP_CACHE_STATUS] shouldBe "hit"
            cached.bodyAsBytes().contentEquals(bytes) shouldBe true
            assets
                .fetchInfo()
                .shouldBeSuccessful()
                .body.variants.size shouldBe 2
        }

    @Test
    fun `a fitted thumbnail rounded down by libvips still reaches both minimum dimensions`() =
        testInMemory {
            val image = testImage(format = ImageFormat.PNG)
            konifer()
                .assets("rounded")
                .newAsset()
                .fromBytes(image.bytes, ImageFormat.PNG)
                .store()
                .shouldBeSuccessful()
            val path = "/assets/rounded/-/content?width=75&height=75&format=pixels&pixel-channels=RGB"
            val resized = client.get(path)
            resized.headers[AssetContentHeaders.WIDTH] shouldBe "74"
            resized.headers[AssetContentHeaders.HEIGHT] shouldBe "56"
            val padded = client.get("$path&pad-to-width=75&pad-to-height=75")
            padded.headers[AssetContentHeaders.WIDTH] shouldBe "75"
            padded.headers[AssetContentHeaders.HEIGHT] shouldBe "75"
            padded.bodyAsBytes().size shouldBe 75 * 75 * 3
        }

    @Test
    fun `invalid and oversized canvases are rejected before generation`() =
        testInMemory {
            (val bytes, val attributes) = testImage()
            val assets = konifer().assets("limits")
            assets
                .newAsset()
                .fromBytes(bytes, attributes.format)
                .store()
                .shouldBeSuccessful()
            for (query in listOf(
                "pad-to-width=0",
                "pad-to-height=-1",
                "pad-to-height=x",
                "pad-to-width=2147483648",
                "pad-to-width=2147483647",
            )) {
                client.get("/assets/limits/-/content?$query").status shouldBe HttpStatusCode.BadRequest
            }
            assets
                .fetchInfo()
                .shouldBeSuccessful()
                .body.variants.size shouldBe 1
        }
}
