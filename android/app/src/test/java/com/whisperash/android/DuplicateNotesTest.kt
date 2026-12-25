package com.whisperash.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Voice notes the old recording screen saved twice: found, the right copy kept, the other binned. */
class DuplicateNotesTest {
    private val clip = AudioClip("/data/note-audio/rec-1.m4a", 30_000, 0)

    private fun note(id: String, created: Long, edited: Long = created + 5_000, body: String = "Okay so here is what I am going to do",
                     raw: String = "okay so here is what I am going to do", audio: List<AudioClip> = emptyList(), title: String = "Plan") =
        Note(id, title, body, raw, null, false, created, edited, audio = audio, editedMs = edited)

    @Test fun twoCopiesMadeMillisecondsApartArePairedAndTheOneWithTheRecordingStays() {
        val a = note("a", 1_000_000, audio = listOf(clip))
        val b = note("b", 1_000_047)                                  // 47 ms later, as in "Meta and Google Ads"
        val other = note("c", 1_900_000, title = "Something else")
        val pairs = DuplicateNotes.find(listOf(b, other, a))
        assertEquals(1, pairs.size)
        assertEquals("a", pairs[0].keep.id)
        assertEquals("b", pairs[0].drop.id)
    }

    @Test fun theCopyTheUserKeptWorkingOnStaysAndGetsTheRecording() {
        // "WhisperAsh rotation bug fix": one copy had more said into it 8 minutes later.
        val withClip = note("first", 2_000_000, edited = 2_002_300, audio = listOf(clip))
        val worked = note("second", 2_000_008, edited = 2_494_000, body = "longer text after adding more")
        val p = DuplicateNotes.find(listOf(withClip, worked)).single()
        assertEquals("second", p.keep.id)
        val saved = DuplicateNotes.resolve(p, now = 9_000_000)
        val kept = saved.single { it.id == "second" }
        val binned = saved.single { it.id == "first" }
        assertEquals(listOf(clip), kept.audio)                   // the recording moved over, not deleted
        assertTrue(binned.audio.isEmpty())                        // so emptying the bin later can't delete it
        assertEquals(9_000_000L, binned.binnedAt)
        assertNull(kept.binnedAt)
    }

    @Test fun bothWorkedOnMeansLeaveThemAlone() {
        val a = note("a", 3_000_000, edited = 3_500_000)
        val b = note("b", 3_000_005, edited = 3_900_000)
        assertTrue(DuplicateNotes.find(listOf(a, b)).isEmpty())
    }

    @Test fun anEmptyTwinGoesAndTheWrittenOneStays() {
        val empty = note("e", 4_000_000, body = "", raw = "", title = "")
        val typed = note("t", 4_000_002, body = "1. Figure out the protein shake", raw = "", title = "Protein")
        val p = DuplicateNotes.find(listOf(empty, typed)).single()
        assertEquals("t", p.keep.id)
        assertEquals("e", p.drop.id)
    }

    @Test fun notesMadeSecondsApartOrTypedOrBinnedOrBusyAreNotTouched() {
        assertTrue(DuplicateNotes.find(listOf(note("a", 5_000_000), note("b", 5_002_000))).isEmpty())           // 2 s apart
        assertTrue(DuplicateNotes.find(listOf(note("a", 6_000_000, raw = ""), note("b", 6_000_010, raw = ""))).isEmpty())  // typed
        assertTrue(DuplicateNotes.find(listOf(note("a", 7_000_000), note("b", 7_000_010).copy(binnedAt = 1))).isEmpty())
        assertTrue(DuplicateNotes.find(listOf(note("a", 8_000_000), note("b", 8_000_010)), busy = setOf("b")).isEmpty())
    }

    @Test fun withNoRecordingOrEditTheLongerTextStays() {
        val short = note("s", 9_000_000, body = "- Need to put notes here")
        val long = note("l", 9_000_023, body = "- Need to put notes made yesterday morning here today\n- Long list of things")
        assertEquals("l", DuplicateNotes.find(listOf(short, long)).single().keep.id)
    }
}
