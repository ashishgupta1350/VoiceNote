package com.whisperash.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Medium-style note editor: Markdown shortcuts, headings and quotes, italic, the live look and auto titles. */
class NoteEditorTest {
    private fun typeSpace(before: String): NoteFormat.Edit? = NoteFormat.shortcut(before, "$before ", before.length + 1)

    @Test fun shortcutsAtTheStartOfALineBecomeTheStoredMarkers() {
        assertEquals("- ", typeSpace("*")!!.text)
        assertEquals("- [ ] ", typeSpace("[]")!!.text)
        assertEquals("- [ ] ", typeSpace("[ ]")!!.text)
        assertEquals("- [ ] ", typeSpace("- []")!!.text)
        val e = typeSpace("Shopping\n  *")!!
        assertEquals("Shopping\n  - ", e.text)
        assertEquals(e.text.length, e.selStart)
        // Already the stored format, or not at a line start: left alone.
        assertNull(typeSpace("-"))
        assertNull(typeSpace("#"))
        assertNull(typeSpace("a *"))
        assertNull(NoteFormat.shortcut("*", "*x", 2))
    }

    @Test fun enterContinuesQuotesAndEndsAnEmptyOne() {
        val cont = NoteFormat.continueList("> wise", "> wise\n", 7)!!
        assertEquals("> wise\n> ", cont.text)
        val end = NoteFormat.continueList("> wise\n> ", "> wise\n> \n", 10)!!
        assertEquals("> wise\n", end.text)
    }

    @Test fun italicWrapsAndUnwrapsWithoutTouchingBold() {
        val on = NoteFormat.toggleItalic("a word here", 2, 6)
        assertEquals("a *word* here", on.text)
        assertEquals(3 to 7, on.selStart to on.selEnd)
        assertEquals("a word here", NoteFormat.toggleItalic(on.text, on.selStart, on.selEnd).text)
        assertEquals("a ***word*** here", NoteFormat.toggleItalic("a **word** here", 4, 8).text)
    }

    @Test fun headingsAndQuotesToggleOnTheSelectedLines() {
        val h = NoteFormat.toggleBlock("Plan\nmore", 1, 1, "# ")
        assertEquals("# Plan\nmore", h.text)
        assertEquals("## Plan\nmore", NoteFormat.toggleBlock(h.text, 3, 3, "## ").text)   // replaces the level
        assertEquals("Plan\nmore", NoteFormat.toggleBlock(h.text, 3, 3, "# ").text)
        assertEquals("> a\n> b", NoteFormat.toggleBlock("a\nb", 0, 3, "> ").text)
    }

    @Test fun headingsQuotesAndDividersShowAsTheirOwnBlocks() {
        val blocks = NoteBlocks.parse("# Plan\n## Week\n> said well\n---\n- [ ] milk\n**Total**")
        assertEquals(NoteBlock.Heading(0, 1, "Plan"), blocks[0])
        assertEquals(NoteBlock.Heading(1, 2, "Week"), blocks[1])
        assertEquals(NoteBlock.Quote(2, "said well"), blocks[2])
        assertEquals(NoteBlock.Divider(3), blocks[3])
        assertTrue(blocks[4] is NoteBlock.Todo)
        assertEquals(NoteBlock.Para(5, "**Total**"), blocks[5])
        // "#hashtag" is not a heading.
        assertEquals(NoteBlock.Para(0, "#tag"), NoteBlocks.parse("#tag")[0])
        val share = NotePrompts.shareText(Note("n", "T", "# Plan\n> q\n---", "", null, false, 0, 0))
        assertEquals("T\n\nPlan\n“q”\n———", share)
    }

    @Test fun theLiveLookKeepsEveryCharacterInPlace() {
        val src = "# Plan\n- [ ] milk\n- [x] eggs\n- bread\n> wise\n---\nsay **this** and *that*"
        val shown = NoteLook.shown(src)
        assertEquals(src.length, shown.length)
        val z = '​'
        assertEquals("$z${z}Plan", shown.lines()[0])
        assertEquals("☐$z$z$z$z milk", shown.lines()[1])
        assertEquals("☑$z$z$z$z eggs", shown.lines()[2])
        assertEquals("• bread", shown.lines()[3])
        assertEquals("▎ wise", shown.lines()[4])
        assertEquals("───", shown.lines()[5])
        assertEquals("say ${z}${z}this$z$z and ${z}that$z", shown.lines()[6])
    }

    @Test fun autoTitleFallsBackToTheFirstWordsWithoutMarkers() {
        assertEquals("call Ravi about the invoice today…",
            NotePrompts.fallbackTitleOf("- [ ] call **Ravi** about the invoice today please"))
        assertEquals("Plan ship it", NotePrompts.fallbackTitleOf("# Plan\n---\nship it."))
        assertEquals("Grocery run", NotePrompts.cleanTitle("Title: \"Grocery run.\"\nextra"))
        assertEquals("Note", NotePrompts.fallbackTitleOf("  "))
    }

    @Test
    fun noteTimeLineShowsWrittenAndEdited() {
        val t = 1_797_312_000_000L
        assertEquals(NoteTimes.format(t), NoteTimes.line(t, t + 20_000L))
        assertEquals(NoteTimes.format(t) + " · Edited " + NoteTimes.format(t + 3_600_000L), NoteTimes.line(t, t + 3_600_000L))
        assertEquals("Edited " + NoteTimes.format(t), NoteTimes.line(0L, t))
        assertEquals("", NoteTimes.line(0L, 0L))
    }
}
