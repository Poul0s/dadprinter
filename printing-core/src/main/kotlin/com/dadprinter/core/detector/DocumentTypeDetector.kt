package com.dadprinter.core.detector

import com.dadprinter.core.document.CompoundFile
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream

enum class DetectedDocumentType(
    val displayNameFr: String,
    val isImage: Boolean = false,
    val isRichOfficeOrText: Boolean = false
) {
    PDF("Document PDF"),
    JPEG("Photo JPEG", isImage = true),
    PNG("Image PNG", isImage = true),
    WEBP("Image WebP", isImage = true),
    GIF("Image GIF", isImage = true),
    BMP("Image BMP", isImage = true),
    HEIC("Photo HEIC", isImage = true),
    DOCX("Document Word (.docx)", isRichOfficeOrText = true),
    ODT("Document LibreOffice (.odt)", isRichOfficeOrText = true),
    XLSX("Tableur Excel (.xlsx)", isRichOfficeOrText = true),
    RTF("Document RTF", isRichOfficeOrText = true),
    HTML("Page Web (HTML)", isRichOfficeOrText = true),
    CSV("Tableau CSV", isRichOfficeOrText = true),
    MARKDOWN("Document Markdown", isRichOfficeOrText = true),
    PLAIN_TEXT("Fichier texte", isRichOfficeOrText = true),
    DOC("Document Word 97-2003 (.doc)", isRichOfficeOrText = true),
    XLS("Tableur Excel 97-2003 (.xls)", isRichOfficeOrText = true),
    PPT("Présentation PowerPoint 97-2003 (.ppt)", isRichOfficeOrText = true),
    PPTX("Présentation PowerPoint (.pptx)", isRichOfficeOrText = true),
    PASSWORD_PROTECTED("Document protégé par mot de passe", isRichOfficeOrText = true),
    UNKNOWN("Format non reconnu")
}

object DocumentTypeDetector {

    fun detect(file: File, fileNameHint: String? = null, mimeHint: String? = null): DetectedDocumentType {
        if (!file.exists() || file.length() == 0L) return DetectedDocumentType.UNKNOWN
        val headSize = minOf(file.length(), 4096L).toInt()
        val head = ByteArray(headSize)
        file.inputStream().use { input ->
            var offset = 0
            while (offset < headSize) {
                val read = input.read(head, offset, headSize - offset)
                if (read <= 0) break
                offset += read
            }
        }
        val effectiveName = fileNameHint ?: file.name
        if (isZipHeader(head)) {
            val zipType = detectZipContainer(file)
            if (zipType != null) return zipType
        }
        if (isCompoundFileHeader(head) && file.length() <= MAX_COMPOUND_FILE_BYTES) {
            val oleType = detectCompoundFile(file.readBytes())
            if (oleType != null) return oleType
        }
        return detectFromBytes(head, effectiveName, mimeHint)
    }

    fun detect(bytes: ByteArray, fileNameHint: String? = null, mimeHint: String? = null): DetectedDocumentType {
        if (bytes.isEmpty()) return DetectedDocumentType.UNKNOWN
        if (isZipHeader(bytes)) {
            val zipType = detectZipContainer(bytes)
            if (zipType != null) return zipType
        }
        if (isCompoundFileHeader(bytes)) {
            val oleType = detectCompoundFile(bytes)
            if (oleType != null) return oleType
        }
        return detectFromBytes(bytes, fileNameHint, mimeHint)
    }

    private const val MAX_COMPOUND_FILE_BYTES = 128L * 1024 * 1024

    private fun isCompoundFileHeader(bytes: ByteArray): Boolean =
        bytes.size >= 8 && bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte() &&
            bytes[2] == 0x11.toByte() && bytes[3] == 0xE0.toByte() &&
            bytes[4] == 0xA1.toByte() && bytes[5] == 0xB1.toByte() &&
            bytes[6] == 0x1A.toByte() && bytes[7] == 0xE1.toByte()

    /** Legacy Office files (and password-protected .docx/.xlsx/.pptx) are OLE2 compound files. */
    private fun detectCompoundFile(bytes: ByteArray): DetectedDocumentType? = runCatching {
        val names = CompoundFile.open(bytes).rootStreamNames.map { it.lowercase() }.toSet()
        when {
            "encryptedpackage" in names -> DetectedDocumentType.PASSWORD_PROTECTED
            "worddocument" in names -> DetectedDocumentType.DOC
            "workbook" in names || "book" in names -> DetectedDocumentType.XLS
            "powerpoint document" in names -> DetectedDocumentType.PPT
            else -> null
        }
    }.getOrNull()

    private fun detectFromBytes(bytes: ByteArray, fileNameHint: String?, mimeHint: String?): DetectedDocumentType {
        // 1. Magic bytes for binary formats (always authoritative over MIME/extension!)
        if (startsWithAscii(bytes, "%PDF-")) return DetectedDocumentType.PDF
        // Some malformed PDFs have leading whitespace/BOM before %PDF-
        val prefixAscii = String(bytes, 0, minOf(bytes.size, 64), Charsets.ISO_8859_1)
        if (prefixAscii.contains("%PDF-")) return DetectedDocumentType.PDF

        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return DetectedDocumentType.JPEG
        }
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
        ) {
            return DetectedDocumentType.PNG
        }
        if (bytes.size >= 12 && startsWithAscii(bytes, "RIFF") &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) {
            return DetectedDocumentType.WEBP
        }
        if (startsWithAscii(bytes, "GIF87a") || startsWithAscii(bytes, "GIF89a")) {
            return DetectedDocumentType.GIF
        }
        if (bytes.size >= 2 && bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()) {
            return DetectedDocumentType.BMP
        }
        if (bytes.size >= 12 &&
            bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) {
            val brand = String(bytes, 8, 4, Charsets.US_ASCII).lowercase()
            if (brand in setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1", "avif")) {
                return DetectedDocumentType.HEIC
            }
        }
        if (prefixAscii.trimStart().startsWith("{\\rtf", ignoreCase = true)) {
            return DetectedDocumentType.RTF
        }

        // 2. Check if text-like (no NUL bytes in sample)
        val ext = fileNameHint?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val mime = mimeHint?.lowercase().orEmpty()

        val sampleLen = minOf(bytes.size, 2048)
        val hasNul = (0 until sampleLen).any { bytes[it] == 0.toByte() }
        if (!hasNul) {
            val textHead = String(bytes, 0, sampleLen, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            val lowerHead = textHead.lowercase()
            if (ext in setOf("html", "htm") || mime == "text/html" ||
                lowerHead.startsWith("<!doctype html") ||
                lowerHead.startsWith("<html") ||
                (lowerHead.contains("<body") && lowerHead.contains("</body>"))
            ) {
                return DetectedDocumentType.HTML
            }
            if (ext == "csv" || mime == "text/csv" || mime == "text/comma-separated-values") {
                return DetectedDocumentType.CSV
            }
            if (ext in setOf("md", "markdown") || mime == "text/markdown") {
                return DetectedDocumentType.MARKDOWN
            }
            if (ext in setOf("txt", "log", "json", "xml", "eml") || mime.startsWith("text/")) {
                return DetectedDocumentType.PLAIN_TEXT
            }
            // If mostly printable UTF-8 text without extension hint, still treat as plain text
            val printableCount = textHead.count { ch ->
                ch == '\n' || ch == '\r' || ch == '\t' || !ch.isISOControl()
            }
            if (textHead.isNotEmpty() && printableCount.toDouble() / textHead.length >= 0.90) {
                return DetectedDocumentType.PLAIN_TEXT
            }
        }

        // 3. Fallback on explicit hints only for known non-text types
        return when {
            ext == "pdf" || mime == "application/pdf" -> DetectedDocumentType.PDF
            ext in setOf("jpg", "jpeg") || mime == "image/jpeg" -> DetectedDocumentType.JPEG
            ext == "png" || mime == "image/png" -> DetectedDocumentType.PNG
            ext == "webp" || mime == "image/webp" -> DetectedDocumentType.WEBP
            ext == "docx" || mime.contains("wordprocessingml") -> DetectedDocumentType.DOCX
            ext == "odt" || mime.contains("opendocument.text") -> DetectedDocumentType.ODT
            ext == "xlsx" || mime.contains("spreadsheetml") -> DetectedDocumentType.XLSX
            ext == "rtf" || mime.contains("rtf") -> DetectedDocumentType.RTF
            ext == "doc" || mime == "application/msword" -> DetectedDocumentType.DOC
            ext == "xls" || mime == "application/vnd.ms-excel" -> DetectedDocumentType.XLS
            ext == "ppt" || mime == "application/vnd.ms-powerpoint" -> DetectedDocumentType.PPT
            ext == "pptx" || mime.contains("presentationml") -> DetectedDocumentType.PPTX
            else -> DetectedDocumentType.UNKNOWN
        }
    }

    private fun isZipHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()

    private fun detectZipContainer(file: File): DetectedDocumentType? =
        runCatching {
            file.inputStream().use { detectZipStream(ZipInputStream(it)) }
        }.getOrNull()

    private fun detectZipContainer(bytes: ByteArray): DetectedDocumentType? =
        runCatching {
            detectZipStream(ZipInputStream(ByteArrayInputStream(bytes)))
        }.getOrNull()

    private fun detectZipStream(zis: ZipInputStream): DetectedDocumentType? {
        var hasContentXml = false
        var entriesChecked = 0
        while (entriesChecked < 200) {
            val entry = zis.nextEntry ?: break
            entriesChecked++
            val name = entry.name
            when {
                name == "word/document.xml" -> return DetectedDocumentType.DOCX
                name == "xl/workbook.xml" || name.startsWith("xl/worksheets/") -> return DetectedDocumentType.XLSX
                name == "ppt/presentation.xml" || name.startsWith("ppt/slides/") -> return DetectedDocumentType.PPTX
                name == "mimetype" -> {
                    val mimeBytes = zis.readBytes()
                    val mimeStr = String(mimeBytes, Charsets.UTF_8).trim()
                    if (mimeStr.contains("opendocument.text")) return DetectedDocumentType.ODT
                }
                name == "content.xml" -> hasContentXml = true
            }
            zis.closeEntry()
        }
        return if (hasContentXml) DetectedDocumentType.ODT else null
    }

    private fun startsWithAscii(bytes: ByteArray, prefix: String): Boolean {
        if (bytes.size < prefix.length) return false
        for (i in prefix.indices) {
            if (bytes[i] != prefix[i].code.toByte()) return false
        }
        return true
    }
}
