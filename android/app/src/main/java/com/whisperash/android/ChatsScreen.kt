package com.whisperash.android

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whisperash.android.ui.AiLabel
import com.whisperash.android.ui.Btn
import com.whisperash.android.ui.BtnKind
import com.whisperash.android.ui.G
import com.whisperash.android.ui.GlassField
import com.whisperash.android.ui.GlassList
import com.whisperash.android.ui.GlassSheet
import com.whisperash.android.ui.Gutter
import com.whisperash.android.ui.Ic
import com.whisperash.android.ui.LargeTitle
import com.whisperash.android.ui.ListRow
import com.whisperash.android.ui.Meta
import com.whisperash.android.ui.NoteBox
import com.whisperash.android.ui.RoundGlass
import com.whisperash.android.ui.SearchBox
import com.whisperash.android.ui.SheetRow
import com.whisperash.android.ui.Spinner
import com.whisperash.android.ui.Tone
import com.whisperash.android.ui.glass
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/** Answers in progress, kept outside the screen so leaving and coming back shows them. */
object AskState {
    /** chat id → the answer text so far. */
    val streaming = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Bumped when a chat changes on this phone. */
    val version = MutableStateFlow(0)
}

@Composable
fun AskTab(app: WhisperAshApp, dataVersion: Int, start: String? = null) {
    var open by remember { mutableStateOf(start) }
    BackHandler(enabled = open != null) { open = null }
    val id = open
    if (id == null) ChatList(app, dataVersion, onOpen = { open = it })
    else ChatView(app, dataVersion, id, onBack = { open = null })
}

@Composable
private fun ChatList(app: WhisperAshApp, dataVersion: Int, onOpen: (String) -> Unit) {
    val ver by AskState.version.collectAsState()
    val chats = remember(dataVersion, ver) { app.db.chats() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Gutter)) {
        Spacer(Modifier.height(12.dp))
        LargeTitle("Ask WhisperAsh")
        Meta("Questions about your notes, diaries and meetings, with the items each answer used.", Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(14.dp))
        Btn("New chat", { onOpen(app.db.newChat(ChatContext()).id); AskState.version.value++ }, Modifier.fillMaxWidth(), BtnKind.Primary, Ic.plus)
        Spacer(Modifier.height(16.dp))
        if (chats.isEmpty()) Meta("No chats yet. Try “What did I decide about the invoice?” or “Summarise my week”.")
        else GlassList {
            chats.forEachIndexed { i, c ->
                val preview = c.messages.lastOrNull { it.text.isNotBlank() }?.text?.replace('\n', ' ') ?: "No messages yet"
                ListRow(c.title, shortDate(c.updatedMs) + " · " + preview, Ic.spark, Tone.Ai, divider = i < chats.size - 1, onClick = { onOpen(c.id) })
            }
        }
        Spacer(Modifier.height(bottomClearance() + 12.dp))
    }
}

private fun shortDate(ms: Long): String {
    val today = Calendar.getInstance()
    val d = Calendar.getInstance().apply { timeInMillis = ms }
    return if (today.get(Calendar.YEAR) == d.get(Calendar.YEAR) && today.get(Calendar.DAY_OF_YEAR) == d.get(Calendar.DAY_OF_YEAR))
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
    else DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatView(app: WhisperAshApp, dataVersion: Int, id: String, onBack: () -> Unit) {
    val ver by AskState.version.collectAsState()
    val streaming by AskState.streaming.collectAsState()
    var reload by remember { mutableIntStateOf(0) }
    val chat = remember(id, dataVersion, ver, reload) { app.db.chat(id) }
    if (chat == null) { LaunchedEffect(id) { onBack() }; return }
    var input by remember(id) { mutableStateOf("") }
    var sheet by remember { mutableStateOf<String?>(null) }   // "more", "rename", "pick", "dates"
    val running = streaming.containsKey(id) || chat.messages.any { it.pending } && app.assistant.isRunning(id)
    val list = rememberLazyListState()
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    fun setContext(c: ChatContext) { app.db.saveChat(chat.copy(context = c)); reload++; app.sync.requestSync(SyncClient.Reason.CHANGE) }
    fun send() {
        val q = input.trim()
        if (q.isEmpty() || running) return
        input = ""
        AskState.streaming.value = AskState.streaming.value + (id to "")
        reload++
        app.scope.launch {
            try {
                app.assistant.ask(id, q) { text -> AskState.streaming.value = AskState.streaming.value + (id to text) }
            } finally {
                AskState.streaming.value = AskState.streaming.value - id
                AskState.version.value++
            }
        }
        scope.launch { kotlinx.coroutines.delay(150); reload++ }
    }
    val count = chat.messages.size
    LaunchedEffect(count, streaming[id]?.length) { if (count > 0) list.animateScrollToItem(count - 1) }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Gutter).heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundGlass(Ic.back, "Back to chats", onBack)
            Spacer(Modifier.width(10.dp))
            Text(chat.title, Modifier.weight(1f), style = G.SectionTitle.copy(fontSize = 17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            RoundGlass(Ic.more, "More", { sheet = "more" })
        }
        // What this chat can read.
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Gutter, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val c = chat.context
            ContextChip("Notes", c.notes) { setContext(c.copy(notes = !c.notes)) }
            ContextChip("Diaries", c.diaries) { setContext(c.copy(diaries = !c.diaries)) }
            ContextChip("Meetings", c.meetings) { setContext(c.copy(meetings = !c.meetings)) }
            ContextChip("Web search", c.web) { setContext(c.copy(web = !c.web)) }
            ContextChip(if (c.ids.isEmpty()) "Pick items" else "${c.ids.size} picked", c.ids.isNotEmpty()) { sheet = "pick" }
            ContextChip(dateLabel(c), c.from != null || c.to != null) { sheet = "dates" }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            contentPadding = PaddingValues(horizontal = Gutter, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (chat.messages.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Ic.spark, null, Modifier.size(30.dp), tint = G.Ai)
                    Spacer(Modifier.height(10.dp))
                    Text("Ask about your notes, diaries and meetings", style = G.ItemTitle)
                    Meta("Answers show the items they used. Turn on Web search for anything else.", Modifier.padding(top = 4.dp))
                }
            }
            items(chat.messages, key = { it.id }) { m -> MessageView(m, streaming[id]) { url ->
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } }
        }
        val ime = WindowInsets.isImeVisible
        Row(Modifier.fillMaxWidth().padding(horizontal = Gutter).padding(top = 6.dp, bottom = if (ime) 8.dp else bottomClearance() - 6.dp)
            .glass(RoundedCornerShape(26.dp), SolidColor(Color(0xEBFFFFFF))).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(input, { input = it }, Modifier.weight(1f).heightIn(min = 40.dp, max = 140.dp).padding(vertical = 8.dp),
                textStyle = G.Body, cursorBrush = SolidColor(G.Accent),
                decorationBox = { inner -> Box { if (input.isEmpty()) Text("Ask anything…", style = G.Body.copy(color = G.Ink3)); inner() } })
            Spacer(Modifier.width(6.dp))
            if (running) RoundGlass(Ic.stop, "Stop", { app.assistant.stop(id) })
            else Box(Modifier.size(44.dp).clip(CircleShape).background(if (input.isBlank()) G.Line else G.Accent)
                .clickable(enabled = input.isNotBlank(), onClickLabel = "Send") { send() }, contentAlignment = Alignment.Center) {
                Icon(Ic.send, "Send", Modifier.size(20.dp), tint = Color.White)
            }
        }
    }

    when (sheet) {
        "more" -> GlassSheet(chat.title, { sheet = null }) {
            SheetRow("Rename", Ic.pen) { sheet = "rename" }
            SheetRow("Delete chat", Ic.trash, Tone.Bad, sub = "From all your synced devices") {
                app.db.deleteChat(id); sheet = null; AskState.version.value++
                app.sync.requestSync(SyncClient.Reason.CHANGE); onBack()
            }
        }
        "rename" -> {
            var name by remember { mutableStateOf(chat.title) }
            GlassSheet("Rename chat", { sheet = null }) {
                GlassField(name, { name = it.take(120) }, Modifier.fillMaxWidth(), placeholder = "Chat name")
                Spacer(Modifier.height(12.dp))
                Btn("Save", {
                    if (name.isNotBlank()) { app.db.saveChat(chat.copy(title = name.trim(), titled = true)); reload++; AskState.version.value++ }
                    app.sync.requestSync(SyncClient.Reason.CHANGE); sheet = null
                }, Modifier.fillMaxWidth(), BtnKind.Primary)
            }
        }
        "pick" -> {
            val items = remember { app.assistant.docs().sortedByDescending { it.date } }
            var query by remember { mutableStateOf("") }
            GlassSheet("Pick items", { sheet = null }) {
                Meta("Only the picked items are read; the toggles are ignored while any are picked.", Modifier.padding(bottom = 8.dp))
                SearchBox(query, { query = it }, "Search notes, diaries and meetings")
                Spacer(Modifier.height(8.dp))
                val c = chat.context
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    items.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) }.take(150).forEach { d ->
                        val on = d.id in c.ids
                        SheetRow((if (on) "✓  " else "") + d.title.ifBlank { "Untitled" }, null, if (on) Tone.Ai else Tone.Neutral, on,
                            sub = (Retrieval.TYPE_LABEL[d.type] ?: d.type) + " · " + Retrieval.formatDate(d.date)) {
                            setContext(c.copy(ids = if (on) c.ids - d.id else (c.ids + d.id).take(50)))
                        }
                    }
                }
                if (c.ids.isNotEmpty()) Btn("Clear picks", { setContext(c.copy(ids = emptyList())) }, Modifier.fillMaxWidth().padding(top = 8.dp), BtnKind.Glass)
            }
        }
        "dates" -> GlassSheet("Dates", { sheet = null }) {
            val c = chat.context
            val day = 86_400_000L
            val now = System.currentTimeMillis()
            fun pick(from: Long?) { setContext(c.copy(from = from, to = null)); sheet = null }
            SheetRow("Any time", Ic.check, selected = c.from == null && c.to == null) { pick(null) }
            SheetRow("Last 7 days", null) { pick(now - 7 * day) }
            SheetRow("Last 30 days", null) { pick(now - 30 * day) }
            SheetRow("Last 90 days", null) { pick(now - 90 * day) }
            SheetRow("This year", null) { pick(Calendar.getInstance().apply { set(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0) }.timeInMillis) }
        }
    }
}

private fun dateLabel(c: ChatContext): String = when {
    c.from == null && c.to == null -> "Any time"
    c.to == null -> "Since " + Retrieval.formatDate(c.from!!)
    c.from == null -> "Until " + Retrieval.formatDate(c.to)
    else -> Retrieval.formatDate(c.from) + " – " + Retrieval.formatDate(c.to)
}

@Composable
private fun ContextChip(label: String, on: Boolean, onClick: () -> Unit) {
    Row(Modifier.clip(G.Pill).background(if (on) G.AiSoft else Color(0x99FFFFFF)).border(1.dp, if (on) G.Ai.copy(alpha = .45f) else G.Line, G.Pill)
        .clickable(onClick = onClick).heightIn(min = 36.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (on) { Icon(Ic.check, null, Modifier.size(14.dp), tint = G.Ai); Spacer(Modifier.width(4.dp)) }
        Text(label, style = G.Sub.copy(color = if (on) G.Ai else G.Ink, fontWeight = FontWeight.SemiBold))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageView(m: ChatMessage, streamText: String?, openUrl: (String) -> Unit) {
    if (m.role == "user") {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Text(m.text, Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)).background(G.Accent)
                .padding(horizontal = 14.dp, vertical = 10.dp), style = G.Body.copy(color = Color.White))
        }
        return
    }
    val text = if (m.pending) streamText ?: m.text else m.text
    Column(Modifier.fillMaxWidth()) {
        AiLabel("WhisperAsh")
        Spacer(Modifier.height(4.dp))
        if (text.isNotBlank()) NoteBodyView(text, fontSize = 16.sp)
        else if (m.pending) Row(verticalAlignment = Alignment.CenterVertically) {
            Spinner(Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Meta("Reading your notes…")
        }
        m.error?.let { NoteBox(it, Tone.Bad, Modifier.padding(top = 6.dp)) }
        m.note?.let { Meta(it, Modifier.padding(top = 4.dp)) }
        if (!m.pending && m.sources.isNotEmpty()) FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            m.sources.forEach { s ->
                val label = if (s.url != null) "🌐 " + s.title else (s.n?.let { "S$it · " } ?: "") + (Retrieval.TYPE_LABEL[s.type] ?: s.type) + ": " + s.title
                Text(label, Modifier.widthIn(max = 260.dp).clip(G.Pill).background(Color(0x99FFFFFF)).border(1.dp, G.Line, G.Pill)
                    .then(if (s.url != null) Modifier.clickable { openUrl(s.url) } else Modifier).padding(horizontal = 10.dp, vertical = 5.dp),
                    style = G.Sub.copy(fontSize = 12.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
