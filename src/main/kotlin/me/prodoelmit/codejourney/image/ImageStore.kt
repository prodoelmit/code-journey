package me.prodoelmit.codejourney.image

import com.intellij.util.SVGLoader
import me.prodoelmit.codejourney.model.BlockStatus
import me.prodoelmit.codejourney.model.Problem
import java.awt.Image
import java.awt.image.BufferedImage
import java.io.IOException
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.fileSize
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile

/** Loads the local images a journey shows. Blocks; not for the EDT. */
object ImageStore {
    const val MAX_BYTES = 10L * 1024 * 1024
    const val MAX_DIMENSION = 4000

    /**
     * @param image null if the image cannot be shown, and then [problem] says why
     * @param file the local file, if there is one to open
     */
    class Loaded(val image: Image?, val file: Path?, val problem: Problem?)

    /** Two letters at least, so that a Windows drive is not taken for a scheme. */
    private val SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]+):")

    /**
     * @param source the image path as the markdown has it, possibly percent-encoded
     * @param base directory relative paths start from
     */
    fun load(source: String, base: Path?): Loaded {
        val scheme = SCHEME.find(source)?.groupValues?.get(1)?.lowercase()
        if (scheme == "http" || scheme == "https") {
            return failed(BlockStatus.REMOTE, "Remote images are not loaded; shown as a link")
        }
        if (scheme != null || source.startsWith("//")) {
            return failed(BlockStatus.FORBIDDEN_SCHEME, "Only local image files are shown")
        }
        val file = find(source, base) ?: return failed(BlockStatus.FILE_NOT_FOUND, "No such image file")
        return try {
            if (file.fileSize() > MAX_BYTES) return failed(BlockStatus.TOO_BIG, "Image is larger than 10 MB", file)
            val image = if (file.fileName.toString().endsWith(".svg", ignoreCase = true)) svg(file) else raster(file)
            if (image == null) failed(BlockStatus.UNSUPPORTED, "Not an image format the IDE can decode", file)
            else Loaded(image, file, null)
        } catch (e: Exception) {
            failed(BlockStatus.UNSUPPORTED, "Cannot decode the image: ${e.message}", file)
        } catch (e: LinkageError) {
            failed(BlockStatus.UNSUPPORTED, "Cannot decode the image: ${e.javaClass.simpleName}", file)
        }
    }

    private fun failed(status: BlockStatus, message: String, file: Path? = null) =
        Loaded(null, file, Problem(status, message))

    /** The path as written wins over its percent-decoded reading. */
    private fun find(source: String, base: Path?): Path? {
        val decoded = try {
            // A plus stands for itself in a path.
            URLDecoder.decode(source.replace("+", "%2B"), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            null
        }
        return listOfNotNull(source, decoded).firstNotNullOfOrNull { candidate ->
            try {
                val path = Path.of(candidate)
                val absolute = if (path.isAbsolute) path else base?.resolve(path)
                absolute?.normalize()?.takeIf { it.isAbsolute && it.isRegularFile() && Files.isReadable(it) }
            } catch (_: InvalidPathException) {
                null
            }
        }
    }

    private fun svg(file: Path): Image? = file.inputStream().use { shrink(SVGLoader.load(it, 1f)) }

    /** Subsamples while reading, so that a huge picture is never held in memory whole. */
    private fun raster(file: Path): Image? {
        val input = ImageIO.createImageInputStream(file.toFile()) ?: throw IOException("Cannot read the file")
        input.use {
            val reader = ImageIO.getImageReaders(it).asSequence().firstOrNull() ?: return null
            try {
                reader.input = it
                val largest = maxOf(reader.getWidth(0), reader.getHeight(0))
                val parameters = reader.defaultReadParam
                val step = (largest + MAX_DIMENSION - 1) / MAX_DIMENSION
                if (step > 1) parameters.setSourceSubsampling(step, step, 0, 0)
                return reader.read(0, parameters)
            } finally {
                reader.dispose()
            }
        }
    }

    private fun shrink(image: Image): Image {
        val width = image.getWidth(null)
        val height = image.getHeight(null)
        val largest = maxOf(width, height)
        if (largest <= MAX_DIMENSION) return image
        val scale = MAX_DIMENSION.toDouble() / largest
        val w = (width * scale).toInt().coerceAtLeast(1)
        val h = (height * scale).toInt().coerceAtLeast(1)
        @Suppress("UndesirableClassUsage") // Pixel sizes are meant here, not scaled UI units.
        val result = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val graphics = result.createGraphics()
        try {
            graphics.drawImage(image.getScaledInstance(w, h, Image.SCALE_SMOOTH), 0, 0, null)
        } finally {
            graphics.dispose()
        }
        return result
    }
}
