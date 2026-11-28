package com.dadprinter.core.raster

import com.dadprinter.core.model.BackSideTransform
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DuplexMode

/**
 * Uncompressed pixel raster for a single print page.
 * - MONOCHROME: 1 byte per pixel (sGray8: 0 = black, 255 = white)
 * - COLOR: 3 bytes per pixel (sRGB8: R, G, B)
 */
data class RasterPage(
    val width: Int,
    val height: Int,
    val dpi: Int,
    val colorMode: ColorMode,
    val pixels: ByteArray
) {
    val bytesPerPixel: Int
        get() = if (colorMode == ColorMode.MONOCHROME) 1 else 3

    val bytesPerLine: Int
        get() = width * bytesPerPixel

    init {
        require(width > 0 && height > 0) { "Raster dimensions must be positive: ${width}x${height}" }
        require(pixels.size == width * height * bytesPerPixel) {
            "Expected ${width * height * bytesPerPixel} bytes, got ${pixels.size}"
        }
    }

    /**
     * Transforms a back-side page for printers whose duplex engine rotates or flips the back of sheets
     * (e.g. HP ENVY 5000 series reports pwg-raster-document-sheet-back = rotated).
     * The pixel operation depends on long-edge vs short-edge duplex, see [BackSideTransform.backSideFlips].
     */
    fun applyBackSideTransform(
        transform: BackSideTransform,
        duplexMode: DuplexMode = DuplexMode.TWO_SIDED_LONG_EDGE
    ): RasterPage {
        val (crossFeed, feed) = transform.backSideFlips(duplexMode)
        return applyFlips(crossFeed, feed)
    }

    /**
     * Returns a copy mirrored horizontally ([crossFeed]) and/or flipped vertically ([feed]).
     * Both together is a 180° rotation. Returns `this` when no flip is needed.
     */
    fun applyFlips(crossFeed: Boolean, feed: Boolean): RasterPage {
        if (!crossFeed && !feed) return this
        val bpp = bytesPerPixel
        val rowBytes = bytesPerLine
        val out = ByteArray(pixels.size)
        for (y in 0 until height) {
            val srcRow = y * rowBytes
            val dstRow = (if (feed) height - 1 - y else y) * rowBytes
            if (!crossFeed) {
                System.arraycopy(pixels, srcRow, out, dstRow, rowBytes)
            } else {
                for (x in 0 until width) {
                    val src = srcRow + x * bpp
                    val dst = dstRow + (width - 1 - x) * bpp
                    for (c in 0 until bpp) {
                        out[dst + c] = pixels[src + c]
                    }
                }
            }
        }
        return copy(pixels = out)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RasterPage) return false
        return width == other.width && height == other.height && dpi == other.dpi &&
            colorMode == other.colorMode && pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + dpi
        result = 31 * result + colorMode.hashCode()
        result = 31 * result + pixels.contentHashCode()
        return result
    }

    companion object {
        /**
         * Converts Android/JVM 32-bit ARGB pixels into a print-ready RasterPage.
         * Transparent pixels are alpha-blended onto pure white paper (0xFFFFFF).
         * Monochrome conversion uses ITU-R BT.709 luminance so black & white prints
         * consume zero color ink even if the printer ignores IPP print-color-mode.
         */
        fun fromArgb(
            width: Int,
            height: Int,
            dpi: Int,
            colorMode: ColorMode,
            argb: IntArray
        ): RasterPage {
            require(argb.size == width * height) {
                "ARGB array size ${argb.size} != ${width * height}"
            }
            val bpp = if (colorMode == ColorMode.MONOCHROME) 1 else 3
            val out = ByteArray(width * height * bpp)
            convertArgbInto(argb, argb.size, colorMode, out, 0)
            return RasterPage(width, height, dpi, colorMode, out)
        }

        /**
         * Builds a page band by band: [readRows] fills an ARGB buffer with `rowCount` rows starting at
         * `startRow` (e.g. `Bitmap.getPixels`). Peak heap is the output raster plus one small band,
         * instead of an extra full-page IntArray (139 MB for A4 at 600 dpi).
         */
        fun fromArgbRows(
            width: Int,
            height: Int,
            dpi: Int,
            colorMode: ColorMode,
            rowsPerBand: Int = 64,
            readRows: (startRow: Int, rowCount: Int, argbOut: IntArray) -> Unit
        ): RasterPage {
            require(width > 0 && height > 0) { "Raster dimensions must be positive: ${width}x${height}" }
            val bpp = if (colorMode == ColorMode.MONOCHROME) 1 else 3
            val out = ByteArray(width * height * bpp)
            val band = rowsPerBand.coerceIn(1, height)
            val buffer = IntArray(width * band)
            var row = 0
            while (row < height) {
                val count = minOf(band, height - row)
                readRows(row, count, buffer)
                convertArgbInto(buffer, width * count, colorMode, out, row * width * bpp)
                row += count
            }
            return RasterPage(width, height, dpi, colorMode, out)
        }

        private fun convertArgbInto(
            argb: IntArray,
            pixelCount: Int,
            colorMode: ColorMode,
            out: ByteArray,
            outOffset: Int
        ) {
            if (colorMode == ColorMode.MONOCHROME) {
                for (i in 0 until pixelCount) {
                    val pixel = argb[i]
                    val a = (pixel ushr 24) and 0xFF
                    var r = (pixel ushr 16) and 0xFF
                    var g = (pixel ushr 8) and 0xFF
                    var b = pixel and 0xFF
                    if (a < 255) {
                        val invA = 255 - a
                        r = (r * a + 255 * invA) / 255
                        g = (g * a + 255 * invA) / 255
                        b = (b * a + 255 * invA) / 255
                    }
                    // ITU-R BT.709 integer luminance
                    val gray = ((2126 * r + 7152 * g + 722 * b + 5000) / 10000).coerceIn(0, 255)
                    out[outOffset + i] = gray.toByte()
                }
            } else {
                var dst = outOffset
                for (i in 0 until pixelCount) {
                    val pixel = argb[i]
                    val a = (pixel ushr 24) and 0xFF
                    var r = (pixel ushr 16) and 0xFF
                    var g = (pixel ushr 8) and 0xFF
                    var b = pixel and 0xFF
                    if (a < 255) {
                        val invA = 255 - a
                        r = (r * a + 255 * invA) / 255
                        g = (g * a + 255 * invA) / 255
                        b = (b * a + 255 * invA) / 255
                    }
                    out[dst++] = r.toByte()
                    out[dst++] = g.toByte()
                    out[dst++] = b.toByte()
                }
            }
        }
    }
}
