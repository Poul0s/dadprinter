package com.dadprinter.core.raster

import com.dadprinter.core.model.BackSideTransform
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DuplexMode
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Apple URF / UNIRAST (`image/urf`) AirPrint raster encoder.
 * Supported by virtually all Wi-Fi printers sold since 2012 (HP, Canon, Epson, Brother).
 */
object UrfEncoder {

    const val FILE_HEADER_SIZE = 12
    const val PAGE_HEADER_SIZE = 32
    private val MAGIC_UNIRAST = byteArrayOf(
        'U'.code.toByte(), 'N'.code.toByte(), 'I'.code.toByte(), 'R'.code.toByte(),
        'A'.code.toByte(), 'S'.code.toByte(), 'T'.code.toByte(), 0
    )

    private const val COLOR_SPACE_SGRAY = 0
    private const val COLOR_SPACE_SRGB = 1

    fun encode(
        pages: List<RasterPage>,
        out: OutputStream,
        duplexMode: DuplexMode = DuplexMode.ONE_SIDED,
        backSideTransform: BackSideTransform = BackSideTransform.NORMAL,
        quality: Int = 4 // 3 = draft, 4 = normal, 5 = high
    ) {
        encodeStreaming(
            pageCount = pages.size,
            pageProvider = { pages[it] },
            out = out,
            duplexMode = duplexMode,
            backSideTransform = backSideTransform,
            quality = quality
        )
    }

    fun encodeStreaming(
        pageCount: Int,
        pageProvider: (pageIndex: Int) -> RasterPage,
        out: OutputStream,
        duplexMode: DuplexMode = DuplexMode.ONE_SIDED,
        backSideTransform: BackSideTransform = BackSideTransform.NORMAL,
        quality: Int = 4,
        onPageEncoded: ((completedPages: Int, totalPages: Int) -> Unit)? = null
    ) {
        val fileHeader = ByteBuffer.allocate(FILE_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        fileHeader.put(MAGIC_UNIRAST)
        fileHeader.putInt(pageCount)
        out.write(fileHeader.array())

        val isDuplex = duplexMode != DuplexMode.ONE_SIDED
        // Same values as CUPS' Apple raster writer: 1 = simplex, 2 = short edge (tumble), 3 = long edge
        val duplexByte: Byte = when (duplexMode) {
            DuplexMode.ONE_SIDED -> 1
            DuplexMode.TWO_SIDED_SHORT_EDGE -> 2
            DuplexMode.TWO_SIDED_LONG_EDGE -> 3
        }
        val (backCrossFeed, backFeed) = backSideTransform.backSideFlips(duplexMode)

        for (index in 0 until pageCount) {
            val rawPage = pageProvider(index)
            val isBackSide = isDuplex && (index % 2 == 1)
            val page = if (isBackSide) rawPage.applyFlips(backCrossFeed, backFeed) else rawPage

            val pageHeader = ByteBuffer.allocate(PAGE_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
            pageHeader.put(0, (page.bytesPerPixel * 8).toByte()) // bitsPerPixel (8 or 24)
            pageHeader.put(1, (if (page.colorMode == ColorMode.MONOCHROME) COLOR_SPACE_SGRAY else COLOR_SPACE_SRGB).toByte())
            pageHeader.put(2, duplexByte)
            pageHeader.put(3, quality.toByte())
            // 4..11 reserved (0)
            pageHeader.putInt(12, page.width)
            pageHeader.putInt(16, page.height)
            pageHeader.putInt(20, page.dpi)
            // 24..31 reserved (0)

            out.write(pageHeader.array())
            PackBitsCodec.encodePage(page, out)
            onPageEncoded?.invoke(index + 1, pageCount)
        }
        out.flush()
    }
}
