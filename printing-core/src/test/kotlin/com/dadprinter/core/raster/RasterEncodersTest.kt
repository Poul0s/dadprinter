package com.dadprinter.core.raster

import com.dadprinter.core.model.BackSideTransform
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DuplexMode
import com.dadprinter.core.model.PaperSize
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RasterEncodersTest {

    @Test
    fun `packbits roundtrip monochrome with runs, literals and repeated lines`() {
        val width = 200
        val height = 40
        val pixels = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                pixels[y * width + x] = when {
                    y in 0..9 -> 0xFF.toByte() // 10 identical white rows
                    y in 10..19 -> ((x * 7 + y) % 256).toByte() // non-repeating literals > 128 pixels
                    y in 20..29 -> if (x % 3 == 0) 0 else 128.toByte() // alternating
                    else -> if (x < 140) 0x20 else 0xE0.toByte() // run > 128 pixels
                }
            }
        }
        val page = RasterPage(width, height, 300, ColorMode.MONOCHROME, pixels)
        val out = ByteArrayOutputStream()
        PackBitsCodec.encodePage(page, out)

        val encoded = out.toByteArray()
        val (decoded, endOffset) = PackBitsCodec.decodePage(encoded, 0, width, height, 1)
        assertEquals(encoded.size, endOffset)
        assertArrayEquals(pixels, decoded)
    }

    @Test
    fun `packbits roundtrip color sRGB8`() {
        val width = 150
        val height = 16
        val pixels = ByteArray(width * height * 3)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val off = (y * width + x) * 3
                if (y < 6) {
                    // Solid blue lines repeated
                    pixels[off] = 10
                    pixels[off + 1] = 20
                    pixels[off + 2] = 200.toByte()
                } else {
                    // Gradient + literal runs
                    pixels[off] = (x % 256).toByte()
                    pixels[off + 1] = ((x + y) % 256).toByte()
                    pixels[off + 2] = ((255 - x) % 256).toByte()
                }
            }
        }
        val page = RasterPage(width, height, 300, ColorMode.COLOR, pixels)
        val out = ByteArrayOutputStream()
        PackBitsCodec.encodePage(page, out)

        val encoded = out.toByteArray()
        val (decoded, endOffset) = PackBitsCodec.decodePage(encoded, 0, width, height, 3)
        assertEquals(encoded.size, endOffset)
        assertArrayEquals(pixels, decoded)
    }

    @Test
    fun `argb to raster monochrome blends transparency on white and computes grayscale`() {
        val argb = intArrayOf(
            0x00000000, // fully transparent -> pure white (255)
            0xFF000000.toInt(), // opaque black -> 0
            0xFFFFFFFF.toInt(), // opaque white -> 255
            0xFFFF0000.toInt()  // pure red -> ~54 luminance
        )
        val page = RasterPage.fromArgb(2, 2, 300, ColorMode.MONOCHROME, argb)
        assertEquals(255, page.pixels[0].toInt() and 0xFF)
        assertEquals(0, page.pixels[1].toInt() and 0xFF)
        assertEquals(255, page.pixels[2].toInt() and 0xFF)
        val redGray = page.pixels[3].toInt() and 0xFF
        assertTrue(redGray in 50..60, "Expected BT.709 red luminance ~54, got $redGray")
    }

    @Test
    fun `back side rotated transform rotates 180 degrees`() {
        val pixels = byteArrayOf(1, 2, 3, 4, 5, 6) // 3x2 monochrome
        val page = RasterPage(3, 2, 300, ColorMode.MONOCHROME, pixels)
        val rotated = page.applyBackSideTransform(BackSideTransform.ROTATED)
        assertArrayEquals(byteArrayOf(6, 5, 4, 3, 2, 1), rotated.pixels)
    }

    @Test
    fun `back side flips follow CUPS rules for long-edge and short-edge duplex`() {
        val page = RasterPage(3, 2, 300, ColorMode.MONOCHROME, byteArrayOf(1, 2, 3, 4, 5, 6))
        val long = DuplexMode.TWO_SIDED_LONG_EDGE
        val short = DuplexMode.TWO_SIDED_SHORT_EDGE

        // manual-tumble: nothing on long edge, 180° on short edge (never a mirror image)
        assertArrayEquals(page.pixels, page.applyBackSideTransform(BackSideTransform.MANUAL_TUMBLE, long).pixels)
        assertArrayEquals(byteArrayOf(6, 5, 4, 3, 2, 1), page.applyBackSideTransform(BackSideTransform.MANUAL_TUMBLE, short).pixels)
        // rotated: 180° on long edge, nothing on short edge
        assertArrayEquals(page.pixels, page.applyBackSideTransform(BackSideTransform.ROTATED, short).pixels)
        // flipped: vertical flip on long edge, horizontal mirror on short edge
        assertArrayEquals(byteArrayOf(4, 5, 6, 1, 2, 3), page.applyBackSideTransform(BackSideTransform.FLIPPED, long).pixels)
        assertArrayEquals(byteArrayOf(3, 2, 1, 6, 5, 4), page.applyBackSideTransform(BackSideTransform.FLIPPED, short).pixels)
        // one-sided never transforms
        assertEquals(false to false, BackSideTransform.ROTATED.backSideFlips(DuplexMode.ONE_SIDED))
    }

    @Test
    fun `banded argb conversion matches full-page conversion`() {
        val width = 7
        val height = 23
        val argb = IntArray(width * height) { i -> (0xFF shl 24) or (i * 2654435761L).toInt().and(0xFFFFFF) }
        for (mode in ColorMode.entries) {
            val full = RasterPage.fromArgb(width, height, 300, mode, argb)
            val banded = RasterPage.fromArgbRows(width, height, 300, mode, rowsPerBand = 5) { start, count, buf ->
                System.arraycopy(argb, start * width, buf, 0, count * width)
            }
            assertArrayEquals(full.pixels, banded.pixels, "mode=$mode")
        }
    }

    @Test
    fun `urf duplex byte uses CUPS Apple raster values`() {
        val page = RasterPage(4, 2, 300, ColorMode.MONOCHROME, ByteArray(8))
        val expected = mapOf(
            DuplexMode.ONE_SIDED to 1,
            DuplexMode.TWO_SIDED_SHORT_EDGE to 2,
            DuplexMode.TWO_SIDED_LONG_EDGE to 3
        )
        for ((mode, value) in expected) {
            val baos = ByteArrayOutputStream()
            UrfEncoder.encode(listOf(page), baos, duplexMode = mode)
            assertEquals(value, baos.toByteArray()[12 + 2].toInt(), "duplex byte for $mode")
        }
    }

    @Test
    fun `pwg raster encoder writes valid RaS2 magic, 1796-byte header and decodable pages`() {
        val p1 = RasterPage(8, 4, 300, ColorMode.MONOCHROME, ByteArray(32) { it.toByte() })
        val p2 = RasterPage(8, 4, 300, ColorMode.MONOCHROME, ByteArray(32) { (100 + it).toByte() })

        val baos = ByteArrayOutputStream()
        PwgRasterEncoder.encode(
            pages = listOf(p1, p2),
            out = baos,
            duplexMode = DuplexMode.TWO_SIDED_LONG_EDGE,
            backSideTransform = BackSideTransform.ROTATED,
            paperSize = PaperSize.A4
        )
        val data = baos.toByteArray()
        assertEquals("RaS2", String(data, 0, 4, Charsets.US_ASCII))

        // Verify page 1 header
        val h1 = ByteBuffer.wrap(data, 4, PwgRasterEncoder.PAGE_HEADER_SIZE).slice().order(ByteOrder.BIG_ENDIAN)
        assertEquals(1, h1.getInt(272)) // Duplex = true
        assertEquals(300, h1.getInt(276)) // HWResolution X
        assertEquals(300, h1.getInt(280)) // HWResolution Y
        assertEquals(595, h1.getInt(352)) // A4 width pt
        assertEquals(842, h1.getInt(356)) // A4 height pt
        assertEquals(8, h1.getInt(372)) // width px
        assertEquals(4, h1.getInt(376)) // height px
        assertEquals(8, h1.getInt(388)) // bitsPerPixel
        assertEquals(18, h1.getInt(400)) // sGray
        assertEquals(1, h1.getInt(456)) // front CrossFeedTransform
        assertEquals(1, h1.getInt(460)) // front FeedTransform
        // PWG 5102.4: RenderingIntent at 1668 must stay empty, PageSizeName lives at 1732
        assertEquals(0, data[4 + 1668].toInt())
        assertTrue(String(data, 4 + 1732, 16, Charsets.US_ASCII).startsWith("iso_a4_210x297mm"))

        // Decode page 1
        val (dec1, nextOffset) = PackBitsCodec.decodePage(data, 4 + PwgRasterEncoder.PAGE_HEADER_SIZE, 8, 4, 1)
        assertArrayEquals(p1.pixels, dec1)

        // Verify page 2 header has rotated transforms (-1, -1) and rotated pixel data
        val h2 = ByteBuffer.wrap(data, nextOffset, PwgRasterEncoder.PAGE_HEADER_SIZE).slice().order(ByteOrder.BIG_ENDIAN)
        assertEquals(-1, h2.getInt(456))
        assertEquals(-1, h2.getInt(460))
        val (dec2, endOffset) = PackBitsCodec.decodePage(data, nextOffset + PwgRasterEncoder.PAGE_HEADER_SIZE, 8, 4, 1)
        assertEquals(data.size, endOffset)
        assertArrayEquals(p2.applyBackSideTransform(BackSideTransform.ROTATED).pixels, dec2)
    }

    @Test
    fun `urf encoder writes UNIRAST header, 32-byte page header and decodable data`() {
        val p1 = RasterPage(10, 6, 300, ColorMode.COLOR, ByteArray(10 * 6 * 3) { (it % 251).toByte() })
        val baos = ByteArrayOutputStream()
        UrfEncoder.encode(listOf(p1), baos)
        val data = baos.toByteArray()

        assertEquals("UNIRAST", String(data, 0, 7, Charsets.US_ASCII))
        assertEquals(0, data[7].toInt())
        val fh = ByteBuffer.wrap(data, 8, 4).slice().order(ByteOrder.BIG_ENDIAN)
        assertEquals(1, fh.int) // 1 page

        val ph = ByteBuffer.wrap(data, 12, 32).slice().order(ByteOrder.BIG_ENDIAN)
        assertEquals(24, ph.get(0).toInt()) // 24 bpp
        assertEquals(1, ph.get(1).toInt())  // sRGB
        assertEquals(10, ph.getInt(12))
        assertEquals(6, ph.getInt(16))
        assertEquals(300, ph.getInt(20))

        val (decoded, endOffset) = PackBitsCodec.decodePage(data, 12 + 32, 10, 6, 3)
        assertEquals(data.size, endOffset)
        assertArrayEquals(p1.pixels, decoded)
    }

    @Test
    fun `pclm encoder produces valid PDF 1_7 PCLm stream with strips`() {
        val p1 = RasterPage(16, 40, 300, ColorMode.MONOCHROME, ByteArray(16 * 40) { 0xCC.toByte() })
        val baos = ByteArrayOutputStream()
        PclmEncoder.encode(listOf(p1), baos, stripHeight = 32)
        val text = String(baos.toByteArray(), Charsets.ISO_8859_1)

        assertTrue(text.startsWith("%PDF-1.7\n%PCLm 1.0\n"))
        assertTrue(text.contains("/MediaBox [ 0 0 595 842 ]"))
        assertTrue(text.contains("/Image0"))
        assertTrue(text.contains("/Image1")) // 40 px with stripHeight 32 => 2 strips (32 + 8)
        assertTrue(text.contains("/ColorSpace /DeviceGray"))
        assertTrue(text.contains("/Filter /FlateDecode"))
        assertTrue(text.contains("%%EOF"))
    }
}
