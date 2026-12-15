package com.whisperash.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whisperash.android.ui.G
import com.whisperash.android.ui.GlassSheet
import com.whisperash.android.ui.Ic
import com.whisperash.android.ui.IconSquare
import com.whisperash.android.ui.Tone

/**
 * How a diary entry (and Markdown meeting notes) read on the phone: sections with icons, bullets,
 * task boxes and bold, the date and length with icons, and the transcript in a sheet.
 * Keep the section names in step with DiaryPrompts.ENTRY and the desktop app (WhisperAshDiaryEntry.tsx).
 */
object DiaryLook {
    private val SECTION_ICONS: List<Triple<Regex, ImageVector, Tone>> = listOf(
        Triple(Regex("^in short", RegexOption.IGNORE_CASE), Ic.book, Tone.Info),
        Triple(Regex("^key points", RegexOption.IGNORE_CASE), Ic.spark, Tone.Wait),
        Triple(Regex("^what happened", RegexOption.IGNORE_CASE), Ic.clock, Tone.Ok),
        Triple(Regex("^what.s next", RegexOption.IGNORE_CASE), Ic.chev, Tone.Info),
        Triple(Regex("^thoughts", RegexOption.IGNORE_CASE), Ic.heart, Tone.Lilac),
        Triple(Regex("^to-?dos?", RegexOption.IGNORE_CASE), Ic.listChecks, Tone.Bad),
        Triple(Regex("^people", RegexOption.IGNORE_CASE), Ic.users, Tone.Ai),
        Triple(Regex("^in my own words", RegexOption.IGNORE_CASE), Ic.mic, Tone.Accent),
    )

    fun sectionIcon(heading: String): Pair<ImageVector, Tone> =
        SECTION_ICONS.firstOrNull { it.first.containsMatchIn(heading.trim()) }?.let { it.second to it.third } ?: (Ic.note to Tone.Neutral)

    private val LEGACY_LABEL = Regex(
        """^\s*(?:\*\*)?\s*(Summary|Key points|Decisions|Action items|Open questions|Next steps)\s*(?:\*\*)?\s*:\s*(?:\*\*)?\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val LEGACY_ACTION = Regex("""^\s*[-*]\s+([^→]+?)\s*→\s*(.+)$""")

    /**
     * A stored meeting summary as Markdown. Notes v2 already are; older ones ("Summary:\n…\nKey points:\n- …",
     * actions "who → what → when") get headings. Mirrors summaryMarkdown in the desktop app (whisperashMeetingNotes.ts).
     */
    fun meetingSummaryMarkdown(summary: String): String {
        val text = summary.replace("\r\n", "\n").trim()
        if (text.isEmpty()) return ""
        if (Regex("""(?m)^#{1,3}\s""").containsMatchIn(text)) return text
        val out = mutableListOf<String>()
        for (line in text.split("\n")) {
            val m = LEGACY_LABEL.matchEntire(line)
            if (m != null) {
                val label = m.groupValues[1].lowercase().let { if (it == "summary") "overview" else it }
                out += listOf("", "## " + label.replaceFirstChar { it.uppercase() }, "")
                if (m.groupValues[2].isNotBlank()) out += m.groupValues[2].trim()
                continue
            }
            val a = LEGACY_ACTION.matchEntire(line)
            if (a != null) {
                out += "- **${a.groupValues[1].trim()}**: ${a.groupValues[2].replace(Regex("""\s*→\s*"""), " · ")}"
                continue
            }
            out += line
        }
        return out.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /** "1. Topic [12:30]" → ("1. Topic", "12:30"); no time → (text, null). */
    fun splitTime(heading: String): Pair<String, String?> {
        val m = Regex("""^(.*?)\s*\[(\d{1,2}:\d{2}(?::\d{2})?)]\s*$""").matchEntire(heading) ?: return heading to null
        return m.groupValues[1] to m.groupValues[2]
    }

    /** "**bold**" runs in a line. */
    fun inline(text: String): AnnotatedString = buildAnnotatedString {
        var rest = text
        while (true) {
            val start = rest.indexOf("**")
            val end = if (start >= 0) rest.indexOf("**", start + 2) else -1
            if (start < 0 || end < 0) { append(rest); break }
            append(rest.substring(0, start))
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(rest.substring(start + 2, end)) }
            rest = rest.substring(end + 2)
        }
    }

    sealed class Block {
        data class Heading(val text: String, val level: Int) : Block()
        data class Bullet(val text: String, val indent: Int) : Block()
        data class Numbered(val number: String, val text: String) : Block()
        data class Task(val text: String, val done: Boolean) : Block()
        data class Paragraph(val text: String) : Block()
        data class Quote(val text: String) : Block()
    }

    private val HEADING = Regex("""^(#{1,6})\s+(.*\S)\s*$""")
    private val TASK = Regex("""^\s*[-*]\s+\[( |x|X)]\s+(.*)$""")
    private val BULLET = Regex("""^(\s*)[-*•]\s+(.*)$""")
    private val NUMBERED = Regex("""^\s*(\d{1,3})[.)]\s+(.*)$""")
    private val QUOTE = Regex("""^\s*>\s?(.*)$""")

    /** A small Markdown reader: headings, bullets, numbered items, task items and paragraphs. */
    fun parse(markdown: String): List<Block> {
        val out = mutableListOf<Block>()
        val para = StringBuilder()
        fun flush() { if (para.isNotBlank()) out += Block.Paragraph(para.toString().trim()); para.clear() }
        for (raw in markdown.replace("\r\n", "\n").lines()) {
            val line = raw.trimEnd()
            if (line.isBlank()) { flush(); continue }
            val h = HEADING.matchEntire(line)
            val t = TASK.matchEntire(line)
            val b = BULLET.matchEntire(line)
            val n = NUMBERED.matchEntire(line)
            val q = QUOTE.matchEntire(line)
            val block = when {
                h != null -> Block.Heading(h.groupValues[2].trim('*', ' '), h.groupValues[1].length)
                t != null -> Block.Task(t.groupValues[2], t.groupValues[1] != " ")
                b != null -> Block.Bullet(b.groupValues[2], b.groupValues[1].length / 2)
                n != null -> Block.Numbered(n.groupValues[1], n.groupValues[2])
                q != null -> Block.Quote(q.groupValues[1].trim())
                else -> null
            }
            if (block != null) { flush(); out += block }
            else { if (para.isNotEmpty()) para.append(' '); para.append(line.trim()) }
        }
        flush()
        return out
    }
}

/** Markdown notes; [sectionIcons] puts an icon before each section heading (diary entries). */
@Composable
fun NotesMarkdown(markdown: String, modifier: Modifier = Modifier, sectionIcons: Boolean = true) {
    val body = G.Body
    SelectionContainer(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            var first = true
            for (b in DiaryLook.parse(markdown)) {
                when (b) {
                    is DiaryLook.Block.Heading -> {
                        if (!first) Spacer(Modifier.size(10.dp))
                        if (sectionIcons && b.level <= 2) {
                            val (icon, tone) = DiaryLook.sectionIcon(b.text)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconSquare(icon, tone, 30.dp)
                                Spacer(Modifier.width(10.dp))
                                Text(DiaryLook.inline(b.text), style = G.ItemTitle.copy(fontSize = 16.sp))
                            }
                        } else {
                            // Meeting topics end in their time ("## 1. Pricing [12:30]"): shown muted after the name.
                            val (name, time) = DiaryLook.splitTime(b.text)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(DiaryLook.inline(name), style = G.ItemTitle.copy(fontSize = if (b.level <= 2) 16.sp else 15.sp),
                                    modifier = Modifier.weight(1f, fill = false))
                                if (time != null) {
                                    Spacer(Modifier.width(8.dp))
                                    Text(time, style = G.Sub.copy(fontSize = 12.sp, color = G.Ink3))
                                }
                            }
                        }
                    }
                    is DiaryLook.Block.Bullet -> Row(Modifier.padding(start = (4 + 14 * b.indent).dp)) {
                        Text("•", style = body.copy(color = G.Ink3), modifier = Modifier.width(14.dp))
                        Text(DiaryLook.inline(b.text), style = body)
                    }
                    is DiaryLook.Block.Numbered -> Row(Modifier.padding(start = 4.dp)) {
                        Text("${b.number}.", style = body.copy(color = G.Ink3), modifier = Modifier.width(22.dp))
                        Text(DiaryLook.inline(b.text), style = body)
                    }
                    is DiaryLook.Block.Task -> Row(Modifier.padding(start = 2.dp), verticalAlignment = Alignment.Top) {
                        Icon(if (b.done) Ic.boxChecked else Ic.box, null, Modifier.padding(top = 2.dp).size(18.dp), tint = G.Ink3)
                        Spacer(Modifier.width(8.dp))
                        Text(DiaryLook.inline(b.text), style = body)
                    }
                    is DiaryLook.Block.Paragraph -> Text(DiaryLook.inline(b.text), style = body)
                    is DiaryLook.Block.Quote -> Row(Modifier.padding(start = 4.dp).height(IntrinsicSize.Min)) {
                        Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(G.Line))
                        Spacer(Modifier.width(10.dp))
                        Text(DiaryLook.inline(b.text), style = body.copy(color = G.Ink2, fontStyle = FontStyle.Italic))
                    }
                }
                first = false
            }
        }
    }
}

/** Date and length of an entry, each with its icon. */
@Composable
fun DiaryMetaRow(m: Meeting, modifier: Modifier = Modifier) {
    val style = G.Sub
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(Ic.calendar, null, Modifier.size(13.dp), tint = G.Ink3)
        Spacer(Modifier.width(4.dp))
        Text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(m.createdMs)),
            style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (m.durationMs > 0) {
            Spacer(Modifier.width(12.dp))
            Icon(Ic.timer, null, Modifier.size(13.dp), tint = G.Ink3)
            Spacer(Modifier.width(4.dp))
            Text(MeetingText.durationText(m.durationMs), style = style, maxLines = 1)
        }
    }
}

/** The transcript in a sheet: one paragraph per line, its time in front. */
@Composable
fun TranscriptSheet(title: String, transcript: String, onDismiss: () -> Unit) {
    GlassSheet(title, onDismiss) {
        val stamp = Regex("""^\[(\d{1,2}:\d{2}(?::\d{2})?)]\s*(.*)$""")
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                for (line in transcript.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
                    val m = stamp.matchEntire(line)
                    if (m == null) Text(line, style = if (line.startsWith("(")) G.Sub.copy(fontWeight = FontWeight.SemiBold) else G.Body)
                    else Row {
                        Text(m.groupValues[1], style = G.Sub.copy(fontSize = 12.sp, color = G.Ink3), modifier = Modifier.width(48.dp).padding(top = 3.dp))
                        Text(m.groupValues[2], style = G.Body)
                    }
                }
            }
        }
    }
}
