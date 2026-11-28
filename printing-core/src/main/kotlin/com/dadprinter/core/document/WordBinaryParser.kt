package com.dadprinter.core.document

import com.dadprinter.core.model.DocumentBlock
import com.dadprinter.core.model.RichDocument
import com.dadprinter.core.model.TextRun
import java.nio.ByteBuffer

/**
 * Word 97-2003 binary documents (.doc, [MS-DOC]).
 *
 * Extracts the main document text through the piece table (CLX), drops field instructions,
 * and reads paragraph properties (PAPX FKPs) to rebuild tables (row ends are "table terminating
 * paragraphs"), headings (built-in style istd 1..9) and list items. Character formatting is not kept.
 */
object WordBinaryParser {

    private const val SPRM_P_F_PAGE_BREAK_BEFORE = 0x2407
    private const val SPRM_P_ILVL = 0x260A
    private const val SPRM_P_ILFO = 0x460B
    private const val SPRM_P_F_IN_TABLE = 0x2416
    private const val SPRM_P_F_TTP = 0x2417
    private const val SPRM_P_F_INNER_TTP = 0x244C
    private const val SPRM_P_ITAP = 0x6649
    private const val SPRM_T_DEF_TABLE = 0xD608
    private const val SPRM_P_CHG_TABS = 0xC615
    private const val NFIB_WORD97 = 0x00C1

    private val CP1252: CharArray = String(ByteArray(256) { it.toByte() }, charset("windows-1252")).toCharArray()

    private class Piece(val cpStart: Int, val cpEnd: Int, val fc: Int, val compressed: Boolean)

    private class ParaProps(
        val fcStart: Int,
        val fcEnd: Int,
        val istd: Int,
        val inTable: Boolean,
        val rowEnd: Boolean,
        val listLevel: Int?,
        val pageBreakBefore: Boolean = false
    )

    fun parse(bytes: ByteArray, title: String): RichDocument {
        val cfb = CompoundFile.open(bytes)
        val wordDoc = cfb.readStream("WordDocument") ?: error("Missing WordDocument stream")
        check(wordDoc.size >= 0x200) { "WordDocument stream too short" }
        val fib = CompoundFile.le(wordDoc)
        check((fib.getShort(0).toInt() and 0xFFFF) == 0xA5EC) { "Not a Word binary document" }
        if ((fib.getShort(2).toInt() and 0xFFFF) < NFIB_WORD97) {
            throw UnsupportedOperationException(
                "Ce document Word est trop ancien (Word 95 ou antérieur). Ouvrez-le dans Word ou LibreOffice " +
                    "et enregistrez-le en .docx ou en PDF pour l'imprimer."
            )
        }
        val flags = fib.getShort(0x0A).toInt() and 0xFFFF
        if (flags and 0x0100 != 0 || flags and 0x8000 != 0) throw PasswordProtectedDocumentException()
        val table = cfb.readStream(if (flags and 0x0200 != 0) "1Table" else "0Table")
            ?: error("Missing table stream")

        // FIB: FibBase(32) | csw | fibRgW | cslw | fibRgLw | cbRgFcLcb | fibRgFcLcb
        val csw = fib.getShort(32).toInt() and 0xFFFF
        val cslwOffset = 34 + csw * 2
        val cslw = fib.getShort(cslwOffset).toInt() and 0xFFFF
        val rgLw = cslwOffset + 2
        val ccpText = fib.getInt(rgLw + 3 * 4)
        val rgFcLcb = rgLw + cslw * 4 + 2
        fun fcLcb(index: Int): Pair<Int, Int> = fib.getInt(rgFcLcb + index * 8) to fib.getInt(rgFcLcb + index * 8 + 4)

        val (fcClx, lcbClx) = fcLcb(33)
        val pieces = readPieceTable(table, fcClx, lcbClx)
        val (text, fcs) = extractText(wordDoc, pieces, ccpText)
        val (fcBtePapx, lcbBtePapx) = fcLcb(13)
        val paraProps = runCatching { readParagraphProperties(wordDoc, table, fcBtePapx, lcbBtePapx) }
            .getOrDefault(emptyList())

        return RichDocument(title, buildBlocks(text, fcs, paraProps))
    }

    private fun readPieceTable(table: ByteArray, fcClx: Int, lcbClx: Int): List<Piece> {
        check(fcClx >= 0 && lcbClx > 0 && fcClx + lcbClx <= table.size) { "Invalid CLX" }
        val buf = CompoundFile.le(table)
        var pos = fcClx
        val end = fcClx + lcbClx
        while (pos < end) {
            when (table[pos].toInt()) {
                0x01 -> pos += 3 + (buf.getShort(pos + 1).toInt() and 0xFFFF) // Prc: skip grpprl
                0x02 -> {
                    val lcb = buf.getInt(pos + 1)
                    val plc = pos + 5
                    val n = (lcb - 4) / 12
                    check(n > 0 && plc + lcb <= table.size) { "Invalid PlcPcd" }
                    return (0 until n).map { i ->
                        val pcd = plc + (n + 1) * 4 + i * 8
                        val fcCompressed = buf.getInt(pcd + 2)
                        val compressed = fcCompressed and 0x40000000 != 0
                        val fc = fcCompressed and 0x3FFFFFFF
                        Piece(buf.getInt(plc + i * 4), buf.getInt(plc + (i + 1) * 4), if (compressed) fc / 2 else fc, compressed)
                    }
                }
                else -> error("Invalid CLX entry")
            }
        }
        error("No piece table")
    }

    /** Main-document text plus, for every character, its byte offset in the WordDocument stream. */
    private fun extractText(wordDoc: ByteArray, pieces: List<Piece>, ccpText: Int): Pair<String, IntArray> {
        val limit = ccpText.coerceAtLeast(0)
        val sb = StringBuilder(limit)
        val fcs = IntArray(limit)
        for (piece in pieces) {
            val from = maxOf(piece.cpStart, 0)
            val to = minOf(piece.cpEnd, limit)
            for (cp in from until to) {
                val k = cp - piece.cpStart
                if (piece.compressed) {
                    val off = piece.fc + k
                    if (off >= wordDoc.size) break
                    fcs[sb.length] = off
                    sb.append(CP1252[wordDoc[off].toInt() and 0xFF])
                } else {
                    val off = piece.fc + 2 * k
                    if (off + 1 >= wordDoc.size) break
                    fcs[sb.length] = off
                    sb.append(((wordDoc[off].toInt() and 0xFF) or ((wordDoc[off + 1].toInt() and 0xFF) shl 8)).toChar())
                }
            }
        }
        return sb.toString() to fcs.copyOf(sb.length)
    }

    private fun readParagraphProperties(wordDoc: ByteArray, table: ByteArray, fc: Int, lcb: Int): List<ParaProps> {
        if (lcb < 12 || fc < 0 || fc + lcb > table.size) return emptyList()
        val tbl = CompoundFile.le(table)
        val doc = CompoundFile.le(wordDoc)
        val n = (lcb - 4) / 8
        val result = mutableListOf<ParaProps>()
        for (i in 0 until n) {
            val pn = tbl.getInt(fc + (n + 1) * 4 + i * 4) and 0x3FFFFF
            val page = pn * 512
            if (page + 512 > wordDoc.size) continue
            val crun = wordDoc[page + 511].toInt() and 0xFF
            for (r in 0 until crun) {
                val fcStart = doc.getInt(page + r * 4)
                val fcEnd = doc.getInt(page + (r + 1) * 4)
                val bOffset = wordDoc[page + (crun + 1) * 4 + r * 13].toInt() and 0xFF
                result.add(
                    if (bOffset == 0) ParaProps(fcStart, fcEnd, 0, false, false, null)
                    else parsePapx(wordDoc, doc, page + bOffset * 2, fcStart, fcEnd)
                )
            }
        }
        return result.sortedBy { it.fcStart }
    }

    private fun parsePapx(wordDoc: ByteArray, doc: ByteBuffer, off: Int, fcStart: Int, fcEnd: Int): ParaProps {
        val cb = wordDoc[off].toInt() and 0xFF
        val (start, len) = if (cb != 0) (off + 1) to (2 * cb - 1) else (off + 2) to (2 * (wordDoc[off + 1].toInt() and 0xFF))
        val end = minOf(start + len, wordDoc.size)
        val istd = if (start + 2 <= end) doc.getShort(start).toInt() and 0xFFFF else 0
        var inTable = false
        var rowEnd = false
        var ilfo = 0
        var ilvl = 0
        var pageBreakBefore = false
        var p = start + 2
        while (p + 2 <= end) {
            val sprm = doc.getShort(p).toInt() and 0xFFFF
            p += 2
            val operand = p
            val size = when (sprm ushr 13) {
                0, 1 -> 1
                2, 4, 5 -> 2
                3 -> 4
                7 -> 3
                else -> when (sprm) {
                    SPRM_T_DEF_TABLE -> if (p + 2 <= end) (doc.getShort(p).toInt() and 0xFFFF) + 1 else end
                    SPRM_P_CHG_TABS -> (wordDoc[p].toInt() and 0xFF).let { if (it == 255) end else it + 1 }
                    else -> (wordDoc[p].toInt() and 0xFF) + 1
                }
            }
            if (operand + size > end) break
            when (sprm) {
                SPRM_P_F_IN_TABLE -> inTable = wordDoc[operand].toInt() != 0
                SPRM_P_F_TTP, SPRM_P_F_INNER_TTP -> if (wordDoc[operand].toInt() != 0) rowEnd = true
                SPRM_P_ITAP -> if (doc.getInt(operand) > 0) inTable = true
                SPRM_P_ILFO -> ilfo = doc.getShort(operand).toInt()
                SPRM_P_ILVL -> ilvl = wordDoc[operand].toInt() and 0xFF
                SPRM_P_F_PAGE_BREAK_BEFORE -> pageBreakBefore = wordDoc[operand].toInt() != 0
            }
            p = operand + size
        }
        return ParaProps(fcStart, fcEnd, istd, inTable || rowEnd, rowEnd, if (ilfo > 0) ilvl.coerceIn(0, 8) else null, pageBreakBefore)
    }

    private fun propsAt(props: List<ParaProps>, fc: Int): ParaProps? {
        var lo = 0
        var hi = props.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val p = props[mid]
            when {
                fc < p.fcStart -> hi = mid - 1
                fc >= p.fcEnd -> lo = mid + 1
                else -> return p
            }
        }
        return null
    }

    private fun buildBlocks(text: String, fcs: IntArray, props: List<ParaProps>): List<DocumentBlock> {
        val blocks = mutableListOf<DocumentBlock>()
        val paragraph = StringBuilder()
        val cell = StringBuilder()
        val row = mutableListOf<String>()
        val rows = mutableListOf<List<String>>()
        // Field nesting: true = instruction part (hidden), false = result part (visible)
        val fields = ArrayDeque<Boolean>()
        var listIndex = 0
        var lastMarkWasCell = false

        fun flushTable() {
            if (row.isNotEmpty()) {
                rows.add(row.toList())
                row.clear()
            }
            if (rows.isNotEmpty()) {
                blocks.add(DocumentBlock.Table(rows.toList(), hasHeaderRow = rows.size > 1))
                rows.clear()
            }
        }

        fun flushParagraph(p: ParaProps?) {
            val content = paragraph.toString().trim()
            paragraph.setLength(0)
            if (content.isEmpty()) return
            flushTable()
            // "Saut de page avant" is a paragraph property in Word, not a character
            if (p?.pageBreakBefore == true && blocks.isNotEmpty() && blocks.last() != DocumentBlock.PageBreak) {
                blocks.add(DocumentBlock.PageBreak)
            }
            val istd = p?.istd ?: 0
            when {
                istd in 1..9 -> {
                    listIndex = 0
                    blocks.add(DocumentBlock.Heading(minOf(istd, 4), listOf(TextRun(content, bold = true))))
                }
                p?.listLevel != null -> {
                    listIndex++
                    blocks.add(DocumentBlock.ListItem(listOf(TextRun(content)), ordered = false, index = listIndex, indentLevel = p.listLevel))
                }
                else -> {
                    listIndex = 0
                    blocks.add(DocumentBlock.Paragraph(listOf(TextRun(content))))
                }
            }
        }

        for (i in text.indices) {
            val ch = text[i]
            when (ch.code) {
                0x13 -> { fields.addLast(true); continue }
                0x14 -> { if (fields.isNotEmpty()) { fields.removeLast(); fields.addLast(false) }; continue }
                0x15 -> { if (fields.isNotEmpty()) fields.removeLast(); continue }
            }
            if (fields.any { it }) continue
            val wasCell = lastMarkWasCell
            lastMarkWasCell = false
            when (ch.code) {
                0x0D -> {
                    val p = propsAt(props, fcs[i])
                    if (p?.inTable == true) {
                        // Paragraph inside a table cell: keep it in the cell
                        if (cell.isNotEmpty()) cell.append('\n')
                        cell.append(paragraph.toString().trim())
                        paragraph.setLength(0)
                    } else {
                        flushParagraph(p)
                    }
                }
                0x07 -> {
                    val p = propsAt(props, fcs[i])
                    // Without paragraph properties, fall back to "two marks in a row = end of row"
                    val rowEnd = p?.rowEnd ?: wasCell
                    if (rowEnd) {
                        if (row.isNotEmpty()) rows.add(row.toList())
                        row.clear()
                        cell.setLength(0)
                        paragraph.setLength(0)
                    } else {
                        if (cell.isNotEmpty() && paragraph.isNotEmpty()) cell.append('\n')
                        cell.append(paragraph.toString().trim())
                        paragraph.setLength(0)
                        row.add(cell.toString().trim())
                        cell.setLength(0)
                        lastMarkWasCell = true
                    }
                }
                0x0C -> {
                    flushParagraph(propsAt(props, fcs[i]))
                    flushTable()
                    if (blocks.isNotEmpty() && blocks.last() != DocumentBlock.PageBreak) blocks.add(DocumentBlock.PageBreak)
                }
                0x0B -> paragraph.append('\n')
                0x09 -> paragraph.append('\t')
                0x1E -> paragraph.append('-')
                0x1F -> Unit
                else -> if (ch.code >= 0x20) paragraph.append(ch)
            }
        }
        flushParagraph(null)
        flushTable()
        while (blocks.lastOrNull() == DocumentBlock.PageBreak) blocks.removeAt(blocks.lastIndex)
        return blocks
    }
}
