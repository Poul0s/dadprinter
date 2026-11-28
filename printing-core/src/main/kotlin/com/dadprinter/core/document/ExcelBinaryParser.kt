package com.dadprinter.core.document

import com.dadprinter.core.model.DocumentBlock
import com.dadprinter.core.model.RichDocument
import com.dadprinter.core.model.TextRun

/**
 * Excel 97-2003 workbooks (.xls, BIFF8 [MS-XLS]): one heading + table per visible worksheet,
 * with the shared string table (including strings split across CONTINUE records), cached
 * formula results and number formats (dates, percentages) rendered like on screen.
 */
object ExcelBinaryParser {

    private const val BOF = 0x0809
    private const val EOF = 0x000A
    private const val FILEPASS = 0x002F
    private const val DATEMODE = 0x0022
    private const val FORMAT = 0x041E
    private const val XF = 0x00E0
    private const val BOUNDSHEET = 0x0085
    private const val SST = 0x00FC
    private const val CONTINUE = 0x003C
    private const val LABELSST = 0x00FD
    private const val LABEL = 0x0204
    private const val RSTRING = 0x00D6
    private const val NUMBER = 0x0203
    private const val RK = 0x027E
    private const val MULRK = 0x00BD
    private const val BOOLERR = 0x0205
    private const val FORMULA = 0x0006
    private const val STRING = 0x0207

    private const val MAX_COLUMNS = 12
    private const val MAX_ROWS = 5_000

    private class BiffRecord(val type: Int, val offset: Int, val length: Int)
    private class Sheet(val name: String, val offset: Int)

    fun parse(bytes: ByteArray, title: String): RichDocument {
        val cfb = CompoundFile.open(bytes)
        val stream = cfb.readStream("Workbook")
            ?: if (cfb.hasStream("Book")) {
                throw UnsupportedOperationException(
                    "Ce classeur Excel est trop ancien (Excel 95 ou antérieur). Ouvrez-le dans Excel ou LibreOffice " +
                        "et enregistrez-le en .xlsx ou en PDF pour l'imprimer."
                )
            } else {
                error("Missing Workbook stream")
            }
        val buf = CompoundFile.le(stream)

        fun recordAt(pos: Int): BiffRecord? {
            if (pos + 4 > stream.size) return null
            val len = buf.getShort(pos + 2).toInt() and 0xFFFF
            if (pos + 4 + len > stream.size) return null
            return BiffRecord(buf.getShort(pos).toInt() and 0xFFFF, pos + 4, len)
        }

        // ---- Workbook globals ----
        var date1904 = false
        val customFormats = mutableMapOf<Int, String>()
        val xfFormatIds = mutableListOf<Int>()
        val sheets = mutableListOf<Sheet>()
        var sst: List<String> = emptyList()
        var pos = 0
        var first = true
        while (true) {
            val rec = recordAt(pos) ?: break
            pos = rec.offset + rec.length
            if (first) {
                check(rec.type == BOF) { "Missing BOF" }
                if ((buf.getShort(rec.offset).toInt() and 0xFFFF) != 0x0600) {
                    throw UnsupportedOperationException(
                        "Ce classeur Excel est trop ancien (Excel 95 ou antérieur). Enregistrez-le en .xlsx ou en PDF pour l'imprimer."
                    )
                }
                first = false
                continue
            }
            when (rec.type) {
                FILEPASS -> throw PasswordProtectedDocumentException()
                DATEMODE -> date1904 = buf.getShort(rec.offset).toInt() != 0
                FORMAT -> {
                    val id = buf.getShort(rec.offset).toInt() and 0xFFFF
                    customFormats[id] = readUnicodeString(stream, rec.offset + 2, twoByteLength = true).first
                }
                XF -> xfFormatIds.add(buf.getShort(rec.offset + 2).toInt() and 0xFFFF)
                BOUNDSHEET -> {
                    val visible = stream[rec.offset + 4].toInt() and 0x03 == 0
                    val isWorksheet = stream[rec.offset + 5].toInt() == 0
                    if (visible && isWorksheet) {
                        sheets.add(Sheet(readUnicodeString(stream, rec.offset + 6, twoByteLength = false).first, buf.getInt(rec.offset)))
                    }
                }
                SST -> {
                    val segments = mutableListOf(stream.copyOfRange(rec.offset, rec.offset + rec.length))
                    while (true) {
                        val next = recordAt(pos) ?: break
                        if (next.type != CONTINUE) break
                        segments.add(stream.copyOfRange(next.offset, next.offset + next.length))
                        pos = next.offset + next.length
                    }
                    sst = readSharedStrings(segments)
                }
                EOF -> break
            }
        }

        fun formatNumber(value: Double, ixfe: Int): String {
            val fmtId = xfFormatIds.getOrNull(ixfe) ?: 0
            return SpreadsheetFormat.format(value, SpreadsheetFormat.formatCode(fmtId, customFormats), date1904)
        }

        // ---- Worksheets ----
        val blocks = mutableListOf<DocumentBlock>()
        for ((index, sheet) in sheets.withIndex()) {
            val cells = sortedMapOf<Int, MutableMap<Int, String>>()
            var maxCol = 0
            var pendingFormula: Pair<Int, Int>? = null
            fun put(row: Int, col: Int, value: String) {
                if (value.isEmpty() || col >= MAX_COLUMNS || row >= MAX_ROWS) return
                cells.getOrPut(row) { mutableMapOf() }[col] = value
                if (col + 1 > maxCol) maxCol = col + 1
            }

            var p = sheet.offset
            val bof = recordAt(p)
            if (bof == null || bof.type != BOF) continue
            p = bof.offset + bof.length
            while (true) {
                val rec = recordAt(p) ?: break
                p = rec.offset + rec.length
                val o = rec.offset
                when (rec.type) {
                    EOF -> break
                    LABELSST -> put(u16(buf, o), u16(buf, o + 2), sst.getOrNull(buf.getInt(o + 6)).orEmpty())
                    LABEL, RSTRING -> put(u16(buf, o), u16(buf, o + 2), readUnicodeString(stream, o + 6, twoByteLength = true).first)
                    NUMBER -> put(u16(buf, o), u16(buf, o + 2), formatNumber(buf.getDouble(o + 6), u16(buf, o + 4)))
                    RK -> put(u16(buf, o), u16(buf, o + 2), formatNumber(decodeRk(buf.getInt(o + 6)), u16(buf, o + 4)))
                    MULRK -> {
                        val row = u16(buf, o)
                        val firstCol = u16(buf, o + 2)
                        val count = (rec.length - 6) / 6
                        for (k in 0 until count) {
                            val e = o + 4 + k * 6
                            put(row, firstCol + k, formatNumber(decodeRk(buf.getInt(e + 2)), u16(buf, e)))
                        }
                    }
                    BOOLERR -> {
                        val v = stream[o + 6].toInt() and 0xFF
                        val text = if (stream[o + 7].toInt() != 0) errorText(v) else if (v != 0) "VRAI" else "FAUX"
                        put(u16(buf, o), u16(buf, o + 2), text)
                    }
                    FORMULA -> {
                        val row = u16(buf, o)
                        val col = u16(buf, o + 2)
                        val isSpecial = (stream[o + 12].toInt() and 0xFF) == 0xFF && (stream[o + 13].toInt() and 0xFF) == 0xFF
                        if (!isSpecial) {
                            put(row, col, formatNumber(buf.getDouble(o + 6), u16(buf, o + 4)))
                        } else when (stream[o + 6].toInt()) {
                            0 -> pendingFormula = row to col // text result is in the next STRING record
                            1 -> put(row, col, if (stream[o + 8].toInt() != 0) "VRAI" else "FAUX")
                            2 -> put(row, col, errorText(stream[o + 8].toInt() and 0xFF))
                        }
                    }
                    STRING -> pendingFormula?.let { (row, col) ->
                        put(row, col, readUnicodeString(stream, o, twoByteLength = true).first)
                        pendingFormula = null
                    }
                }
            }

            if (cells.isEmpty()) continue
            if (blocks.isNotEmpty()) blocks.add(DocumentBlock.PageBreak)
            blocks.add(DocumentBlock.Heading(2, listOf(TextRun(sheet.name.ifBlank { "Feuille ${index + 1}" }, bold = true))))
            val rows = cells.values.map { rowMap -> (0 until maxCol).map { rowMap[it].orEmpty() } }
            blocks.add(DocumentBlock.Table(rows, hasHeaderRow = rows.size > 1))
        }
        return RichDocument(title, blocks)
    }

    private fun u16(buf: java.nio.ByteBuffer, offset: Int): Int = buf.getShort(offset).toInt() and 0xFFFF

    private fun decodeRk(rk: Int): Double {
        val value = if (rk and 0x02 != 0) {
            (rk shr 2).toDouble()
        } else {
            java.lang.Double.longBitsToDouble((rk.toLong() and 0xFFFFFFFCL) shl 32)
        }
        return if (rk and 0x01 != 0) value / 100.0 else value
    }

    private fun errorText(code: Int): String = when (code) {
        0x00 -> "#NUL!"
        0x07 -> "#DIV/0!"
        0x0F -> "#VALEUR!"
        0x17 -> "#REF!"
        0x1D -> "#NOM?"
        0x24 -> "#NOMBRE!"
        0x2A -> "#N/A"
        else -> "#ERREUR"
    }

    /** XLUnicodeString (2-byte length) or ShortXLUnicodeString (1-byte length) inside one record. */
    private fun readUnicodeString(data: ByteArray, offset: Int, twoByteLength: Boolean): Pair<String, Int> {
        var p = offset
        val cch: Int
        if (twoByteLength) {
            cch = (data[p].toInt() and 0xFF) or ((data[p + 1].toInt() and 0xFF) shl 8)
            p += 2
        } else {
            cch = data[p].toInt() and 0xFF
            p += 1
        }
        val highByte = data[p++].toInt() and 0x01 != 0
        val byteLen = if (highByte) cch * 2 else cch
        val end = minOf(p + byteLen, data.size)
        val text = if (highByte) String(data, p, end - p, Charsets.UTF_16LE) else String(data, p, end - p, Charsets.ISO_8859_1)
        return text to end
    }

    /** SST strings, honouring CONTINUE boundaries (a split string restarts with a new flags byte). */
    private fun readSharedStrings(segments: List<ByteArray>): List<String> {
        val reader = SegmentReader(segments)
        reader.skip(4) // cstTotal
        val unique = reader.int32()
        val result = ArrayList<String>(unique.coerceIn(0, 100_000))
        repeat(unique.coerceAtMost(1_000_000)) {
            if (reader.exhausted()) return result
            val cch = reader.u16()
            val flags = reader.u8()
            val runs = if (flags and 0x08 != 0) reader.u16() else 0
            val ext = if (flags and 0x04 != 0) reader.int32() else 0
            result.add(reader.chars(cch, flags and 0x01 != 0))
            reader.skip(runs * 4)
            reader.skip(ext)
        }
        return result
    }

    private class SegmentReader(private val segments: List<ByteArray>) {
        private var seg = 0
        private var pos = 0

        fun exhausted(): Boolean {
            while (seg < segments.size && pos >= segments[seg].size) { seg++; pos = 0 }
            return seg >= segments.size
        }

        fun u8(): Int {
            check(!exhausted()) { "Truncated SST" }
            return segments[seg][pos++].toInt() and 0xFF
        }

        fun u16(): Int = u8() or (u8() shl 8)
        fun int32(): Int = u16() or (u16() shl 16)

        fun skip(count: Int) {
            var left = count
            while (left > 0 && !exhausted()) {
                val n = minOf(left, segments[seg].size - pos)
                pos += n
                left -= n
            }
        }

        fun chars(count: Int, startHighByte: Boolean): String {
            val sb = StringBuilder(count)
            var high = startHighByte
            var first = true
            while (sb.length < count) {
                if (!first) {
                    // The string continues in the next CONTINUE record, which starts with a fresh flags byte
                    check(!exhausted()) { "Truncated SST string" }
                    high = u8() and 0x01 != 0
                }
                first = false
                if (seg >= segments.size) break
                val data = segments[seg]
                while (sb.length < count && pos + (if (high) 1 else 0) < data.size) {
                    if (high) {
                        sb.append(((data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)).toChar())
                        pos += 2
                    } else {
                        sb.append((data[pos].toInt() and 0xFF).toChar())
                        pos += 1
                    }
                }
                if (sb.length < count) { seg++; pos = 0 }
            }
            return sb.toString()
        }
    }
}
