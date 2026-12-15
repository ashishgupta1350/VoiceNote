package com.whisperash.android

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em

/**
 * How a note looks while it is written: the stored text stays plain Markdown lines, but list markers show as
 * bullets and boxes, "# " lines as headings, "> " as a quote bar and **bold** / *italic* without their stars.
 * Every change keeps the text's length, so the caret and selection map one to one.
 */
class NoteLook(private val dim: Color, private val accent: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText =
        TransformedText(style(text.text, dim, accent), OffsetMapping.Identity)

    override fun equals(other: Any?) = other is NoteLook && other.dim == dim && other.accent == accent
    override fun hashCode() = dim.hashCode() * 31 + accent.hashCode()

    companion object {
        private const val HIDDEN = '​'   // zero width: the character is there, but takes no room
        private val DIVIDER = Regex("""^\s*-{3,}\s*$""")
        private val HEADING = Regex("""^(#{1,3}) """)
        private val QUOTE = Regex("""^> ?""")
        private val TODO = Regex("""^(\s*)- \[( |x|X)] """)
        private val BULLET = Regex("""^(\s*)([-*•]) """)
        private val BOLD = Regex("""\*\*(?=\S)(.+?)(?<=\S)\*\*""")
        private val ITALIC = Regex("""(?<![*\w])\*(?=[^\s*])(.+?)(?<=[^\s*])\*(?![*\w])""")

        /** The shown text: same length as [src], with substitutions and styles. Pure, so it is unit-tested. */
        fun shown(src: String): String = transform(src, Color.Unspecified, Color.Unspecified).text

        fun style(src: String, dim: Color, accent: Color): AnnotatedString = transform(src, dim, accent)

        private fun transform(src: String, dim: Color, accent: Color): AnnotatedString {
            val out = src.toCharArray()
            val spans = ArrayList<AnnotatedString.Range<SpanStyle>>()
            fun span(s: Int, e: Int, style: SpanStyle) { if (e > s) spans += AnnotatedString.Range(style, s, e) }
            fun hide(s: Int, e: Int) { for (i in s until e) out[i] = HIDDEN }

            var start = 0
            for (line in src.split('\n')) {
                val end = start + line.length
                when {
                    DIVIDER.matches(line) -> {
                        for (i in start until end) if (out[i] == '-') out[i] = '─'
                        span(start, end, SpanStyle(color = dim, letterSpacing = 0.em))
                    }
                    HEADING.containsMatchIn(line) -> {
                        val m = HEADING.find(line)!!
                        val level = m.groupValues[1].length
                        hide(start, start + m.value.length)
                        span(start, end, SpanStyle(fontWeight = FontWeight.Bold,
                            fontSize = when (level) { 1 -> 1.45f.em; 2 -> 1.25f.em; else -> 1.1f.em }))
                    }
                    QUOTE.containsMatchIn(line) -> {
                        out[start] = '▎'
                        span(start, start + 1, SpanStyle(color = dim, fontWeight = FontWeight.Bold))
                        span(start + 1, end, SpanStyle(fontStyle = FontStyle.Italic))
                    }
                    TODO.containsMatchIn(line) -> {
                        val m = TODO.find(line)!!
                        val at = start + m.groupValues[1].length
                        val done = m.groupValues[2] != " "
                        out[at] = if (done) '☑' else '☐'
                        hide(at + 1, at + 5)                    // " [ ]" → nothing; the space after stays
                        span(at, at + 1, SpanStyle(color = if (done) accent else dim))
                        if (done) span(at + 6, end, SpanStyle(color = dim, textDecoration = TextDecoration.LineThrough))
                    }
                    BULLET.containsMatchIn(line) -> {
                        val m = BULLET.find(line)!!
                        val at = start + m.groupValues[1].length
                        out[at] = '•'
                        span(at, at + 1, SpanStyle(color = dim, fontWeight = FontWeight.Bold))
                    }
                }
                for (m in BOLD.findAll(line)) {
                    val s = start + m.range.first; val e = start + m.range.last + 1
                    hide(s, s + 2); hide(e - 2, e)
                    span(s + 2, e - 2, SpanStyle(fontWeight = FontWeight.Bold))
                }
                for (m in ITALIC.findAll(line)) {
                    val s = start + m.range.first; val e = start + m.range.last + 1
                    hide(s, s + 1); hide(e - 1, e)
                    span(s + 1, e - 1, SpanStyle(fontStyle = FontStyle.Italic))
                }
                start = end + 1
            }
            return AnnotatedString(String(out), spans)
        }
    }
}
