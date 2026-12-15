package com.whisperash.android

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** The WhisperAsh account refused (limit, paused, signed out): no other provider would help. */
class MeetingStopped(message: String) : Exception(message)

/** Every provider failed some part; the audio is kept for Retry. */
class MeetingFailed(message: String, val detail: String = message) : Exception(message)

/** One part's audio. [index] from 0, [total] parts in the meeting. */
data class MeetingPart(
    val index: Int, val total: Int, val file: File, val mime: String,
    val startMs: Long, val durationMs: Long, val hasSpeech: Boolean,
)

/** One part's transcript lines, times from the start of the part. engine "" = no speech, nothing sent. */
data class PartResult(val index: Int, val engine: String, val lines: List<String>)

interface AudioEngine {
    val name: String
    /** Deepgram / Groq output goes through the ROMANIZE pass; Gemini writes Roman script itself. */
    val needsRomanize: Boolean
    fun transcribe(part: MeetingPart, prompt: String): List<String>
}

interface TextEngine {
    val name: String
    /** Most words of transcript per ROMANIZE call (the answer must fit the model's output limit). */
    val maxWords: Int
    fun complete(system: String, user: String): String
}

/** A text engine for meeting notes. [paced] = Groq: kept under its per-minute token limit, long transcripts in parts. */
interface NotesEngine {
    val name: String
    val paced: Boolean
    fun complete(system: String, user: String): String
}

/**
 * Groq's free tier allows 8,000 tokens a minute (prompt + answer). Each call books its tokens in a rolling
 * minute and waits while there is no room. One pacer for the whole phone: every meeting shares the key.
 */
class TokenPacer(
    private val limit: Int = GROQ_TOKENS_PER_MINUTE,
    private val windowMs: Long = 60_000,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    class Entry(val at: Long, val tokens: Int)
    private val spent = ArrayList<Entry>()

    fun take(tokens: Int): Entry {
        // Bounded, so a clock that never moves (a test's fake sleep) can't spin forever.
        repeat(50) {
            val wait = synchronized(spent) {
                val t = now()
                spent.removeAll { t - it.at >= windowMs }
                if (spent.isEmpty() || spent.sumOf { it.tokens } + tokens <= limit) return Entry(t, tokens).also { spent += it }
                maxOf(50L, spent[0].at + windowMs - t)
            }
            sleep(wait)
        }
        return synchronized(spent) { Entry(now(), tokens).also { spent += it } }
    }

    /** A call that failed before Groq counted it gives its tokens back. */
    fun release(e: Entry) { synchronized(spent) { spent.remove(e) } }

    companion object {
        const val GROQ_TOKENS_PER_MINUTE = 7600
        val shared = TokenPacer()
    }
}

/**
 * Meeting notes v2 (Key points + Summary), as on the desktop (whisperashMeetings.js writeNotes): the engines in
 * order (Gemini 3.6 Flash, Gemini Flash-Lite, then Groq). A Groq transcript too long for one call under the
 * per-minute limit is noted part by part, then the parts' summaries are merged.
 */
class MeetingNotesWriter(
    private val engines: List<NotesEngine>,
    private val pacer: TokenPacer = TokenPacer.shared,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val log: (String) -> Unit = {},
) {
    /** Throws [MeetingStopped] (the account said no) or [MeetingFailed] (every engine failed; detail = why). */
    fun write(transcript: String, onPart: (part: Int, parts: Int) -> Unit = { _, _ -> }): MeetingNotes {
        val text = transcript.trim()
        if (text.isEmpty()) return MeetingNotes(null, "", "")
        if (engines.isEmpty()) throw MeetingFailed(NO_ENGINE)
        val errors = ArrayList<String>()
        for (e in engines) {
            try {
                if (e.paced) return pacedNotes(e, text, onPart)
                val notes = MeetingText.parseNotes(e.complete(MeetingPrompts.NOTES_PROMPT, text))
                if (notes.keyPoints.isBlank() || notes.summary.isBlank()) throw IllegalStateException("incomplete notes")
                return notes
            } catch (ex: Exception) {
                if (ex is MeetingStopped) throw ex
                if (MeetingChain.isStop(ex)) throw MeetingStopped(ex.message ?: "WhisperAsh stopped the meeting notes")
                log("notes with ${e.name} failed: ${ex.message}")
                errors += "${e.name}: ${ex.message}"
            }
        }
        throw MeetingFailed(errors.joinToString(" · "))
    }

    private fun pacedNotes(e: NotesEngine, text: String, onPart: (Int, Int) -> Unit): MeetingNotes {
        val chunks = MeetingText.splitByTokens(text.lines().map { it.trim() }.filter { it.isNotEmpty() }, CHUNK_TOKENS)
        if (chunks.size <= 1) {
            val notes = MeetingText.parseNotes(pacedCall(e, MeetingPrompts.NOTES_PROMPT, text))
            if (notes.keyPoints.isBlank() || notes.summary.isBlank()) throw IllegalStateException("incomplete notes")
            return notes
        }
        val parts = chunks.mapIndexed { i, chunk ->
            onPart(i + 1, chunks.size)
            MeetingText.parseNotes(pacedCall(e, MeetingPrompts.notesPart(i + 1, chunks.size), chunk.joinToString("\n")))
                .also { if (it.keyPoints.isBlank()) throw IllegalStateException("no key points for part ${i + 1}") }
        }
        val keyPoints = MeetingText.numberTopics(parts.joinToString("\n\n") { it.keyPoints })
        val summaries = parts.map { it.summary }
        val mergeInput = summaries.mapIndexed { i, s -> "Part ${i + 1} of ${parts.size}:\n$s" }.joinToString("\n\n")
        if (MeetingText.estimateTokens(mergeInput) <= CHUNK_TOKENS) {
            try {
                val merged = MeetingText.parseNotes(pacedCall(e, MeetingPrompts.NOTES_MERGE_PROMPT, mergeInput))
                if (merged.summary.isNotBlank()) return MeetingNotes(merged.title, keyPoints, merged.summary)
            } catch (ex: Exception) {
                if (MeetingChain.isStop(ex)) throw ex
                log("notes merge with ${e.name} failed: ${ex.message}")
            }
        }
        return MeetingNotes(null, keyPoints, MeetingText.joinPartSummaries(summaries))
    }

    /** One call booked with the pacer (prompt + the longest answer); a rate limit waits and tries twice more. */
    private fun pacedCall(e: NotesEngine, system: String, user: String): String {
        val cost = MeetingText.estimateTokens(system) + MeetingText.estimateTokens(user) + GroqMeetingClient.MAX_TOKENS
        var attempt = 0
        while (true) {
            val booked = pacer.take(cost)
            try {
                return e.complete(system, user).ifBlank { throw ApiException(502, e.name, "empty answer") }
            } catch (ex: Exception) {
                val limited = ex is ApiException && ex.status == 429
                // Only a rate-limited or answered call used tokens; one that never got an answer gives them back.
                val answered = ex is ApiException && (ex.message?.let { "cut off" in it || "empty answer" in it } == true)
                if (!limited && !answered) pacer.release(booked)
                if (!limited || MeetingChain.isStop(ex) || attempt >= 2) throw ex
                attempt++
                log("${e.name} rate limit; waiting")
                sleep(RATE_LIMIT_WAIT_MS)
            }
        }
    }

    companion object {
        /** Transcript tokens per Groq call: with the prompt and a 4,096-token answer it stays under the minute's limit. */
        const val CHUNK_TOKENS = 2600
        const val RATE_LIMIT_WAIT_MS = 20_000L
        const val NO_ENGINE = "Sign in on the Account tab, or add a Gemini or Groq key in Settings, to write key points."

        fun failedText(detail: String) =
            "The transcript is ready, but the key points could not be written ($detail). Use Regenerate key points to try again."
    }
}

/**
 * Per part: Gemini → Deepgram (+ ROMANIZE) → Groq Whisper (+ ROMANIZE), at most [maxParallel] parts at
 * a time; then one SUMMARY over the whole transcript (Gemini text, then Groq). Engines without a key or
 * account are simply left out of the lists.
 */
class MeetingChain(
    private val audio: List<AudioEngine>,
    private val text: List<TextEngine>,
    private val maxParallel: Int = 2,
    private val kind: RecordingKind = RecordingKind.MEETING,
    private val log: (String) -> Unit = {},
) {
    class PartFailed(message: String) : Exception(message)

    fun transcribePart(part: MeetingPart, previous: List<String>?): PartResult {
        if (!part.hasSpeech) return PartResult(part.index, "", emptyList())
        val prompt = if (kind.isDiary) DiaryPrompts.transcribe(part.index + 1, part.total)
            else MeetingPrompts.transcribe(part.index + 1, part.total, previous)
        val errors = ArrayList<String>()
        for (e in audio) {
            try {
                var lines = e.transcribe(part, prompt)
                if (lines.isEmpty()) throw ApiException(502, e.name, "empty answer")
                if (e.needsRomanize) lines = romanize(lines)
                return PartResult(part.index, e.name, lines)
            } catch (ex: Exception) {
                if (isStop(ex)) throw MeetingStopped(ex.message ?: "WhisperAsh stopped the meeting transcript")
                log("part ${part.index + 1}/${part.total} ${e.name} failed: ${ex.message}")
                errors += "${MeetingText.engineName(e.name).ifEmpty { e.name }}: ${ex.message}"
            }
        }
        throw PartFailed(
            if (errors.isEmpty()) "No meeting engine is set up" else errors.joinToString("; ")
        )
    }

    /**
     * Transcribes the parts not in [cached], in order, [maxParallel] at a time. A part gets the previous
     * part's last lines when that part is already done. [onPart] sees each new result (to keep it for Retry).
     */
    suspend fun transcribeAll(
        parts: List<MeetingPart>,
        cached: Map<Int, PartResult> = emptyMap(),
        onPart: (PartResult) -> Unit = {},
        onProgress: (done: Int, total: Int, inFlight: List<Int>) -> Unit = { _, _, _ -> },
    ): List<PartResult> = coroutineScope {
        val results = ConcurrentHashMap(cached)
        val failures = ConcurrentHashMap<Int, String>()
        val inFlight = java.util.concurrent.ConcurrentSkipListSet<Int>()
        val sem = Semaphore(maxParallel)
        fun report() = onProgress(results.size, parts.size, ArrayList(inFlight)) // ArrayList(set) copies via toArray: safe while parts finish (toList() can throw)
        report()
        val jobs = parts.filter { !results.containsKey(it.index) }.map { part ->
            sem.acquire() // in order: part n starts before part n+1
            inFlight += part.index
            report()
            launch(Dispatchers.IO) {
                try {
                    val prev = if (part.index == 0) null else results[part.index - 1]?.lines?.takeLast(6)?.takeIf { it.isNotEmpty() }
                    val r = transcribePart(part, prev)
                    results[part.index] = r
                    onPart(r)
                } catch (e: PartFailed) {
                    failures[part.index] = e.message ?: "failed"
                } finally {
                    inFlight -= part.index
                    sem.release()
                    report()
                }
            }
        }
        jobs.joinAll()
        if (failures.isNotEmpty()) {
            val first = failures.keys.min()
            throw MeetingFailed("Could not transcribe part ${first + 1} of ${parts.size} (${failures[first]}). The recording is kept: tap Retry.", failures[first] ?: "failed")
        }
        parts.map { results.getValue(it.index) }
    }

    /** ROMANIZE in chunks; a chunk every text engine fails on is kept as it was. */
    fun romanize(lines: List<String>): List<String> {
        if (text.isEmpty() || lines.isEmpty()) return lines
        return MeetingText.chunkByWords(lines, text[0].maxWords).flatMap { romanizeChunk(it, 0) }
    }

    private fun romanizeChunk(chunk: List<String>, engine: Int): List<String> {
        if (engine >= text.size) return chunk
        val e = text[engine]
        if (chunk.size > 1 && MeetingText.words(chunk) > e.maxWords) {
            return MeetingText.chunkByWords(chunk, e.maxWords).flatMap { romanizeChunk(it, engine) }
        }
        try {
            val out = MeetingText.modelLines(e.complete(MeetingPrompts.ROMANIZE, chunk.joinToString("\n")))
            // Must look like the same transcript, not an answer about it.
            if (out.isNotEmpty() && out.size * 2 >= chunk.size) return out
            log("romanize with ${e.name}: ${out.size} lines for ${chunk.size}")
        } catch (ex: Exception) {
            if (isStop(ex)) throw MeetingStopped(ex.message ?: "WhisperAsh stopped the meeting transcript")
            log("romanize with ${e.name} failed: ${ex.message}")
        }
        return romanizeChunk(chunk, engine + 1)
    }

    /** Null when every text engine fails; throws [MeetingStopped] when the account says no. */
    fun summarize(transcript: String): MeetingSummary? {
        if (transcript.isBlank()) return null
        for (e in text) {
            try {
                val s = MeetingText.parseSummary(e.complete(if (kind.isDiary) DiaryPrompts.SUMMARY else MeetingPrompts.SUMMARY, transcript))
                if (s.title != null || s.body.isNotBlank()) return s
            } catch (ex: Exception) {
                if (isStop(ex)) throw MeetingStopped(ex.message ?: "WhisperAsh stopped the meeting summary")
                log("summary with ${e.name} failed: ${ex.message}")
            }
        }
        return null
    }

    companion object {
        const val TAG = "WhisperAshMeeting"
        val STOP_CODES = setOf("session_expired", "account_blocked", "meeting_limit")

        /** Account refusals stop the chain; own-key errors and gateway trouble (busy, no key, 5xx) do not. */
        fun isStop(e: Throwable) = e is ApiException && e.provider == "WhisperAsh" && e.code in STOP_CODES

        /** Gemini busy (503 / 429), not an account refusal and not a missing gateway key: worth one retry. */
        fun isBusy(e: Throwable) = e is ApiException && (e.status == 503 || e.status == 429) &&
            !isStop(e) && e.code != "no_key_configured"

        const val BUSY_WAIT_MS = 5_000L

        /** Runs [call]; when Gemini says it is busy, waits 5 s and tries the same call once more. */
        fun <T> retryIfBusy(sleep: (Long) -> Unit = { Thread.sleep(it) }, call: () -> T): T = try {
            call()
        } catch (e: Exception) {
            if (!isBusy(e)) throw e
            sleep(BUSY_WAIT_MS)
            call()
        }
    }
}

/** Builds the engine lists from whatever keys / account this phone has. */
/**
 * [better] = "Re-transcribe (better model)": the audio goes only to Gemini [GeminiMeetingClient.BETTER_MODEL]
 * (minimal thinking, 4-minute limit), so a failure is reported instead of quietly using another
 * engine; ROMANIZE and SUMMARY run as usual.
 */
class MeetingEngines(private val app: WhisperAshApp, private val better: Boolean = false,
    private val kind: RecordingKind = RecordingKind.MEETING, private val diaryOwner: String = "") {
    private val gemini = GeminiMeetingClient(app.http)
    private val deepgram = DeepgramClient(app.http)
    private val groq = GroqMeetingClient(app.http)

    private fun geminiTarget(): ApiTarget? = app.meetingTarget(MeetingRoutes.GEMINI)
        ?.takeIf { !kind.isDiary || !it.viaAccount || app.settings.userId == diaryOwner }

    fun audio(): List<AudioEngine> {
        val model = if (kind.isDiary && !better) GeminiMeetingClient.MODEL else GeminiMeetingClient.MEETING_MODEL
        val geminiEngine = geminiTarget()?.let { target ->
            object : AudioEngine {
                override val name = "gemini"
                override val needsRomanize = false
                override fun transcribe(part: MeetingPart, prompt: String) = MeetingText.modelLines(MeetingChain.retryIfBusy {
                    gemini.generate(target, null, prompt, part.file, part.mime, model, retranscribe = better)
                })
            }
        }
        if (better || kind.isDiary) return listOfNotNull(geminiEngine)
        return listOfNotNull(
            geminiEngine,
            app.meetingTarget(MeetingRoutes.DEEPGRAM)?.let { t ->
                object : AudioEngine {
                    override val name = "deepgram"
                    override val needsRomanize = true
                    override fun transcribe(part: MeetingPart, prompt: String) = MeetingText.deepgramLines(deepgram.listen(t, part.file, part.mime))
                }
            },
            app.meetingTarget(MeetingRoutes.GROQ)?.let { t ->
                object : AudioEngine {
                    override val name = "groq"
                    override val needsRomanize = true
                    override fun transcribe(part: MeetingPart, prompt: String): List<String> {
                        val lines = MeetingText.groqLines(groq.transcribe(t, part.file, part.mime))
                        if (!t.viaAccount) app.db.recordUsage("stt", part.durationMs / 1000.0, 0, GroqMeetingClient.STT_MODEL)
                        return lines
                    }
                }
            },
        )
    }

    /** Meeting notes: Gemini 3.6 Flash (minimal thinking), Gemini Flash-Lite, then Groq (not for diaries). */
    fun notes(): List<NotesEngine> {
        val g = geminiTarget()
        fun geminiNotes(t: ApiTarget, model: String) = object : NotesEngine {
            override val name = "Gemini ($model)"
            override val paced = false
            override fun complete(system: String, user: String) =
                MeetingChain.retryIfBusy { gemini.generate(t, system, user, model = model, notes = true) }
        }
        return listOfNotNull(
            g?.let { geminiNotes(it, GeminiMeetingClient.BETTER_MODEL) },
            g?.let { geminiNotes(it, GeminiMeetingClient.MODEL) },
            if (kind.isDiary) null else app.meetingTarget(MeetingRoutes.GROQ)?.let { t ->
                object : NotesEngine {
                    override val name = "Groq"
                    override val paced = true
                    override fun complete(system: String, user: String) = groq.chat(t, system, user)
                }
            },
        )
    }

    fun text(): List<TextEngine> = listOfNotNull(
        geminiTarget()?.let { t ->
            object : TextEngine {
                override val name = "gemini"
                override val maxWords = 6000
                override fun complete(system: String, user: String) = MeetingChain.retryIfBusy { gemini.generate(t, system, user) }
            }
        },
        if (kind.isDiary) null else app.meetingTarget(MeetingRoutes.GROQ)?.let { t ->
            object : TextEngine {
                override val name = "groq"
                // 4,096 output tokens hold about 2,000 words of Hinglish.
                override val maxWords = 2000
                override fun complete(system: String, user: String) = groq.chat(t, system, user)
            }
        },
    )
}

/**
 * Turns a recorded meeting into transcript + summary: cut into parts, run the chain, save. Parts that
 * finished are kept on disk, so Retry after a failure only redoes the rest.
 */
class MeetingJob(private val app: WhisperAshApp) {

    /**
     * [better] = "Re-transcribe (better model)": the old title / summary / transcript / engine are kept for Undo,
     * and if it fails the meeting keeps its old text (status stays done) with the reason shown.
     */
    suspend fun run(id: String, fresh: Boolean, better: Boolean = false, progress: (String) -> Unit) {
        val m = app.db.meeting(id) ?: return
        // A diary entry with "Add more" recordings: only the new ones are transcribed (DiaryAdd.kt).
        if (m.kind.isDiary) {
            val dir = DiaryAdd.dirOf(app.filesDir, m)
            DiarySegments.read(dir)?.let { segs -> DiaryAddJob(app).run(m, dir, segs, better, progress); return }
        }
        val audio = m.audioPath?.let(::File)?.takeIf { it.exists() && it.length() > 0 }
        if (audio == null) {
            if (better) app.db.saveMeeting(m.copy(error = "The recording for this meeting is no longer on the phone."))
            else app.db.saveMeeting(m.copy(status = "failed", error = "The recording is not on this phone."))
            return
        }
        val dir = audio.parentFile!!
        if (fresh || better) MeetingFiles.clearParts(dir, keepText = false)
        val hadText = m.status == "done" && m.transcript.isNotBlank()
        app.db.saveMeeting(
            if (better && hadText) m.copy(status = "transcribing", error = null,
                prevTitle = m.title, prevSummary = m.summary, prevTranscript = m.transcript, prevEngine = m.engine,
                prevKeyPoints = m.keyPoints)
            else m.copy(status = "transcribing", error = null)
        )
        if (better) progress("Re-transcribing with ${GeminiMeetingClient.BETTER_LABEL}…")

        val engines = MeetingEngines(app, better, m.kind, m.diaryOwner)
        val audioEngines = engines.audio()
        if (audioEngines.isEmpty()) {
            fail(id, if (better || m.kind.isDiary) "Sign into the diary's WhisperAsh account or add a Gemini key in Settings, then tap Retry."
                else "Sign in on the Account tab, or add a Gemini, Deepgram or Groq key in Settings, then tap Retry.", better)
            return
        }
        val chain = MeetingChain(audioEngines, engines.text(), kind = m.kind, log = { Log.w(MeetingChain.TAG, it) })

        progress("Preparing the recording…")
        val (rms, speech) = MeetingFiles.readEnergy(dir) ?: (FloatArray(0) to BooleanArray(0))
        val spans = CutPlanner.spans(rms, speech, m.durationMs.coerceAtLeast(1))
        val parts = try {
            spans.map { s ->
                val file = if (spans.size == 1) audio else File(dir, "part-${s.index}.m4a").also {
                    if (!it.exists() || it.length() == 0L) MeetingAudio.cut(audio, it, s.startMs, s.endMs)
                }
                MeetingPart(s.index, spans.size, file, "audio/mp4", s.startMs, s.endMs - s.startMs, s.hasSpeech)
            }
        } catch (e: Exception) {
            fail(id, "Could not read the recording (${e.message}).", better)
            return
        }
        val cached = spans.mapNotNull { MeetingFiles.readPart(dir, it.index) }.associateBy { it.index }

        val results = try {
            chain.transcribeAll(parts, cached,
                onPart = { MeetingFiles.writePart(dir, it) },
                onProgress = { done, total, inFlight ->
                    if (done < total) progress(
                        if (total == 1) "Transcribing…"
                        else "Transcribing part ${(inFlight.minOrNull() ?: done) + 1} of $total…"
                    )
                })
        } catch (e: MeetingStopped) {
            fail(id, e.message ?: "Stopped by WhisperAsh.", better); return
        } catch (e: MeetingFailed) {
            fail(id, if (better) "Re-transcribe didn't work (${e.detail}). The old transcript is kept." else e.message ?: "Transcription failed.", better); return
        }

        val transcript = MeetingText.join(spans, results)
        var note: String? = null
        // Meetings: key points + summary (notes v2). Diaries keep their own summary.
        val notes = if (transcript.isBlank() || m.kind.isDiary) null else {
            progress("Writing key points…")
            try {
                writer(engines).write(transcript) { p, n -> progress("Writing key points, part $p of $n…") }
            } catch (e: MeetingStopped) {
                note = e.message; null
            } catch (e: MeetingFailed) {
                note = MeetingNotesWriter.failedText(e.detail); null
            }
        }
        val summary = if (transcript.isBlank() || !m.kind.isDiary) null else {
            progress("Writing the diary summary…")
            try {
                chain.summarize(transcript) ?: run { note = "The summary could not be written; the transcript is complete."; null }
            } catch (e: MeetingStopped) {
                note = e.message; null
            }
        }
        val current = app.db.meeting(id) ?: run { MeetingFiles.deleteFor(audio.path); return } // deleted meanwhile
        // Keep a title the user typed while it was transcribing.
        val untouched = current.title.isBlank() || current.title == current.kind.defaultTitle(current.createdMs) ||
            (better && current.title == current.prevTitle)
        app.db.saveMeeting(current.copy(
            title = when {
                !untouched -> current.title
                m.kind.isDiary -> DiaryText.title(m.createdMs, summary?.title ?: DiaryText.themeFromTranscript(transcript))
                else -> notes?.title ?: current.title
            },
            summary = if (m.kind.isDiary) summary?.body?.replace(Regex("^Summary\\s*:\\s*", RegexOption.IGNORE_CASE), "") ?: ""
                else notes?.summary ?: "",
            keyPoints = notes?.keyPoints ?: "",
            transcript = transcript.ifBlank { "(No speech was heard in this recording.)" },
            engine = MeetingText.engineLabel(results).ifEmpty { audioEngines.first().name },
            status = "done",
            error = note,
        ))
        MeetingFiles.clearParts(dir, keepText = false)
        app.sync.requestSync(SyncClient.Reason.CHANGE)
        app.sync.dataVersion.value++
    }

    private fun writer(engines: MeetingEngines) = MeetingNotesWriter(engines.notes(), log = { Log.w(MeetingChain.TAG, it) })

    /**
     * "Regenerate key points": writes the key points and summary again from the saved transcript (meetings only;
     * older meetings get them for the first time). Returns null when done, else why not. On failure the old notes
     * stay and the reason is shown on the meeting. A title the user typed is kept.
     */
    suspend fun regenerateNotes(id: String, progress: (String) -> Unit = {}): String? = withContext(Dispatchers.IO) {
        val m = app.db.meeting(id) ?: return@withContext "This meeting is no longer on the phone."
        if (m.kind.isDiary) return@withContext "Key points are only written for meetings."
        if (m.status == "recording" || m.status == "transcribing") return@withContext "Wait until the transcript is ready."
        if (m.transcript.isBlank()) return@withContext "There is no transcript to write key points from."
        progress("Writing key points…")
        val failure = try {
            val notes = writer(MeetingEngines(app, kind = m.kind, diaryOwner = m.diaryOwner))
                .write(m.transcript) { p, n -> progress("Writing key points, part $p of $n…") }
            val current = app.db.meeting(id) ?: return@withContext null // deleted meanwhile
            val untouched = current.title.isBlank() || current.title == current.kind.defaultTitle(current.createdMs)
            app.db.saveMeeting(current.copy(
                title = if (untouched) notes.title ?: current.title else current.title,
                summary = notes.summary, keyPoints = notes.keyPoints, error = null,
            ))
            null
        } catch (e: MeetingStopped) {
            e.message ?: "Stopped by WhisperAsh."
        } catch (e: MeetingFailed) {
            "Key points could not be written: ${e.detail}"
        }
        if (failure != null) app.db.meeting(id)?.let { app.db.saveMeeting(it.copy(error = failure)) }
        app.sync.requestSync(SyncClient.Reason.CHANGE)
        app.sync.dataVersion.value++
        failure
    }

    private fun fail(id: String, message: String, better: Boolean = false) {
        val m = app.db.meeting(id) ?: return
        if (better && m.prevTranscript != null) {
            // Nothing was replaced: the old text stays, with the reason; nothing to undo.
            app.db.saveMeeting(m.copy(status = "done", error = message, title = m.prevTitle ?: m.title, summary = m.prevSummary ?: m.summary,
                transcript = m.prevTranscript, engine = m.prevEngine ?: m.engine, keyPoints = m.prevKeyPoints ?: m.keyPoints,
                prevTitle = null, prevSummary = null, prevTranscript = null, prevEngine = null, prevKeyPoints = null))
        } else app.db.saveMeeting(m.copy(status = "failed", error = message))
        app.sync.requestSync(SyncClient.Reason.CHANGE)
        app.sync.dataVersion.value++
    }
}
