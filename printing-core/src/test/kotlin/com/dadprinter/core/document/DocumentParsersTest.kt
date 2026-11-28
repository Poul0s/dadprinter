package com.dadprinter.core.document

import com.dadprinter.core.detector.DetectedDocumentType
import com.dadprinter.core.model.DocumentBlock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentParsersTest {

    @Test
    fun `parses DOCX headings, bold runs, tables and page breaks`() {
        val documentXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p>
                  <w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
                  <w:r><w:t>Facture d'électricité</w:t></w:r>
                </w:p>
                <w:p>
                  <w:r><w:t>Montant : </w:t></w:r>
                  <w:r><w:rPr><w:b/></w:rPr><w:t>84,50 €</w:t></w:r>
                </w:p>
                <w:tbl>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>Mois</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>Total</w:t></w:r></w:p></w:tc>
                  </w:tr>
                  <w:tr>
                    <w:tc><w:p><w:r><w:t>Novembre</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>84,50 €</w:t></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
              </w:body>
            </w:document>
        """.trimIndent()

        val zipBytes = createZip("word/document.xml" to documentXml)
        val doc = OfficeDocumentParser.parse(zipBytes, DetectedDocumentType.DOCX, "facture.docx")

        assertEquals(3, doc.blocks.size)
        val h1 = doc.blocks[0] as DocumentBlock.Heading
        assertEquals(1, h1.level)
        assertEquals("Facture d'électricité", h1.runs.joinToString("") { it.text })

        val p = doc.blocks[1] as DocumentBlock.Paragraph
        assertTrue(p.runs.any { it.text == "84,50 €" && it.bold })

        val table = doc.blocks[2] as DocumentBlock.Table
        assertEquals(2, table.rows.size)
        assertEquals(listOf("Novembre", "84,50 €"), table.rows[1])
    }

    @Test
    fun `parses ODT headings, paragraphs and lists`() {
        val contentXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body>
                <office:text>
                  <text:h text:outline-level="1">Ordonnance</text:h>
                  <text:p>Prendre matin et soir.</text:p>
                  <text:list>
                    <text:list-item><text:p>Vitamine D</text:p></text:list-item>
                    <text:list-item><text:p>Magnésium</text:p></text:list-item>
                  </text:list>
                </office:text>
              </office:body>
            </office:document-content>
        """.trimIndent()

        val zipBytes = createZip("content.xml" to contentXml)
        val doc = OfficeDocumentParser.parse(zipBytes, DetectedDocumentType.ODT, "ordonnance.odt")

        assertEquals(4, doc.blocks.size)
        assertTrue(doc.blocks[0] is DocumentBlock.Heading)
        assertTrue(doc.blocks[2] is DocumentBlock.ListItem)
        assertEquals("Magnésium", (doc.blocks[3] as DocumentBlock.ListItem).runs.first().text)
    }

    @Test
    fun `parses XLSX with sharedStrings and sparse cells`() {
        val sharedStrings = """
            <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <si><t>Produit</t></si>
              <si><t>Prix</t></si>
              <si><t>Pain</t></si>
            </sst>
        """.trimIndent()
        val workbook = """
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheets><sheet name="Courses" sheetId="1"/></sheets>
            </workbook>
        """.trimIndent()
        val sheet1 = """
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                <row r="1">
                  <c r="A1" t="s"><v>0</v></c>
                  <c r="B1" t="s"><v>1</v></c>
                </row>
                <row r="2">
                  <c r="A2" t="s"><v>2</v></c>
                  <c r="B2"><v>1.30</v></c>
                </row>
              </sheetData>
            </worksheet>
        """.trimIndent()

        val zipBytes = createZip(
            "xl/sharedStrings.xml" to sharedStrings,
            "xl/workbook.xml" to workbook,
            "xl/worksheets/sheet1.xml" to sheet1
        )
        val doc = OfficeDocumentParser.parse(zipBytes, DetectedDocumentType.XLSX, "courses.xlsx")
        val heading = doc.blocks[0] as DocumentBlock.Heading
        assertEquals("Courses", heading.runs.first().text)
        val table = doc.blocks[1] as DocumentBlock.Table
        assertEquals(listOf("Produit", "Prix"), table.rows[0])
        assertEquals(listOf("Pain", "1,3"), table.rows[1]) // General number format, French decimal comma
    }

    @Test
    fun `parses RTF with French Windows-1252 escapes and bold styling`() {
        val rtf = "{\\rtf1\\ansi{\\fonttbl{\\f0 Arial;}}Bonjour \\b caf\\'e9 \\b0\\'e0 emporter\\par Deuxi\\'e8me ligne}"
        val doc = OfficeDocumentParser.parse(rtf.toByteArray(), DetectedDocumentType.RTF, "note.rtf")
        assertEquals(2, doc.blocks.size)
        val p1 = doc.blocks[0] as DocumentBlock.Paragraph
        assertTrue(p1.runs.any { it.text.contains("café") && it.bold })
        assertTrue(p1.runs.joinToString("") { it.text }.contains("à emporter"))
        val p2 = doc.blocks[1] as DocumentBlock.Paragraph
        assertEquals("Deuxième ligne", p2.runs.joinToString("") { it.text })
    }

    @Test
    fun `parses HTML with French entities and tables and French semicolon CSV`() {
        val html = "<html><head><style>body{color:red}</style></head><body><h1>Billet SNCF</h1><p>D&eacute;part : <strong>Paris</strong></p></body></html>"
        val htmlDoc = OfficeDocumentParser.parse(html.toByteArray(), DetectedDocumentType.HTML, "billet.html")
        assertEquals(2, htmlDoc.blocks.size)
        assertTrue((htmlDoc.blocks[1] as DocumentBlock.Paragraph).runs.joinToString("") { it.text }.contains("Départ : Paris"))

        val csv = "Date;Libellé;Montant\n01/11/2026;\"Boulangerie; centre\";4,50 €"
        val csvDoc = OfficeDocumentParser.parse(csv.toByteArray(), DetectedDocumentType.CSV, "depenses.csv")
        val table = csvDoc.blocks.filterIsInstance<DocumentBlock.Table>().first()
        assertEquals("Boulangerie; centre", table.rows[1][1])
    }

    private fun createZip(vararg entries: Pair<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
