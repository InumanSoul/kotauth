package com.kauth.infrastructure

import com.kauth.domain.model.AssetFormat
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.port.ImageProcessResult
import com.kauth.domain.port.ImageRefusal
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ImageIoImageProcessorTest {
    private val processor = ImageIoImageProcessor()

    private fun image(
        w: Int,
        h: Int,
        argb: Int = 0xFF3366CC.toInt(),
        type: Int = BufferedImage.TYPE_INT_ARGB,
    ): BufferedImage =
        BufferedImage(w, h, type).also { img ->
            for (y in 0 until h) for (x in 0 until w) img.setRGB(x, y, argb)
        }

    private fun encode(
        img: BufferedImage,
        format: String,
    ): ByteArray = ByteArrayOutputStream().also { check(ImageIO.write(img, format, it)) }.toByteArray()

    private fun processed(result: ImageProcessResult): ImageProcessResult.Processed {
        assertIs<ImageProcessResult.Processed>(result)
        return result
    }

    private fun decode(p: ImageProcessResult.Processed): BufferedImage = ImageIO.read(ByteArrayInputStream(p.bytes))

    private fun refusal(result: ImageProcessResult): ImageRefusal {
        assertIs<ImageProcessResult.Refused>(result)
        return result.reason
    }

    @Test
    fun `logo is scaled down to fit 512x128 keeping aspect ratio`() {
        val p = processed(processor.process(encode(image(2048, 1024), "png"), AssetSlot.LOGO))
        assertEquals(256, p.width)
        assertEquals(128, p.height)
        assertEquals(AssetFormat.PNG, p.format)
        val out = decode(p)
        assertEquals(256, out.width)
        assertEquals(128, out.height)
    }

    @Test
    fun `a small image is re-encoded at its own size`() {
        val p = processed(processor.process(encode(image(100, 40), "png"), AssetSlot.LOGO))
        assertEquals(100, p.width)
        assertEquals(40, p.height)
    }

    @Test
    fun `favicon and app icon sit on a square transparent canvas`() {
        val src = encode(image(300, 100), "png")
        val fav = processed(processor.process(src, AssetSlot.FAVICON))
        assertEquals(64, fav.width)
        assertEquals(64, fav.height)
        val favImg = decode(fav)
        assertEquals(0, favImg.getRGB(0, 0) ushr 24)
        assertEquals(255, favImg.getRGB(32, 32) ushr 24)

        val icon = processed(processor.process(src, AssetSlot.APP_ICON))
        assertEquals(256, icon.width)
        assertEquals(256, icon.height)
        assertEquals(0, decode(icon).getRGB(0, 0) ushr 24)
    }

    @Test
    fun `background is JPEG at most 2560 wide`() {
        val p =
            processed(
                processor.process(
                    encode(image(4000, 2000, type = BufferedImage.TYPE_INT_RGB), "png"),
                    AssetSlot.LOGIN_BACKGROUND,
                ),
            )
        assertEquals(AssetFormat.JPEG, p.format)
        assertEquals(2560, p.width)
        assertEquals(1280, p.height)
        assertEquals(2560, decode(p).width)
    }

    @Test
    fun `a background with transparency stays PNG with its alpha`() {
        val img = image(4000, 2000)
        for (y in 0 until 1000) for (x in 0 until 4000) img.setRGB(x, y, 0x80FF0000.toInt())
        val p = processed(processor.process(encode(img, "png"), AssetSlot.LOGIN_BACKGROUND))
        assertEquals(AssetFormat.PNG, p.format)
        assertEquals(2560, p.width)
        assertEquals(1280, p.height)
        val alpha = decode(p).getRGB(1280, 200) ushr 24
        assertTrue(kotlin.math.abs(alpha - 0x80) <= 2, "alpha was $alpha")
    }

    @Test
    fun `a background PNG with an all-opaque alpha channel becomes JPEG`() {
        val p = processed(processor.process(encode(image(300, 200), "png"), AssetSlot.LOGIN_BACKGROUND))
        assertEquals(AssetFormat.JPEG, p.format)
    }

    @Test
    fun `PNG transparency is kept for the logo`() {
        val img = image(50, 50)
        img.setRGB(10, 10, 0x00000000)
        val out = decode(processed(processor.process(encode(img, "png"), AssetSlot.LOGO)))
        assertEquals(0, out.getRGB(10, 10) ushr 24)
        assertEquals(255, out.getRGB(20, 20) ushr 24)
    }

    @Test
    fun `JPEG EXIF orientation 6 is applied`() {
        val marked = image(200, 100, type = BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 10) for (x in 0 until 10) marked.setRGB(x, y, 0xFFFF0000.toInt())
        val jpeg = encode(marked, "jpg")
        val tiff =
            byteArrayOf(
                'M'.code.toByte(),
                'M'.code.toByte(),
                0,
                0x2A,
                0,
                0,
                0,
                8,
                0,
                1,
                0x01,
                0x12,
                0,
                3,
                0,
                0,
                0,
                1,
                0,
                6,
                0,
                0,
                0,
                0,
                0,
                0,
            )
        val payload = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff
        val len = payload.size + 2
        val exif = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (len shr 8).toByte(), len.toByte()) + payload
        val spliced = jpeg.copyOfRange(0, 2) + exif + jpeg.copyOfRange(2, jpeg.size)
        val p = processed(processor.process(spliced, AssetSlot.LOGIN_BACKGROUND))
        assertEquals(100, p.width)
        assertEquals(200, p.height)
        // orientation 6 rotates 90 degrees clockwise: top-left lands at top-right
        val out = decode(p)
        val topRight = out.getRGB(95, 5)
        assertTrue(
            ((topRight shr 16) and 0xFF) > 200 && ((topRight shr 8) and 0xFF) < 80,
            "top-right was ${topRight.toString(16)}",
        )
        val topLeft = out.getRGB(5, 5)
        assertTrue(((topLeft shr 16) and 0xFF) < 100, "top-left was ${topLeft.toString(16)}")
    }

    @Test
    fun `faint transparency on the source keeps a background PNG`() {
        val img = image(4000, 2000)
        for (y in 0 until 3) for (x in 0 until 3) img.setRGB(x, y, 0xFC3366CC.toInt())
        val p = processed(processor.process(encode(img, "png"), AssetSlot.LOGIN_BACKGROUND))
        assertEquals(AssetFormat.PNG, p.format)
    }

    @Test
    fun `metadata is gone`() {
        val jpeg = encode(image(20, 20, type = BufferedImage.TYPE_INT_RGB), "jpg")
        val withExif = jpeg.copyOfRange(0, 2) + exifSegment() + jpeg.copyOfRange(2, jpeg.size)
        val outJpeg = processed(processor.process(withExif, AssetSlot.LOGIN_BACKGROUND)).bytes
        assertFalse(String(outJpeg, Charsets.ISO_8859_1).contains("Exif"))

        val png = encode(image(20, 20), "png")
        val withText = insertChunk(png, "tEXt", "Comment\u0000secret".toByteArray())
        assertTrue(String(withText, Charsets.ISO_8859_1).contains("tEXt"))
        val outPng = processed(processor.process(withText, AssetSlot.LOGO)).bytes
        assertFalse(String(outPng, Charsets.ISO_8859_1).contains("tEXt"))
    }

    @Test
    fun `WebP decodes`() {
        val bytes = javaClass.getResourceAsStream("/images/sample.webp")!!.readBytes()
        val p = processed(processor.process(bytes, AssetSlot.LOGO))
        assertEquals(32, p.width)
        assertEquals(16, p.height)
    }

    @Test
    fun `unsupported types are refused`() {
        val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".toByteArray()
        val gif = "GIF89a".toByteArray() + ByteArray(20)
        val heic = byteArrayOf(0, 0, 0, 0x18) + "ftypheic".toByteArray() + ByteArray(8)
        val html = "<html><script>alert(1)</script></html>".toByteArray()
        for (b in listOf(svg, gif, heic, html, ByteArray(0))) {
            assertEquals(ImageRefusal.UNSUPPORTED_TYPE, refusal(processor.process(b, AssetSlot.LOGO)))
        }
    }

    @Test
    fun `a header claiming 20000x20000 is refused before decoding`() {
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val ihdr =
            ByteBuffer
                .allocate(13)
                .putInt(20000)
                .putInt(20000)
                .put(8)
                .put(6)
                .put(0)
                .put(0)
                .put(0)
                .array()
        val bytes = insertChunk(sig, "IHDR", ihdr, hasSignature = false)
        assertEquals(ImageRefusal.TOO_MANY_PIXELS, refusal(processor.process(bytes, AssetSlot.LOGO)))
    }

    @Test
    fun `truncated and undecodable files are refused, never thrown`() {
        val jpeg = encode(image(200, 200, type = BufferedImage.TYPE_INT_RGB), "jpg")
        assertEquals(ImageRefusal.UNREADABLE, refusal(processor.process(jpeg.copyOf(100), AssetSlot.LOGO)))

        val cmyk =
            byteArrayOf(
                0xFF.toByte(),
                0xD8.toByte(),
                0xFF.toByte(),
                0xC0.toByte(),
                0,
                20,
                8,
                0,
                10,
                0,
                10,
                4,
                1,
                0x11,
                0,
                2,
                0x11,
                0,
                3,
                0x11,
                0,
                4,
                0x11,
                0,
                0xFF.toByte(),
                0xD9.toByte(),
            )
        assertEquals(ImageRefusal.UNREADABLE, refusal(processor.process(cmyk, AssetSlot.LOGO)))
    }

    private fun exifSegment(): ByteArray {
        val payload = "Exif\u0000\u0000secretcamera".toByteArray(Charsets.ISO_8859_1)
        val len = payload.size + 2
        return byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (len shr 8).toByte(), len.toByte()) + payload
    }

    private fun insertChunk(
        png: ByteArray,
        type: String,
        data: ByteArray,
        hasSignature: Boolean = true,
    ): ByteArray {
        val crc =
            CRC32()
                .also {
                    it.update(type.toByteArray())
                    it.update(data)
                }.value
        val chunk =
            ByteBuffer
                .allocate(12 + data.size)
                .putInt(data.size)
                .put(type.toByteArray())
                .put(data)
                .putInt(crc.toInt())
                .array()
        // after the 8-byte signature (and IHDR when inserting a non-IHDR chunk into a real PNG)
        val at = if (hasSignature && type != "IHDR") 8 + 25 else 8
        return png.copyOfRange(0, at) + chunk + png.copyOfRange(at, png.size)
    }
}
