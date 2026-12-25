package com.whisperash.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

class MeetingExportTest {
    private val meeting = Meeting(
        id = "m1", title = "Orders API review",
        summary = "## In brief\nA cache will be tried.\n\n## Action items\n- [ ] **Rahul**: Try it on staging. (Due: Friday)",
        transcript = "[00:00] Speaker 1: Let's start.\n[00:05] Speaker 2: Okay.",
        engine = "gemini", durationMs = 0, createdMs = 0, updatedMs = 0, audioPath = null, status = "done", error = null,
        keyPoints = "## 1. Caching [02:10]\n- Pages take **4 seconds** at peak <times> & more.",
    )

    @Test fun `markdown puts title, info, Summary, Key points and Transcript in order`() {
        val md = MeetingExport.markdown(meeting, "25 Dec · 32 min")
        assertTrue(md.startsWith("# Orders API review\n\n25 Dec · 32 min\n\n# Summary\n\n## In brief"))
        assertTrue(md.indexOf("# Summary") < md.indexOf("# Key points"))
        assertTrue(md.indexOf("# Key points") < md.indexOf("# Transcript"))
    }

    @Test fun `file names drop characters file systems refuse`() {
        assertEquals("Q4 plan review.pdf", MeetingExport.fileName("Q4: \"plan\" / review?", "pdf"))
        assertEquals("Meeting.docx", MeetingExport.fileName("  ", "docx"))
    }

    @Test fun `blocks - title, headings, task boxes, bullets and one paragraph per transcript line`() {
        val b = MeetingExport.blocks(MeetingExport.markdown(meeting, "info"))
        assertEquals(MeetingExport.Block(MeetingExport.Kind.TITLE, "Orders API review"), b[0])
        assertEquals(MeetingExport.Kind.H1, b.first { it.text == "Summary" }.kind)
        assertEquals(MeetingExport.Kind.H2, b.first { it.text == "In brief" }.kind)
        assertTrue(b.any { it.kind == MeetingExport.Kind.BULLET && it.text.startsWith("☐\u00a0\u00a0**Rahul**") })
        assertTrue(b.any { it.kind == MeetingExport.Kind.PARAGRAPH && it.text == "[00:05] Speaker 2: Okay." })
    }

    @Test fun `runs split at bold marks`() {
        assertEquals(listOf("Pages take " to false, "4 seconds" to true, " at peak" to false), MeetingExport.runs("Pages take **4 seconds** at peak"))
    }

    @Test fun `docx is a valid package with escaped text and bold runs`() {
        val bytes = MeetingExport.docx(MeetingExport.markdown(meeting, "info"))
        val names = mutableListOf<String>()
        var document = ""
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                names += e.name
                if (e.name == "word/document.xml") document = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertEquals(listOf("[Content_Types].xml", "_rels/.rels", "word/_rels/document.xml.rels", "word/styles.xml", "word/document.xml"), names)
        assertTrue(document.contains("<w:pStyle w:val=\"Title\"/></w:pPr><w:r><w:t xml:space=\"preserve\">Orders API review</w:t>"))
        assertTrue(document.contains("<w:r><w:rPr><w:b/></w:rPr><w:t xml:space=\"preserve\">4 seconds</w:t></w:r>"))
        assertTrue(document.contains("&lt;times&gt; &amp; more"))
    }

    @Test fun `notes v3 - merge fallback keeps In brief and In detail, preview shows only In brief`() {
        val joined = MeetingText.joinPartSummaries(listOf(
            "## In brief\nPart one in brief.\n\n## In detail\nPart one detail.\n\n## Decisions\n- A.",
            "## In brief\nPart two in brief.\n\n## In detail\nPart two detail.\n\n## Open questions\n- Why?",
        ))
        assertEquals(
            "## In brief\nPart one in brief.\n\nPart two in brief.\n\n## In detail\nPart one detail.\n\nPart two detail.\n\n## Decisions\n- A.\n\n## Action items\n- None recorded.\n\n## Open questions\n- Why?",
            joined,
        )
        assertEquals("A cache will be tried.", MeetingText.preview("## In brief\nA cache will be tried.\n\n## In detail\nLong account.\n\n## Decisions\n- None recorded."))
    }
}
