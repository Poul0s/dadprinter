package com.dadprinter.core.raster

import java.io.OutputStream

/**
 * PWG 5102.4 Section 4.3 / Apple URF PackBits-like line + pixel run-length codec.
 *
 * Per-line format:
 * - 1 byte line-repeat count: N in [0..255] => repeat line (N + 1) times (1..256)
 * - Sequence of pixel packets covering exactly `width` pixels:
 *   - Control byte C in [0..127]: repeat the single following pixel (C + 1) times (1..128)
 *   - Control byte C in [129..255]: copy (257 - C) literal pixels (2..128)
 */
object PackBitsCodec {

    fun encodePage(page: RasterPage, out: OutputStream) {
        val width = page.width
        val height = page.height
        val bpp = page.bytesPerPixel
        val rowBytes = page.bytesPerLine
        val pixels = page.pixels

        var y = 0
        while (y < height) {
            val rowStart = y * rowBytes
            var repeatLines = 1
            while (repeatLines < 256 && y + repeatLines < height &&
                rowsEqual(pixels, rowStart, (y + repeatLines) * rowBytes, rowBytes)
            ) {
                repeatLines++
            }
            // Write line repeat count (count - 1)
            out.write(repeatLines - 1)
            encodeRow(pixels, rowStart, width, bpp, out)
            y += repeatLines
        }
    }

    private fun encodeRow(pixels: ByteArray, rowStart: Int, width: Int, bpp: Int, out: OutputStream) {
        var x = 0
        while (x < width) {
            // Check for a repeating pixel run
            var runLen = 1
            while (runLen < 128 && x + runLen < width &&
                pixelsEqual(pixels, rowStart + x * bpp, rowStart + (x + runLen) * bpp, bpp)
            ) {
                runLen++
            }

            if (runLen >= 2) {
                // Repeat run packet: (runLen - 1) + 1 pixel
                out.write(runLen - 1)
                out.write(pixels, rowStart + x * bpp, bpp)
                x += runLen
            } else {
                // Collect literal pixels until a run of >= 2 identical pixels starts or max 128
                val literalStart = x
                var litLen = 1
                x++
                while (litLen < 128 && x < width) {
                    if (x + 1 < width &&
                        pixelsEqual(pixels, rowStart + x * bpp, rowStart + (x + 1) * bpp, bpp)
                    ) {
                        break
                    }
                    litLen++
                    x++
                }

                if (litLen == 1) {
                    // Single literal pixel is encoded as repeat count 1 (control byte 0x00)
                    out.write(0)
                    out.write(pixels, rowStart + literalStart * bpp, bpp)
                } else {
                    // Literal packet of 2..128 pixels: control byte = 257 - litLen (129..255)
                    out.write(257 - litLen)
                    out.write(pixels, rowStart + literalStart * bpp, litLen * bpp)
                }
            }
        }
    }

    /**
     * Decodes PackBits compressed raster bytes back into uncompressed pixels.
     * Used to verify bit-exact roundtrip integrity in unit tests.
     */
    fun decodePage(
        encoded: ByteArray,
        offset: Int,
        width: Int,
        height: Int,
        bpp: Int
    ): Pair<ByteArray, Int> {
        val rowBytes = width * bpp
        val out = ByteArray(height * rowBytes)
        var pos = offset
        var y = 0

        while (y < height) {
            val lineRepeat = (encoded[pos++].toInt() and 0xFF) + 1
            val rowStart = y * rowBytes
            var x = 0
            while (x < width) {
                val ctrl = encoded[pos++].toInt() and 0xFF
                if (ctrl <= 127) {
                    val count = ctrl + 1
                    for (k in 0 until count) {
                        System.arraycopy(encoded, pos, out, rowStart + (x + k) * bpp, bpp)
                    }
                    pos += bpp
                    x += count
                } else {
                    val count = 257 - ctrl
                    val bytesLen = count * bpp
                    System.arraycopy(encoded, pos, out, rowStart + x * bpp, bytesLen)
                    pos += bytesLen
                    x += count
                }
            }
            for (r in 1 until lineRepeat) {
                if (y + r < height) {
                    System.arraycopy(out, rowStart, out, (y + r) * rowBytes, rowBytes)
                }
            }
            y += lineRepeat
        }
        return out to pos
    }

    private fun rowsEqual(data: ByteArray, off1: Int, off2: Int, len: Int): Boolean {
        for (i in 0 until len) {
            if (data[off1 + i] != data[off2 + i]) return false
        }
        return true
    }

    private fun pixelsEqual(data: ByteArray, off1: Int, off2: Int, bpp: Int): Boolean {
        for (i in 0 until bpp) {
            if (data[off1 + i] != data[off2 + i]) return false
        }
        return true
    }
}
