package com.dadprinter.app.render

import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import com.dadprinter.core.model.DocumentBlock
import com.dadprinter.core.model.PaperSize
import com.dadprinter.core.model.RichDocument
import com.dadprinter.core.model.TextAlignment
import com.dadprinter.core.model.TextRun
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Renders a structured [RichDocument] (from DOCX, ODT, XLSX, RTF, HTML, CSV, Markdown, TXT)
 * into a crisp, multi-page A4 vector PDF using Android's native [PdfDocument] + [StaticLayout].
 * Runs completely off the main thread (safe inside ForegroundService and PrintService).
 */
object RichDocumentPdfRenderer {

    private const val PAGE_WIDTH = 595 // A4 in PostScript points
    private const val PAGE_HEIGHT = 842
    private const val MARGIN_X = 42f
    private const val MARGIN_TOP = 44f
    private const val MARGIN_BOTTOM = 44f
    private val CONTENT_WIDTH = PAGE_WIDTH - (MARGIN_X * 2)

    fun renderToPdf(document: RichDocument, outputFile: File): File {
        val pdf = PdfDocument()
        try {
            var pageNumber = 1
            var currentPage = startNewPage(pdf, pageNumber)
            var canvas = currentPage.canvas
            var cursorY = MARGIN_TOP

            fun ensureSpace(neededHeight: Float) {
                if (cursorY + neededHeight > PAGE_HEIGHT - MARGIN_BOTTOM && cursorY > MARGIN_TOP + 4f) {
                    drawFooter(canvas, pageNumber)
                    pdf.finishPage(currentPage)
                    pageNumber++
                    currentPage = startNewPage(pdf, pageNumber)
                    canvas = currentPage.canvas
                    cursorY = MARGIN_TOP
                }
            }

            fun newPageForced() {
                drawFooter(canvas, pageNumber)
                pdf.finishPage(currentPage)
                pageNumber++
                currentPage = startNewPage(pdf, pageNumber)
                canvas = currentPage.canvas
                cursorY = MARGIN_TOP
            }

            val blocks = if (document.blocks.isEmpty()) {
                listOf(DocumentBlock.Paragraph(listOf(TextRun("(Document vide)"))))
            } else {
                document.blocks
            }

            for (block in blocks) {
                when (block) {
                    is DocumentBlock.Heading -> {
                        val sizePt = when (block.level) {
                            1 -> 18f
                            2 -> 15f
                            3 -> 13f
                            else -> 11.5f
                        }
                        val paint = createTextPaint(sizePt, boldDefault = true)
                        val spanned = buildSpanned(block.runs, forceBold = true)
                        val layout = createStaticLayout(spanned, paint, CONTENT_WIDTH.toInt(), block.alignment)
                        ensureSpace(layout.height + 14f)
                        if (cursorY > MARGIN_TOP + 2f) cursorY += 8f
                        drawLayout(canvas, layout, MARGIN_X, cursorY)
                        cursorY += layout.height + 6f
                    }

                    is DocumentBlock.Paragraph -> {
                        val paint = createTextPaint(10.5f)
                        val indent = block.indentLevel * 14f
                        val width = (CONTENT_WIDTH - indent).toInt().coerceAtLeast(100)
                        val spanned = buildSpanned(block.runs)
                        val layout = createStaticLayout(spanned, paint, width, block.alignment)
                        cursorY = drawPaginatedLayout(
                            layout = layout,
                            x = MARGIN_X + indent,
                            startY = cursorY,
                            canvasProvider = { canvas },
                            onPageBreak = {
                                newPageForced()
                                MARGIN_TOP
                            }
                        ) + 6f
                    }

                    is DocumentBlock.ListItem -> {
                        val paint = createTextPaint(10.5f)
                        val indent = 16f + block.indentLevel * 14f
                        val bullet = if (block.ordered) "${block.index}. " else "• "
                        val prefixed = listOf(TextRun(bullet, bold = true)) + block.runs
                        val layout = createStaticLayout(
                            buildSpanned(prefixed),
                            paint,
                            (CONTENT_WIDTH - indent).toInt().coerceAtLeast(100),
                            TextAlignment.LEFT
                        )
                        ensureSpace(layout.height + 4f)
                        drawLayout(canvas, layout, MARGIN_X + indent, cursorY)
                        cursorY += layout.height + 4f
                    }

                    is DocumentBlock.Table -> {
                        cursorY = drawTable(
                            table = block,
                            startY = cursorY,
                            canvasProvider = { canvas },
                            onPageBreak = {
                                newPageForced()
                                MARGIN_TOP
                            }
                        ) + 8f
                    }

                    is DocumentBlock.EmbeddedImage -> {
                        // Downsample big photos (slides, Word pictures): ~2000 px is plenty for half an A4 page
                        val bmp = runCatching {
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(block.bytes, 0, block.bytes.size, bounds)
                            var sample = 1
                            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2000) sample *= 2
                            BitmapFactory.decodeByteArray(
                                block.bytes, 0, block.bytes.size,
                                BitmapFactory.Options().apply { inSampleSize = sample }
                            )
                        }.getOrNull()
                        if (bmp != null) {
                            try {
                                val maxW = CONTENT_WIDTH
                                val maxH = (PAGE_HEIGHT - MARGIN_TOP - MARGIN_BOTTOM) * 0.7f
                                val scale = minOf(maxW / bmp.width.toFloat(), maxH / bmp.height.toFloat(), 1f)
                                val drawW = bmp.width * scale
                                val drawH = bmp.height * scale
                                ensureSpace(drawH + 10f)
                                val left = MARGIN_X + (CONTENT_WIDTH - drawW) / 2f
                                canvas.drawBitmap(
                                    bmp,
                                    null,
                                    RectF(left, cursorY, left + drawW, cursorY + drawH),
                                    Paint(Paint.FILTER_BITMAP_FLAG)
                                )
                                cursorY += drawH + 10f
                            } finally {
                                bmp.recycle()
                            }
                        }
                    }

                    DocumentBlock.HorizontalRule -> {
                        ensureSpace(14f)
                        cursorY += 4f
                        val linePaint = Paint().apply {
                            color = Color.LTGRAY
                            strokeWidth = 1f
                        }
                        canvas.drawLine(MARGIN_X, cursorY, PAGE_WIDTH - MARGIN_X, cursorY, linePaint)
                        cursorY += 8f
                    }

                    DocumentBlock.PageBreak -> {
                        newPageForced()
                    }
                }
            }

            drawFooter(canvas, pageNumber)
            pdf.finishPage(currentPage)

            FileOutputStream(outputFile).use { pdf.writeTo(it) }
            return outputFile
        } finally {
            pdf.close()
        }
    }

    /**
     * Generates a clean, friendly French DadPrinter Test Page PDF.
     */
    fun generateTestPagePdf(
        outputFile: File,
        printerName: String,
        printerModel: String,
        printerUri: String
    ): File {
        val pdf = PdfDocument()
        try {
            val page = startNewPage(pdf, 1)
            val canvas = page.canvas

            // Header bar
            val headerPaint = Paint().apply { color = Color.rgb(21, 101, 192) }
            canvas.drawRoundRect(RectF(MARGIN_X, 42f, PAGE_WIDTH - MARGIN_X, 118f), 10f, 10f, headerPaint)

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 24f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            canvas.drawText("DadPrinter — Page de test", MARGIN_X + 20f, 80f, titlePaint)

            val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(225, 240, 255)
                textSize = 12f
            }
            canvas.drawText("Votre imprimante est prête à imprimer !", MARGIN_X + 20f, 102f, subtitlePaint)

            // Info box
            var y = 155f
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 13f
                typeface = Typeface.SANS_SERIF
            }
            val boldPaint = Paint(bodyPaint).apply {
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }

            val dateStr = SimpleDateFormat("dd/MM/yyyy 'à' HH:mm", Locale.FRANCE).format(Date())
            canvas.drawText("Imprimante :", MARGIN_X, y, boldPaint)
            canvas.drawText(printerName, MARGIN_X + 110f, y, bodyPaint)
            y += 24f
            canvas.drawText("Modèle :", MARGIN_X, y, boldPaint)
            canvas.drawText(printerModel.ifBlank { printerName }, MARGIN_X + 110f, y, bodyPaint)
            y += 24f
            canvas.drawText("Format :", MARGIN_X, y, boldPaint)
            canvas.drawText("A4 (${PaperSize.A4.widthMm} × ${PaperSize.A4.heightMm} mm)", MARGIN_X + 110f, y, bodyPaint)
            y += 24f
            canvas.drawText("Date :", MARGIN_X, y, boldPaint)
            canvas.drawText(dateStr, MARGIN_X + 110f, y, bodyPaint)
            y += 24f
            val smallPaint = Paint(bodyPaint).apply {
                textSize = 10f
                color = Color.DKGRAY
            }
            canvas.drawText("Adresse réseau : $printerUri", MARGIN_X, y, smallPaint)

            // Color & Grayscale test strips
            y += 42f
            canvas.drawText("Test Noir & Blanc (niveaux de gris) :", MARGIN_X, y, boldPaint)
            y += 14f
            val grays = listOf(0, 50, 100, 150, 200, 235)
            val swatchW = CONTENT_WIDTH / grays.size
            grays.forEachIndexed { i, g ->
                val p = Paint().apply { color = Color.rgb(g, g, g) }
                val rect = RectF(MARGIN_X + i * swatchW, y, MARGIN_X + (i + 1) * swatchW - 4f, y + 34f)
                canvas.drawRect(rect, p)
            }

            y += 58f
            canvas.drawText("Test Couleur :", MARGIN_X, y, boldPaint)
            y += 14f
            val colors = listOf(
                Color.rgb(220, 38, 38),   // Red
                Color.rgb(234, 179, 8),   // Yellow
                Color.rgb(22, 163, 74),   // Green
                Color.rgb(37, 99, 235),   // Blue
                Color.rgb(147, 51, 234),  // Purple
                Color.rgb(234, 88, 12)    // Orange
            )
            colors.forEachIndexed { i, c ->
                val p = Paint().apply { color = c }
                val rect = RectF(MARGIN_X + i * swatchW, y, MARGIN_X + (i + 1) * swatchW - 4f, y + 34f)
                canvas.drawRect(rect, p)
            }

            // Friendly reminder card
            y += 72f
            val boxPaint = Paint().apply {
                color = Color.rgb(240, 249, 244)
                style = Paint.Style.FILL
            }
            val borderPaint = Paint().apply {
                color = Color.rgb(22, 163, 74)
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
            }
            val boxRect = RectF(MARGIN_X, y, PAGE_WIDTH - MARGIN_X, y + 125f)
            canvas.drawRoundRect(boxRect, 8f, 8f, boxPaint)
            canvas.drawRoundRect(boxRect, 8f, 8f, borderPaint)

            canvas.drawText("Comment imprimer facilement sur votre téléphone :", MARGIN_X + 16f, y + 28f, boldPaint)
            canvas.drawText("1. Ouvrez votre PDF, photo ou document Word.", MARGIN_X + 16f, y + 54f, bodyPaint)
            canvas.drawText("2. Appuyez sur Partager.", MARGIN_X + 16f, y + 76f, bodyPaint)
            canvas.drawText("3. Choisissez « Imprimer — Noir & Blanc » ou « Imprimer — Couleur ».", MARGIN_X + 16f, y + 98f, bodyPaint)

            drawFooter(canvas, 1)
            pdf.finishPage(page)
            FileOutputStream(outputFile).use { pdf.writeTo(it) }
            return outputFile
        } finally {
            pdf.close()
        }
    }

    private fun drawTable(
        table: DocumentBlock.Table,
        startY: Float,
        canvasProvider: () -> Canvas,
        onPageBreak: () -> Float
    ): Float {
        if (table.rows.isEmpty()) return startY
        val colCount = table.rows.maxOf { it.size }.coerceAtLeast(1)
        val colWidth = CONTENT_WIDTH / colCount
        val cellPadX = 4f
        val cellPadY = 4f
        val textWidth = (colWidth - cellPadX * 2).toInt().coerceAtLeast(24)

        val borderPaint = Paint().apply {
            color = Color.rgb(180, 180, 180)
            style = Paint.Style.STROKE
            strokeWidth = 0.75f
        }
        val headerBgPaint = Paint().apply {
            color = Color.rgb(235, 240, 248)
            style = Paint.Style.FILL
        }

        var cursorY = startY
        table.rows.forEachIndexed { rowIdx, row ->
            val isHeader = rowIdx == 0 && table.hasHeaderRow
            val cellPaint = createTextPaint(if (colCount > 6) 8f else 9.5f, boldDefault = isHeader)
            val layouts = (0 until colCount).map { col ->
                val cellText = row.getOrElse(col) { "" }
                createStaticLayout(cellText, cellPaint, textWidth, TextAlignment.LEFT)
            }
            val rowHeight = (layouts.maxOfOrNull { it.height } ?: 12) + cellPadY * 2

            if (cursorY + rowHeight > PAGE_HEIGHT - MARGIN_BOTTOM && cursorY > MARGIN_TOP + 4f) {
                cursorY = onPageBreak()
            }

            val canvas = canvasProvider()
            for (col in 0 until colCount) {
                val left = MARGIN_X + col * colWidth
                val rect = RectF(left, cursorY, left + colWidth, cursorY + rowHeight)
                if (isHeader) {
                    canvas.drawRect(rect, headerBgPaint)
                }
                canvas.drawRect(rect, borderPaint)
                drawLayout(canvas, layouts[col], left + cellPadX, cursorY + cellPadY)
            }
            cursorY += rowHeight
        }
        return cursorY
    }

    private fun drawPaginatedLayout(
        layout: StaticLayout,
        x: Float,
        startY: Float,
        canvasProvider: () -> Canvas,
        onPageBreak: () -> Float
    ): Float {
        var cursorY = startY
        if (cursorY + layout.height <= PAGE_HEIGHT - MARGIN_BOTTOM) {
            drawLayout(canvasProvider(), layout, x, cursorY)
            return cursorY + layout.height
        }
        // Draw line by line across page breaks for very long paragraphs
        for (line in 0 until layout.lineCount) {
            val lineTop = layout.getLineTop(line)
            val lineBottom = layout.getLineBottom(line)
            val lineHeight = (lineBottom - lineTop).toFloat()
            if (cursorY + lineHeight > PAGE_HEIGHT - MARGIN_BOTTOM && cursorY > MARGIN_TOP + 4f) {
                cursorY = onPageBreak()
            }
            val canvas = canvasProvider()
            canvas.save()
            canvas.translate(x, cursorY - lineTop)
            canvas.clipRect(Rect(0, lineTop, layout.width, lineBottom))
            layout.draw(canvas)
            canvas.restore()
            cursorY += lineHeight
        }
        return cursorY
    }

    private fun startNewPage(pdf: PdfDocument, pageNumber: Int): PdfDocument.Page {
        val info = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
        val page = pdf.startPage(info)
        page.canvas.drawColor(Color.WHITE)
        return page
    }

    private fun drawFooter(canvas: Canvas, pageNumber: Int) {
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GRAY
            textSize = 9f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("Page $pageNumber", PAGE_WIDTH / 2f, PAGE_HEIGHT - 18f, footerPaint)
    }

    private fun drawLayout(canvas: Canvas, layout: StaticLayout, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun createTextPaint(sizePt: Float, boldDefault: Boolean = false): TextPaint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = sizePt
            typeface = Typeface.create(Typeface.SANS_SERIF, if (boldDefault) Typeface.BOLD else Typeface.NORMAL)
        }

    private fun buildSpanned(runs: List<TextRun>, forceBold: Boolean = false): CharSequence {
        val ssb = SpannableStringBuilder()
        for (run in runs) {
            val start = ssb.length
            ssb.append(run.text)
            val end = ssb.length
            if (end <= start) continue

            val bold = forceBold || run.bold
            val style = when {
                bold && run.italic -> Typeface.BOLD_ITALIC
                bold -> Typeface.BOLD
                run.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            if (style != Typeface.NORMAL) {
                ssb.setSpan(StyleSpan(style), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.underline) {
                ssb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.monospace) {
                ssb.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            run.colorHex?.let { hex ->
                runCatching { Color.parseColor(hex) }.getOrNull()?.let { colorInt ->
                    ssb.setSpan(ForegroundColorSpan(colorInt), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        return ssb
    }

    private fun createStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        width: Int,
        alignment: TextAlignment
    ): StaticLayout {
        val layoutAlign = when (alignment) {
            TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            TextAlignment.LEFT -> Layout.Alignment.ALIGN_NORMAL
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(16))
            .setAlignment(layoutAlign)
            .setLineSpacing(2f, 1.15f)
            .setIncludePad(false)
            .build()
    }
}
