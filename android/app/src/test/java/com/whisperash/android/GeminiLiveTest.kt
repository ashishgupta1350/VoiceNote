package com.whisperash.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveTest {
    private val quiet = 0.005 // a quiet phone mic
    private val loud = 0.1

    @Test fun joinsTurnsAndTheOpenPartial() {
        val t = LiveTurns()
        t.partial("See")
        t.partial("See you")
        t.final("See you Tuesday.")
        assertEquals("See you Tuesday.", t.text())
        t.partial("See you Tuesday. No")
        assertEquals("See you Tuesday. No", t.text())
        t.final("No, wait.")
        assertEquals("See you Tuesday. No, wait.", t.text())
    }

    @Test fun speechReopensAClosedTurn() {
        val t = LiveTurns()
        t.sent(loud, 1_000)
        assertFalse(t.ended)
        t.complete(2_000)
        assertTrue(t.ended)
        t.sent(quiet, 2_500)
        assertTrue(t.ended)
        t.sent(loud, 2_600)
        assertFalse(t.ended)
    }

    @Test fun quietLastWordAfterAPauseIsWaitedFor() {
        val t = LiveTurns()
        t.sent(loud, 1_000)
        t.complete(2_000)
        assertFalse("silence since the turn closed", t.lastWordsMayBeMissing(3_000))
        t.sent(quiet, 2_900)
        assertTrue(t.lastWordsMayBeMissing(3_000))
        // Gemini's answer after the stream ended covers it.
        t.final("No, wait.")
        t.complete(3_400)
        assertFalse(t.lastWordsMayBeMissing(3_000))
    }

    @Test fun anOlderTurnClosingJustAfterReleaseIsNotTheLastAnswer() {
        val t = LiveTurns()
        t.sent(loud, 2_990)
        t.complete(3_050)
        assertTrue(t.lastWordsMayBeMissing(3_000))
    }

    @Test fun measuresLoudness() {
        val pcm = ByteArray(3_200)
        assertEquals(0.0, LiveTurns.rms(pcm, pcm.size), 0.0)
        for (i in pcm.indices step 2) pcm[i + 1] = 0x40 // 0.5
        assertEquals(0.5, LiveTurns.rms(pcm, pcm.size), 0.001)
        assertEquals(0.0, LiveTurns.rms(pcm, 0), 0.0)
    }

    @Test fun uploadTimeGrowsWithTheFile() {
        assertEquals(10_000, GroqClient.uploadTimeoutMs(0))
        assertEquals(22_500, GroqClient.uploadTimeoutMs(100_000))
    }
}
