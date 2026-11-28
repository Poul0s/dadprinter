package com.dadprinter.core.document

import com.dadprinter.core.model.DocumentBlock
import com.dadprinter.core.model.RichDocument
import com.dadprinter.core.model.TextRun
import org.w3c.dom.Element
import java.io.ByteArrayInputStream

/** One printed page per slide: title as heading, then text boxes, bullet lists, tables and pictures. */
private class SlideContent(val title: String?, val blocks: List<DocumentBlock>)

private fun slidesToDocument(title: String, slides: List<SlideContent>): RichDocument {
    val blocks = mutableListOf<DocumentBlock>()
    slides.forEachIndexed { index, slide ->
        if (index > 0) blocks.add(DocumentBlock.PageBreak)
        val heading = slide.title?.takeIf { it.isNotBlank() } ?: "Diapositive ${index + 1}"
        blocks.add(DocumentBlock.Heading(1, listOf(TextRun(heading, bold = true))))
        blocks.addAll(slide.blocks)
    }
    return RichDocument(title, blocks)
}

private fun textToBlocks(text: String, bulleted: Boolean, out: MutableList<DocumentBlock>, levels: List<Int> = emptyList()) {
    var index = 0
    text.split('\r', '\n').forEachIndexed { i, raw ->
        val line = raw.replace('\u000B', '\n').trim()
        if (line.isEmpty()) return@forEachIndexed
        if (bulleted) {
            index++
            out.add(DocumentBlock.ListItem(listOf(TextRun(line)), ordered = false, index = index, indentLevel = levels.getOrElse(i) { 0 }))
        } else {
            out.add(DocumentBlock.Paragraph(listOf(TextRun(line))))
        }
    }
}

/** PowerPoint 2007+ presentations (.pptx). */
object PptxParser {

    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

    fun parse(bytes: ByteArray, title: String): RichDocument {
        val entries = readZipEntries(bytes)
        val slides = orderedSlidePaths(entries).mapNotNull { path ->
            val xml = entries[path] ?: return@mapNotNull null
            runCatching { parseSlide(path, xml, entries) }.getOrNull()
        }
        return slidesToDocument(title, slides)
    }

    private fun orderedSlidePaths(entries: Map<String, ByteArray>): List<String> {
        val fromPresentation = runCatching {
            val rels = relationships(entries["ppt/_rels/presentation.xml.rels"], "ppt/presentation.xml")
            val doc = newSafeXmlBuilder().parse(ByteArrayInputStream(entries.getValue("ppt/presentation.xml")))
            val list = findFirstByLocalName(doc.documentElement, "sldIdLst")
            elementChildren(list).filter { it.localName == "sldId" }.mapNotNull { rels[it.getAttribute("r:id")] }
        }.getOrDefault(emptyList()).filter { it in entries }
        if (fromPresentation.isNotEmpty()) return fromPresentation
        return entries.keys
            .filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
            .sortedBy { it.removePrefix("ppt/slides/slide").removeSuffix(".xml").toIntOrNull() ?: Int.MAX_VALUE }
    }

    private fun parseSlide(path: String, xml: ByteArray, entries: Map<String, ByteArray>): SlideContent {
        val rels = relationships(entries[relsPathFor(path)], path)
        val doc = newSafeXmlBuilder().parse(ByteArrayInputStream(xml))
        val spTree = findFirstByLocalName(doc.documentElement, "spTree") ?: return SlideContent(null, emptyList())
        var title: String? = null
        val blocks = mutableListOf<DocumentBlock>()

        fun visit(container: Element) {
            for (child in elementChildren(container)) {
                when (child.localName) {
                    "grpSp" -> visit(child)
                    "sp" -> {
                        val ph = findFirstByLocalName(child, "nvPr")?.let { findDirectChild(it, "ph") }
                        val phType = ph?.getAttribute("type").orEmpty()
                        val txBody = findDirectChild(child, "txBody") ?: continue
                        val paragraphs = elementChildren(txBody).filter { it.localName == "p" }
                        val lines = paragraphs.map { paragraphText(it) }
                        if (phType == "title" || phType == "ctrTitle") {
                            val t = lines.filter { it.isNotBlank() }.joinToString(" ").trim()
                            if (title == null && t.isNotEmpty()) title = t else textToBlocks(t, false, blocks)
                        } else {
                            val bulleted = ph != null && phType !in setOf("subTitle", "ftr", "dt", "sldNum")
                            val levels = paragraphs.map { p ->
                                findDirectChild(p, "pPr")?.getAttribute("lvl")?.toIntOrNull() ?: 0
                            }
                            textToBlocks(lines.joinToString("\n"), bulleted, blocks, levels)
                        }
                    }
                    "graphicFrame" -> {
                        val tbl = findFirstByLocalName(child, "tbl") ?: continue
                        val rows = elementChildren(tbl).filter { it.localName == "tr" }.map { tr ->
                            elementChildren(tr).filter { it.localName == "tc" }.map { tc ->
                                findDirectChild(tc, "txBody")?.let { body ->
                                    elementChildren(body).filter { it.localName == "p" }.joinToString("\n") { paragraphText(it) }.trim()
                                }.orEmpty()
                            }
                        }.filter { row -> row.any { it.isNotEmpty() } }
                        if (rows.isNotEmpty()) blocks.add(DocumentBlock.Table(rows, hasHeaderRow = rows.size > 1))
                    }
                    "pic" -> {
                        val embed = findFirstByLocalName(child, "blip")?.getAttribute("r:embed").orEmpty()
                        val image = rels[embed]?.let { entries[it] }
                        if (image != null && image.size <= MAX_IMAGE_BYTES) blocks.add(DocumentBlock.EmbeddedImage(image))
                    }
                }
            }
        }
        visit(spTree)
        return SlideContent(title, blocks)
    }

    private fun paragraphText(p: Element): String = buildString {
        for (node in elementChildren(p)) {
            when (node.localName) {
                "r", "fld" -> append(findDirectChild(node, "t")?.textContent.orEmpty())
                "br" -> append('\u000B')
            }
        }
    }

    private fun relsPathFor(partPath: String): String {
        val dir = partPath.substringBeforeLast('/', "")
        return "$dir/_rels/${partPath.substringAfterLast('/')}.rels"
    }

    /** Relationship id -> absolute part path inside the package. */
    private fun relationships(relsXml: ByteArray?, sourcePart: String): Map<String, String> {
        if (relsXml == null) return emptyMap()
        val baseDir = sourcePart.substringBeforeLast('/', "")
        return runCatching {
            val doc = newSafeXmlBuilder().parse(ByteArrayInputStream(relsXml))
            elementChildren(doc.documentElement).filter { it.localName == "Relationship" }
                .associate { it.getAttribute("Id") to resolvePath(baseDir, it.getAttribute("Target")) }
        }.getOrDefault(emptyMap())
    }

    private fun resolvePath(baseDir: String, target: String): String {
        if (target.startsWith("/")) return target.removePrefix("/")
        val parts = (if (baseDir.isEmpty()) emptyList() else baseDir.split('/')).toMutableList()
        for (seg in target.split('/')) {
            when (seg) {
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                ".", "" -> Unit
                else -> parts.add(seg)
            }
        }
        return parts.joinToString("/")
    }

    private fun elementChildren(parent: Element?): List<Element> {
        if (parent == null) return emptyList()
        val nodes = parent.childNodes
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
    }
}

/**
 * PowerPoint 97-2003 presentations (.ppt, [MS-PPT]). Follows the live edit chain
 * (Current User -> UserEditAtom -> persist directory) so text deleted in later
 * "fast saves" is never printed, then reads each slide's text in drawing order.
 */
object PowerPointBinaryParser {

    private const val RT_DOCUMENT = 0x03E8
    private const val RT_SLIDE = 0x03EE
    private const val RT_SLIDE_PERSIST_ATOM = 0x03F3
    private const val RT_SLIDE_LIST_WITH_TEXT = 0x0FF0
    private const val RT_USER_EDIT_ATOM = 0x0FF5
    private const val RT_PERSIST_DIRECTORY_ATOM = 0x1772
    private const val RT_TEXT_HEADER_ATOM = 0x0F9F
    private const val RT_TEXT_CHARS_ATOM = 0x0FA0
    private const val RT_TEXT_BYTES_ATOM = 0x0FA8
    private const val RT_OUTLINE_TEXT_REF_ATOM = 0x0F9E
    private const val RT_CLIENT_TEXTBOX = 0xF00D
    private const val HEADER_TOKEN_ENCRYPTED = 0xF3D1C4DF.toInt()

    private const val TEXT_TITLE = 0
    private const val TEXT_BODY = 1
    private const val TEXT_CENTER_BODY = 5
    private const val TEXT_CENTER_TITLE = 6
    private const val TEXT_HALF_BODY = 7
    private const val TEXT_QUARTER_BODY = 8

    private class Rec(val type: Int, val instance: Int, val isContainer: Boolean, val body: Int, val length: Int) {
        val end: Int get() = body + length
    }

    private class TextBlock(val type: Int, val text: String)

    fun parse(bytes: ByteArray, title: String): RichDocument {
        val cfb = CompoundFile.open(bytes)
        val stream = cfb.readStream("PowerPoint Document") ?: error("Missing PowerPoint Document stream")
        val currentUser = cfb.readStream("Current User") ?: error("Missing Current User stream")
        val cu = CompoundFile.le(currentUser)
        check(currentUser.size >= 20) { "Invalid Current User stream" }
        if (cu.getInt(12) == HEADER_TOKEN_ENCRYPTED) throw PasswordProtectedDocumentException()
        val buf = CompoundFile.le(stream)

        fun recAt(pos: Int, limit: Int = stream.size): Rec? {
            if (pos < 0 || pos + 8 > limit) return null
            val verInst = buf.getShort(pos).toInt() and 0xFFFF
            val len = buf.getInt(pos + 4)
            if (len < 0) return null
            val body = pos + 8
            return Rec(
                type = buf.getShort(pos + 2).toInt() and 0xFFFF,
                instance = verInst ushr 4,
                isContainer = verInst and 0x0F == 0x0F,
                body = body,
                length = minOf(len, limit - body)
            )
        }

        fun children(parent: Rec): List<Rec> {
            val result = mutableListOf<Rec>()
            var p = parent.body
            while (true) {
                val rec = recAt(p, parent.end) ?: break
                result.add(rec)
                p = rec.end
            }
            return result
        }

        // 1. Persist directory, newest edit first (older entries never override newer ones)
        val persist = HashMap<Int, Int>()
        var docPersistId = -1
        var edit = cu.getInt(16)
        var guard = 0
        while (edit > 0 && guard++ < 10_000) {
            val ue = recAt(edit) ?: break
            if (ue.type != RT_USER_EDIT_ATOM || ue.length < 20) break
            val lastEdit = buf.getInt(ue.body + 8)
            val dirOffset = buf.getInt(ue.body + 12)
            if (docPersistId < 0) docPersistId = buf.getInt(ue.body + 16)
            recAt(dirOffset)?.takeIf { it.type == RT_PERSIST_DIRECTORY_ATOM }?.let { dir ->
                var p = dir.body
                while (p + 4 <= dir.end) {
                    val header = buf.getInt(p)
                    p += 4
                    val startId = header and 0xFFFFF
                    val count = header ushr 20
                    for (k in 0 until count) {
                        if (p + 4 > dir.end) break
                        persist.putIfAbsent(startId + k, buf.getInt(p))
                        p += 4
                    }
                }
            }
            if (lastEdit == edit) break
            edit = lastEdit
        }

        val document = persist[docPersistId]?.let { recAt(it) }?.takeIf { it.type == RT_DOCUMENT }
            ?: error("DocumentContainer not found")

        // 2. Slide order + placeholder texts from the slide list
        val slidePersistIds = mutableListOf<Int>()
        val listTexts = mutableMapOf<Int, MutableList<TextBlock>>()
        children(document).firstOrNull { it.type == RT_SLIDE_LIST_WITH_TEXT && it.instance == 0 }?.let { list ->
            var currentType = 4
            var current: MutableList<TextBlock>? = null
            for (rec in children(list)) {
                when (rec.type) {
                    RT_SLIDE_PERSIST_ATOM -> {
                        val id = buf.getInt(rec.body)
                        slidePersistIds.add(id)
                        current = mutableListOf<TextBlock>().also { listTexts[id] = it }
                    }
                    RT_TEXT_HEADER_ATOM -> currentType = buf.getInt(rec.body)
                    RT_TEXT_CHARS_ATOM -> current?.add(TextBlock(currentType, utf16(stream, rec)))
                    RT_TEXT_BYTES_ATOM -> current?.add(TextBlock(currentType, latin1(stream, rec)))
                }
            }
        }

        // 3. Each slide: text boxes in drawing order (placeholders refer back to the slide list)
        val slides = slidePersistIds.map { persistId ->
            val placeholderTexts = listTexts[persistId].orEmpty()
            val drawingTexts = mutableListOf<TextBlock>()
            val slide = persist[persistId]?.let { recAt(it) }?.takeIf { it.type == RT_SLIDE }
            fun walk(container: Rec, depth: Int) {
                if (depth > 32) return
                for (rec in children(container)) {
                    if (rec.type == RT_CLIENT_TEXTBOX) {
                        var type = 4
                        for (atom in children(rec)) {
                            when (atom.type) {
                                RT_OUTLINE_TEXT_REF_ATOM -> placeholderTexts.getOrNull(buf.getInt(atom.body))?.let { drawingTexts.add(it) }
                                RT_TEXT_HEADER_ATOM -> type = buf.getInt(atom.body)
                                RT_TEXT_CHARS_ATOM -> drawingTexts.add(TextBlock(type, utf16(stream, atom)))
                                RT_TEXT_BYTES_ATOM -> drawingTexts.add(TextBlock(type, latin1(stream, atom)))
                            }
                        }
                    } else if (rec.isContainer) {
                        walk(rec, depth + 1)
                    }
                }
            }
            if (slide != null) walk(slide, 0)
            toSlide(if (drawingTexts.isNotEmpty()) drawingTexts else placeholderTexts)
        }
        return slidesToDocument(title, slides)
    }

    private fun toSlide(texts: List<TextBlock>): SlideContent {
        var title: String? = null
        val blocks = mutableListOf<DocumentBlock>()
        for (t in texts) {
            val clean = t.text.trim()
            if (clean.isEmpty()) continue
            when (t.type) {
                TEXT_TITLE, TEXT_CENTER_TITLE ->
                    if (title == null) title = clean.replace('\r', ' ').replace('\u000B', ' ') else textToBlocks(clean, false, blocks)
                TEXT_BODY, TEXT_HALF_BODY, TEXT_QUARTER_BODY -> textToBlocks(clean, true, blocks)
                TEXT_CENTER_BODY -> textToBlocks(clean, false, blocks)
                else -> textToBlocks(clean, false, blocks)
            }
        }
        return SlideContent(title, blocks)
    }

    private fun utf16(data: ByteArray, rec: Rec): String = String(data, rec.body, rec.length - rec.length % 2, Charsets.UTF_16LE)
    private fun latin1(data: ByteArray, rec: Rec): String = String(data, rec.body, rec.length, Charsets.ISO_8859_1)
}
