package com.dadprinter.core.model

enum class TextAlignment {
    LEFT,
    CENTER,
    RIGHT
}

data class TextRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val monospace: Boolean = false,
    val colorHex: String? = null
)

sealed interface DocumentBlock {
    data class Heading(
        val level: Int,
        val runs: List<TextRun>,
        val alignment: TextAlignment = TextAlignment.LEFT
    ) : DocumentBlock

    data class Paragraph(
        val runs: List<TextRun>,
        val alignment: TextAlignment = TextAlignment.LEFT,
        val indentLevel: Int = 0
    ) : DocumentBlock

    data class ListItem(
        val runs: List<TextRun>,
        val ordered: Boolean,
        val index: Int,
        val indentLevel: Int = 0
    ) : DocumentBlock

    data class Table(
        val rows: List<List<String>>,
        val hasHeaderRow: Boolean = true
    ) : DocumentBlock

    data class EmbeddedImage(
        val bytes: ByteArray,
        val description: String? = null
    ) : DocumentBlock {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is EmbeddedImage) return false
            return bytes.contentEquals(other.bytes) && description == other.description
        }

        override fun hashCode(): Int = 31 * bytes.contentHashCode() + (description?.hashCode() ?: 0)
    }

    data object HorizontalRule : DocumentBlock

    data object PageBreak : DocumentBlock
}

data class RichDocument(
    val title: String,
    val blocks: List<DocumentBlock>
) {
    fun plainTextSummary(): String = buildString {
        for (block in blocks) {
            when (block) {
                is DocumentBlock.Heading -> appendLine(block.runs.joinToString("") { it.text })
                is DocumentBlock.Paragraph -> appendLine(block.runs.joinToString("") { it.text })
                is DocumentBlock.ListItem -> appendLine(block.runs.joinToString("") { it.text })
                is DocumentBlock.Table -> block.rows.forEach { appendLine(it.joinToString(" | ")) }
                is DocumentBlock.EmbeddedImage -> appendLine("[Image]")
                DocumentBlock.HorizontalRule -> appendLine("---")
                DocumentBlock.PageBreak -> appendLine()
            }
        }
    }.trim()
}
