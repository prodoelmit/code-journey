package me.prodoelmit.codejourney.image

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import me.prodoelmit.codejourney.model.BlockStatus
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class ImageStoreTest : BasePlatformTestCase() {
    private lateinit var directory: Path

    override fun setUp() {
        super.setUp()
        directory = Files.createTempDirectory("journey-images")
    }

    override fun tearDown() {
        try {
            directory.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    @Suppress("UndesirableClassUsage")
    private fun png(name: String, width: Int, height: Int) {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        ImageIO.write(image, "png", directory.resolve(name).toFile())
    }

    private fun load(source: String) = ImageStore.load(source, directory)

    fun testLoadsRelativeAbsoluteAndPercentEncodedPaths() {
        png("a b+c.png", 30, 20)
        for (source in listOf("a b+c.png", "a%20b+c.png", directory.resolve("a b+c.png").toString())) {
            val loaded = load(source)
            assertNull(source, loaded.problem)
            assertEquals(30, loaded.image!!.getWidth(null))
        }
    }

    fun testShrinksHugeImages() {
        png("wide.png", ImageStore.MAX_DIMENSION * 2 + 10, 40)
        assertTrue(load("wide.png").image!!.getWidth(null) <= ImageStore.MAX_DIMENSION)
    }

    fun testLoadsSvg() {
        directory.resolve("a.svg")
            .writeText("""<svg xmlns="http://www.w3.org/2000/svg" width="12" height="8"><rect width="12" height="8"/></svg>""")
        val loaded = load("a.svg")
        assertNull(loaded.problem?.message, loaded.problem)
        assertEquals(12, loaded.image!!.getWidth(null))
    }

    fun testReportsWhatCannotBeShown() {
        directory.resolve("text.png").writeText("not an image")
        directory.resolve("broken.svg").writeText("<svg")
        directory.resolve("big.png").writeBytes(ByteArray(ImageStore.MAX_BYTES.toInt() + 1))
        val expected = mapOf(
            "missing.png" to BlockStatus.FILE_NOT_FOUND,
            "." to BlockStatus.FILE_NOT_FOUND,
            "text.png" to BlockStatus.UNSUPPORTED,
            "broken.svg" to BlockStatus.UNSUPPORTED,
            "big.png" to BlockStatus.TOO_BIG,
            "https://example.com/a.png" to BlockStatus.REMOTE,
            "HTTP://example.com/a.png" to BlockStatus.REMOTE,
            "//example.com/a.png" to BlockStatus.FORBIDDEN_SCHEME,
            "data:image/png;base64,AAAA" to BlockStatus.FORBIDDEN_SCHEME,
            "file:///etc/hosts" to BlockStatus.FORBIDDEN_SCHEME,
        )
        for ((source, status) in expected) {
            val loaded = load(source)
            assertEquals(source, status, loaded.problem?.status)
            assertNull(source, loaded.image)
        }
    }
}
