package com.dadprinter.core.raster

import com.dadprinter.core.model.BackSideTransform
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DuplexMode
import com.dadprinter.core.model.PaperSize
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * PWG 5102.4 (PWG Raster) encoder.
 * Supported by Mopria / IPP Everywhere printers including HP ENVY, DeskJet, OfficeJet,
 * Canon PIXMA, Epson EcoTank, Brother, Samsung, etc.
 */
object PwgRasterEncoder {

    const val PAGE_HEADER_SIZE = 1796
    const val PAGE_SIZE_NAME_OFFSET = 1732
    private val MAGIC_RAS2 = byteArrayOf('R'.code.toByte(), 'a'.code.toByte(), 'S'.code.toByte(), '2'.code.toByte())

    private const val COLOR_SPACE_SGRAY = 18
    private const val COLOR_SPACE_SRGB = 19

    fun encode(
        pages: List<RasterPage>,
        out: OutputStream,
        duplexMode: DuplexMode = DuplexMode.ONE_SIDED,
        backSideTransform: BackSideTransform = BackSideTransform.NORMAL,
        paperSize: PaperSize = PaperSize.A4,
        printQuality: Int = 4 // 3 = draft, 4 = normal, 5 = high
    ) {
        encodeStreaming(
            pageCount = pages.size,
            pageProvider = { pages[it] },
            out = out,
            duplexMode = duplexMode,
            backSideTransform = backSideTransform,
            paperSize = paperSize,
            printQuality = printQuality
        )
    }

    /**
     * Memory-efficient streaming encoder: renders and encodes one page at a time so
     * multi-page PDFs never exceed RAM budgets on entry-level Android phones (e.g. Redmi).
     */
    fun encodeStreaming(
        pageCount: Int,
        pageProvider: (pageIndex: Int) -> RasterPage,
        out: OutputStream,
        duplexMode: DuplexMode = DuplexMode.ONE_SIDED,
        backSideTransform: BackSideTransform = BackSideTransform.NORMAL,
        paperSize: PaperSize = PaperSize.A4,
        printQuality: Int = 4,
        onPageEncoded: ((completedPages: Int, totalPages: Int) -> Unit)? = null
    ) {
        out.write(MAGIC_RAS2)
        val isDuplex = duplexMode != DuplexMode.ONE_SIDED
        val isTumble = duplexMode == DuplexMode.TWO_SIDED_SHORT_EDGE
        val (backCrossFeed, backFeed) = backSideTransform.backSideFlips(duplexMode)

        for (index in 0 until pageCount) {
            val rawPage = pageProvider(index)
            val isBackSide = isDuplex && (index % 2 == 1)
            val crossFeedFlip = isBackSide && backCrossFeed
            val feedFlip = isBackSide && backFeed
            val page = rawPage.applyFlips(crossFeedFlip, feedFlip)

            val header = buildPageHeader(
                page = page,
                duplex = isDuplex,
                tumble = isTumble,
                totalPageCount = pageCount,
                crossFeedFlip = crossFeedFlip,
                feedFlip = feedFlip,
                paperSize = paperSize,
                printQuality = printQuality
            )
            out.write(header)
            PackBitsCodec.encodePage(page, out)
            onPageEncoded?.invoke(index + 1, pageCount)
        }
        out.flush()
    }

    internal fun buildPageHeader(
        page: RasterPage,
        duplex: Boolean,
        tumble: Boolean,
        totalPageCount: Int,
        crossFeedFlip: Boolean,
        feedFlip: Boolean,
        paperSize: PaperSize,
        printQuality: Int
    ): ByteArray {
        val buf = ByteBuffer.allocate(PAGE_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)

        // 0..63: PwgRaster identifier
        putFixedString(buf, 0, 64, "PwgRaster")
        // 64..127: MediaColor (empty = printer default)
        // 128..191: MediaType
        // 192..255: PrintContentOptimize
        // 272: Duplex (0 = false, 1 = true)
        buf.putInt(272, if (duplex) 1 else 0)
        // 276..283: HWResolution[2] (cross-feed DPI, feed DPI)
        buf.putInt(276, page.dpi)
        buf.putInt(280, page.dpi)
        // 340: NumCopies (1; IPP job copies attribute controls copies)
        buf.putInt(340, 1)
        // 352..359: PageSize[2] in PostScript points (1/72 inch)
        buf.putInt(352, paperSize.widthPoints)
        buf.putInt(356, paperSize.heightPoints)
        // 368: Tumble (0 = long-edge, 1 = short-edge)
        buf.putInt(368, if (tumble) 1 else 0)
        // 372: Width in pixels
        buf.putInt(372, page.width)
        // 376: Height in pixels
        buf.putInt(376, page.height)
        // 384: BitsPerColor
        buf.putInt(384, 8)
        // 388: BitsPerPixel (8 for sGray, 24 for sRGB)
        buf.putInt(388, page.bytesPerPixel * 8)
        // 392: BytesPerLine
        buf.putInt(392, page.bytesPerLine)
        // 396: ColorOrder (0 = chunky)
        buf.putInt(396, 0)
        // 400: ColorSpace (18 = sGray, 19 = sRGB)
        buf.putInt(400, if (page.colorMode == ColorMode.MONOCHROME) COLOR_SPACE_SGRAY else COLOR_SPACE_SRGB)
        // 420: NumColors (1 = sGray, 3 = sRGB)
        buf.putInt(420, page.bytesPerPixel)
        // 452: TotalPageCount
        buf.putInt(452, totalPageCount)
        // 456: CrossFeedTransform, 460: FeedTransform (1 or -1)
        buf.putInt(456, if (crossFeedFlip) -1 else 1)
        buf.putInt(460, if (feedFlip) -1 else 1)
        // 480: AlternatePrimary (0x00FFFFFF = white)
        buf.putInt(480, 0x00FFFFFF)
        // 484: PrintQuality (3=draft, 4=normal, 5=high)
        buf.putInt(484, printQuality)
        // 1668..1731: RenderingIntent (empty = printer default)
        // 1732..1795: PageSizeName (PWG MSN e.g. "iso_a4_210x297mm")
        putFixedString(buf, PAGE_SIZE_NAME_OFFSET, 64, paperSize.pwgMediaName)

        return buf.array()
    }

    private fun putFixedString(buf: ByteBuffer, offset: Int, maxLen: Int, value: String) {
        val bytes = value.toByteArray(Charsets.US_ASCII)
        val len = minOf(bytes.size, maxLen - 1)
        for (i in 0 until len) {
            buf.put(offset + i, bytes[i])
        }
    }
}
