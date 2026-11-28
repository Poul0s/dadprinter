package com.dadprinter.core.document

import com.dadprinter.core.detector.DetectedDocumentType
import com.dadprinter.core.model.DocumentBlock
import com.dadprinter.core.model.RichDocument
import com.dadprinter.core.model.TextAlignment
import com.dadprinter.core.model.TextRun
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

object OfficeDocumentParser {

    fun parse(file: File, type: DetectedDocumentType, titleFallback: String = file.name): RichDocument {
        return parse(file.readBytes(), type, titleFallback)
    }

    fun parse(bytes: ByteArray, type: DetectedDocumentType, titleFallback: String = "Document"): RichDocument {
        return when (type) {
            DetectedDocumentType.DOCX -> DocxParser.parse(bytes, titleFallback)
            DetectedDocumentType.ODT -> OdtParser.parse(bytes, titleFallback)
            DetectedDocumentType.XLSX -> XlsxParser.parse(bytes, titleFallback)
            DetectedDocumentType.RTF -> RtfParser.parse(bytes, titleFallback)
            DetectedDocumentType.HTML -> HtmlParser.parse(bytes, titleFallback)
            DetectedDocumentType.CSV -> CsvParser.parse(bytes, titleFallback)
            DetectedDocumentType.MARKDOWN -> PlainTextParser.parseMarkdown(bytes, titleFallback)
            DetectedDocumentType.PLAIN_TEXT -> PlainTextParser.parsePlain(bytes, titleFallback)
            DetectedDocumentType.DOC -> WordBinaryParser.parse(bytes, titleFallback)
            DetectedDocumentType.XLS -> ExcelBinaryParser.parse(bytes, titleFallback)
            DetectedDocumentType.PPT -> PowerPointBinaryParser.parse(bytes, titleFallback)
            DetectedDocumentType.PPTX -> PptxParser.parse(bytes, titleFallback)
            DetectedDocumentType.PASSWORD_PROTECTED -> throw PasswordProtectedDocumentException()
            else -> RichDocument(
                title = titleFallback,
                blocks = listOf(
                    DocumentBlock.Paragraph(
                        listOf(TextRun("Format non pris en charge pour la conversion texte : ${type.displayNameFr}"))
                    )
                )
            )
        }
    }
}

internal fun newSafeXmlBuilder(): javax.xml.parsers.DocumentBuilder {
    val factory = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
    }
    return factory.newDocumentBuilder()
}

internal fun readZipEntries(
    bytes: ByteArray,
    maxEntryBytes: Int = 15 * 1024 * 1024,
    maxTotalBytes: Long = 150L * 1024 * 1024
): Map<String, ByteArray> {
    val entries = linkedMapOf<String, ByteArray>()
    var total = 0L
    val chunk = ByteArray(64 * 1024)
    ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
        while (true) {
            val entry = zis.nextEntry ?: break
            if (!entry.isDirectory) {
                // Bounded read: an oversized entry (big video, zip bomb) is skipped, never fully inflated
                val out = java.io.ByteArrayOutputStream()
                var tooBig = false
                while (true) {
                    val n = zis.read(chunk)
                    if (n < 0) break
                    if (out.size() + n > maxEntryBytes) { tooBig = true; break }
                    out.write(chunk, 0, n)
                }
                if (!tooBig) {
                    total += out.size()
                    check(total <= maxTotalBytes) { "Archive too large once uncompressed" }
                    entries[entry.name] = out.toByteArray()
                }
            }
            zis.closeEntry()
        }
    }
    return entries
}

private fun decodeTextWithCharsetFallback(bytes: ByteArray): String {
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }
    if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    }
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    }
    val utf8 = String(bytes, Charsets.UTF_8)
    // If invalid UTF-8 replacement character appears, fall back to Windows-1252 (very common in French docs)
    return if (utf8.contains('\uFFFD')) {
        String(bytes, Charset.forName("windows-1252"))
    } else {
        utf8
    }
}

object DocxParser {

    fun parse(bytes: ByteArray, title: String): RichDocument {
        val entries = readZipEntries(bytes)
        val docXml = entries["word/document.xml"]
            ?: return RichDocument(title, emptyList())

        val relsMap = parseRelationships(entries["word/_rels/document.xml.rels"])
        val doc = newSafeXmlBuilder().parse(ByteArrayInputStream(docXml))
        val body = findFirstByLocalName(doc.documentElement, "body")
            ?: return RichDocument(title, emptyList())

        val blocks = mutableListOf<DocumentBlock>()
        var listCounter = 0

        val children = body.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val elem = node as Element
            when (elem.localName) {
                "p" -> {
                    val parsed = parseParagraph(elem, relsMap, entries, listCounter)
                    if (parsed.isListItem) {
                        listCounter++
                    } else {
                        listCounter = 0
                    }
                    blocks.addAll(parsed.blocks)
                }
                "tbl" -> {
                    listCounter = 0
                    val table = parseTable(elem)
                    if (table != null) blocks.add(table)
                }
            }
        }
        return RichDocument(title, blocks)
    }

    private data class ParagraphResult(
        val blocks: List<DocumentBlock>,
        val isListItem: Boolean
    )

    private fun parseParagraph(
        p: Element,
        rels: Map<String, String>,
        entries: Map<String, ByteArray>,
        currentListIndex: Int
    ): ParagraphResult {
        val pPr = findDirectChild(p, "pPr")
        val styleId = pPr?.let { findDirectChild(it, "pStyle") }?.getAttribute("w:val")
            ?: pPr?.let { findDirectChild(it, "pStyle") }?.getAttribute("val")
        val isList = pPr?.let { findDirectChild(it, "numPr") } != null
        val jc = pPr?.let { findDirectChild(it, "jc") }?.let {
            it.getAttribute("w:val").ifEmpty { it.getAttribute("val") }
        }
        val alignment = when (jc?.lowercase()) {
            "center" -> TextAlignment.CENTER
            "right", "end" -> TextAlignment.RIGHT
            else -> TextAlignment.LEFT
        }

        val headingLevel = when {
            styleId == null -> 0
            styleId.equals("Title", ignoreCase = true) -> 1
            styleId.startsWith("Heading", ignoreCase = true) ->
                styleId.removePrefix("Heading").removePrefix("heading").toIntOrNull()?.coerceIn(1, 6) ?: 1
            styleId.startsWith("Titre", ignoreCase = true) ->
                styleId.removePrefix("Titre").removePrefix("titre").toIntOrNull()?.coerceIn(1, 6) ?: 1
            else -> 0
        }

        val blocks = mutableListOf<DocumentBlock>()
        val runs = mutableListOf<TextRun>()

        fun flushText() {
            if (runs.isEmpty()) return
            val merged = mergeAdjacentRuns(runs)
            runs.clear()
            if (merged.all { it.text.isBlank() }) return
            when {
                headingLevel > 0 -> blocks.add(DocumentBlock.Heading(headingLevel, merged, alignment))
                isList -> blocks.add(DocumentBlock.ListItem(merged, ordered = false, index = currentListIndex + 1))
                else -> blocks.add(DocumentBlock.Paragraph(merged, alignment))
            }
        }

        fun visitRunChildren(runElem: Element, bold: Boolean, italic: Boolean, underline: Boolean, color: String?) {
            val childNodes = runElem.childNodes
            for (i in 0 until childNodes.length) {
                val n = childNodes.item(i)
                if (n.nodeType != Node.ELEMENT_NODE) continue
                val el = n as Element
                when (el.localName) {
                    "t" -> {
                        val txt = el.textContent ?: ""
                        if (txt.isNotEmpty()) {
                            runs.add(TextRun(txt, bold = bold, italic = italic, underline = underline, colorHex = color))
                        }
                    }
                    "tab" -> runs.add(TextRun("    ", bold = bold, italic = italic))
                    "br" -> {
                        val type = el.getAttribute("w:type").ifEmpty { el.getAttribute("type") }
                        if (type.equals("page", ignoreCase = true)) {
                            flushText()
                            blocks.add(DocumentBlock.PageBreak)
                        } else {
                            runs.add(TextRun("\n"))
                        }
                    }
                    "drawing", "pict" -> {
                        val embedIds = findAllEmbedIds(el)
                        for (rId in embedIds) {
                            val target = rels[rId] ?: continue
                            val fullPath = if (target.startsWith("word/")) target else "word/${target.removePrefix("/")}"
                            val imgBytes = entries[fullPath] ?: continue
                            flushText()
                            blocks.add(DocumentBlock.EmbeddedImage(imgBytes))
                        }
                    }
                }
            }
        }

        fun visitChildren(parent: Element, inheritedBold: Boolean, inheritedItalic: Boolean, inheritedUnderline: Boolean) {
            val childNodes = parent.childNodes
            for (i in 0 until childNodes.length) {
                val n = childNodes.item(i)
                if (n.nodeType != Node.ELEMENT_NODE) continue
                val child = n as Element
                when (child.localName) {
                    "r" -> {
                        val rPr = findDirectChild(child, "rPr")
                        val bold = inheritedBold || hasToggleOn(rPr, "b")
                        val italic = inheritedItalic || hasToggleOn(rPr, "i")
                        val underline = inheritedUnderline || hasUnderlineOn(rPr)
                        val color = rPr?.let { findDirectChild(it, "color") }?.let {
                            val v = it.getAttribute("w:val").ifEmpty { it.getAttribute("val") }
                            if (v.length == 6 && !v.equals("auto", ignoreCase = true)) "#$v" else null
                        }
                        visitRunChildren(child, bold, italic, underline, color)
                    }
                    "hyperlink" -> visitChildren(child, inheritedBold, inheritedItalic, inheritedUnderline = true)
                    "ins" -> visitChildren(child, inheritedBold, inheritedItalic, inheritedUnderline)
                }
            }
        }

        visitChildren(p, false, false, false)
        flushText()
        return ParagraphResult(blocks, isList)
    }

    private fun parseTable(tbl: Element): DocumentBlock.Table? {
        val rows = mutableListOf<List<String>>()
        val trNodes = tbl.childNodes
        for (i in 0 until trNodes.length) {
            val n = trNodes.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && (n as Element).localName == "tr") {
                val cells = mutableListOf<String>()
                val tcNodes = n.childNodes
                for (j in 0 until tcNodes.length) {
                    val cn = tcNodes.item(j)
                    if (cn.nodeType == Node.ELEMENT_NODE && (cn as Element).localName == "tc") {
                        cells.add(extractCellText(cn))
                    }
                }
                if (cells.isNotEmpty()) rows.add(cells)
            }
        }
        return if (rows.isEmpty()) null else DocumentBlock.Table(rows, hasHeaderRow = rows.size > 1)
    }

    private fun extractCellText(tc: Element): String {
        val paragraphs = mutableListOf<String>()
        val children = tc.childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && (n as Element).localName == "p") {
                val text = collectAllText(n).trim()
                if (text.isNotEmpty()) paragraphs.add(text)
            }
        }
        return paragraphs.joinToString("\n")
    }

    private fun collectAllText(elem: Element): String = buildString {
        val children = elem.childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            if (n.nodeType == Node.ELEMENT_NODE) {
                val el = n as Element
                when (el.localName) {
                    "t" -> append(el.textContent ?: "")
                    "tab" -> append(" ")
                    "br" -> append("\n")
                    else -> append(collectAllText(el))
                }
            }
        }
    }

    private fun parseRelationships(relsBytes: ByteArray?): Map<String, String> {
        if (relsBytes == null) return emptyMap()
        val map = mutableMapOf<String, String>()
        runCatching {
            val doc = newSafeXmlBuilder().parse(ByteArrayInputStream(relsBytes))
            val list = doc.getElementsByTagName("*")
            for (i in 0 until list.length) {
                val el = list.item(i) as? Element ?: continue
                if (el.localName == "Relationship") {
                    val id = el.getAttribute("Id")
                    val target = el.getAttribute("Target")
                    if (id.isNotEmpty() && target.isNotEmpty()) {
                        map[id] = target
                    }
                }
            }
        }
        return map
    }

    private fun findAllEmbedIds(root: Element): List<String> {
        val result = mutableListOf<String>()
        val list = root.getElementsByTagName("*")
        for (i in 0 until list.length) {
            val el = list.item(i) as? Element ?: continue
            if (el.localName == "blip") {
                val rId = el.getAttribute("r:embed")
                    .ifEmpty { el.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "embed") }
                if (rId.isNotEmpty()) result.add(rId)
            }
        }
        return result
    }

    private fun hasToggleOn(rPr: Element?, name: String): Boolean {
        val tag = rPr?.let { findDirectChild(it, name) } ?: return false
        val value = tag.getAttribute("w:val").ifEmpty { tag.getAttribute("val") }
        return value.isEmpty() || (value != "0" && !value.equals("false", ignoreCase = true))
    }

    private fun hasUnderlineOn(rPr: Element?): Boolean {
        val tag = rPr?.let { findDirectChild(it, "u") } ?: return false
        val value = tag.getAttribute("w:val").ifEmpty { tag.getAttribute("val") }
        return !value.equals("none", ignoreCase = true)
    }
}

object OdtParser {

    fun parse(bytes: ByteArray, title: String): RichDocument {
        val entries = readZipEntries(bytes)
        val contentXml = entries["content.xml"] ?: return RichDocument(title, emptyList())
        val doc = newSafeXmlBuilder().parse(ByteArrayInputStream(contentXml))
        val textBody = findFirstByLocalName(doc.documentElement, "text")
            ?: return RichDocument(title, emptyList())

        val blocks = mutableListOf<DocumentBlock>()
        visitOdtContainer(textBody, entries, blocks, orderedList = false)
        return RichDocument(title, blocks)
    }

    private fun visitOdtContainer(
        container: Element,
        entries: Map<String, ByteArray>,
        blocks: MutableList<DocumentBlock>,
        orderedList: Boolean
    ) {
        var listIndex = 0
        val children = container.childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            if (n.nodeType != Node.ELEMENT_NODE) continue
            val el = n as Element
            when (el.localName) {
                "h" -> {
                    val level = el.getAttribute("text:outline-level").toIntOrNull()?.coerceIn(1, 6) ?: 1
                    val text = extractOdtText(el).trim()
                    if (text.isNotEmpty()) {
                        blocks.add(DocumentBlock.Heading(level, listOf(TextRun(text, bold = true))))
                    }
                }
                "p" -> {
                    extractOdtImages(el, entries).forEach { blocks.add(it) }
                    val text = extractOdtText(el).trim()
                    if (text.isNotEmpty()) {
                        blocks.add(DocumentBlock.Paragraph(listOf(TextRun(text))))
                    }
                }
                "list" -> {
                    val itemNodes = el.childNodes
                    for (j in 0 until itemNodes.length) {
                        val itemNode = itemNodes.item(j)
                        if (itemNode.nodeType == Node.ELEMENT_NODE && (itemNode as Element).localName == "list-item") {
                            listIndex++
                            val text = extractOdtText(itemNode).trim()
                            if (text.isNotEmpty()) {
                                blocks.add(DocumentBlock.ListItem(listOf(TextRun(text)), ordered = orderedList, index = listIndex))
                            }
                        }
                    }
                }
                "table" -> {
                    val rows = mutableListOf<List<String>>()
                    val rowNodes = el.getElementsByTagName("*")
                    for (j in 0 until rowNodes.length) {
                        val rn = rowNodes.item(j) as? Element ?: continue
                        if (rn.localName == "table-row") {
                            val cells = mutableListOf<String>()
                            val cn = rn.childNodes
                            for (k in 0 until cn.length) {
                                val cell = cn.item(k)
                                if (cell.nodeType == Node.ELEMENT_NODE && (cell as Element).localName == "table-cell") {
                                    cells.add(extractOdtText(cell).trim())
                                }
                            }
                            if (cells.isNotEmpty()) rows.add(cells)
                        }
                    }
                    if (rows.isNotEmpty()) {
                        blocks.add(DocumentBlock.Table(rows, hasHeaderRow = rows.size > 1))
                    }
                }
                "section" -> visitOdtContainer(el, entries, blocks, orderedList)
            }
        }
    }

    private fun extractOdtText(el: Element): String = buildString {
        val children = el.childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            when (n.nodeType) {
                Node.TEXT_NODE -> append(n.textContent ?: "")
                Node.ELEMENT_NODE -> {
                    val child = n as Element
                    when (child.localName) {
                        "s" -> {
                            val count = child.getAttribute("text:c").toIntOrNull()?.coerceIn(1, 32) ?: 1
                            repeat(count) { append(' ') }
                        }
                        "tab" -> append("    ")
                        "line-break" -> append('\n')
                        else -> append(extractOdtText(child))
                    }
                }
            }
        }
    }

    private fun extractOdtImages(el: Element, entries: Map<String, ByteArray>): List<DocumentBlock.EmbeddedImage> {
        val images = mutableListOf<DocumentBlock.EmbeddedImage>()
        val nodes = el.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val item = nodes.item(i) as? Element ?: continue
            if (item.localName == "image") {
                val href = item.getAttribute("xlink:href")
                    .ifEmpty { item.getAttributeNS("http://www.w3.org/1999/xlink", "href") }
                    .removePrefix("./")
                val imgBytes = entries[href]
                if (imgBytes != null && imgBytes.isNotEmpty()) {
                    images.add(DocumentBlock.EmbeddedImage(imgBytes))
                }
            }
        }
        return images
    }
}

object XlsxParser {

    fun parse(bytes: ByteArray, title: String): RichDocument {
        val entries = readZipEntries(bytes)
        val sharedStrings = parseSharedStrings(entries["xl/sharedStrings.xml"])
        val sheetNames = parseSheetNames(entries["xl/workbook.xml"])
        val styles = parseNumberStyles(entries["xl/styles.xml"], entries["xl/workbook.xml"])

        val sheetEntries = entries.entries
            .filter { it.key.startsWith("xl/worksheets/sheet") && it.key.endsWith(".xml") }
            .sortedBy { entry ->
                entry.key.substringAfter("sheet").substringBefore(".xml").toIntOrNull() ?: Int.MAX_VALUE
            }

        val blocks = mutableListOf<DocumentBlock>()
        sheetEntries.forEachIndexed { idx, (_, sheetBytes) ->
            val rows = parseWorksheet(sheetBytes, sharedStrings, styles)
            if (rows.isNotEmpty()) {
                if (blocks.isNotEmpty()) blocks.add(DocumentBlock.PageBreak)
                val sheetTitle = sheetNames.getOrNull(idx) ?: "Feuille ${idx + 1}"
                blocks.add(DocumentBlock.Heading(2, listOf(TextRun(sheetTitle, bold = true))))
                blocks.add(DocumentBlock.Table(rows, hasHeaderRow = rows.size > 1))
            }
        }
        return RichDocument(title, blocks)
    }

    private fun parseSharedStrings(bytes: ByteArray?): List<String> {
        if (bytes == null) return emptyList()
        val result = mutableListOf<String>()
        runCatching {
            val doc = newSafeXmlBuilder().parse(ByteArrayInputStream(bytes))
            val siList = doc.getElementsByTagName("*")
            for (i in 0 until siList.length) {
                val el = siList.item(i) as? Element ?: continue
                if (el.localName == "si") {
                    result.add(el.textContent ?: "")
                }
            }
        }
        return result
    }

    private fun parseSheetNames(bytes: ByteArray?): List<String> {
        if (bytes == null) return emptyList()
        val names = mutableListOf<String>()
        runCatching {
            val doc = newSafeXmlBuilder().parse(ByteArrayInputStream(bytes))
            val list = doc.getElementsByTagName("*")
            for (i in 0 until list.length) {
                val el = list.item(i) as? Element ?: continue
                if (el.localName == "sheet") {
                    val name = el.getAttribute("name")
                    if (name.isNotEmpty()) names.add(name)
                }
            }
        }
        return names
    }

    /** Number format of each cell style (cellXfs index), so dates/percentages print like on screen. */
    private class NumberStyles(val xfFormatIds: List<Int>, val customFormats: Map<Int, String>, val date1904: Boolean) {
        fun format(raw: String, styleIndex: Int?): String {
            val value = raw.toDoubleOrNull() ?: return raw
            val fmtId = styleIndex?.let { xfFormatIds.getOrNull(it) } ?: 0
            return SpreadsheetFormat.format(value, SpreadsheetFormat.formatCode(fmtId, customFormats), date1904)
        }
    }

    private fun parseNumberStyles(stylesXml: ByteArray?, workbookXml: ByteArray?): NumberStyles {
        val xfIds = mutableListOf<Int>()
        val custom = mutableMapOf<Int, String>()
        runCatching {
            val doc = newSafeXmlBuilder().parse(ByteArrayInputStream(stylesXml ?: return@runCatching))
            findFirstByLocalName(doc.documentElement, "numFmts")?.let { numFmts ->
                val list = numFmts.childNodes
                for (i in 0 until list.length) {
                    val el = list.item(i) as? Element ?: continue
                    val id = el.getAttribute("numFmtId").toIntOrNull() ?: continue
                    custom[id] = el.getAttribute("formatCode")
                }
            }
            findFirstByLocalName(doc.documentElement, "cellXfs")?.let { cellXfs ->
                val list = cellXfs.childNodes
                for (i in 0 until list.length) {
                    val el = list.item(i) as? Element ?: continue
                    if (el.localName == "xf") xfIds.add(el.getAttribute("numFmtId").toIntOrNull() ?: 0)
                }
            }
        }
        val date1904 = runCatching {
            val doc = newSafeXmlBuilder().parse(ByteArrayInputStream(workbookXml ?: return@runCatching false))
            findFirstByLocalName(doc.documentElement, "workbookPr")?.getAttribute("date1904") in setOf("1", "true")
        }.getOrDefault(false)
        return NumberStyles(xfIds, custom, date1904)
    }

    private fun parseWorksheet(sheetBytes: ByteArray, sharedStrings: List<String>, styles: NumberStyles): List<List<String>> {
        val doc = newSafeXmlBuilder().parse(ByteArrayInputStream(sheetBytes))
        val sheetData = findFirstByLocalName(doc.documentElement, "sheetData") ?: return emptyList()
        val rawRows = mutableListOf<Map<Int, String>>()
        var maxCol = 0

        val rowNodes = sheetData.childNodes
        for (i in 0 until rowNodes.length) {
            val rn = rowNodes.item(i)
            if (rn.nodeType != Node.ELEMENT_NODE || (rn as Element).localName != "row") continue
            val rowMap = linkedMapOf<Int, String>()
            val cellNodes = rn.childNodes
            var fallbackCol = 0
            for (j in 0 until cellNodes.length) {
                val cn = cellNodes.item(j)
                if (cn.nodeType != Node.ELEMENT_NODE || (cn as Element).localName != "c") continue
                val ref = cn.getAttribute("r")
                val colIndex = parseColumnIndex(ref) ?: fallbackCol
                fallbackCol = colIndex + 1

                val cellType = cn.getAttribute("t")
                val valueText = when (cellType) {
                    "s" -> {
                        val idx = findDirectChild(cn, "v")?.textContent?.trim()?.toIntOrNull()
                        if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                    }
                    "inlineStr" -> findDirectChild(cn, "is")?.textContent ?: ""
                    "b" -> if (findDirectChild(cn, "v")?.textContent?.trim() == "1") "VRAI" else "FAUX"
                    "str", "e" -> findDirectChild(cn, "v")?.textContent?.trim() ?: ""
                    else -> findDirectChild(cn, "v")?.textContent?.trim()
                        ?.let { styles.format(it, cn.getAttribute("s").toIntOrNull()) } ?: ""
                }
                if (valueText.isNotEmpty()) {
                    rowMap[colIndex] = valueText
                    if (colIndex + 1 > maxCol) maxCol = colIndex + 1
                }
            }
            if (rowMap.isNotEmpty()) rawRows.add(rowMap)
        }

        if (maxCol == 0) return emptyList()
        // Cap columns to avoid extreme sparse sheets breaking table readability
        val cappedCols = minOf(maxCol, 12)
        return rawRows.map { rowMap ->
            (0 until cappedCols).map { col -> rowMap[col].orEmpty() }
        }
    }

    private fun parseColumnIndex(cellRef: String): Int? {
        val letters = cellRef.takeWhile { it.isLetter() }.uppercase()
        if (letters.isEmpty()) return null
        var col = 0
        for (ch in letters) {
            col = col * 26 + (ch - 'A' + 1)
        }
        return col - 1
    }
}

object RtfParser {

    private data class StyleState(
        var bold: Boolean = false,
        var italic: Boolean = false,
        var underline: Boolean = false,
        var skipGroup: Boolean = false
    )

    private val skipDestinations = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "object",
        "header", "footer", "headerl", "headerr", "footerl", "footerr",
        "themedata", "colorschememapping", "latentstyles", "datastore", "xmlnstbl"
    )

    fun parse(bytes: ByteArray, title: String): RichDocument {
        val src = String(bytes, Charset.forName("windows-1252"))
        val blocks = mutableListOf<DocumentBlock>()
        val runs = mutableListOf<TextRun>()
        val buffer = StringBuilder()
        val stack = ArrayDeque<StyleState>()
        var state = StyleState()

        fun flushBuffer() {
            if (buffer.isNotEmpty()) {
                runs.add(TextRun(buffer.toString(), bold = state.bold, italic = state.italic, underline = state.underline))
                buffer.clear()
            }
        }

        fun flushParagraph() {
            flushBuffer()
            if (runs.isNotEmpty()) {
                val merged = mergeAdjacentRuns(runs)
                runs.clear()
                if (merged.any { it.text.isNotBlank() }) {
                    blocks.add(DocumentBlock.Paragraph(merged))
                }
            }
        }

        var i = 0
        var ignorablePrefix = false
        while (i < src.length) {
            val ch = src[i]
            when (ch) {
                '{' -> {
                    flushBuffer()
                    stack.addLast(state.copy())
                    ignorablePrefix = false
                    i++
                }
                '}' -> {
                    flushBuffer()
                    if (stack.isNotEmpty()) state = stack.removeLast()
                    ignorablePrefix = false
                    i++
                }
                '\r', '\n' -> i++
                '\\' -> {
                    i++
                    if (i >= src.length) break
                    val next = src[i]
                    when {
                        next == '\\' || next == '{' || next == '}' -> {
                            if (!state.skipGroup) buffer.append(next)
                            i++
                        }
                        next == '~' -> {
                            if (!state.skipGroup) buffer.append(' ')
                            i++
                        }
                        next == '-' || next == '_' -> {
                            if (!state.skipGroup) buffer.append('-')
                            i++
                        }
                        next == '*' -> {
                            ignorablePrefix = true
                            state.skipGroup = true
                            i++
                        }
                        next == '\'' && i + 2 < src.length -> {
                            val hex = src.substring(i + 1, i + 3)
                            val byteVal = hex.toIntOrNull(16)
                            if (byteVal != null && !state.skipGroup) {
                                val decoded = String(byteArrayOf(byteVal.toByte()), Charset.forName("windows-1252"))
                                buffer.append(decoded)
                            }
                            i += 3
                        }
                        next.isLetter() -> {
                            val wordStart = i
                            while (i < src.length && src[i].isLetter()) i++
                            val word = src.substring(wordStart, i)
                            var param: Int? = null
                            if (i < src.length && (src[i] == '-' || src[i].isDigit())) {
                                val numStart = i
                                if (src[i] == '-') i++
                                while (i < src.length && src[i].isDigit()) i++
                                param = src.substring(numStart, i).toIntOrNull()
                            }
                            if (i < src.length && src[i] == ' ') i++

                            if (word in skipDestinations || ignorablePrefix) {
                                state.skipGroup = true
                            } else if (!state.skipGroup) {
                                when (word) {
                                    "par" -> flushParagraph()
                                    "line" -> buffer.append('\n')
                                    "tab" -> buffer.append("    ")
                                    "page" -> {
                                        flushParagraph()
                                        blocks.add(DocumentBlock.PageBreak)
                                    }
                                    "b" -> {
                                        flushBuffer()
                                        state.bold = (param != 0)
                                    }
                                    "i" -> {
                                        flushBuffer()
                                        state.italic = (param != 0)
                                    }
                                    "ul" -> {
                                        flushBuffer()
                                        state.underline = (param != 0)
                                    }
                                    "ulnone" -> {
                                        flushBuffer()
                                        state.underline = false
                                    }
                                    "u" -> {
                                        if (param != null) {
                                            val codePoint = if (param < 0) param + 65536 else param
                                            buffer.append(codePoint.toChar())
                                            // Skip replacement char (usually '?') following \uN
                                            if (i < src.length && src[i] != '\\' && src[i] != '{' && src[i] != '}') {
                                                i++
                                            }
                                        }
                                    }
                                }
                            }
                            ignorablePrefix = false
                        }
                        else -> i++
                    }
                }
                else -> {
                    if (!state.skipGroup) buffer.append(ch)
                    i++
                }
            }
        }
        flushParagraph()
        return RichDocument(title, blocks)
    }
}

object HtmlParser {

    private val stripBlockRegex = Regex("<(script|style|head)[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE)
    private val commentRegex = Regex("<!--[\\s\\S]*?-->")
    private val tagRegex = Regex("<(/?)([a-zA-Z0-9]+)([^>]*)>")

    fun parse(bytes: ByteArray, title: String): RichDocument {
        var html = decodeTextWithCharsetFallback(bytes)
        html = stripBlockRegex.replace(html, "")
        html = commentRegex.replace(html, "")

        val blocks = mutableListOf<DocumentBlock>()
        val runs = mutableListOf<TextRun>()
        var boldDepth = 0
        var italicDepth = 0
        var underlineDepth = 0
        var monoDepth = 0
        var currentHeading = 0
        var inListItem = false
        var listOrdered = false
        var listIndex = 0

        // Table tracking
        var inTable = false
        val tableRows = mutableListOf<MutableList<String>>()
        var currentRow: MutableList<String>? = null
        var inCell = false
        val cellBuffer = StringBuilder()

        fun flushRuns() {
            if (runs.isEmpty()) return
            val merged = mergeAdjacentRuns(runs)
            runs.clear()
            if (merged.all { it.text.isBlank() }) return
            when {
                currentHeading > 0 -> blocks.add(DocumentBlock.Heading(currentHeading, merged))
                inListItem -> blocks.add(DocumentBlock.ListItem(merged, ordered = listOrdered, index = listIndex))
                else -> blocks.add(DocumentBlock.Paragraph(merged))
            }
        }

        var lastIndex = 0
        for (match in tagRegex.findAll(html)) {
            val rawText = html.substring(lastIndex, match.range.first)
            if (rawText.isNotEmpty()) {
                val decoded = decodeHtmlEntities(rawText).replace(Regex("[\\t\\r\\n]+"), " ")
                if (inCell) {
                    cellBuffer.append(decoded)
                } else if (decoded.isNotBlank() || runs.isNotEmpty()) {
                    runs.add(
                        TextRun(
                            text = decoded,
                            bold = boldDepth > 0 || currentHeading > 0,
                            italic = italicDepth > 0,
                            underline = underlineDepth > 0,
                            monospace = monoDepth > 0
                        )
                    )
                }
            }
            lastIndex = match.range.last + 1

            val isClosing = match.groupValues[1] == "/"
            val tag = match.groupValues[2].lowercase()

            when (tag) {
                "b", "strong" -> boldDepth = (boldDepth + if (isClosing) -1 else 1).coerceAtLeast(0)
                "i", "em" -> italicDepth = (italicDepth + if (isClosing) -1 else 1).coerceAtLeast(0)
                "u" -> underlineDepth = (underlineDepth + if (isClosing) -1 else 1).coerceAtLeast(0)
                "code", "pre" -> monoDepth = (monoDepth + if (isClosing) -1 else 1).coerceAtLeast(0)
                "br" -> if (inCell) cellBuffer.append('\n') else runs.add(TextRun("\n"))
                "hr" -> {
                    flushRuns()
                    blocks.add(DocumentBlock.HorizontalRule)
                }
                "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    flushRuns()
                    currentHeading = if (isClosing) 0 else tag[1].digitToInt()
                }
                "p", "div", "section", "article", "blockquote" -> {
                    if (!inCell) flushRuns()
                }
                "ul" -> {
                    flushRuns()
                    if (!isClosing) {
                        listOrdered = false
                        listIndex = 0
                    }
                }
                "ol" -> {
                    flushRuns()
                    if (!isClosing) {
                        listOrdered = true
                        listIndex = 0
                    }
                }
                "li" -> {
                    flushRuns()
                    if (!isClosing) {
                        inListItem = true
                        listIndex++
                    } else {
                        inListItem = false
                    }
                }
                "table" -> {
                    flushRuns()
                    if (!isClosing) {
                        inTable = true
                        tableRows.clear()
                    } else {
                        inTable = false
                        if (tableRows.isNotEmpty()) {
                            blocks.add(DocumentBlock.Table(tableRows.map { it.toList() }, hasHeaderRow = tableRows.size > 1))
                        }
                        tableRows.clear()
                    }
                }
                "tr" -> if (inTable) {
                    if (!isClosing) {
                        currentRow = mutableListOf()
                    } else {
                        currentRow?.takeIf { it.isNotEmpty() }?.let { tableRows.add(it) }
                        currentRow = null
                    }
                }
                "td", "th" -> if (inTable) {
                    if (!isClosing) {
                        inCell = true
                        cellBuffer.clear()
                    } else {
                        inCell = false
                        currentRow?.add(cellBuffer.toString().trim())
                        cellBuffer.clear()
                    }
                }
            }
        }

        if (lastIndex < html.length) {
            val tail = decodeHtmlEntities(html.substring(lastIndex)).trim()
            if (tail.isNotEmpty()) runs.add(TextRun(tail))
        }
        flushRuns()
        return RichDocument(title, blocks)
    }

    private fun decodeHtmlEntities(text: String): String {
        val named = mapOf(
            "&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'",
            "&nbsp;" to " ", "&euro;" to "€", "&copy;" to "©", "&reg;" to "®", "&hellip;" to "…",
            "&laquo;" to "«", "&raquo;" to "»", "&ndash;" to "–", "&mdash;" to "—",
            "&eacute;" to "é", "&egrave;" to "è", "&ecirc;" to "ê", "&euml;" to "ë",
            "&agrave;" to "à", "&acirc;" to "â", "&ccedil;" to "ç",
            "&icirc;" to "î", "&iuml;" to "ï", "&ocirc;" to "ô", "&ouml;" to "ö",
            "&ugrave;" to "ù", "&ucirc;" to "û", "&uuml;" to "ü", "&oelig;" to "œ",
            "&Eacute;" to "É", "&Egrave;" to "È", "&Agrave;" to "À", "&Ccedil;" to "Ç"
        )
        var out = text
        for ((entity, replacement) in named) {
            if (out.contains(entity)) out = out.replace(entity, replacement)
        }
        out = Regex("&#(\\d+);").replace(out) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
        }
        out = Regex("&#x([0-9a-fA-F]+);").replace(out) { m ->
            m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
        }
        return out
    }
}

object CsvParser {

    fun parse(bytes: ByteArray, title: String): RichDocument {
        val text = decodeTextWithCharsetFallback(bytes)
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return RichDocument(title, emptyList())

        // Auto-detect ';' (standard in France for Excel CSV) vs ',' vs '\t'
        val sample = lines.take(5).joinToString("\n")
        val delimiter = listOf(';', ',', '\t').maxBy { ch -> sample.count { it == ch } }

        val rows = lines.map { parseCsvLine(it, delimiter) }
        val maxCols = rows.maxOfOrNull { it.size }?.coerceAtMost(12) ?: 0
        val normalized = rows.map { row ->
            (0 until maxCols).map { i -> row.getOrElse(i) { "" }.trim() }
        }
        return RichDocument(
            title = title,
            blocks = listOf(
                DocumentBlock.Heading(2, listOf(TextRun(title, bold = true))),
                DocumentBlock.Table(normalized, hasHeaderRow = normalized.size > 1)
            )
        )
    }

    private fun parseCsvLine(line: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        current.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == delimiter && !inQuotes -> {
                    result.add(current.toString())
                    current.clear()
                }
                else -> current.append(ch)
            }
            i++
        }
        result.add(current.toString())
        return result
    }
}

object PlainTextParser {

    fun parsePlain(bytes: ByteArray, title: String): RichDocument {
        val text = decodeTextWithCharsetFallback(bytes).replace("\r\n", "\n").replace("\r", "\n")
        val blocks = text.split("\n").map { line ->
            DocumentBlock.Paragraph(listOf(TextRun(line.ifEmpty { " " })))
        }
        return RichDocument(title, blocks)
    }

    fun parseMarkdown(bytes: ByteArray, title: String): RichDocument {
        val text = decodeTextWithCharsetFallback(bytes).replace("\r\n", "\n").replace("\r", "\n")
        val blocks = mutableListOf<DocumentBlock>()
        var orderedIndex = 0
        for (rawLine in text.lines()) {
            val trimmed = rawLine.trim()
            when {
                trimmed.isEmpty() -> {
                    orderedIndex = 0
                }
                trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                    orderedIndex = 0
                    blocks.add(DocumentBlock.HorizontalRule)
                }
                trimmed.startsWith("#") -> {
                    orderedIndex = 0
                    val level = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 6)
                    val content = trimmed.drop(level).trim()
                    if (content.isNotEmpty()) {
                        blocks.add(DocumentBlock.Heading(level, parseInlineMarkdown(content, forceBold = true)))
                    }
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    orderedIndex = 0
                    blocks.add(DocumentBlock.ListItem(parseInlineMarkdown(trimmed.drop(2)), ordered = false, index = 0))
                }
                Regex("^\\d+\\.\\s+.*").matches(trimmed) -> {
                    orderedIndex++
                    val content = trimmed.substringAfter(". ").trim()
                    blocks.add(DocumentBlock.ListItem(parseInlineMarkdown(content), ordered = true, index = orderedIndex))
                }
                else -> {
                    orderedIndex = 0
                    blocks.add(DocumentBlock.Paragraph(parseInlineMarkdown(trimmed)))
                }
            }
        }
        return RichDocument(title, blocks)
    }

    private fun parseInlineMarkdown(line: String, forceBold: Boolean = false): List<TextRun> {
        val runs = mutableListOf<TextRun>()
        val tokenRegex = Regex("(\\*\\*[^*]+\\*\\*|\\*[^*]+\\*|`[^`]+`)")
        var pos = 0
        for (m in tokenRegex.findAll(line)) {
            if (m.range.first > pos) {
                runs.add(TextRun(line.substring(pos, m.range.first), bold = forceBold))
            }
            val token = m.value
            when {
                token.startsWith("**") && token.endsWith("**") ->
                    runs.add(TextRun(token.substring(2, token.length - 2), bold = true))
                token.startsWith("*") && token.endsWith("*") ->
                    runs.add(TextRun(token.substring(1, token.length - 1), bold = forceBold, italic = true))
                token.startsWith("`") && token.endsWith("`") ->
                    runs.add(TextRun(token.substring(1, token.length - 1), bold = forceBold, monospace = true))
            }
            pos = m.range.last + 1
        }
        if (pos < line.length) {
            runs.add(TextRun(line.substring(pos), bold = forceBold))
        }
        return if (runs.isEmpty()) listOf(TextRun(line, bold = forceBold)) else runs
    }
}

internal fun findFirstByLocalName(root: Element, localName: String): Element? {
    if (root.localName == localName) return root
    val list = root.getElementsByTagName("*")
    for (i in 0 until list.length) {
        val el = list.item(i) as? Element ?: continue
        if (el.localName == localName) return el
    }
    return null
}

internal fun findDirectChild(parent: Element, localName: String): Element? {
    val children = parent.childNodes
    for (i in 0 until children.length) {
        val n = children.item(i)
        if (n.nodeType == Node.ELEMENT_NODE && (n as Element).localName == localName) {
            return n
        }
    }
    return null
}

private fun mergeAdjacentRuns(runs: List<TextRun>): List<TextRun> {
    if (runs.size <= 1) return runs.toList()
    val merged = mutableListOf<TextRun>()
    for (run in runs) {
        val last = merged.lastOrNull()
        if (last != null &&
            last.bold == run.bold &&
            last.italic == run.italic &&
            last.underline == run.underline &&
            last.monospace == run.monospace &&
            last.colorHex == run.colorHex
        ) {
            merged[merged.lastIndex] = last.copy(text = last.text + run.text)
        } else {
            merged.add(run)
        }
    }
    return merged
}
