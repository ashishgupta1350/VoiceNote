package com.whisperash.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whisperash.android.ui.AiLabel
import com.whisperash.android.ui.BackBar
import com.whisperash.android.ui.Btn
import com.whisperash.android.ui.BtnKind
import com.whisperash.android.ui.CenteredScrollColumn
import com.whisperash.android.ui.Chip
import com.whisperash.android.ui.G
import com.whisperash.android.ui.GlassCard
import com.whisperash.android.ui.Gutter
import com.whisperash.android.ui.Ic
import com.whisperash.android.ui.IconSquare
import com.whisperash.android.ui.LargeTitle
import com.whisperash.android.ui.Meta
import com.whisperash.android.ui.Meter
import com.whisperash.android.ui.NoteBox
import com.whisperash.android.ui.RoundGlass
import com.whisperash.android.ui.SectionTitle
import com.whisperash.android.ui.Spinner
import com.whisperash.android.ui.Subtitle
import com.whisperash.android.ui.Tone
import com.whisperash.android.ui.glass
import com.whisperash.android.ui.GlassSheet
import com.whisperash.android.ui.SheetRow
import com.whisperash.android.ui.Segmented
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Meetings tab: record a meeting (keeps going with the screen off), then a speaker-labelled Roman
 * Hinglish transcript + summary. Recording and transcription run in [MeetingRecorderService].
 * [autoRecord]: Home's "Record meeting" asked to start right away.
 */
@Composable
fun MeetingsTab(
    app: WhisperAshApp,
    version: Int,
    hasMic: () -> Boolean,
    askMic: () -> Unit,
    askNotificationsOnce: () -> Unit,
    autoRecord: Boolean = false,
    onAutoRecordHandled: () -> Unit = {},
    kind: RecordingKind = RecordingKind.MEETING,
    onOpenOtherRecorder: () -> Unit = {},
) {
    val context = LocalContext.current
    val live by MeetingRecorderService.state.collectAsState()
    var openId by rememberSaveable { mutableStateOf<String?>(null) }   // kept when the phone is turned
    var refresh by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    val owner = if (kind.isDiary) app.settings.userId else ""
    val recordingHere = live.recordingId != null && live.recordingKind == kind &&
        (!kind.isDiary || live.recordingOwner == owner || live.recordingOwner.isEmpty())
    val recordingElsewhere = live.recordingId != null && !recordingHere

    fun record() {
        message = ""
        MeetingRecorderService.clearMessage()
        if (!hasMic()) { askMic(); return }
        if (recordingElsewhere) { onOpenOtherRecorder(); return }
        val ready = if (kind.isDiary) app.meetingTarget(MeetingRoutes.GEMINI) != null else app.canRecordMeetings()
        if (!ready) {
            message = if (kind.isDiary) "Sign in under Settings → Account or add a Gemini key to transcribe your diary."
                else "Sign in under Settings → Account, or add a Gemini, Deepgram or Groq key in Settings (My own keys)."
            return
        }
        askNotificationsOnce()
        MeetingRecorderService.send(context, MeetingRecorderService.ACTION_START, kind = kind)
    }

    /** Diaries "Add more": speak more into a finished entry; only the new audio is transcribed. */
    fun addMore(entryId: String) {
        message = ""
        MeetingRecorderService.clearMessage()
        if (!hasMic()) { askMic(); return }
        if (live.recordingId != null) { onOpenOtherRecorder(); return }
        if (app.meetingTarget(MeetingRoutes.GEMINI) == null) {
            message = "Sign in under Settings → Account or add a Gemini key to transcribe your diary."
            return
        }
        askNotificationsOnce()
        MeetingRecorderService.send(context, MeetingRecorderService.ACTION_ADD, entryId, kind = kind)
    }

    LaunchedEffect(autoRecord) {
        if (autoRecord) {
            if (live.recordingId == null) record()
            onAutoRecordHandled()
        }
    }
    BackHandler(enabled = openId != null && live.recordingId == null) { openId = null; refresh++ }

    val id = openId
    when {
        recordingHere -> RecordingView(live,
            diary = kind.isDiary,
            addingTitle = remember(live.addingTo) {
                live.addingTo?.let { app.db.meeting(it)?.title }?.let { DiaryText.displayTitle(it).ifEmpty { "Diary entry" } }
            },
            onPause = { MeetingRecorderService.send(context, MeetingRecorderService.ACTION_PAUSE) },
            onResume = { MeetingRecorderService.send(context, MeetingRecorderService.ACTION_RESUME) },
            onStop = {
                openId = live.recordingId
                MeetingRecorderService.send(context, MeetingRecorderService.ACTION_STOP)
            },
            onCancel = { MeetingRecorderService.send(context, MeetingRecorderService.ACTION_CANCEL) })
        id != null -> {
            val m = remember(id, version, refresh, live.working[id]) { app.db.meeting(id)?.takeIf { it.kind == kind && it.diaryOwner == owner } }
            if (m == null) {
                // Still being saved right after Stop: wait for it; otherwise it was deleted.
                if (live.working.containsKey(id)) Busy(live.working[id] ?: "Saving…") else LaunchedEffect(id) { openId = null }
            } else MeetingDetail(app, context, m, live.working[m.id],
                onAddMore = { saveFirst -> saveFirst(); addMore(m.id) },
                onBack = { openId = null; refresh++ },
                onChanged = { refresh++ },
                onDeleted = { openId = null; refresh++ })
        }
        else -> MeetingList(app, version + refresh, live,
            (if (live.recordingKind == kind) live.message else "").ifEmpty { message },
            kind, owner, recordingElsewhere, onOpen = { openId = it }, onRecord = { record() })
    }
}

@Composable
private fun Busy(text: String) {
    Box(Modifier.fillMaxSize().padding(Gutter), contentAlignment = Alignment.Center) {
        GlassCard(fill = G.TintTeal) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spinner(); Spacer(Modifier.width(14.dp)); Text(text, style = G.ItemTitle)
            }
        }
    }
}

private fun statusChip(m: Meeting, progress: String?): Pair<String, Tone>? = when {
    progress != null -> "Working" to Tone.Ai
    m.status == "failed" -> "Not transcribed" to Tone.Bad
    m.status == "done" && !m.error.isNullOrBlank() -> "No summary" to Tone.Wait
    else -> null
}

@Composable
private fun MeetingList(app: WhisperAshApp, version: Int, live: MeetingLive, message: String,
    kind: RecordingKind, owner: String, recordingElsewhere: Boolean, onOpen: (String) -> Unit, onRecord: () -> Unit) {
    val meetings = remember(kind, owner, version, live.working.keys) { app.db.meetings(kind, owner) }
    val icon = if (kind.isDiary) Ic.pen else Ic.users
    var minutes by remember { mutableStateOf(app.sync.lastPlan?.meetingSummary()) }
    LaunchedEffect(version, app.sync.signedIn) {
        if (app.sync.signedIn) minutes = withContext(Dispatchers.IO) { app.sync.fetchPlan() }?.meetingSummary() ?: minutes
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f).padding(horizontal = Gutter),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 16.dp),
        ) {
            item {
                LargeTitle(kind.section)
                Subtitle(listOfNotNull(
                    if (kind.isDiary) {
                        if (meetings.isEmpty()) "Voice entries with transcripts and summaries" else counted(meetings.size, "entry")
                    } else if (meetings.isEmpty()) "Transcript with speakers and a summary" else counted(meetings.size, "meeting"),
                    minutes?.takeIf { app.sync.signedIn && !kind.isDiary },
                ).joinToString(" · "))
            }
            if (message.isNotEmpty()) item { NoteBox(message, Tone.Bad) }
            if (meetings.isEmpty()) item {
                GlassCard {
                    Text(if (kind.isDiary) "No diary entries yet" else "No meetings yet", style = G.ItemTitle)
                    val description = if (kind.isDiary)
                        "Record an entry in Hindi, English or Hinglish, pausing whenever you like. Gemini writes the entry: key points, what happened, thoughts and to-dos."
                    else "Put the phone on the table and tap Record meeting. It keeps recording with the screen off, up to 3 hours, in Hindi, English or Hinglish."
                    Meta(description, Modifier.padding(top = 4.dp))
                }
            }
            items(meetings, key = { it.id }) { m ->
                val progress = live.working[m.id]
                GlassCard(padding = PaddingValues(16.dp), onClick = { onOpen(m.id) }) {
                    Row(verticalAlignment = Alignment.Top) {
                        IconSquare(icon, if (m.status == "failed") Tone.Bad else Tone.Info)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            if (kind.isDiary) {
                                // The date shows below, so the title goes without it.
                                val shown = DiaryText.displayTitle(m.title)
                                Text(shown.ifEmpty { "Untitled entry" }, style = if (shown.isEmpty()) G.ItemTitle.copy(color = G.Ink3) else G.ItemTitle,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                DiaryMetaRow(m, Modifier.padding(top = 2.dp))
                            } else {
                                Text(m.title, style = G.ItemTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Meta(MeetingText.metaLine(m), maxLines = 1)
                            }
                        }
                        statusChip(m, progress)?.let { (t, tone) -> Spacer(Modifier.width(8.dp)); Chip(t, tone) }
                    }
                    when {
                        progress != null -> Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Spinner(Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text(progress, style = G.Sub.copy(color = G.Ai))
                        }
                        m.summary.isNotBlank() -> Text(
                            MeetingText.preview(m.summary),
                            Modifier.padding(top = 8.dp), style = G.Sub.copy(color = G.Ink2), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        val action = if (recordingElsewhere) "Open recording" else if (kind.isDiary) "Record diary entry" else "Record meeting"
        Btn(action, onRecord, Modifier.fillMaxWidth().padding(horizontal = Gutter).padding(top = 8.dp, bottom = bottomClearance() - 4.dp),
            BtnKind.Primary, Ic.wave, big = true)
    }
}

@Composable
private fun RecordingView(live: MeetingLive, diary: Boolean, addingTitle: String?,
    onPause: () -> Unit, onResume: () -> Unit, onStop: () -> Unit, onCancel: () -> Unit) {
    var confirmCancel by remember { mutableStateOf(false) }
    // A diary entry is made (or added to) on Finish, from everything said between pauses.
    val finish = if (diary) "Finish" else "Stop"
    CenteredScrollColumn(Modifier.fillMaxSize().padding(horizontal = Gutter).padding(bottom = bottomClearance())) {
        if (addingTitle != null) {
            Meta("Adding to", Modifier.padding(bottom = 2.dp))
            Text(addingTitle, style = G.ItemTitle, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 12.dp))
        }
        Chip(if (live.paused) "Paused" else "Recording", if (live.paused) Tone.Wait else Tone.Bad)
        Spacer(Modifier.height(10.dp))
        Text(MeetingText.clock(live.elapsedMs), style = G.LargeTitle.copy(fontSize = 56.sp, lineHeight = 60.sp))
        Spacer(Modifier.height(20.dp))
        GlassCard(Modifier.fillMaxWidth(), padding = PaddingValues(16.dp)) {
            Meta(if (live.paused) "Nothing is being recorded while paused." else "Sound level")
            Spacer(Modifier.height(8.dp))
            Meter(if (live.paused) 0f else live.level.coerceIn(0.03f, 1f), color = G.Ai)
        }
        Spacer(Modifier.height(28.dp))
        Box(
            Modifier.size(132.dp).glass(CircleShape, SolidColor(G.Accent)).clickable { onStop() },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(if (diary) Ic.check else Ic.stop, null, Modifier.size(30.dp), tint = Color.White)
                Text(finish, style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White))
            }
        }
        Spacer(Modifier.height(20.dp))
        Btn(if (live.paused) "Resume" else "Pause", { if (live.paused) onResume() else onPause() }, kind = BtnKind.Glass,
            icon = if (live.paused) Ic.play else Ic.pause)
        Spacer(Modifier.height(14.dp))
        Meta(if (diary) "Pause whenever you like and resume to keep speaking. Keeps recording with the screen off. Stops by itself at 3 hours."
            else "Keeps recording with the screen off or in another app. Stops by itself at 3 hours.")
        Spacer(Modifier.height(8.dp))
        if (!confirmCancel) Btn("Cancel", { confirmCancel = true }, kind = BtnKind.Plain, icon = Ic.close)
        else Btn(if (addingTitle != null) "Tap again to throw away what you added" else "Tap again to throw it away",
            onCancel, kind = BtnKind.Danger, icon = Ic.trash)
    }
}

/** A note under older text, with its Regenerate button. */
@Composable
private fun OlderFormat(text: String, action: String?, onAction: () -> Unit) {
    Spacer(Modifier.height(10.dp))
    GlassCard(padding = PaddingValues(14.dp)) {
        Meta(text)
        if (action != null) {
            Spacer(Modifier.height(8.dp))
            Btn(action, onAction, kind = BtnKind.Tint, icon = Ic.spark)
        }
    }
}

@Composable
private fun MeetingDetail(
    app: WhisperAshApp, context: Context, m: Meeting, progress: String?,
    /** Diaries "Add more"; gets the title saver to run first. */
    onAddMore: (saveTitle: () -> Unit) -> Unit,
    onBack: () -> Unit, onChanged: () -> Unit, onDeleted: () -> Unit,
) {
    // A diary title shows without its date (the date is on the line below).
    val shownTitle = if (m.kind.isDiary) DiaryText.displayTitle(m.title) else m.title
    var title by remember(m.id, m.updatedMs) { mutableStateOf(shownTitle) }
    var confirmDelete by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var transcriptOpen by remember { mutableStateOf(false) }
    // Meetings: Summary (In brief, then In detail; shown first) and Key points tabs.
    val hasKeyPoints = m.keyPoints.isNotBlank()
    var tab by remember(m.id, hasKeyPoints) { mutableStateOf(if (m.summary.isBlank() && hasKeyPoints) "keyPoints" else "summary") }
    // Notes written before notes v3 have no "In brief" section: offer to write them again.
    val olderNotes = hasKeyPoints && !Regex("""(?im)^##\s+In brief\s*$""").containsMatchIn(m.summary)
    // Export as PDF or Word: the system picker asks where to save; the file is written off the main thread.
    val exportScope = rememberCoroutineScope()
    fun exportTo(uri: android.net.Uri?, pdf: Boolean) {
        if (uri == null) return
        val markdown = MeetingExport.markdown(m.copy(title = title.ifBlank { m.kind.defaultTitle(m.createdMs) }), MeetingText.metaLine(m))
        exportScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        if (pdf) MeetingExport.writePdf(markdown, out) else out.write(MeetingExport.docx(markdown))
                    } ?: error("no stream")
                }.isSuccess
            }
            Toast.makeText(context, if (ok) "Saved" else "Couldn't save the file", Toast.LENGTH_SHORT).show()
        }
    }
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(MeetingExport.PDF_MIME)) { exportTo(it, pdf = true) }
    val docxPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(MeetingExport.DOCX_MIME)) { exportTo(it, pdf = false) }
    val edited = title.isNotBlank() && title.trim() != shownTitle.trim()
    fun saveTitle() {
        if (!edited) return
        val cur = app.db.meeting(m.id) ?: return
        app.db.saveMeeting(cur.copy(title = title.trim()))
        app.sync.requestSync(SyncClient.Reason.CHANGE)
        onChanged()
    }
    val shown = m.copy(title = title.ifBlank { m.kind.defaultTitle(m.createdMs) })
    val canRegenerate = progress == null && m.status == "done" && m.transcript.isNotBlank()
    fun regenerate() {
        saveTitle()
        MeetingRecorderService.send(context, MeetingRecorderService.ACTION_REGENERATE, m.id, kind = m.kind)
    }
    val canRetry = progress == null && m.status != "recording" && (m.audioPath?.let { java.io.File(it).exists() } == true ||
        (m.kind.isDiary && DiaryAdd.hasPending(context.filesDir, m)))

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Gutter).padding(bottom = bottomClearance())) {
        BackBar(m.kind.section, { saveTitle(); onBack() }) {
            statusChip(m, progress)?.let { (t, tone) -> Chip(t, tone) }
            // The transcript is a tap away: the entry (or the notes) is what this screen is for.
            if (m.transcript.isNotBlank() && !edited) { Spacer(Modifier.width(8.dp)); Btn("Transcript", { transcriptOpen = true }, kind = BtnKind.Glass, icon = Ic.note) }
            if (edited) { Spacer(Modifier.width(8.dp)); Btn("Save", { saveTitle() }, kind = BtnKind.Tint, icon = Ic.check) }
        }
        BasicTextField(title, { title = it }, Modifier.fillMaxWidth(), textStyle = G.EntryTitle,
            cursorBrush = SolidColor(G.Accent), decorationBox = { field ->
                if (title.isEmpty() && m.kind.isDiary) Text("Untitled entry", style = G.EntryTitle.copy(color = G.Ink3))
                field()
            })
        if (m.kind.isDiary) DiaryMetaRow(m, Modifier.padding(top = 6.dp))
        else Meta(MeetingText.metaLine(m), Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(12.dp))

        if (progress != null) {
            GlassCard(fill = G.TintTeal) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spinner(); Spacer(Modifier.width(12.dp))
                    Column { AiLabel("VoiceNote"); Text(progress, style = G.ItemTitle) }
                }
            }
            Spacer(Modifier.height(10.dp))
            NoteBox("You can leave this screen: the transcript is made in the background.", Tone.Wait)
            Spacer(Modifier.height(12.dp))
        }
        if (progress == null && !m.error.isNullOrBlank()) {
            NoteBox(m.error, if (m.status == "failed") Tone.Bad else Tone.Wait)
            Spacer(Modifier.height(12.dp))
        }

        // Undo for "Re-transcribe (better model)", while the old text is still kept.
        if (progress == null && m.prevTranscript != null) {
            GlassCard(fill = G.TintTeal, padding = PaddingValues(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AiLabel("Re-transcribed with ${GeminiMeetingClient.BETTER_LABEL}", Modifier.weight(1f))
                    Btn("Undo", { app.db.restoreMeeting(m.id); app.sync.requestSync(SyncClient.Reason.CHANGE); onChanged() }, kind = BtnKind.Plain, icon = Ic.undo)
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (canRetry && m.status == "failed") Btn("Retry", {
                saveTitle()
                MeetingRecorderService.send(context, MeetingRecorderService.ACTION_RETRY, m.id, fresh = false)
            }, kind = BtnKind.Primary, icon = Ic.redo)
            if (DiaryAdd.canAdd(m, progress)) Btn("Add more", { onAddMore { saveTitle() } }, kind = BtnKind.Tint, icon = Ic.mic)
            Spacer(Modifier.weight(1f))
            if (m.transcript.isNotBlank()) {
                RoundGlass(Ic.copy, "Copy", {
                    saveTitle()
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText(m.kind.label, MeetingText.shareText(shown)))
                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                })
                RoundGlass(Ic.share, "Share", {
                    saveTitle()
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, shown.title).putExtra(Intent.EXTRA_TEXT, MeetingText.shareText(shown))
                    context.startActivity(Intent.createChooser(send, if (m.kind.isDiary) "Share diary entry" else "Share meeting notes").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                })
            }
            if (progress == null) RoundGlass(Ic.more, "More", { menu = true })
        }
        if (menu) GlassSheet(title.ifBlank { m.kind.defaultTitle(m.createdMs) }, { menu = false }) {
            // Hidden when the recording is no longer on this phone.
            val retranscribeLabel = if (m.kind.isDiary) "Re-transcribe (better model)" else "Re-transcribe with Gemini 3.6 Flash"
            val canRetranscribe = if (m.kind.isDiary) DiaryAdd.canRetranscribe(context.filesDir, m) else Retranscribe.canRun(m.audioPath)
            if (progress == null && canRetranscribe) SheetRow(retranscribeLabel, Ic.spark, Tone.Ai,
                sub = "${GeminiMeetingClient.BETTER_LABEL}. The current transcript is kept for Undo.") {
                menu = false; saveTitle()
                MeetingRecorderService.send(context, MeetingRecorderService.ACTION_RETRY, m.id, fresh = true, better = true)
            }
            if (m.summary.isNotBlank() || hasKeyPoints || m.transcript.isNotBlank()) {
                val name = title.ifBlank { m.kind.defaultTitle(m.createdMs) }
                SheetRow("Export as PDF", Ic.share, sub = "Summary, key points and transcript, ready to print or send") {
                    menu = false; saveTitle(); pdfPicker.launch(MeetingExport.fileName(name, "pdf"))
                }
                SheetRow("Export as Word", Ic.note, sub = "A .docx file you can edit in Word or Google Docs") {
                    menu = false; saveTitle(); docxPicker.launch(MeetingExport.fileName(name, "docx"))
                }
            }
            if (canRegenerate) SheetRow(if (m.kind.isDiary) "Regenerate entry" else "Regenerate notes", Ic.spark, Tone.Ai,
                sub = if (m.kind.isDiary) "Write the entry again from the transcript, with key points, what happened, thoughts and to-dos"
                    else "Write the summary and key points again from the transcript") {
                menu = false; regenerate()
            }
            if (m.prevTranscript != null) SheetRow("Restore previous transcript", Ic.undo, sub = "The text from before the re-transcribe") {
                menu = false; app.db.restoreMeeting(m.id); app.sync.requestSync(SyncClient.Reason.CHANGE); onChanged()
            }
            SheetRow(if (m.kind.isDiary) "Delete diary entry" else "Delete meeting", Ic.trash, Tone.Bad) { menu = false; confirmDelete = true }
        }
        if (confirmDelete) {
            Spacer(Modifier.height(10.dp))
            GlassCard(fill = SolidColor(G.surface(0xCC))) {
                Text(if (m.kind.isDiary) "Delete this diary entry?" else "Delete this meeting?", style = G.ItemTitle)
                Meta("The transcript, summary and recording are removed from this phone, and the text from your other devices.", Modifier.padding(top = 2.dp, bottom = 10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn("Cancel", { confirmDelete = false }, kind = BtnKind.Glass)
                    Btn("Delete", {
                        m.audioPath?.let { MeetingFiles.deleteFor(it) }
                        app.db.deleteMeeting(m.id)
                        app.sync.requestSync(SyncClient.Reason.CHANGE)
                        onDeleted()
                    }, kind = BtnKind.Danger, icon = Ic.trash)
                }
            }
        }

        if (m.kind.isDiary) {
            if (m.summary.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                GlassCard(fill = G.TintTeal) {
                    AiLabel("Written by AI from what you said")
                    Spacer(Modifier.height(12.dp))
                    NotesMarkdown(m.summary.trim(), sectionIcons = true)
                }
                if (canRegenerate && !DiaryText.isSectioned(m.summary)) OlderFormat(
                    "This entry was written before the detailed format.", "Regenerate entry") { regenerate() }
            }
        } else if (m.summary.isNotBlank() || hasKeyPoints) {
            Spacer(Modifier.height(8.dp))
            Segmented(listOf("summary" to "Summary", "keyPoints" to "Key points"), tab, { tab = it })
            Spacer(Modifier.height(10.dp))
            if (tab == "keyPoints" && hasKeyPoints) GlassCard(fill = G.TintTeal) {
                AiLabel("Written by AI from the transcript")
                Spacer(Modifier.height(12.dp))
                NotesMarkdown(m.keyPoints.trim(), sectionIcons = false)
            } else if (tab == "keyPoints") {
                OlderFormat(
                    if (m.summary.isNotBlank()) "This meeting was saved before detailed key points existed. Its earlier summary is on the Summary tab."
                    else "No key points yet.",
                    if (canRegenerate) "Regenerate notes" else null,
                ) { regenerate() }
            } else if (m.summary.isNotBlank()) {
                GlassCard(fill = G.TintTeal) {
                    AiLabel("Written by AI from the transcript")
                    Spacer(Modifier.height(12.dp))
                    NotesMarkdown(DiaryLook.meetingSummaryMarkdown(m.summary), sectionIcons = false)
                }
                if (olderNotes && canRegenerate) OlderFormat(
                    "These notes were written in the older, shorter style. Regenerate them for a brief summary, a detailed account of the meeting and key points explained in full sentences.",
                    "Regenerate notes") { regenerate() }
                if (!hasKeyPoints && canRegenerate) OlderFormat(
                    "Want the detailed key points and a fresh summary for this older meeting?", "Regenerate notes") { regenerate() }
            } else Meta("No summary yet.")
        }
        if (transcriptOpen) TranscriptSheet("Transcript", m.transcript) { transcriptOpen = false }
        if (m.status == "done" && m.audioPath != null) {
            Meta("The recording stays on this phone so you can redo the transcript. The transcript and summary sync with your account.",
                Modifier.padding(top = 12.dp))
        }
    }
}
