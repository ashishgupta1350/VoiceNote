package com.whisperash.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ask WhisperAsh: what a chat may read, which passages a question picks, the turns sent and the citations. */
class AssistantTest {
    private val day = 86_400_000L
    private val now = 1_800_000_000_000L
    private val docs = listOf(
        AskDoc("note", "n1", "Invoice for Ravi", now - 2 * day, "Send Ravi the invoice for the website work. Amount 45,000."),
        AskDoc("note", "n2", "Groceries", now - 1 * day, "- milk\n- eggs\n- bread"),
        AskDoc("diary", "d1", "Tuesday", now - 3 * day, "Aaj ka din accha tha. Gym gaya aur project khatam kiya."),
        AskDoc("meeting", "m1", "Design review", now - 40 * day, "Decided to ship the new invoice screen in March."),
    )

    @Test fun contextTogglesDatesAndPicksDecideWhatIsRead() {
        fun ids(c: ChatContext) = Retrieval.filter(docs, c).map { it.id }
        assertEquals(listOf("n1", "n2", "d1", "m1"), ids(ChatContext()))
        assertEquals(listOf("n1", "n2"), ids(ChatContext(diaries = false, meetings = false)))
        assertEquals(listOf("d1", "m1"), ids(ChatContext(notes = false)))
        assertEquals(listOf("n1", "n2", "d1"), ids(ChatContext(from = now - 10 * day)))
        assertEquals(listOf("m1"), ids(ChatContext(to = now - 10 * day)))
        // Picked items win over the toggles.
        assertEquals(listOf("m1"), ids(ChatContext(notes = false, meetings = false, ids = listOf("m1"))))
    }

    @Test fun theQuestionsWordsPickAndNumberTheSources() {
        val s = Retrieval.select(docs, "What did I say about the invoice for Ravi?", now = now)
        assertEquals("n1", s[0].id)
        assertEquals(1, s[0].n)
        assertTrue(s.any { it.id == "m1" })              // "invoice" in the meeting too
        assertFalse(s.any { it.id == "n2" })             // nothing in common with groceries
        // Hinglish words match too.
        assertEquals("d1", Retrieval.select(docs, "gym kab gaya tha?", now = now)[0].id)
    }

    @Test fun withNoMatchingWordTheNewestItemsAreUsedWithinTheBudget() {
        val s = Retrieval.select(docs, "summarise my week", now = now)
        assertEquals(listOf("n2", "n1", "d1", "m1"), s.map { it.id })
        val big = listOf(AskDoc("note", "x", "Long", now, "word ".repeat(20_000)))
        val cut = Retrieval.select(big, "word", now = now, budget = 3_000)
        assertTrue(cut.sumOf { it.text.length } <= 3_000)
    }

    @Test fun longTextsAreChunkedOnParagraphs() {
        assertEquals(listOf("short"), Retrieval.chunk("short"))
        val parts = Retrieval.chunk(("a".repeat(900) + "\n\n").repeat(3), 1_400)
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.length <= 1_400 })
    }

    @Test fun turnsAlternateStartWithTheUserAndEndWithSourcesAndQuestion() {
        val history = listOf(
            ChatMessage("1", "assistant", "hello", 1),
            ChatMessage("2", "user", "first", 2),
            ChatMessage("3", "assistant", "answer", 3),
            ChatMessage("4", "user", "unanswered", 4),
            ChatMessage("5", "assistant", "", 5, error = "failed"),
        )
        val sources = Retrieval.select(docs.take(1), "invoice", now = now)
        val turns = Retrieval.turns("And the amount?", history, sources)
        assertEquals(listOf("user", "model", "user"), turns.map { it.role })
        assertEquals("first", turns[0].text)
        assertTrue(turns.last().text.startsWith("<sources>\n[S1] Note: \"Invoice for Ravi\""))
        assertTrue(turns.last().text.endsWith("Question: And the amount?"))
    }

    @Test fun answersCiteSourcesAndThePromptFollowsTheToggles() {
        val sources = Retrieval.select(docs, "invoice", now = now)
        val cited = Retrieval.cited("Amount is 45,000 [S1]. Shipping in March [S2][S1].", sources)
        assertEquals(listOf(1, 2), cited.map { it.n })
        assertEquals("n1", cited[0].id)
        assertTrue(Retrieval.systemPrompt(true, "notes").contains("Google Search is available"))
        assertTrue(Retrieval.systemPrompt(false, "notes").contains("Web search is off"))
        assertEquals("notes, diaries and meeting transcripts and summaries", Retrieval.scopeLabel(ChatContext()))
        assertEquals("What did I decide about the…", Retrieval.fallbackTitle("What did I decide about the invoice?"))
    }

    @Test
    fun groqGetsASliceThatFitsItsPerMinuteLimit() {
        val turns = (0 until 10).map { Turn(if (it % 2 == 0) "user" else "model", "turn $it " + "x".repeat(3_000)) } +
            Turn("user", "word ".repeat(12_000) + "Question: what next?")
        val out = Retrieval.groqSlice(turns)
        assertTrue(out.sumOf { it.text.length } <= 12_100)
        assertEquals("user", out.first().role)
        assertTrue(out.last().text.endsWith("Question: what next?"))
        assertTrue(Retrieval.systemPrompt(false, "notes").contains("Reply in English unless"))
    }
}
