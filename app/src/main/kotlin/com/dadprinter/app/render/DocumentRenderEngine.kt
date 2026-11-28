package com.dadprinter.app.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.dadprinter.core.detector.DetectedDocumentType
import com.dadprinter.core.detector.DocumentTypeDetector
import com.dadprinter.core.document.OfficeDocumentParser
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.PaperSize
import com.dadprinter.core.raster.RasterPage
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class PreparedPrintDocument(
    val id: String,
    val displayName: String,
    val detectedType: DetectedDocumentType,
    val pageCount: Int,
    val sourceFiles: List<File>,
    val pdfFile: File?,
    val isMultiImage: Boolean,
    val previewBitmap: Bitmap?
) {
    fun cleanupTempFiles() {
        sourceFiles.forEach { runCatching { it.delete() } }
        val pdf = pdfFile
        if (pdf != null && pdf !in sourceFiles) {
            runCatching { pdf.delete() }
        }
    }
}

/**
 * Copies incoming Android URIs immediately into private app cache (preventing MIUI/WhatsApp URI
 * permission expiry), detects exact file formats via magic bytes, converts Office/text files to A4 PDF,
 * generates quick thumbnails, and renders pages one-by-one into A4 RasterPages for low-RAM safety.
 */
class DocumentRenderEngine(private val context: Context) {

    private val workDir: File
        get() = File(context.cacheDir, "print_work").apply { mkdirs() }

    fun prepareFromUris(uris: List<Uri>, fallbackMime: String? = null): PreparedPrintDocument {
        require(uris.isNotEmpty()) { "Aucun fichier sélectionné" }

        val copied = uris.mapIndexed { idx, uri ->
            copyUriToTempFile(uri, idx, fallbackMime)
        }

        // Multi-file share (typically multiple photos from Gallery/WhatsApp)
        if (copied.size > 1) {
            val imageFiles = copied.filter { it.detectedType.isImage }
            if (imageFiles.isNotEmpty()) {
                val preview = renderImageThumbnail(imageFiles.first().file)
                val label = "${imageFiles.size} photos"
                return PreparedPrintDocument(
                    id = UUID.randomUUID().toString(),
                    displayName = label,
                    detectedType = imageFiles.first().detectedType,
                    pageCount = imageFiles.size,
                    sourceFiles = imageFiles.map { it.file },
                    pdfFile = null,
                    isMultiImage = true,
                    previewBitmap = preview
                )
            }
        }

        val first = copied.first()
        return prepareFromLocalFile(first.file, first.displayName, first.mimeHint)
    }

    fun prepareFromLocalFile(
        file: File,
        displayName: String = file.name,
        mimeHint: String? = null
    ): PreparedPrintDocument {
        val detected = DocumentTypeDetector.detect(file, displayName, mimeHint)
        return when {
            detected == DetectedDocumentType.PDF -> {
                val (count, preview) = inspectPdf(file)
                PreparedPrintDocument(
                    id = UUID.randomUUID().toString(),
                    displayName = displayName,
                    detectedType = detected,
                    pageCount = count,
                    sourceFiles = listOf(file),
                    pdfFile = file,
                    isMultiImage = false,
                    previewBitmap = preview
                )
            }
            detected.isImage -> {
                val preview = renderImageThumbnail(file)
                PreparedPrintDocument(
                    id = UUID.randomUUID().toString(),
                    displayName = displayName,
                    detectedType = detected,
                    pageCount = 1,
                    sourceFiles = listOf(file),
                    pdfFile = null,
                    isMultiImage = true,
                    previewBitmap = preview
                )
            }
            detected.isRichOfficeOrText -> {
                val richDoc = OfficeDocumentParser.parse(file, detected, displayName)
                val generatedPdf = File(workDir, "converted_${UUID.randomUUID()}.pdf")
                RichDocumentPdfRenderer.renderToPdf(richDoc, generatedPdf)
                val (count, preview) = inspectPdf(generatedPdf)
                PreparedPrintDocument(
                    id = UUID.randomUUID().toString(),
                    displayName = displayName,
                    detectedType = detected,
                    pageCount = count,
                    sourceFiles = listOf(file),
                    pdfFile = generatedPdf,
                    isMultiImage = false,
                    previewBitmap = preview
                )
            }
            else -> throw UnsupportedOperationException(
                "Ce type de fichier (${displayName}) n'est pas encore pris en charge pour l'impression."
            )
        }
    }

    /**
     * Renders a single 0-indexed page into an A4 [RasterPage] at the requested DPI and ColorMode.
     * Allocates and immediately recycles Android Bitmaps so multi-page PDFs stay well inside Redmi RAM limits.
     */
    fun renderPageToRaster(
        prepared: PreparedPrintDocument,
        pageIndex: Int,
        dpi: Int,
        colorMode: ColorMode,
        paperSize: PaperSize = PaperSize.A4
    ): RasterPage {
        val targetW = paperSize.widthPixels(dpi)
        val targetH = paperSize.heightPixels(dpi)

        val pageBitmap = if (prepared.pdfFile != null) {
            renderPdfPageToBitmap(prepared.pdfFile, pageIndex, targetW, targetH)
        } else {
            val imgFile = prepared.sourceFiles[pageIndex.coerceIn(0, prepared.sourceFiles.lastIndex)]
            renderImageToA4Bitmap(imgFile, targetW, targetH, dpi)
        }

        return try {
            // Convert band by band: no extra full-page IntArray (139 MB for A4 at 600 dpi)
            RasterPage.fromArgbRows(targetW, targetH, dpi, colorMode) { startRow, rowCount, buffer ->
                pageBitmap.getPixels(buffer, 0, targetW, 0, startRow, targetW, rowCount)
            }
        } finally {
            pageBitmap.recycle()
        }
    }

    /**
     * Renders a single image file directly to a clean A4-fitted JPEG for printers that only accept image/jpeg.
     */
    fun renderPageToJpegFile(
        prepared: PreparedPrintDocument,
        pageIndex: Int,
        dpi: Int,
        outputFile: File,
        paperSize: PaperSize = PaperSize.A4
    ): File {
        val targetW = paperSize.widthPixels(dpi)
        val targetH = paperSize.heightPixels(dpi)
        val bitmap = if (prepared.pdfFile != null) {
            renderPdfPageToBitmap(prepared.pdfFile, pageIndex, targetW, targetH)
        } else {
            val imgFile = prepared.sourceFiles[pageIndex.coerceIn(0, prepared.sourceFiles.lastIndex)]
            renderImageToA4Bitmap(imgFile, targetW, targetH, dpi)
        }
        return try {
            FileOutputStream(outputFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, fos)
            }
            outputFile
        } finally {
            bitmap.recycle()
        }
    }

    fun cleanupStaleCache(maxAgeMs: Long = 24 * 60 * 60 * 1000L) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        workDir.listFiles()?.forEach { file ->
            if (file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }

    private data class CopiedFile(
        val file: File,
        val displayName: String,
        val mimeHint: String?,
        val detectedType: DetectedDocumentType
    )

    private fun copyUriToTempFile(uri: Uri, index: Int, fallbackMime: String?): CopiedFile {
        val resolver = context.contentResolver
        val displayName = queryDisplayName(uri) ?: "document_${index + 1}"
        val mime = resolver.getType(uri) ?: fallbackMime
        val safeExt = displayName.substringAfterLast('.', "").take(8).filter { it.isLetterOrDigit() }
        val tempFile = File(workDir, "in_${UUID.randomUUID()}${if (safeExt.isNotEmpty()) ".$safeExt" else ""}")

        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output ->
                input.copyTo(output, bufferSize = 32 * 1024)
            }
        } ?: throw IllegalArgumentException("Impossible de lire le fichier partagé.")

        val detected = DocumentTypeDetector.detect(tempFile, displayName, mime)
        return CopiedFile(tempFile, displayName, mime, detected)
    }

    private fun queryDisplayName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }

    private fun inspectPdf(pdfFile: File): Pair<Int, Bitmap?> {
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val count = renderer.pageCount.coerceAtLeast(1)
                val preview = if (renderer.pageCount > 0) {
                    renderer.openPage(0).use { page ->
                        val thumbW = 420
                        val thumbH = ((page.height.toFloat() / page.width.coerceAtLeast(1)) * thumbW)
                            .toInt().coerceIn(200, 620)
                        val bmp = Bitmap.createBitmap(thumbW, thumbH, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                } else null
                return count to preview
            }
        }
    }

    private fun renderPdfPageToBitmap(
        pdfFile: File,
        pageIndex: Int,
        targetW: Int,
        targetH: Int
    ): Bitmap {
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val safeIdx = pageIndex.coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0))
                renderer.openPage(safeIdx).use { page ->
                    val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)

                    val pageW = page.width.toFloat().coerceAtLeast(1f)
                    val pageH = page.height.toFloat().coerceAtLeast(1f)

                    // Auto-rotate landscape PDF pages 90° so they fill A4 portrait cleanly
                    val matrix = Matrix()
                    if (pageW > pageH * 1.05f) {
                        val scale = minOf(targetW / pageH, targetH / pageW)
                        matrix.postRotate(90f)
                        matrix.postTranslate(pageH, 0f)
                        matrix.postScale(scale, scale)
                        val dx = (targetW - pageH * scale) / 2f
                        val dy = (targetH - pageW * scale) / 2f
                        matrix.postTranslate(dx, dy)
                    } else {
                        val scale = minOf(targetW / pageW, targetH / pageH)
                        matrix.postScale(scale, scale)
                        val dx = (targetW - pageW * scale) / 2f
                        val dy = (targetH - pageH * scale) / 2f
                        matrix.postTranslate(dx, dy)
                    }

                    page.render(bmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    return bmp
                }
            }
        }
    }

    private fun renderImageToA4Bitmap(
        imageFile: File,
        targetW: Int,
        targetH: Int,
        dpi: Int
    ): Bitmap {
        val raw = decodeOrientedBitmap(imageFile, maxDimension = maxOf(targetW, targetH))
            ?: throw IllegalArgumentException("Impossible de décoder cette image.")
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        out.eraseColor(Color.WHITE)
        val canvas = Canvas(out)

        // Comfortable 8mm margin around photos so printers never clip edges
        val marginPx = (8f * dpi / 25.4f)
        val availW = targetW - 2 * marginPx
        val availH = targetH - 2 * marginPx

        try {
            // Auto-rotate landscape photos 90° to fill portrait A4 paper nicely
            val oriented = if (raw.width > raw.height * 1.05f) {
                val m = Matrix().apply { postRotate(90f) }
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also {
                    if (it !== raw) raw.recycle()
                }
            } else {
                raw
            }
            try {
                val scale = minOf(availW / oriented.width.toFloat(), availH / oriented.height.toFloat())
                val drawW = oriented.width * scale
                val drawH = oriented.height * scale
                val left = (targetW - drawW) / 2f
                val top = (targetH - drawH) / 2f
                canvas.drawBitmap(
                    oriented,
                    null,
                    RectF(left, top, left + drawW, top + drawH),
                    Paint(Paint.FILTER_BITMAP_FLAG)
                )
            } finally {
                oriented.recycle()
            }
        } catch (e: Exception) {
            out.recycle()
            throw e
        }
        return out
    }

    private fun renderImageThumbnail(imageFile: File): Bitmap? =
        runCatching { decodeOrientedBitmap(imageFile, maxDimension = 480) }.getOrNull()

    private fun decodeOrientedBitmap(file: File, maxDimension: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > maxDimension * 2 || bounds.outHeight / sampleSize > maxDimension * 2) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null

        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return decoded
        }
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (rotated !== decoded) decoded.recycle()
        return rotated
    }
}
