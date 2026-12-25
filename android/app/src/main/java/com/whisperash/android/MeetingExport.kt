package com.whisperash.android

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StyleSpan
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Meeting export to Word (.docx) and PDF, like the Windows app (app/src/helpers/meetingExport.js).
 * The meeting goes in as Markdown (title, info line, Summary, Key points, Transcript); the user picks
 * where to save it with the system file picker. The Word part is pure and unit-tested (MeetingExportTest).
 */
object MeetingExport {
    const val PDF_MIME = "application/pdf"
    const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    /** The meeting as Markdown, in the same order as the Windows app's Copy and Export. */
    fun markdown(m: Meeting, info: String): String {
        val blocks = mutableListOf("# ${m.title}", info)
        val summary = DiaryLook.meetingSummaryMarkdown(m.summary)
        if (summary.isNotBlank()) blocks += "# Summary\n\n$summary"
        if (m.keyPoints.isNotBlank()) blocks += "# Key points\n\n${m.keyPoints.trim()}"
        if (m.transcript.isNotBlank()) blocks += "# Transcript\n\n${m.transcript.trim()}"
        return blocks.filter { it.isNotBlank() }.joinToString("\n\n")
    }

    /** A file name from the title: no characters file systems refuse, at most 80 characters. */
    fun fileName(title: String, ext: String): String {
        val base = title.replace(Regex("""[<>:"/\\|?*\u0000-\u001f]"""), " ").replace(Regex("\\s+"), " ").trim()
            .trimEnd('.', ' ').take(80).ifEmpty { "Meeting" }
        return "$base.$ext"
    }

    // ---------- Markdown blocks (shared by Word and PDF) ----------

    enum class Kind { TITLE, H1, H2, H3, BULLET, PARAGRAPH }

    /** One line of the export: [text] still carries **bold** marks; [depth] is the list nesting. */
    data class Block(val kind: Kind, val text: String, val depth: Int = 0)

    private val HEADING = Regex("""^(#{1,3})\s+(.*)$""")
    private val BULLET = Regex("""^(\s*)[-*+]\s+(.*)$""")
    private val NUMBERED = Regex("""^(\s*)(\d{1,3})[.)]\s+(.*)$""")
    private val CHECKBOX = Regex("""^\[( |x|X)]\s+""")

    fun blocks(markdown: String): List<Block> {
        val out = ArrayList<Block>()
        var firstHeading = true
        for (raw in markdown.replace("\r\n", "\n").split("\n")) {
            val line = raw.trimEnd()
            if (line.isBlank()) continue
            val h = HEADING.matchEntire(line)
            val b = BULLET.matchEntire(line)
            val n = NUMBERED.matchEntire(line)
            when {
                h != null -> {
                    val level = h.groupValues[1].length
                    val kind = if (level == 1) (if (firstHeading) Kind.TITLE else Kind.H1) else if (level == 2) Kind.H2 else Kind.H3
                    firstHeading = false
                    out += Block(kind, h.groupValues[2])
                }
                b != null -> {
                    var text = b.groupValues[2]
                    val box = CHECKBOX.find(text)
                    val mark = if (box == null) "•" else if (box.groupValues[1].isBlank()) "☐" else "☑"
                    if (box != null) text = text.substring(box.value.length)
                    out += Block(Kind.BULLET, "$mark\u00a0\u00a0$text", minOf(3, b.groupValues[1].replace("\t", "  ").length / 2))
                }
                n != null -> out += Block(Kind.BULLET, "${n.groupValues[2]}.\u00a0${n.groupValues[3]}", minOf(3, n.groupValues[1].length / 2))
                // Every other line is its own paragraph (notes paragraphs are one line; so is each transcript line).
                else -> out += Block(Kind.PARAGRAPH, line.trim())
            }
        }
        return out
    }

    /** Text split into (text, bold) runs at **bold** marks; backticks are dropped. */
    fun runs(text: String): List<Pair<String, Boolean>> {
        val out = ArrayList<Pair<String, Boolean>>()
        val clean = text.replace("`", "")
        var i = 0
        for (m in Regex("""\*\*([^*]+)\*\*""").findAll(clean)) {
            if (m.range.first > i) out += clean.substring(i, m.range.first) to false
            out += m.groupValues[1] to true
            i = m.range.last + 1
        }
        if (i < clean.length) out += clean.substring(i) to false
        return out
    }

    // ---------- Word ----------

    private fun xml(s: String) = s.replace(Regex("[\u0000-\u0008\u000b\u000c\u000e-\u001f]"), "")
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun docxBody(markdown: String): String = buildString {
        for (b in blocks(markdown)) {
            append("<w:p>")
            val style = when (b.kind) {
                Kind.TITLE -> "Title"; Kind.H1 -> "Heading1"; Kind.H2 -> "Heading2"; Kind.H3 -> "Heading3"; else -> null
            }
            if (style != null) append("<w:pPr><w:pStyle w:val=\"$style\"/></w:pPr>")
            if (b.kind == Kind.BULLET) append("<w:pPr><w:ind w:left=\"${360 + b.depth * 360}\" w:hanging=\"280\"/></w:pPr>")
            for ((t, bold) in runs(b.text)) {
                append("<w:r>")
                if (bold) append("<w:rPr><w:b/></w:rPr>")
                append("<w:t xml:space=\"preserve\">").append(xml(t)).append("</w:t></w:r>")
            }
            append("</w:p>")
        }
    }

    private const val STYLES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:eastAsia="Calibri" w:cs="Calibri"/><w:sz w:val="22"/><w:szCs w:val="22"/></w:rPr></w:rPrDefault>
<w:pPrDefault><w:pPr><w:spacing w:after="120" w:line="276" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults>
<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:qFormat/></w:style>
<w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:spacing w:after="60"/></w:pPr><w:rPr><w:b/><w:sz w:val="40"/><w:szCs w:val="40"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:keepNext/><w:spacing w:before="360" w:after="120"/><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/><w:color w:val="1F3864"/><w:sz w:val="32"/><w:szCs w:val="32"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:keepNext/><w:spacing w:before="240" w:after="80"/><w:outlineLvl w:val="1"/></w:pPr><w:rPr><w:b/><w:sz w:val="26"/><w:szCs w:val="26"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:keepNext/><w:spacing w:before="200" w:after="60"/><w:outlineLvl w:val="2"/></w:pPr><w:rPr><w:b/><w:sz w:val="23"/><w:szCs w:val="23"/></w:rPr></w:style>
</w:styles>"""

    fun docx(markdown: String): ByteArray {
        val document = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>" + docxBody(markdown) +
            "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>"
        val parts = linkedMapOf(
            "[Content_Types].xml" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/><Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/></Types>",
            "_rels/.rels" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>",
            "word/_rels/document.xml.rels" to "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>",
            "word/styles.xml" to STYLES_XML,
            "word/document.xml" to document,
        )
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, text) in parts) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    // ---------- PDF ----------

    private const val PAGE_W = 595 // A4 in points
    private const val PAGE_H = 842
    private const val MARGIN = 48f

    /** Writes the meeting as an A4 PDF: headings, bullets, bold, and page breaks between lines. */
    fun writePdf(markdown: String, out: OutputStream) {
        val doc = PdfDocument()
        val width = (PAGE_W - 2 * MARGIN).toInt()
        var pageNo = 0
        var page: PdfDocument.Page? = null
        var canvas: Canvas? = null
        var y = 0f
        fun newPage() {
            page?.let { doc.finishPage(it) }
            pageNo += 1
            page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
            canvas = page!!.canvas
            y = MARGIN
        }
        newPage()
        for (b in blocks(markdown)) {
            val (size, bold, before, after) = when (b.kind) {
                Kind.TITLE -> Style(20f, true, 0f, 4f)
                Kind.H1 -> Style(15f, true, 18f, 6f)
                Kind.H2 -> Style(12.5f, true, 12f, 4f)
                Kind.H3 -> Style(11.5f, true, 10f, 3f)
                else -> Style(10.5f, false, 0f, 5f)
            }
            val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                color = if (b.kind == Kind.H1) Color.rgb(0x1F, 0x38, 0x64) else Color.rgb(0x1F, 0x23, 0x28)
                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            val indent = if (b.kind == Kind.BULLET) 14f + b.depth * 14f else 0f
            val text = SpannableStringBuilder()
            for ((t, strong) in runs(b.text)) {
                val start = text.length
                text.append(t)
                if (strong) text.setSpan(StyleSpan(Typeface.BOLD), start, text.length, 0)
            }
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, (width - indent).toInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.25f).build()
            y += before
            // A heading stays with the first line that follows it.
            val keep = if (b.kind == Kind.H1 || b.kind == Kind.H2 || b.kind == Kind.H3) layout.height + 30f else 0f
            if (y + keep > PAGE_H - MARGIN && y > MARGIN) newPage()
            for (line in 0 until layout.lineCount) {
                val top = layout.getLineTop(line).toFloat()
                val bottom = layout.getLineBottom(line).toFloat()
                if (y + (bottom - top) > PAGE_H - MARGIN) newPage()
                val c = canvas!!
                c.save()
                c.translate(MARGIN + indent, y - top)
                c.clipRect(0f, top, width - indent, bottom)
                layout.draw(c)
                c.restore()
                y += bottom - top
            }
            y += after
        }
        page?.let { doc.finishPage(it) }
        try {
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    private data class Style(val size: Float, val bold: Boolean, val before: Float, val after: Float)
}
