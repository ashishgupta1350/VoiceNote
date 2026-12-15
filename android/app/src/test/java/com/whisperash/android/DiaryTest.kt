package com.whisperash.android

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DiaryTest {
    @Test fun diaryPromptAndSummaryUsePersonalVoice() {
        var prompt = ""
        val engine = object : AudioEngine {
            override val name = "gemini"
            override val needsRomanize = false
            override fun transcribe(part: MeetingPart, input: String): List<String> {
                prompt = input
                return listOf("[00:00] Kal main park gaya")
            }
        }
        val text = object : TextEngine {
            override val name = "gemini"
            override val maxWords = 6000
            override fun complete(system: String, user: String): String {
                assertTrue(system.contains("first person"))
                return "Title: Walk in the park\nSummary:\nI went to the park."
            }
        }
        val chain = MeetingChain(listOf(engine), listOf(text), kind = RecordingKind.DIARY)
        val result = chain.transcribePart(MeetingPart(0, 1, File("fixture.m4a"), "audio/mp4", 0, 1000, true), null)
        assertTrue(prompt.contains("Do not add speaker labels"))
        assertEquals("Walk in the park", chain.summarize(result.lines.single())?.title)
        assertEquals("Kal main park gaya", DiaryText.themeFromTranscript(result.lines.single()))
        assertTrue(DiaryText.title(1, "Walk in the park").endsWith(" · Walk in the park"))
        assertNotEquals(RecordingKind.DIARY.wireName, RecordingKind.MEETING.wireName)
    }

    // ---------- "Add more" ----------

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) =
        java.util.Calendar.getInstance().apply { clear(); set(y, mo, d, h, mi) }.timeInMillis

    @Test fun addedMarkerMatchesTheDesktopApp() {
        assertEquals("(Added 15 Dec 2026, 09:05)", DiaryText.addedMarker(at(2026, 11, 15, 9, 5)))
        assertEquals("(Added 3 Sep 2026, 21:40)", DiaryText.addedMarker(at(2026, 8, 3, 21, 40)))
    }

    @Test fun onlyTheAppsDatedTitlesAreRewritten() {
        assertTrue(DiaryText.isAutoTitle("15 Dec 2026"))
        assertTrue(DiaryText.isAutoTitle("15 Dec 2026 · Starting a brief voice diary"))
        assertTrue(DiaryText.isAutoTitle("3 Sept 2026 · From the PC"))
        assertTrue(DiaryText.isAutoTitle(DiaryText.title(at(2026, 11, 15, 12, 0), "Theme")))
        assertFalse(DiaryText.isAutoTitle("Trip to Jaipur"))
        assertFalse(DiaryText.isAutoTitle("Trip on 15 Dec 2026"))
    }

    @Test fun segmentsRoundTripAndNextName() {
        val segs = listOf(
            DiarySegment("", 0, 6_000, 0, true),
            DiarySegment("add-1", 6_000, 9_000, 1_765_000_000_000, false),
        )
        assertEquals(segs, DiarySegments.parse(DiarySegments.format(segs)))
        assertEquals("add-2", DiarySegments.nextName(segs))
        assertEquals("add-1", DiarySegments.nextName(listOf(DiarySegment("", 0, 1, 0, true))))
        assertTrue(DiarySegments.parse("garbage\n\n").isEmpty())
    }

    @Test fun addedSpeechContinuesTheEntrysTimes() {
        val seg = DiarySegment("add-1", 65_000, 4_000, at(2026, 11, 15, 12, 50), false)
        val text = DiarySegments.segmentText(seg, "[00:02] Doosra\n\n[00:03] Teesra")
        assertEquals("(Added 15 Dec 2026, 12:50)\n[01:07] Doosra\n[01:08] Teesra", text)
        assertEquals("[00:00] Pehla\n$text", DiarySegments.append("[00:00] Pehla\n", text))
        assertEquals(text, DiarySegments.append(DiaryAdd.NO_SPEECH, text))
        // The first recording has no "(Added …)" line.
        assertEquals("[00:01] A", DiarySegments.segmentText(DiarySegment("", 0, 1_000, 0, false), "[00:01] A"))
    }

    @Test fun reTranscribeNeedsAudioForTheWholeEntry() {
        val segs = listOf(DiarySegment("", 0, 6_000, 0, true), DiarySegment("add-1", 6_000, 4_000, 1, true))
        assertTrue(DiarySegments.covers(segs, 10_000) { true })
        assertFalse("another device added a minute", DiarySegments.covers(segs, 70_000) { true })
        assertFalse("a recording is missing", DiarySegments.covers(segs, 10_000) { it.name.isNotEmpty() })
        // An entry from another device: its own text has no audio here, the addition starts later.
        val remote = listOf(DiarySegment("", 0, 40_000, 0, true), DiarySegment("add-1", 40_000, 5_000, 1, true))
        assertFalse(DiarySegments.covers(remote, 45_000) { it.name.isNotEmpty() })
        assertFalse(DiarySegments.covers(emptyList(), 0) { true })
    }

    @Test fun titlesShowWithoutTheirDate() {
        assertEquals("Starting a brief voice diary", DiaryText.displayTitle("15 Dec 2026 · Starting a brief voice diary"))
        assertEquals("Gym", DiaryText.displayTitle("3 Sept 2026 · Gym"))
        assertEquals("", DiaryText.displayTitle("15 Dec 2026"))
        assertEquals("My gym day", DiaryText.displayTitle("My gym day"))
        assertEquals("Trip on 15 Dec 2026", DiaryText.displayTitle("Trip on 15 Dec 2026"))
    }

    @Test fun sectionedEntriesAndTheirMarkdown() {
        val entry = "## In short\nI met **Ravi**.\n\n## To-dos\n- [ ] Go to the gym at 5\n- [x] Call Mom\n\n## Key points\n- One\n  - nested\n1. First\n\n## In my own words\n> Aaj ka din accha tha"
        assertTrue(DiaryText.isSectioned(entry))
        assertFalse(DiaryText.isSectioned("I started a diary.\n\nThen I went home."))
        val blocks = DiaryLook.parse(entry)
        assertEquals(DiaryLook.Block.Heading("In short", 2), blocks[0])
        assertEquals(DiaryLook.Block.Paragraph("I met **Ravi**."), blocks[1])
        assertEquals(DiaryLook.Block.Task("Go to the gym at 5", false), blocks[3])
        assertEquals(DiaryLook.Block.Task("Call Mom", true), blocks[4])
        assertEquals(DiaryLook.Block.Bullet("nested", 1), blocks[7])
        assertEquals(DiaryLook.Block.Numbered("1", "First"), blocks[8])
        assertEquals(DiaryLook.Block.Quote("Aaj ka din accha tha"), blocks.last())
        assertEquals("I met Ravi.", DiaryLook.inline("I met **Ravi**.").text)
        // An older entry: paragraphs, lines of one paragraph joined.
        assertEquals(listOf(DiaryLook.Block.Paragraph("One two"), DiaryLook.Block.Paragraph("Three")), DiaryLook.parse("One\ntwo\n\nThree"))
    }

    @Test fun olderMeetingSummariesGetHeadingsAsOnTheDesktop() {
        val old = "Summary:\nWe met.\nKey points:\n- one\nDecisions:\n- None\nAction items:\n- Ravi → send deck → Friday"
        assertEquals(
            "## Overview\n\nWe met.\n\n## Key points\n\n- one\n\n## Decisions\n\n- None\n\n## Action items\n\n- **Ravi**: send deck · Friday",
            DiaryLook.meetingSummaryMarkdown(old),
        )
        val v2 = "We met.\n\n## Decisions\n- Ship it"
        assertEquals(v2, DiaryLook.meetingSummaryMarkdown(v2))
        assertEquals("1. Pricing" to "12:30", DiaryLook.splitTime("1. Pricing [12:30]"))
        assertEquals("Pricing" to null, DiaryLook.splitTime("Pricing"))
    }

    @Test fun theEntryPromptAsksForEverySection() {
        for (h in listOf("## In short", "## Key points", "## What happened", "## What's next", "## Thoughts and feelings",
            "## To-dos", "## People, places and projects", "## In my own words")) assertTrue(h, DiaryPrompts.SUMMARY.contains(h))
        assertTrue(DiaryPrompts.SUMMARY.contains("Title: "))
    }
}
