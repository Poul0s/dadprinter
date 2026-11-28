package com.dadprinter.core.detector

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentTypeDetectorTest {

    @Test
    fun `detects PDF even when MIME is octet-stream and extension missing`() {
        val bytes = "%PDF-1.7\n1 0 obj\n".toByteArray()
        assertEquals(
            DetectedDocumentType.PDF,
            DocumentTypeDetector.detect(bytes, fileNameHint = "document_sans_extension", mimeHint = "application/octet-stream")
        )
    }

    @Test
    fun `detects JPEG and PNG by magic bytes`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)
        assertEquals(DetectedDocumentType.JPEG, DocumentTypeDetector.detect(jpeg))
        assertEquals(DetectedDocumentType.PNG, DocumentTypeDetector.detect(png))
    }

    @Test
    fun `detects DOCX, ODT and XLSX from ZIP structure without relying on extension`() {
        val docx = createZip("word/document.xml" to "<w:document/>")
        val odt = createZip(
            "mimetype" to "application/vnd.oasis.opendocument.text",
            "content.xml" to "<office:document-content/>"
        )
        val xlsx = createZip("xl/workbook.xml" to "<workbook/>")

        assertEquals(DetectedDocumentType.DOCX, DocumentTypeDetector.detect(docx, fileNameHint = "file.bin", mimeHint = "*/*"))
        assertEquals(DetectedDocumentType.ODT, DocumentTypeDetector.detect(odt, fileNameHint = "file.bin", mimeHint = "*/*"))
        assertEquals(DetectedDocumentType.XLSX, DocumentTypeDetector.detect(xlsx, fileNameHint = "file.bin", mimeHint = "*/*"))
    }

    @Test
    fun `detects RTF, HTML, CSV, Markdown and plain text`() {
        assertEquals(
            DetectedDocumentType.RTF,
            DocumentTypeDetector.detect("{\\rtf1\\ansi Bonjour}".toByteArray())
        )
        assertEquals(
            DetectedDocumentType.HTML,
            DocumentTypeDetector.detect("<!DOCTYPE html><html><body><p>Test</p></body></html>".toByteArray())
        )
        assertEquals(
            DetectedDocumentType.CSV,
            DocumentTypeDetector.detect("Nom;Prénom;Ville\nDupont;Jean;Lyon".toByteArray(), fileNameHint = "liste.csv")
        )
        assertEquals(
            DetectedDocumentType.MARKDOWN,
            DocumentTypeDetector.detect("# Titre\n- Point 1".toByteArray(), fileNameHint = "notes.md")
        )
        assertEquals(
            DetectedDocumentType.PLAIN_TEXT,
            DocumentTypeDetector.detect("Bonjour papa, voici la liste de courses.".toByteArray())
        )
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
