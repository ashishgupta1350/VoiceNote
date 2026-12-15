package com.whisperash.android

import android.util.Log
import java.io.File

/**
 * Diaries "Add more": record more into a finished entry. Each recording of an entry is a segment.
 * The first is the entry's own audio.m4a; every addition gets its own folder add-N/ (audio.m4a,
 * energy.bin, its parts while transcribing), listed in segments.txt. Only the new segment is
 * transcribed; its lines go after the entry's transcript with times that continue from where the
 * entry ended, under a "(Added 15 Dec 2026, 12:50)" line. Then the summary and title are written
 * again from the whole transcript. Re-transcribe redoes every segment while all their audio is here.
 */
data class DiarySegment(
    /** "" for the entry's first recording, "add-N" for an addition. */
    val name: String,
    /** Where it starts in the entry. */
    val offsetMs: Long,
    val durationMs: Long,
    /** When it was added (0 for the first recording): shown as the "(Added …)" line. */
    val addedMs: Long,
    /** Its text is in the entry's transcript. */
    val done: Boolean,
) {
    fun folder(dir: File) = if (name.isEmpty()) dir else File(dir, name)
    fun audio(dir: File) = File(folder(dir), "audio.m4a")
}

object DiarySegments {
    const val FILE = "segments.txt"
    private const val COVER_SLACK_MS = 1_000L

    fun format(segs: List<DiarySegment>): String = segs.joinToString("\n") {
        listOf(it.name, it.offsetMs, it.durationMs, it.addedMs, if (it.done) 1 else 0).joinToString("\t")
    }

    fun parse(text: String): List<DiarySegment> = text.lines().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size < 5) return@mapNotNull null
        DiarySegment(f[0], f[1].toLongOrNull() ?: return@mapNotNull null, f[2].toLongOrNull() ?: 0,
            f[3].toLongOrNull() ?: 0, f[4] == "1")
    }

    /** Null until the entry's first "Add more". */
    fun read(dir: File): List<DiarySegment>? {
        val f = File(dir, FILE)
        return if (f.exists()) parse(f.readText()) else null
    }

    fun write(dir: File, segs: List<DiarySegment>) {
        dir.mkdirs()
        val tmp = File(dir, "$FILE.tmp")
        tmp.writeText(format(segs))
        if (!tmp.renameTo(File(dir, FILE))) {
            File(dir, FILE).writeText(format(segs)); tmp.delete()
        }
    }

    /** The entry's segments, its first recording included before any addition. */
    fun orBase(dir: File, m: Meeting): List<DiarySegment> =
        read(dir) ?: listOf(DiarySegment("", 0, m.durationMs, 0, done = m.status == "done"))

    fun nextName(segs: List<DiarySegment>): String =
        "add-${(segs.mapNotNull { it.name.removePrefix("add-").toIntOrNull() }.maxOrNull() ?: 0) + 1}"

    /**
     * True when the segments run back to back from 0 to the entry's whole length and each has its
     * audio: Re-transcribe can redo all of it. False when the entry came from another device, or
     * another device added to it (it grew past this phone's audio).
     */
    fun covers(segs: List<DiarySegment>, durationMs: Long, hasAudio: (DiarySegment) -> Boolean): Boolean {
        if (segs.isEmpty() || segs.first().offsetMs > COVER_SLACK_MS) return false
        for (i in 1 until segs.size) {
            if (kotlin.math.abs(segs[i - 1].offsetMs + segs[i - 1].durationMs - segs[i].offsetMs) > COVER_SLACK_MS) return false
        }
        val last = segs.last()
        return kotlin.math.abs(last.offsetMs + last.durationMs - durationMs) <= COVER_SLACK_MS && segs.all(hasAudio)
    }

    /** The transcript text of one segment: its lines moved to entry times, under its "(Added …)" line. */
    fun segmentText(seg: DiarySegment, partText: String): String {
        val lines = MeetingText.offsetLines(partText.lines().filter { it.isNotBlank() }, seg.offsetMs)
        return (listOfNotNull(seg.addedMs.takeIf { it > 0 }?.let(DiaryText::addedMarker)) + lines).joinToString("\n")
    }

    /** The entry's transcript, then what was added (the "no speech" placeholder is dropped). */
    fun append(before: String, added: String): String =
        listOf(before.trim().takeIf { it != DiaryAdd.NO_SPEECH }.orEmpty(), added.trim())
            .filter { it.isNotEmpty() }.joinToString("\n")
}

object DiaryAdd {
    const val NO_SPEECH = "(No speech was heard in this recording.)"

    /** The entry's folder: where its audio is, or where an addition to an entry from another device goes. */
    fun dirOf(filesDir: File, m: Meeting): File =
        m.audioPath?.let { File(it).parentFile } ?: MeetingFiles.dir(filesDir, m.id)

    /** "Add more" is offered on a finished diary entry. */
    fun canAdd(m: Meeting, progress: String?) = m.kind.isDiary && m.status == "done" && progress == null

    /** An addition is recorded but not yet in the transcript (Retry finishes it). */
    fun hasPending(filesDir: File, m: Meeting): Boolean {
        val dir = dirOf(filesDir, m)
        return DiarySegments.read(dir)?.any { !it.done && it.audio(dir).exists() } == true
    }

    /** Re-transcribe (better model): every recording of the entry is on this phone. */
    fun canRetranscribe(filesDir: File, m: Meeting): Boolean {
        val dir = dirOf(filesDir, m)
        val segs = DiarySegments.read(dir) ?: return Retranscribe.canRun(m.audioPath)
        return DiarySegments.covers(segs, m.durationMs) { it.audio(dir).let { f -> f.exists() && f.length() > 0 } }
    }
}

/**
 * Transcribes a diary entry that has segments: only the new ones after "Add more" (or Retry), every
 * one for Re-transcribe. Then the summary and title from the whole transcript.
 */
class DiaryAddJob(private val app: WhisperAshApp) {

    suspend fun run(m: Meeting, dir: File, segs: List<DiarySegment>, better: Boolean, progress: (String) -> Unit) {
        if (better && !DiarySegments.covers(segs, m.durationMs) { it.audio(dir).exists() }) {
            app.db.saveMeeting(m.copy(error = "Some of this entry's recordings are not on this phone, so it can't be re-transcribed."))
            return
        }
        val todo = if (better) segs else segs.filter { !it.done }
        if (todo.isEmpty()) {
            app.db.saveMeeting(m.copy(status = "done", error = null))
            return
        }
        val hadText = m.status == "done" && m.transcript.isNotBlank()
        app.db.saveMeeting(
            if (better && hadText) m.copy(status = "transcribing", error = null,
                prevTitle = m.title, prevSummary = m.summary, prevTranscript = m.transcript, prevEngine = m.engine)
            else m.copy(status = "transcribing", error = null)
        )
        if (better) progress("Re-transcribing with ${GeminiMeetingClient.BETTER_LABEL}…")

        val engines = MeetingEngines(app, better, m.kind, m.diaryOwner)
        val audioEngines = engines.audio()
        if (audioEngines.isEmpty()) {
            fail(m.id, "Sign into the diary's WhisperAsh account or add a Gemini key in Settings, then tap Retry.", better)
            return
        }
        val chain = MeetingChain(audioEngines, engines.text(), kind = m.kind, log = { Log.w(MeetingChain.TAG, it) })

        // Each finished segment is saved at once, so Retry after a failure only redoes the rest.
        var current = segs
        var transcript = if (better) "" else m.transcript
        val engineResults = ArrayList<PartResult>()
        for (seg in todo) {
            val text = try {
                transcribeSegment(chain, dir, seg, fresh = better, progress = progress, engineResults = engineResults)
            } catch (e: MeetingStopped) {
                fail(m.id, e.message ?: "Stopped by WhisperAsh.", better); return
            } catch (e: MeetingFailed) {
                fail(m.id, if (better) "Re-transcribe didn't work (${e.detail}). The old transcript is kept." else e.message ?: "Transcription failed.", better); return
            } catch (e: Exception) {
                fail(m.id, "Could not read the recording (${e.message}).", better); return
            }
            transcript = DiarySegments.append(transcript, DiarySegments.segmentText(seg, text))
            current = current.map { if (it.name == seg.name) it.copy(done = true) else it }
            if (!better) {
                DiarySegments.write(dir, current)
                app.db.meeting(m.id)?.let { app.db.saveMeeting(it.copy(transcript = transcript)) }
            }
        }
        if (better) DiarySegments.write(dir, current)

        progress("Writing the diary summary…")
        var note: String? = null
        val summary = if (transcript.isBlank()) null else try {
            chain.summarize(transcript) ?: run { note = "The summary could not be written; the transcript is complete."; null }
        } catch (e: MeetingStopped) {
            note = e.message; null
        }
        val saved = app.db.meeting(m.id) ?: return // deleted meanwhile
        val last = current.last()
        app.db.saveMeeting(saved.copy(
            // A title the user typed stays; the app's dated title follows the whole entry.
            title = if (DiaryText.isAutoTitle(saved.title) || (better && saved.title == saved.prevTitle))
                DiaryText.title(saved.createdMs, summary?.title ?: DiaryText.themeFromTranscript(transcript))
                else saved.title,
            summary = summary?.body?.replace(Regex("^Summary\\s*:\\s*", RegexOption.IGNORE_CASE), "") ?: saved.summary,
            transcript = transcript.ifBlank { DiaryAdd.NO_SPEECH },
            engine = MeetingText.engineLabel(engineResults).ifEmpty { saved.engine.ifEmpty { audioEngines.first().name } },
            durationMs = maxOf(saved.durationMs, last.offsetMs + last.durationMs),
            status = "done",
            error = note,
        ))
        for (seg in current) MeetingFiles.clearParts(seg.folder(dir), keepText = false)
        app.sync.requestSync(SyncClient.Reason.CHANGE)
        app.sync.dataVersion.value++
    }

    /** One segment's transcript, times from the start of the segment. */
    private suspend fun transcribeSegment(chain: MeetingChain, dir: File, seg: DiarySegment, fresh: Boolean,
        progress: (String) -> Unit, engineResults: MutableList<PartResult>): String {
        val folder = seg.folder(dir)
        val audio = seg.audio(dir)
        if (!audio.exists() || audio.length() == 0L) throw MeetingFailed("The recording is not on this phone.")
        if (fresh) MeetingFiles.clearParts(folder, keepText = false)
        progress("Preparing the recording…")
        val (rms, speech) = MeetingFiles.readEnergy(folder) ?: (FloatArray(0) to BooleanArray(0))
        val spans = CutPlanner.spans(rms, speech, seg.durationMs.coerceAtLeast(1))
        val parts = spans.map { s ->
            val file = if (spans.size == 1) audio else File(folder, "part-${s.index}.m4a").also {
                if (!it.exists() || it.length() == 0L) MeetingAudio.cut(audio, it, s.startMs, s.endMs)
            }
            MeetingPart(s.index, spans.size, file, "audio/mp4", s.startMs, s.endMs - s.startMs, s.hasSpeech)
        }
        val cached = spans.mapNotNull { MeetingFiles.readPart(folder, it.index) }.associateBy { it.index }
        val results = chain.transcribeAll(parts, cached,
            onPart = { MeetingFiles.writePart(folder, it) },
            onProgress = { done, total, inFlight ->
                if (done < total) progress(
                    if (total == 1) "Transcribing…" else "Transcribing part ${(inFlight.minOrNull() ?: done) + 1} of $total…"
                )
            })
        engineResults += results
        return MeetingText.join(spans, results)
    }

    private fun fail(id: String, message: String, better: Boolean) {
        val m = app.db.meeting(id) ?: return
        if (better && m.prevTranscript != null) {
            app.db.saveMeeting(m.copy(status = "done", error = message, title = m.prevTitle ?: m.title, summary = m.prevSummary ?: m.summary,
                transcript = m.prevTranscript, engine = m.prevEngine ?: m.engine,
                prevTitle = null, prevSummary = null, prevTranscript = null, prevEngine = null))
        } else app.db.saveMeeting(m.copy(status = "failed", error = message))
        app.sync.requestSync(SyncClient.Reason.CHANGE)
        app.sync.dataVersion.value++
    }
}

/**
 * "Regenerate entry": writes a diary entry again from its saved transcript (no audio needed), so
 * entries from before the sectioned format get it. The old entry stays if it fails.
 */
class DiaryRegenerateJob(private val app: WhisperAshApp) {
    fun run(id: String, progress: (String) -> Unit) {
        val m = app.db.meeting(id)?.takeIf { it.kind.isDiary && it.status == "done" && it.transcript.isNotBlank() } ?: return
        val engines = MeetingEngines(app, false, m.kind, m.diaryOwner).text()
        if (engines.isEmpty()) {
            app.db.saveMeeting(m.copy(error = "Sign into the diary's WhisperAsh account or add a Gemini key in Settings to write the entry."))
            return
        }
        progress("Writing the diary entry…")
        val chain = MeetingChain(emptyList(), engines, kind = m.kind, log = { Log.w(MeetingChain.TAG, it) })
        var note: String? = null
        val summary = try {
            chain.summarize(m.transcript) ?: run { note = "The entry could not be written again. The earlier entry is kept."; null }
        } catch (e: MeetingStopped) {
            note = e.message; null
        }
        val saved = app.db.meeting(id) ?: return // deleted meanwhile
        val body = summary?.body?.replace(Regex("^Summary\\s*:\\s*", RegexOption.IGNORE_CASE), "")?.trim().orEmpty()
        app.db.saveMeeting(
            if (body.isEmpty()) saved.copy(error = note ?: "The entry could not be written again. The earlier entry is kept.")
            else saved.copy(
                summary = body,
                title = if (DiaryText.isAutoTitle(saved.title))
                    DiaryText.title(saved.createdMs, summary?.title ?: DiaryText.themeFromTranscript(saved.transcript)) else saved.title,
                error = null,
            )
        )
        app.sync.requestSync(SyncClient.Reason.CHANGE)
        app.sync.dataVersion.value++
    }
}
