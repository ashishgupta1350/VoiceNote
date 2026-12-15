package com.whisperash.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Meeting notes v2 (Key points + Summary), as on the desktop (app/test/helpers/whisperashMeetings.test.js). */
class MeetingNotesTest {
    private val summary = """# Summary
The team met to plan the launch.

**Decisions:**
- Launch on 5 March.

Action items:
- [ ] **Ravi**: Send the price list. (Due: Friday)

### Open questions
- None recorded."""

    private fun answer(title: String = "Launch plan for March") = """Title: $title

# Key points
## Launch date [00:10]
- Ravi said the launch moves to **5 March**.
## Pricing [03:20]
- The price stays at ₹499.

$summary"""

    private fun engine(name: String, paced: Boolean = false, calls: MutableList<String> = ArrayList(), result: (String, String) -> String) =
        object : NotesEngine {
            override val name = name
            override val paced = paced
            override fun complete(system: String, user: String): String {
                calls += name
                return result(system, user)
            }
        }

    /** A clock that moves only when the code sleeps. */
    private class FakeClock {
        var now = 0L
        val sleeps = ArrayList<Long>()
        fun sleep(ms: Long) { sleeps += ms; now += ms }
    }

    @Test fun parsesTitleKeyPointsAndSummary() {
        val n = MeetingText.parseNotes(answer())
        assertEquals("Launch plan for March", n.title)
        assertEquals(
            "## 1. Launch date [00:10]\n- Ravi said the launch moves to **5 March**.\n## 2. Pricing [03:20]\n- The price stays at ₹499.",
            n.keyPoints)
        assertTrue(n.summary.startsWith("The team met to plan the launch."))
        assertTrue(n.summary.contains("## Decisions\n- Launch on 5 March."))
        assertTrue(n.summary.contains("## Action items\n- [ ] **Ravi**: Send the price list. (Due: Friday)"))
        assertTrue(n.summary.contains("## Open questions\n- None recorded."))
        assertFalse(n.summary.contains("\n\n\n"))
    }

    @Test fun missingSectionsComeBackEmpty() {
        val n = MeetingText.parseNotes("Title: x\n# Key points\n## A [00:00]\n- a")
        assertEquals("## 1. A [00:00]\n- a", n.keyPoints)
        assertEquals("", n.summary)
        assertEquals("", MeetingText.parseNotes("Just some text").keyPoints)
    }

    @Test fun topicsAreRenumbered() {
        assertEquals("## 1. A\n- x\n## 2. B", MeetingText.numberTopics("## 3. A\n- x\n## 7) B"))
    }

    @Test fun promptsAskForBothParts() {
        val p = MeetingPrompts.NOTES_PROMPT
        assertTrue(p.startsWith(MeetingPrompts.NOTES_RULES))
        assertTrue(p.contains("Title: <5 to 8 words"))
        assertTrue(p.contains("# Key points\n") && p.contains("# Summary\n"))
        assertTrue(p.contains("- [ ] **<Owner, or \"Unassigned\">**"))
        assertTrue(p.contains("Never invent names, owners, dates, numbers or decisions"))
        val part = MeetingPrompts.notesPart(2, 3)
        assertTrue(part.contains("This is part 2 of 3 of a longer meeting transcript."))
        assertFalse(part.contains("Title:"))
        assertTrue(MeetingPrompts.NOTES_MERGE_PROMPT.endsWith(MeetingPrompts.SUMMARY_FORMAT))
    }

    /** The prompts must stay word for word the desktop's. */
    @Test fun promptsMatchTheDesktop() {
        val js = File("../../app/src/helpers/whisperashMeetings.js")
        assumeTrue("desktop source not found", js.exists())
        val src = js.readText().replace("\r\n", "\n")
        for (text in listOf(MeetingPrompts.NOTES_RULES, MeetingPrompts.KEY_POINTS_FORMAT, MeetingPrompts.SUMMARY_FORMAT)) {
            assertTrue(text.take(60), src.contains("`$text`"))
        }
        val merge = MeetingPrompts.NOTES_MERGE_PROMPT.substringBefore("\n\nReply in Markdown")
        assertTrue(src.contains("const NOTES_MERGE_PROMPT = `$merge"))
        assertTrue(src.contains("This is part {n} of {total} of a longer meeting transcript. Write notes for this part only."))
    }

    @Test fun geminiFlashThenFlashLiteThenGroq() {
        val calls = ArrayList<String>()
        val notes = MeetingNotesWriter(listOf(
            engine("flash", calls = calls) { _, _ -> throw ApiException(503, "Gemini", "busy") },
            engine("lite", calls = calls) { _, _ -> "Title: x\n# Key points\n## A [00:00]\n- a" }, // no summary: a failure
            engine("groq", paced = true, calls = calls) { system, _ ->
                assertEquals(MeetingPrompts.NOTES_PROMPT, system); answer()
            },
        ), TokenPacer()).write("[00:00] Speaker 1: hello")
        assertEquals(listOf("flash", "lite", "groq"), calls)
        assertEquals("Launch plan for March", notes.title)
        assertTrue(notes.keyPoints.startsWith("## 1. Launch date"))
    }

    @Test fun accountRefusalStopsWithoutFallback() {
        val writer = MeetingNotesWriter(listOf(
            engine("flash") { _, _ -> throw ApiException(429, "WhisperAsh", "limit", "meeting_limit") },
            engine("groq", paced = true) { _, _ -> fail("not reached"); "" },
        ))
        try { writer.write("[00:00] Speaker 1: hi"); fail("should stop") } catch (_: MeetingStopped) {}
    }

    @Test fun everyEngineFailingGivesTheReasons() {
        try {
            MeetingNotesWriter(listOf(engine("flash") { _, _ -> throw ApiException(500, "Gemini", "down") })).write("x")
            fail("should fail")
        } catch (e: MeetingFailed) {
            assertTrue(e.detail, e.detail.contains("flash: down"))
        }
        try { MeetingNotesWriter(emptyList()).write("x"); fail("should fail") } catch (e: MeetingFailed) {
            assertEquals(MeetingNotesWriter.NO_ENGINE, e.detail)
        }
        assertEquals("", MeetingNotesWriter(emptyList()).write("  ").keyPoints)
    }

    @Test fun longTranscriptOnGroqGoesInPartsUnderTheMinuteLimit() {
        val clock = FakeClock()
        val pacer = TokenPacer(now = { clock.now }, sleep = clock::sleep)
        // ~ 9,000 tokens of transcript: four parts of at most 2,600.
        val lines = (0 until 300).map { "[%02d:%02d] Speaker %d: %s".format(it / 60, it % 60, it % 3 + 1, "kal tak report bhej dunga ".repeat(3).trim()) }
        val seen = ArrayList<Pair<Long, Int>>()
        val progress = ArrayList<String>()
        val groq = engine("groq", paced = true) { system, user ->
            seen += clock.now to (MeetingText.estimateTokens(system) + MeetingText.estimateTokens(user) + GroqMeetingClient.MAX_TOKENS)
            if (system == MeetingPrompts.NOTES_MERGE_PROMPT) "Title: Weekly report review\n# Summary\nMerged overview.\n\n## Decisions\n- None recorded."
            else "# Key points\n## Report [00:00]\n- Point.\n# Summary\nPart overview.\n\n## Action items\n- [ ] **Speaker 1**: Send the report. (Due: kal)"
        }
        val notes = MeetingNotesWriter(listOf(groq), pacer, clock::sleep).write(lines.joinToString("\n")) { p, n -> progress += "$p/$n" }
        val parts = seen.size - 1
        assertTrue("parts: $parts", parts >= 3)
        assertEquals((1..parts).map { "$it/$parts" }, progress)
        assertEquals("Weekly report review", notes.title)
        assertEquals("Merged overview.\n\n## Decisions\n- None recorded.", notes.summary)
        assertEquals((1..parts).joinToString("\n") { "## $it. Report [00:00]\n- Point." }.replace("\n## ", "\n\n## "), notes.keyPoints)
        // No rolling minute ever asks Groq for more than its free tier's 8,000 tokens (prompt + longest answer).
        for ((at, _) in seen) {
            val inWindow = seen.filter { it.first in (at - 59_999)..at }.sumOf { it.second }
            assertTrue("$inWindow tokens in the minute up to $at", inWindow <= 8_000)
        }
        assertTrue(clock.sleeps.isNotEmpty())
    }

    @Test fun failedMergeJoinsThePartSummaries() {
        val joined = MeetingText.joinPartSummaries(listOf(
            "First overview.\n\n## Decisions\n- A.\n\n## Action items\n- None recorded.",
            "Second overview.\n\n## Decisions\n- B.\n\n## Open questions\n- Why?",
        ))
        assertEquals(
            "First overview.\n\nSecond overview.\n\n## Decisions\n- A.\n- B.\n\n## Action items\n- None recorded.\n\n## Open questions\n- Why?",
            joined)
    }

    @Test fun rateLimitWaitsAndRetries() {
        val clock = FakeClock()
        var n = 0
        val groq = engine("groq", paced = true) { _, _ ->
            if (n++ < 2) throw ApiException(429, "Groq", "Groq 429: rate limit") else answer()
        }
        val notes = MeetingNotesWriter(listOf(groq), TokenPacer(now = { clock.now }, sleep = clock::sleep), clock::sleep).write("[00:00] Speaker 1: hi")
        assertEquals(3, n)
        assertTrue(clock.sleeps.count { it == MeetingNotesWriter.RATE_LIMIT_WAIT_MS } == 2)
        assertEquals("Launch plan for March", notes.title)
    }

    @Test fun pacerWaitsForRoomAndGivesBackFailedCalls() {
        val clock = FakeClock()
        val pacer = TokenPacer(limit = 100, now = { clock.now }, sleep = clock::sleep)
        val a = pacer.take(70)
        clock.now = 1_000
        pacer.take(30)
        assertTrue(clock.sleeps.isEmpty())
        pacer.take(10) // no room until the first booking is a minute old
        assertEquals(listOf(59_000L), clock.sleeps)
        assertEquals(70, a.tokens)
        // A call that failed gives its tokens back: the next one goes at once.
        val other = TokenPacer(limit = 100, now = { clock.now }, sleep = clock::sleep)
        clock.sleeps.clear()
        other.release(other.take(80))
        other.take(80)
        assertTrue(clock.sleeps.isEmpty())
        // A single call bigger than the limit still goes once the minute is empty.
        val big = TokenPacer(limit = 10, now = { clock.now }, sleep = clock::sleep)
        assertEquals(500, big.take(500).tokens)
    }

    @Test fun shareTextHasKeyPointsThenSummary() {
        val m = Meeting("1", "Launch", "Overview.\n\n## Decisions\n- A.", "[00:00] Speaker 1: hi", "gemini", 60_000, 0, 0, null,
            "done", null, keyPoints = "## 1. Launch [00:00]\n- Point.")
        val t = MeetingText.shareText(m)
        assertTrue(t.indexOf("Key points\n## 1. Launch") < t.indexOf("Summary\nOverview."))
        assertTrue(t.endsWith("Transcript\n[00:00] Speaker 1: hi"))
        // Older meetings: the summary as it was written.
        val old = MeetingText.shareText(m.copy(keyPoints = "", summary = "Summary:\nShort call."))
        assertTrue(old.contains("\n\nSummary:\nShort call.\n\n"))
        assertFalse(old.contains("Key points"))
    }

    @Test fun listPreviewSkipsHeadingsAndEmptySections() {
        assertEquals("The team met. Launch on 5 March. Ravi: Send it. (Due: Friday)",
            MeetingText.preview("The team met.\n\n## Decisions\n- Launch on 5 March.\n\n## Action items\n- [ ] **Ravi**: Send it. (Due: Friday)\n\n## Open questions\n- None recorded."))
    }

    @Test fun notesTitleIsOptional() {
        assertNull(MeetingText.parseNotes("# Key points\n## A [00:00]\n- a\n# Summary\nOverview.").title)
    }
}
