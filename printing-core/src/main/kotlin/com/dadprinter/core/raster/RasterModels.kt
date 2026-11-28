package com.dadprinter.core.raster

import com.dadprinter.core.model.BackSideTransform
import com.dadprinter.core.model.ColorMode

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
     * Transforms back-side pages for printers whose duplex engine rotates or flips the back of sheets
     * (e.g. HP ENVY 5000 series reports pwg-raster-document-sheet-back = rotated).
     */
    fun applyBackSideTransform(transform: BackSideTransform): RasterPage {
        if (transform == BackSideTransform.NORMAL) return this
        val bpp = bytesPerPixel
        val out = ByteArray(pixels.size)
        when (transform) {
            BackSideTransform.ROTATED -> {
                // Rotate 180 degrees: (x, y) -> (width - 1 - x, height - 1 - y)
                val totalPixels = width * height
                for (i in 0 until totalPixels) {
                    val srcOffset = i * bpp
                    val dstOffset = (totalPixels - 1 - i) * bpp
                    for (c in 0 until bpp) {
                        out[dstOffset + c] = pixels[srcOffset + c]
                    }
                }
            }
            BackSideTransform.FLIPPED -> {
                // Flip vertically (top <-> bottom)
                val rowBytes = bytesPerLine
                for (y in 0 until height) {
                    System.arraycopy(pixels, y * rowBytes, out, (height - 1 - y) * rowBytes, rowBytes)
                }
            }
            BackSideTransform.MANUAL_TUMBLE -> {
                // Mirror horizontally (left <-> right)
                for (y in 0 until height) {
                    val rowStart = y * bytesPerLine
                    for (x in 0 until width) {
                        val src = rowStart + x * bpp
                        val dst = rowStart + (width - 1 - x) * bpp
                        for (c in 0 until bpp) {
                            out[dst + c] = pixels[src + c]
                        }
                    }
                }
            }
            BackSideTransform.NORMAL -> Unit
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

            if (colorMode == ColorMode.MONOCHROME) {
                for (i in argb.indices) {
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
                    out[i] = gray.toByte()
                }
            } else {
                var dst = 0
                for (i in argb.indices) {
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
            return RasterPage(width, height, dpi, colorMode, out)
        }
    }
}
