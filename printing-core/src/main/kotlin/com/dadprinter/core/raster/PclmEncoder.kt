package com.dadprinter.core.raster

import com.dadprinter.core.model.BackSideTransform
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DuplexMode
import com.dadprinter.core.model.PaperSize
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.Deflater

/**
 * HP / Mopria PCLm (`application/PCLm`) encoder.
 *
 * PCLm is a constrained PDF 1.7 stream where each page consists of horizontal raster strips
 * (typically 32 px high, compressed with FlateDecode or DCTDecode/JPEG).
 * Widely supported by HP DeskJet, ENVY, OfficeJet, Smart Tank, and LaserJet models.
 */
object PclmEncoder {

    fun encode(
        pages: List<RasterPage>,
        out: OutputStream,
        duplexMode: DuplexMode = DuplexMode.ONE_SIDED,
        backSideTransform: BackSideTransform = BackSideTransform.NORMAL,
        paperSize: PaperSize = PaperSize.A4,
        stripHeight: Int = 32
    ) {
        encodeStreaming(
            pageCount = pages.size,
            pageProvider = { pages[it] },
            out = out,
            duplexMode = duplexMode,
            backSideTransform = backSideTransform,
            paperSize = paperSize,
            stripHeight = stripHeight
        )
    }

    /**
     * Memory-efficient streaming PCLm encoder: writes each page and its compressed strips
     * immediately before requesting the next page, then writes the Pages tree & Catalog at the end.
     */
    fun encodeStreaming(
        pageCount: Int,
        pageProvider: (pageIndex: Int) -> RasterPage,
        out: OutputStream,
        duplexMode: DuplexMode = DuplexMode.ONE_SIDED,
        backSideTransform: BackSideTransform = BackSideTransform.NORMAL,
        paperSize: PaperSize = PaperSize.A4,
        stripHeight: Int = 32,
        onPageEncoded: ((completedPages: Int, totalPages: Int) -> Unit)? = null
    ) {
        val effectiveStripHeight = stripHeight.coerceIn(16, 256)
        val isDuplex = duplexMode != DuplexMode.ONE_SIDED
        val (backCrossFeed, backFeed) = backSideTransform.backSideFlips(duplexMode)

        val writer = PdfStreamWriter(out)
        writer.writeAscii("%PDF-1.7\n%PCLm 1.0\n")

        // Reserve Object 1 = Catalog, Object 2 = Pages tree (written at end once all pageObjIds known)
        val pageObjectIds = mutableListOf<Int>()
        var nextObjId = 3

        for (idx in 0 until pageCount) {
            val rawPage = pageProvider(idx)
            val isBackSide = isDuplex && (idx % 2 == 1)
            val page = if (isBackSide) rawPage.applyFlips(backCrossFeed, backFeed) else rawPage
            val stripCount = (page.height + effectiveStripHeight - 1) / effectiveStripHeight

            val pageObjId = nextObjId++
            val contentObjId = nextObjId++
            val stripObjIds = List(stripCount) { nextObjId++ }
            pageObjectIds.add(pageObjId)

            val colorSpace = if (page.colorMode == ColorMode.MONOCHROME) "/DeviceGray" else "/DeviceRGB"
            val scale = 72.0 / page.dpi.toDouble()
            val xObjectEntries = stripObjIds.mapIndexed { sIdx, objId -> "/Image$sIdx $objId 0 R" }.joinToString(" ")

            // Page object
            writer.beginObject(pageObjId)
            writer.writeAscii(
                "<< /Type /Page /Parent 2 0 R " +
                    "/MediaBox [ 0 0 ${paperSize.widthPoints} ${paperSize.heightPoints} ] " +
                    "/Resources << /XObject << $xObjectEntries >> >> " +
                    "/Contents [ $contentObjId 0 R ] >>\n"
            )
            writer.endObject()

            // Content stream
            val contentBuilder = StringBuilder()
            contentBuilder.append(String.format(java.util.Locale.US, "%.6f 0 0 %.6f 0 0 cm\n", scale, scale))
            for (stripIdx in 0 until stripCount) {
                val yTop = stripIdx * effectiveStripHeight
                val h = minOf(effectiveStripHeight, page.height - yTop)
                val yPdfBottom = page.height - yTop - h
                contentBuilder.append("q\n")
                contentBuilder.append("${page.width} 0 0 $h 0 $yPdfBottom cm\n")
                contentBuilder.append("/Image$stripIdx Do\n")
                contentBuilder.append("Q\n")
            }
            val contentBytes = contentBuilder.toString().toByteArray(Charsets.US_ASCII)

            writer.beginObject(contentObjId)
            writer.writeAscii("<< /Length ${contentBytes.size} >>\nstream\n")
            writer.writeRaw(contentBytes)
            writer.writeAscii("\nendstream\n")
            writer.endObject()

            // Strip Image XObjects
            val rowBytes = page.bytesPerLine
            for (stripIdx in 0 until stripCount) {
                val yTop = stripIdx * effectiveStripHeight
                val h = minOf(effectiveStripHeight, page.height - yTop)
                val rawLen = h * rowBytes
                val compressed = flateCompress(page.pixels, yTop * rowBytes, rawLen)

                writer.beginObject(stripObjIds[stripIdx])
                writer.writeAscii(
                    "<< /Type /XObject /Subtype /Image " +
                        "/Width ${page.width} /Height $h " +
                        "/ColorSpace $colorSpace /BitsPerComponent 8 " +
                        "/Filter /FlateDecode /Length ${compressed.size} >>\nstream\n"
                )
                writer.writeRaw(compressed)
                writer.writeAscii("\nendstream\n")
                writer.endObject()
            }
            onPageEncoded?.invoke(idx + 1, pageCount)
        }

        // Write Object 1 (Catalog) & Object 2 (Pages)
        writer.beginObject(1)
        writer.writeAscii("<< /Type /Catalog /Pages 2 0 R >>\n")
        writer.endObject()

        writer.beginObject(2)
        val kidsStr = pageObjectIds.joinToString(" ") { "$it 0 R" }
        writer.writeAscii("<< /Type /Pages /Count ${pageObjectIds.size} /Kids [ $kidsStr ] >>\n")
        writer.endObject()

        writer.writeXrefAndTrailer(totalObjects = nextObjId)
        out.flush()
    }

    private fun flateCompress(data: ByteArray, offset: Int, length: Int): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        try {
            deflater.setInput(data, offset, length)
            deflater.finish()
            val baos = ByteArrayOutputStream(length / 2 + 64)
            val buffer = ByteArray(8192)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                if (count > 0) baos.write(buffer, 0, count)
            }
            return baos.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private class PdfStreamWriter(private val out: OutputStream) {
        private var position: Long = 0
        private val offsets = mutableMapOf<Int, Long>()

        fun writeAscii(text: String) {
            val bytes = text.toByteArray(Charsets.US_ASCII)
            out.write(bytes)
            position += bytes.size
        }

        fun writeRaw(bytes: ByteArray) {
            out.write(bytes)
            position += bytes.size
        }

        fun beginObject(id: Int) {
            offsets[id] = position
            writeAscii("$id 0 obj\n")
        }

        fun endObject() {
            writeAscii("endobj\n")
        }

        fun writeXrefAndTrailer(totalObjects: Int) {
            val xrefOffset = position
            writeAscii("xref\n0 $totalObjects\n")
            writeAscii("0000000000 65535 f \n")
            for (id in 1 until totalObjects) {
                val off = offsets[id] ?: 0L
                writeAscii(String.format(java.util.Locale.US, "%010d 00000 n \n", off))
            }
            writeAscii("trailer\n<< /Size $totalObjects /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
        }
    }
}
