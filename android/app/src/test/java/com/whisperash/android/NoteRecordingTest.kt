package com.whisperash.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A voice note keeps recording when the phone is turned: the recording belongs to the app, not the screen. */
class NoteRecordingTest {
    private class FakeSource : VoiceSource {
        var starts = 0; var stops = 0; var cancels = 0
        override var isRunning = false
        override val startedAt = 1_000L
        override val level = 0.0
        override fun start() { starts++; isRunning = true }
        override fun stop(): Recording { stops++; isRunning = false; return Recording(File("a.m4a"), "audio/mp4", 5_000, 0.5, 4_000) }
        override fun cancel() { cancels++; isRunning = false }
    }

    @After fun clean() { NoteRecording.cancel(); NoteRecording.opened(); NoteRecording.errorShown() }

    @Test fun aRecreatedScreenFindsTheSameRecordingAndNeverStartsASecond() {
        val first = FakeSource()
        val a = NoteRecording.start(NoteRecording.NEW, "folder-1") { first }
        // The screen is destroyed and built again (rotation): it reads the running recording from the app.
        assertSame(a, NoteRecording.active.value)
        assertTrue(a.isRunning)
        // Home / the widget asking for a voice note again does not open the mic twice.
        val again = NoteRecording.start(NoteRecording.NEW, null) { FakeSource().also { throw AssertionError("second recorder made") } }
        assertSame(a, again)
        assertEquals(1, first.starts)
        assertEquals("folder-1", again.folderId)
    }

    @Test fun doneHandsTheRecordingOverOnceAndOpensTheNote() {
        val src = FakeSource()
        NoteRecording.start("note-7", null) { src }
        var delivered = 0
        val deliver: (NoteRecording.Active, Recording) -> String = { a, r -> delivered++; assertTrue(a.appending); assertEquals(5_000, r.durationMs); a.into }
        NoteRecording.finish(deliver)
        NoteRecording.finish(deliver)   // a second tap, or the time cap at the same moment
        assertEquals(1, delivered)
        assertEquals(1, src.stops)
        assertNull(NoteRecording.active.value)
        assertEquals("note-7", NoteRecording.toOpen.value)
    }

    @Test fun doneAndTheRecorderStoppingAtTheSameTimeMakeOneNote() {
        // The old screen finished once for the Done tap and again when its loop saw the recorder stop,
        // which saved every voice note twice. Two finishes racing must still deliver once.
        val slow = object : VoiceSource by FakeSource() {
            override fun stop(): Recording { Thread.sleep(150); return Recording(File("a.m4a"), "audio/mp4", 5_000, 0.5, 4_000) }
        }
        NoteRecording.start(NoteRecording.NEW, null) { slow }
        val delivered = java.util.concurrent.atomic.AtomicInteger()
        val threads = List(2) { Thread { NoteRecording.finish({ _, _ -> delivered.incrementAndGet(); "note-1" }) } }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertEquals(1, delivered.get())
        assertNull(NoteRecording.active.value)
    }

    @Test fun cancelThrowsTheRecordingAway() {
        val src = FakeSource()
        NoteRecording.start(NoteRecording.NEW, null) { src }
        NoteRecording.cancel()
        assertEquals(1, src.cancels)
        assertNull(NoteRecording.active.value)
        assertFalse(src.isRunning)
    }

    @Test fun aFailedStopIsReportedAndTheRecorderIsFreed() {
        val bad = object : VoiceSource by FakeSource() {
            override fun stop(): Recording = throw IllegalStateException("Nothing was recorded")
        }
        NoteRecording.start(NoteRecording.NEW, null) { bad }
        NoteRecording.finish({ _, _ -> error("not delivered") })
        assertNull(NoteRecording.active.value)
        assertEquals("Nothing was recorded", NoteRecording.error.value)
    }

    @Test fun aMicThatWontOpenLeavesNothingRunning() {
        val busy = object : VoiceSource by FakeSource() { override fun start() = throw IllegalStateException("Microphone is busy") }
        runCatching { NoteRecording.start(NoteRecording.NEW, null) { busy } }
        assertNull(NoteRecording.active.value)
    }

    @Test fun theAppOpensOnTheRecorderThatIsRunning() {
        fun pick(m: Boolean, d: Boolean, n: Boolean) = StartTab.pick(m, d, n, home = 0, notes = 1, meetings = 2, diaries = 3)
        assertEquals(0, pick(false, false, false))
        assertEquals(1, pick(false, false, true))
        assertEquals(2, pick(true, false, false))
        assertEquals(3, pick(true, true, false))
    }
}
