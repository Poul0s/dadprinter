package com.dadprinter.core.document

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Renders spreadsheet numbers the way a French user expects to read them on paper:
 * dates as 28/11/2026 instead of the raw serial 46354, "12,5 %", "1 290,75 €", decimal comma.
 * Shared by the .xls and .xlsx parsers.
 */
object SpreadsheetFormat {

    private val DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy")
    private val DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
    private val TIME = DateTimeFormatter.ofPattern("HH:mm")

    /** Built-in number formats (ECMA-376 / BIFF8 share the same ids) that matter for display. */
    private val BUILTIN = mapOf(
        1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00",
        9 to "0%", 10 to "0.00%", 11 to "0.00E+00",
        14 to "dd/mm/yyyy", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy",
        18 to "h:mm AM/PM", 19 to "h:mm:ss AM/PM", 20 to "h:mm", 21 to "h:mm:ss", 22 to "dd/mm/yyyy h:mm",
        37 to "#,##0", 38 to "#,##0", 39 to "#,##0.00", 40 to "#,##0.00",
        45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mm:ss.0"
    )

    fun formatCode(numFmtId: Int, customFormats: Map<Int, String>): String? =
        customFormats[numFmtId] ?: BUILTIN[numFmtId]

    fun format(value: Double, formatCode: String?, date1904: Boolean = false): String {
        if (value.isNaN() || value.isInfinite()) return ""
        val code = formatCode?.let { stripLiterals(firstSection(it)) }.orEmpty()
        val lower = code.lowercase()
        val hasDate = 'y' in lower || 'd' in lower
        val hasTime = 'h' in lower || 's' in lower
        if (hasDate || hasTime) {
            toDateTime(value, date1904)?.let { dt ->
                return when {
                    hasDate && hasTime -> dt.format(DATE_TIME)
                    hasDate -> dt.format(DATE)
                    else -> dt.format(TIME)
                }
            }
        }
        if ('%' in code) return number(value * 100, decimalsOf(code), grouping = false) + " %"
        val suffix = if ('€' in (formatCode ?: "")) " €" else ""
        val decimals = if (code.isBlank() || code.equals("general", true)) null else decimalsOf(code)
        return number(value, decimals, grouping = code.contains("#,##") || code.contains("# ##")) + suffix
    }

    private fun firstSection(code: String): String = buildString {
        var inQuote = false
        for (ch in code) {
            if (ch == '"') inQuote = !inQuote
            if (ch == ';' && !inQuote) break
            append(ch)
        }
    }

    /** Removes quoted text, escaped characters and [..] blocks (colors, locales, elapsed time). */
    private fun stripLiterals(code: String): String = buildString {
        var i = 0
        while (i < code.length) {
            when (val ch = code[i]) {
                '"' -> { i = code.indexOf('"', i + 1).let { if (it < 0) code.length else it } }
                '\\', '_', '*' -> i++
                '[' -> {
                    val close = code.indexOf(']', i + 1)
                    val inner = if (close > i) code.substring(i + 1, close) else ""
                    if (inner.isNotEmpty() && inner.all { it.lowercaseChar() in "hms" }) append(inner) // [h]
                    i = if (close < 0) code.length else close
                }
                else -> append(ch)
            }
            i++
        }
    }

    private fun decimalsOf(code: String): Int? {
        val dot = code.indexOf('.')
        if (dot < 0) return if (code.any { it == '0' || it == '#' }) 0 else null
        return code.substring(dot + 1).takeWhile { it == '0' || it == '#' }.length
    }

    private fun number(value: Double, decimals: Int?, grouping: Boolean): String {
        var bd = BigDecimal(value)
        bd = if (decimals != null) {
            bd.setScale(decimals, RoundingMode.HALF_UP)
        } else {
            bd.round(MathContext(12, RoundingMode.HALF_UP)).stripTrailingZeros()
                .let { if (it.scale() < 0) it.setScale(0) else it }
        }
        val plain = bd.toPlainString()
        val negative = plain.startsWith("-")
        val digits = plain.removePrefix("-")
        val intPart = digits.substringBefore('.')
        val fracPart = digits.substringAfter('.', "")
        val groupedInt = if (grouping && intPart.length > 3) {
            intPart.reversed().chunked(3).joinToString(" ").reversed()
        } else {
            intPart
        }
        return (if (negative && digits.any { it in '1'..'9' }) "-" else "") +
            groupedInt + if (fracPart.isNotEmpty()) ",$fracPart" else ""
    }

    private fun toDateTime(serial: Double, date1904: Boolean): LocalDateTime? {
        if (serial < 0 || serial > 2_958_465) return null // after 31/12/9999
        val days = Math.floor(serial).toLong()
        val base = when {
            date1904 -> LocalDate.of(1904, 1, 1)
            days < 60 -> LocalDate.of(1899, 12, 31) // Excel's fictitious 29/02/1900
            else -> LocalDate.of(1899, 12, 30)
        }
        val seconds = Math.round((serial - days) * 86_400.0)
        return base.plusDays(days).atStartOfDay().plusSeconds(seconds)
    }
}
