package com.dadprinter.core.document

import com.dadprinter.core.detector.DetectedDocumentType
import com.dadprinter.core.detector.DocumentTypeDetector
import com.dadprinter.core.model.DocumentBlock
import com.dadprinter.core.model.RichDocument
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Fixtures in src/test/resources/fixtures were produced by LibreOffice from known sources with its
 * "MS Word 97", "MS Excel 97", "MS PowerPoint 97" and OOXML export filters.
 */
class LegacyOfficeParsersTest {

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fixtures/$name")) { "missing fixture $name" }.readBytes()

    private fun dump(doc: RichDocument): List<String> = buildList {
        for (b in doc.blocks) {
            when (b) {
                is DocumentBlock.Heading -> add("H${b.level}: ${b.runs.joinToString("") { it.text }}")
                is DocumentBlock.Paragraph -> add("P: ${b.runs.joinToString("") { it.text }}")
                is DocumentBlock.ListItem -> add("LI${b.indentLevel}: ${b.runs.joinToString("") { it.text }}")
                is DocumentBlock.Table -> b.rows.forEach { add("ROW: " + it.joinToString(" | ")) }
                is DocumentBlock.EmbeddedImage -> add("IMG")
                DocumentBlock.HorizontalRule -> add("HR")
                DocumentBlock.PageBreak -> add("BREAK")
            }
        }
    }

    @Test
    fun `legacy and pptx files are detected by content even with a misleading name and mime`() {
        val expected = mapOf(
            "lettre.doc" to DetectedDocumentType.DOC,
            "classeur.xls" to DetectedDocumentType.XLS,
            "classeur.xlsx" to DetectedDocumentType.XLSX,
            "diapo.ppt" to DetectedDocumentType.PPT,
            "diapo.pptx" to DetectedDocumentType.PPTX
        )
        for ((name, type) in expected) {
            assertEquals(type, DocumentTypeDetector.detect(fixture(name), "piece-jointe.bin", "application/octet-stream"), name)
        }
    }

    @Test
    fun `word 97 doc keeps headings, accents, tables with empty cells, lists and page breaks`() {
        val lines = dump(OfficeDocumentParser.parse(fixture("lettre.doc"), DetectedDocumentType.DOC, "lettre.doc"))
        assertEquals(
            listOf(
                "H1: Courrier à la mairie",
                "P: Madame, Monsieur, l'élève Benoît Garçon (cœur vaillant) doit régler 15 € — « merci ».",
                "P: Deuxième paragraphe avec du texte en gras et une suite normale.",
                "ROW: Nom | Prénom | Ville",
                "ROW: Dupont |  | Lyon",
                "ROW: Martin | Zoé | Nîmes",
                "P: Paragraphe après le tableau.",
                "BREAK",
                "H2: Deuxième page",
                "LI0: Premier point",
                "LI0: Second point",
                "P: Fin du document."
            ),
            lines
        )
    }

    private fun assertWorkbook(lines: List<String>) {
        assertEquals(
            listOf(
                "H2: Budget",
                "ROW: Libellé | Montant | Échéance | Part",
                "ROW: Électricité | 85,5 | 28/11/2026 | 12,5 %",
                "ROW: Loyer | 1200 | 05/12/2026 | 50,0 %",
                "ROW: Assurance | 5,25 | 15/01/2027 | 4,0 %",
                "ROW: Total | 1290,75 |  | ",
                "BREAK",
                "H2: Contacts",
                "ROW: Nom | Téléphone",
                "ROW: Zoé Martin | 06 12 34 56 78",
                "ROW: Benoît | 42",
                "BREAK",
                "H2: Beaucoup"
            ),
            lines.take(13)
        )
        // 700 unique strings: the shared string table spans several CONTINUE records in .xls
        val many = lines.drop(13)
        assertEquals(700, many.size)
        many.forEachIndexed { i, line ->
            assertEquals("ROW: Ligne unique numéro ${"%04d".format(i)} — texte accentué éàü | $i", line)
        }
    }

    @Test
    fun `excel 97 xls reads every sheet, shared strings across CONTINUE, dates and percentages`() {
        assertWorkbook(dump(OfficeDocumentParser.parse(fixture("classeur.xls"), DetectedDocumentType.XLS, "classeur.xls")))
    }

    @Test
    fun `xlsx prints dates and percentages like the xls version`() {
        assertWorkbook(dump(OfficeDocumentParser.parse(fixture("classeur.xlsx"), DetectedDocumentType.XLSX, "classeur.xlsx")))
    }

    @Test
    fun `pptx gives one page per slide with title, bullets and free text boxes`() {
        assertEquals(
            listOf(
                "H1: Réunion de famille",
                "LI0: Repas à 12h chez Zoé",
                "LI0: Apporter le gâteau",
                "P: Zone de texte libre : 15 €",
                "BREAK",
                "H1: Deuxième diapositive",
                "LI0: Merci à tous !"
            ),
            dump(OfficeDocumentParser.parse(fixture("diapo.pptx"), DetectedDocumentType.PPTX, "diapo.pptx"))
        )
    }

    @Test
    fun `powerpoint 97 ppt follows the live edit chain and reads slide text in drawing order`() {
        // LibreOffice exports the 2nd slide's title as a plain text box (TextHeaderAtom type "other")
        assertEquals(
            listOf(
                "H1: Réunion de famille",
                "LI0: Repas à 12h chez Zoé",
                "LI0: Apporter le gâteau",
                "P: Zone de texte libre : 15 €",
                "BREAK",
                "H1: Diapositive 2",
                "P: Deuxième diapositive",
                "P: Merci à tous !"
            ),
            dump(OfficeDocumentParser.parse(fixture("diapo.ppt"), DetectedDocumentType.PPT, "diapo.ppt"))
        )
    }

    @Test
    fun `password protected word document gives a clear message`() {
        val bytes = fixture("lettre.doc").copyOf()
        // Set FibBase.fEncrypted (bit 0x0100 of the flags word at offset 0x0A of the WordDocument stream)
        val fib = (bytes.indices step 512).first { i ->
            i + 1 < bytes.size && bytes[i] == 0xEC.toByte() && bytes[i + 1] == 0xA5.toByte()
        }
        bytes[fib + 0x0B] = (bytes[fib + 0x0B].toInt() or 0x01).toByte()
        val error = assertThrows(PasswordProtectedDocumentException::class.java) {
            OfficeDocumentParser.parse(bytes, DetectedDocumentType.DOC, "secret.doc")
        }
        assertTrue(error.message!!.contains("mot de passe"))
    }

    @Test
    fun `spreadsheet values are formatted for French readers`() {
        val nnbsp = ' '
        assertEquals("28/11/2026", SpreadsheetFormat.format(46354.0, "dd/mm/yyyy"))
        assertEquals("28/11/2026", SpreadsheetFormat.format(44892.0, "dd/mm/yyyy", date1904 = true))
        assertEquals("01/03/1900", SpreadsheetFormat.format(61.0, SpreadsheetFormat.formatCode(14, emptyMap())))
        assertEquals("28/11/2026 14:30", SpreadsheetFormat.format(46354.0 + 14.5 / 24, "dd/mm/yyyy hh:mm"))
        assertEquals("14:30", SpreadsheetFormat.format(14.5 / 24, "[h]:mm"))
        assertEquals("12,5 %", SpreadsheetFormat.format(0.125, "0.0%"))
        assertEquals("1${nnbsp}290,75 €", SpreadsheetFormat.format(1290.75, "#,##0.00\\ [\$€-40C]"))
        assertEquals("-3,5", SpreadsheetFormat.format(-3.5, null))
        assertEquals("0,1", SpreadsheetFormat.format(0.1 + 0.2 - 0.2, "General"))
        assertEquals("123456789", SpreadsheetFormat.format(123456789.0, null))
        assertEquals("42", SpreadsheetFormat.format(42.0, "0"))
    }
}
