package io.konifer.infrastructure.rules.inference

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Siglip2ModelFilesTest {
    @Test
    fun `only a complete pack of regular files is available`(
        @TempDir directory: Path,
    ) {
        val pack = directory.resolve("pack")
        Siglip2ModelFiles.isAvailable(pack) shouldBe false
        Files.createDirectory(pack)
        val files = listOf("vision_model.onnx", "text_model.onnx", "tokenizer.json").map(pack::resolve)
        files.forEach { Files.createFile(it) }
        Siglip2ModelFiles.isAvailable(pack) shouldBe true

        files.forEach { file ->
            Files.delete(file)
            Siglip2ModelFiles.isAvailable(pack) shouldBe false
            Files.createDirectory(file)
            Siglip2ModelFiles.isAvailable(pack) shouldBe false
            Files.delete(file)
            Files.createFile(file)
        }
    }
}
