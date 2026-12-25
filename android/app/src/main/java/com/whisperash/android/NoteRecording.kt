package com.whisperash.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** What [NoteRecording] needs from a recorder; [MicRecorder] in the app, a fake in tests. */
interface VoiceSource {
    val isRunning: Boolean
    val startedAt: Long
    val level: Double
    fun start()
    fun stop(): Recording
    fun cancel()
}

/**
 * The voice note being recorded. It belongs to the app process, not to a screen: turning the phone recreates
 * the screen, and when the recorder lived in the screen's state the recording was dropped with it.
 * The screen only shows [active] and sends Done / Cancel.
 */
object NoteRecording {
    const val NEW = "new"

    /** [into]: [NEW] or the id of the note the words are added to; [folderId]: the folder a new note goes in. */
    class Active(val into: String, val folderId: String?, internal val source: VoiceSource) {
        internal val finishing = AtomicBoolean(false)
        val appending get() = into != NEW
        val startedAt get() = source.startedAt
        val level get() = source.level
        val isRunning get() = source.isRunning
    }

    private val _active = MutableStateFlow<Active?>(null)
    val active: StateFlow<Active?> = _active

    /** The note to open once a recording is finished (the screen opens it and calls [opened]). */
    val toOpen = MutableStateFlow<String?>(null)

    /** Why the last recording could not be kept (the screen shows it and calls [errorShown]). */
    val error = MutableStateFlow<String?>(null)

    /**
     * Starts recording. Throws when the microphone can't be opened. While a recording is already running it is
     * kept and returned, so a screen that comes back after a rotation never starts a second one.
     */
    @Synchronized
    fun start(into: String, folderId: String?, make: () -> VoiceSource): Active {
        _active.value?.let { return it }
        val src = make()
        src.start()
        return Active(into, folderId, src).also { _active.value = it; error.value = null }
    }

    /** Stops and throws the recording away. */
    fun cancel() {
        val a = synchronized(this) { _active.value?.also { _active.value = null } } ?: return
        a.source.cancel()
    }

    /**
     * Stops the recording and hands it to [deliver] (which makes or picks the note and starts writing it down,
     * returning the note's id). Runs once even if Done is tapped twice or the time cap hits at the same moment.
     * Call it from a scope that outlives the screen.
     */
    fun finish(deliver: (Active, Recording) -> String, failed: (Exception) -> String = { it.message ?: "Recording failed" }) {
        val a = _active.value ?: return
        if (!a.finishing.compareAndSet(false, true)) return
        try {
            val rec = a.source.stop()
            val id = deliver(a, rec)
            toOpen.value = id
        } catch (e: Exception) {
            error.value = failed(e)
        } finally {
            synchronized(this) { if (_active.value === a) _active.value = null }
        }
    }

    /** Finishes by itself when the recorder stops on its own (the time cap), whichever screen is showing. */
    fun watchCap(scope: CoroutineScope, deliver: (Active, Recording) -> String) {
        val a = _active.value ?: return
        scope.launch {
            while (_active.value === a && a.isRunning) delay(250)
            if (_active.value === a) finish(deliver)
        }
    }

    fun opened() { toOpen.value = null }
    fun errorShown() { error.value = null }
}

/** The tab the app opens on: the recorder that is running, so turning the phone never hides it. */
object StartTab {
    fun pick(meetingRecording: Boolean, meetingIsDiary: Boolean, noteRecording: Boolean, home: Int, notes: Int, meetings: Int, diaries: Int): Int = when {
        noteRecording -> notes
        !meetingRecording -> home
        meetingIsDiary -> diaries
        else -> meetings
    }
}
