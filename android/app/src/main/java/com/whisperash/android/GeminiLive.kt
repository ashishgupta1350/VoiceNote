package com.whisperash.android

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.sqrt

/**
 * What Gemini Live has transcribed so far, and whether anything may still be missing. The same rules as the
 * desktop (app/src/helpers/geminiLiveStreaming.js); keep them in step.
 */
class LiveTurns {
    private val finals = ArrayList<String>()
    private var partial = ""
    private var endedAt = 0L
    private var lastSoundAt = 0L

    /** The server has answered everything it heard; speech reopens it. */
    var ended = false
        private set
    /** Counts the server's answers, to notice a new one. */
    var answers = 0
        private set

    fun sent(rms: Double, now: Long) {
        if (rms >= LevelMeter.SPEECH_WINDOW_RMS) lastSoundAt = now
        if (rms >= REOPEN_RMS) ended = false
    }

    /** Partials replace each other; they are not appended. */
    fun partial(text: String) {
        partial = text
        ended = false
        answers++
    }

    fun final(text: String) {
        finals += text
        partial = ""
        answers++
    }

    fun complete(now: Long) {
        ended = true
        endedAt = now
        answers++
    }

    /** The turn closed with sound too close to that (or after it) to have been part of it: a last word may be on its way. */
    fun lastWordsMayBeMissing(streamEndAt: Long) =
        ended && lastSoundAt > endedAt - CLOSE_LAG_MS && endedAt < streamEndAt + CLOSE_LAG_MS / 2

    fun text(): String {
        // A partial sometimes restates the finished turns first; only what follows is new.
        var open = partial
        for (f in finals) {
            val rest = open.trimStart()
            if (!rest.startsWith(f)) break
            open = rest.substring(f.length)
        }
        return (finals + open.trim()).filter { it.isNotEmpty() }.joinToString(" ")
    }

    companion object {
        const val REOPEN_RMS = 0.012
        const val CLOSE_LAG_MS = 300L

        fun rms(pcm: ByteArray, len: Int): Double {
            val s = ByteBuffer.wrap(pcm, 0, len).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            if (!s.hasRemaining()) return 0.0
            val n = s.remaining()
            var sum = 0.0
            while (s.hasRemaining()) { val v = s.get() / 32768.0; sum += v * v }
            return sqrt(sum / n)
        }
    }
}

/**
 * One dictation streamed to Gemini Live while it is recorded, so the text is ready about half a second after
 * you stop. The normal recording is made beside it: [finish] returns null unless Gemini received every byte
 * and finished its text, and the caller then transcribes the recording instead.
 */
class GeminiLiveSession(http: OkHttpClient, private val target: ApiTarget) : WebSocketListener() {
    private val client = http.newBuilder().retryOnConnectionFailure(false).build()
    private val lock = Object()
    private val turns = LiveTurns()
    private val waiting = ArrayList<ByteArray>()
    private var socket: WebSocket? = null
    private var dictionary: List<String> = emptyList()
    private var ready = false
    private var broken = false
    private var setupAt = 0L
    private var setupMs = 0L

    fun open(dictionary: List<String>) = synchronized(lock) {
        if (broken) return
        this.dictionary = dictionary
        socket = client.newWebSocket(Request.Builder().url("$URL?key=${target.token}").build(), this)
    }

    /** One chunk of 16 kHz 16-bit mono PCM, in recording order. */
    fun feed(pcm: ByteArray, len: Int) = synchronized(lock) {
        if (broken) return
        if (ready) send(pcm.copyOf(len)) else waiting += pcm.copyOf(len)
        if (waiting.size > MAX_WAITING) fail()
    }

    private fun send(pcm: ByteArray) {
        val audio = JSONObject().put("data", Base64.getEncoder().encodeToString(pcm)).put("mimeType", "audio/pcm;rate=16000")
        if (socket?.send(JSONObject().put("realtimeInput", JSONObject().put("audio", audio)).toString()) != true) return fail()
        turns.sent(LiveTurns.rms(pcm, pcm.size), System.currentTimeMillis())
    }

    /** After the recorder stopped: the whole transcript, or null when any of it may be missing. Blocks up to ~5 s. */
    fun finish(): String? {
        try {
            synchronized(lock) {
                waitUntil(System.currentTimeMillis() + READY_WAIT_MS) { ready }
                if (!ready || broken) return null
                val endAt = System.currentTimeMillis()
                if (socket?.send("""{"realtimeInput":{"audioStreamEnd":true}}""") != true) return null
                waitUntil(endAt + FINAL_WAIT_MS) { turns.ended }
                if (turns.lastWordsMayBeMissing(endAt)) {
                    val seen = turns.answers
                    // Silence for this long is the server's answer that it heard nothing more.
                    waitUntil(System.currentTimeMillis() + LATE_ANSWER_MS + setupMs.coerceAtMost(1_000)) { turns.answers != seen }
                    waitUntil(endAt + FINAL_WAIT_MS) { turns.ended }
                }
                return if (turns.ended && !broken) turns.text() else null
            }
        } finally {
            close()
        }
    }

    fun close() = synchronized(lock) {
        broken = true
        waiting.clear()
        socket?.close(1000, null)
        socket = null
        lock.notifyAll()
    }

    private fun fail() {
        broken = true
        waiting.clear()
        lock.notifyAll()
    }

    private fun waitUntil(deadline: Long, done: () -> Boolean) {
        while (!done() && !broken) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return
            lock.wait(left)
        }
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        synchronized(lock) { setupAt = System.currentTimeMillis() }
        val transcription = JSONObject()
        if (dictionary.isNotEmpty()) transcription.put("customVocabulary", JSONArray(dictionary.take(MAX_VOCABULARY)))
        webSocket.send(
            JSONObject().put("setup", JSONObject().put("model", "models/$MODEL")
                .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT")))
                .put("inputAudioTranscription", transcription)).toString()
        )
    }

    // The server answers in binary frames.
    override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) = onMessage(webSocket, bytes.utf8())

    override fun onMessage(webSocket: WebSocket, text: String) {
        val message = try { JSONObject(text) } catch (_: Exception) { return }
        synchronized(lock) {
            if (broken) return
            if (message.has("setupComplete") && !ready) {
                setupMs = System.currentTimeMillis() - setupAt
                ready = true
                for (pcm in waiting) if (!broken) send(pcm)
                waiting.clear()
            }
            message.optJSONObject("serverContent")?.let { c ->
                c.optJSONObject("interimInputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let(turns::partial)
                c.optJSONObject("inputTranscription")?.optString("text")?.trim()?.takeIf { it.isNotEmpty() }?.let(turns::final)
                if (c.optBoolean("generationComplete")) turns.complete(System.currentTimeMillis())
            }
            lock.notifyAll()
        }
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = synchronized(lock) { fail() }
    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = synchronized(lock) { fail() }

    companion object {
        /** Same model as the desktop's GEMINI_LIVE_DICTATION_MODEL. */
        const val MODEL = "gemini-transcribe-live-1"
        private const val URL =
            "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        private const val MAX_VOCABULARY = 100
        private const val MAX_WAITING = 300 // 30 s of 100 ms chunks
        private const val READY_WAIT_MS = 2_000L
        private const val FINAL_WAIT_MS = 3_000L
        private const val LATE_ANSWER_MS = 800L
    }
}
