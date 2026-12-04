package com.kauth.infrastructure

import com.kauth.domain.model.AssetFormat
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.port.ImageProcessResult
import com.kauth.domain.port.ImageProcessor
import com.kauth.domain.port.ImageRefusal
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Decodes PNG/JPEG/WebP uploads and re-encodes them at slot sizes; the re-encode drops all metadata. */
class ImageIoImageProcessor : ImageProcessor {
    private enum class Kind(
        val readerFormat: String,
    ) {
        PNG("png"),
        JPEG("jpeg"),
        WEBP("webp"),
    }

    override fun process(
        bytes: ByteArray,
        slot: AssetSlot,
    ): ImageProcessResult {
        val kind = sniff(bytes) ?: return refused(ImageRefusal.UNSUPPORTED_TYPE)
        return try {
            decodeAndEncode(bytes, kind, slot)
        } catch (_: Exception) {
            refused(ImageRefusal.UNREADABLE)
        } catch (_: OutOfMemoryError) {
            refused(ImageRefusal.UNREADABLE)
        }
    }

    private fun decodeAndEncode(
        bytes: ByteArray,
        kind: Kind,
        slot: AssetSlot,
    ): ImageProcessResult {
        val source =
            when (val read = readImage(bytes, kind)) {
                is ReadOutcome.Refusal -> return refused(read.reason)
                is ReadOutcome.Image -> read.image
            }
        val orientation = if (kind == Kind.JPEG) jpegOrientation(bytes) else 1
        // Only a slot that may become JPEG needs the full-image scan.
        val jpeg = slot.opaqueAsJpeg && !hasTransparency(source)
        // Scale before orienting so the rotation only touches the small result.
        val swap = orientation >= 5
        val fitted =
            scaleDown(source, if (swap) slot.maxHeight else slot.maxWidth, if (swap) slot.maxWidth else slot.maxHeight)
        val oriented = applyOrientation(fitted, orientation)
        val canvas = if (slot.squareCanvas) onSquareCanvas(oriented) else oriented
        val out = if (jpeg) encodeJpeg(canvas) else encodePng(canvas)
        return ImageProcessResult.Processed(
            out,
            if (jpeg) AssetFormat.JPEG else AssetFormat.PNG,
            canvas.width,
            canvas.height,
        )
    }

    private sealed interface ReadOutcome {
        data class Image(
            val image: BufferedImage,
        ) : ReadOutcome

        data class Refusal(
            val reason: ImageRefusal,
        ) : ReadOutcome
    }

    private fun readImage(
        bytes: ByteArray,
        kind: Kind,
    ): ReadOutcome {
        val iis =
            ImageIO.createImageInputStream(ByteArrayInputStream(bytes))
                ?: return ReadOutcome.Refusal(ImageRefusal.UNREADABLE)
        iis.use { stream ->
            val reader: ImageReader =
                ImageIO.getImageReadersByFormatName(kind.readerFormat).asSequence().firstOrNull()
                    ?: return ReadOutcome.Refusal(ImageRefusal.UNREADABLE)
            try {
                reader.input = stream
                val w = reader.getWidth(0)
                val h = reader.getHeight(0)
                if (w <= 0 || h <= 0) return ReadOutcome.Refusal(ImageRefusal.UNREADABLE)
                if (w > MAX_SIDE || h > MAX_SIDE || w.toLong() * h > MAX_PIXELS) {
                    return ReadOutcome.Refusal(ImageRefusal.TOO_MANY_PIXELS)
                }
                return ReadOutcome.Image(reader.read(0))
            } finally {
                reader.dispose()
            }
        }
    }

    private fun sniff(b: ByteArray): Kind? =
        when {
            b.startsWithBytes(0x89, 0x50, 0x4E, 0x47) -> Kind.PNG
            b.startsWithBytes(0xFF, 0xD8, 0xFF) -> Kind.JPEG
            b.size >= 12 &&
                String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" &&
                String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> Kind.WEBP
            else -> null
        }

    private fun ByteArray.startsWithBytes(vararg prefix: Int): Boolean =
        size >= prefix.size && prefix.indices.all { (this[it].toInt() and 0xFF) == prefix[it] }

    /** Walks JPEG marker segments to the EXIF APP1 and returns its orientation tag (1 when absent). */
    private fun jpegOrientation(b: ByteArray): Int {
        var pos = 2
        while (pos + 4 <= b.size && (b[pos].toInt() and 0xFF) == 0xFF) {
            val marker = b[pos + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break
            val len = u16(b, pos + 2, false)
            if (len < 2) break
            if (marker == 0xE1) exifOrientation(b, pos + 4, min(pos + 2 + len, b.size))?.let { return it }
            pos += 2 + len
        }
        return 1
    }

    private fun exifOrientation(
        b: ByteArray,
        start: Int,
        end: Int,
    ): Int? {
        if (end - start < 14 || String(b, start, 4, Charsets.ISO_8859_1) != "Exif") return null
        val tiff = start + 6
        val little =
            when (String(b, tiff, 2, Charsets.ISO_8859_1)) {
                "II" -> true
                "MM" -> false
                else -> return null
            }
        val ifd = tiff + u32(b, tiff + 4, little)
        if (ifd < tiff || ifd + 2 > end) return null
        val count = u16(b, ifd, little)
        for (i in 0 until count) {
            val entry = ifd + 2 + i * 12
            if (entry + 12 > end) return null
            if (u16(b, entry, little) == TAG_ORIENTATION) {
                return u16(b, entry + 8, little).takeIf { it in 1..8 }
            }
        }
        return null
    }

    private fun u16(
        b: ByteArray,
        at: Int,
        little: Boolean,
    ): Int {
        val a = b[at].toInt() and 0xFF
        val c = b[at + 1].toInt() and 0xFF
        return if (little) (c shl 8) or a else (a shl 8) or c
    }

    private fun u32(
        b: ByteArray,
        at: Int,
        little: Boolean,
    ): Int =
        if (little) {
            (u16(b, at + 2, true) shl 16) or u16(b, at, true)
        } else {
            (u16(b, at, false) shl 16) or u16(b, at + 2, false)
        }

    /** Rotates/flips an already-scaled image upright per its EXIF orientation. */
    private fun applyOrientation(
        src: BufferedImage,
        orientation: Int,
    ): BufferedImage {
        val w = src.width.toDouble()
        val h = src.height.toDouble()
        val t =
            when (orientation) {
                2 -> AffineTransform(-1.0, 0.0, 0.0, 1.0, w, 0.0)
                3 -> AffineTransform(-1.0, 0.0, 0.0, -1.0, w, h)
                4 -> AffineTransform(1.0, 0.0, 0.0, -1.0, 0.0, h)
                5 -> AffineTransform(0.0, 1.0, 1.0, 0.0, 0.0, 0.0)
                6 -> AffineTransform(0.0, 1.0, -1.0, 0.0, h, 0.0)
                7 -> AffineTransform(0.0, -1.0, -1.0, 0.0, h, w)
                8 -> AffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, w)
                else -> return src
            }
        val swap = orientation >= 5
        val out =
            BufferedImage(
                if (swap) src.height else src.width,
                if (swap) src.width else src.height,
                BufferedImage.TYPE_INT_ARGB,
            )
        val g = out.createGraphics()
        g.drawImage(src, t, null)
        g.dispose()
        return out
    }

    private fun scaleDown(
        src: BufferedImage,
        maxWidth: Int,
        maxHeight: Int,
    ): BufferedImage {
        val factor = min(1.0, min(maxWidth.toDouble() / src.width, maxHeight.toDouble() / src.height))
        val tw = max(1, (src.width * factor).roundToInt())
        val th = max(1, (src.height * factor).roundToInt())
        if (tw == src.width && th == src.height) return toArgb(src)
        var cur = src
        // Halving while far above the target avoids aliasing; the last step is bicubic.
        while (cur.width / 2 >= tw && cur.height / 2 >= th) {
            cur = resample(cur, cur.width / 2, cur.height / 2, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        }
        return resample(cur, tw, th, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    }

    private fun toArgb(src: BufferedImage): BufferedImage {
        if (src.type == BufferedImage.TYPE_INT_ARGB) return src
        val out = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.drawImage(src, 0, 0, null)
        g.dispose()
        return out
    }

    private fun resample(
        src: BufferedImage,
        w: Int,
        h: Int,
        hint: Any,
    ): BufferedImage {
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, hint)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.drawImage(src, 0, 0, w, h, null)
        g.dispose()
        return out
    }

    private fun onSquareCanvas(src: BufferedImage): BufferedImage {
        val side = max(src.width, src.height)
        if (src.width == side && src.height == side) return src
        val out = BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.drawImage(src, (side - src.width) / 2, (side - src.height) / 2, null)
        g.dispose()
        return out
    }

    /** True when any pixel of the decoded source is not fully opaque; judged before scaling can blur it away. */
    private fun hasTransparency(img: BufferedImage): Boolean {
        if (!img.colorModel.hasAlpha()) return false
        for (y in 0 until img.height) {
            for (x in 0 until img.width) {
                if ((img.getRGB(x, y) ushr 24) != 0xFF) return true
            }
        }
        return false
    }

    private fun encodePng(img: BufferedImage): ByteArray {
        val out = ByteArrayOutputStream()
        check(ImageIO.write(img, "png", out)) { "no PNG writer" }
        return out.toByteArray()
    }

    private fun encodeJpeg(img: BufferedImage): ByteArray {
        val rgb = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
        val g = rgb.createGraphics()
        g.drawImage(img, 0, 0, null)
        g.dispose()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val out = ByteArrayOutputStream()
        try {
            val param =
                writer.defaultWriteParam.apply {
                    compressionMode = ImageWriteParam.MODE_EXPLICIT
                    compressionQuality = JPEG_QUALITY
                }
            MemoryCacheImageOutputStream(out).use { ios ->
                writer.output = ios
                writer.write(null, IIOImage(rgb, null, null), param)
            }
        } finally {
            writer.dispose()
        }
        return out.toByteArray()
    }

    private fun refused(reason: ImageRefusal) = ImageProcessResult.Refused(reason)

    private companion object {
        const val MAX_PIXELS = 40_000_000L
        const val MAX_SIDE = 10_000
        const val TAG_ORIENTATION = 0x0112
        const val JPEG_QUALITY = 0.85f
    }
}
