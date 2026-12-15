import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Button } from "./ui/button";
import { Input } from "./ui/input";
import { MarkdownRenderer } from "./ui/MarkdownRenderer";
import { ArrowUp, Calendar, Check, Globe, Pencil, Plus, Search, Sparkles, Square, Trash2, X } from "./icons";
import type {
  WhisperAshChat,
  WhisperAshChatContext,
  WhisperAshChatItem,
  WhisperAshChatMessage,
  WhisperAshChatSource,
  WhisperAshChatSummary,
} from "../utils/whisperashSettingsSync";

const NEW_CHAT_CONTEXT: Partial<WhisperAshChatContext> = { notes: true, diaries: true, meetings: true, web: false };
const TYPE_LABEL: Record<string, string> = { note: "Note", diary: "Diary", meeting: "Meeting", web: "Web" };

const dayInput = (ms: number | null) => {
  if (ms == null) return "";
  const d = new Date(ms);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
};
const dayMs = (value: string, end: boolean) => {
  if (!value) return null;
  const [y, m, d] = value.split("-").map(Number);
  return end ? new Date(y, m - 1, d, 23, 59, 59, 999).getTime() : new Date(y, m - 1, d).getTime();
};
const shortDate = (ms: number) =>
  new Date(ms).toLocaleDateString(undefined, { day: "numeric", month: "short" });

function SourceChips({ sources }: { sources?: WhisperAshChatSource[] }) {
  if (!sources?.length) return null;
  return (
    <div className="mt-2 flex flex-wrap gap-1.5" aria-label="Sources">
      {sources.map((s, i) => {
        const label = `${s.n ? `S${s.n} · ` : ""}${s.title || TYPE_LABEL[s.type]}`;
        const cls = "inline-flex max-w-[18rem] items-center gap-1 truncate rounded-full border border-border bg-muted/40 px-2 py-0.5 text-[11px] text-muted-foreground";
        return s.url ? (
          <a key={i} href={s.url} target="_blank" rel="noopener noreferrer" className={`${cls} hover:text-foreground`} title={s.url}>
            <Globe size={11} /> <span className="truncate">{s.title || new URL(s.url).hostname}</span>
          </a>
        ) : (
          <span key={i} className={cls} title={`${TYPE_LABEL[s.type]}: ${s.title}`}>
            <span className="font-medium">{TYPE_LABEL[s.type]}</span> <span className="truncate">{label}</span>
          </span>
        );
      })}
    </div>
  );
}

function Message({ m, streamText }: { m: WhisperAshChatMessage; streamText?: string }) {
  if (m.role === "user") {
    return (
      <div className="flex justify-end">
        <div className="max-w-[80%] whitespace-pre-wrap rounded-2xl rounded-br-md bg-primary px-4 py-2 text-sm text-primary-foreground">{m.text}</div>
      </div>
    );
  }
  const text = m.pending ? (streamText ?? m.text) : m.text;
  return (
    <div className="max-w-[92%]">
      <div className="mb-1 flex items-center gap-1.5 text-xs text-muted-foreground"><Sparkles size={12} /> WhisperAsh</div>
      {text ? (
        <div className="text-sm leading-relaxed"><MarkdownRenderer content={text} /></div>
      ) : m.pending ? (
        <p className="animate-pulse text-sm text-muted-foreground">Reading your notes…</p>
      ) : null}
      {m.error && <p role="alert" className="mt-1 text-sm text-destructive">{m.error}</p>}
      {m.note && <p className="mt-1 text-xs text-muted-foreground">{m.note}</p>}
      {!m.pending && <SourceChips sources={m.sources} />}
    </div>
  );
}

export default function WhisperAshAssistant() {
  const bridge = window.whisperash;
  const [chats, setChats] = useState<WhisperAshChatSummary[]>([]);
  const [chat, setChat] = useState<WhisperAshChat | null>(null);
  const [draftContext, setDraftContext] = useState<WhisperAshChatContext>({
    notes: true, diaries: true, meetings: true, web: false, from: null, to: null, ids: [],
  });
  const [stream, setStream] = useState<Record<string, string>>({});
  const [input, setInput] = useState("");
  const [message, setMessage] = useState("");
  const [renaming, setRenaming] = useState<{ id: string; title: string } | null>(null);
  const [picker, setPicker] = useState(false);
  const [items, setItems] = useState<WhisperAshChatItem[]>([]);
  const [itemQuery, setItemQuery] = useState("");
  const [sending, setSending] = useState(false);
  const chatId = useRef<string | null>(null);
  const bottom = useRef<HTMLDivElement>(null);

  const context = chat?.context ?? draftContext;
  const pending = !!chat?.messages.some((m) => m.pending);

  const refreshList = useCallback(async () => {
    const r = await bridge?.chatsList();
    if (r?.ok) setChats(r.result);
  }, [bridge]);

  const load = useCallback(async (id: string | null) => {
    chatId.current = id;
    setPicker(false);
    if (!id || !bridge) { setChat(null); return; }
    const r = await bridge.chatGet(id);
    if (chatId.current !== id) return;
    if (r.ok) setChat(r.result);
    else setMessage(r.error);
  }, [bridge]);

  useEffect(() => {
    if (!bridge) return;
    void refreshList();
    const offStream = bridge.onChatStream((p) => {
      if (p.chatId !== chatId.current) return;
      if (p.done) {
        setStream((s) => { const { [p.messageId]: _, ...rest } = s; return rest; });
        void load(p.chatId);
      } else setStream((s) => ({ ...s, [p.messageId]: p.text }));
    });
    const offChanged = bridge.onChatsChanged(() => {
      void refreshList();
      if (chatId.current) void load(chatId.current);
    });
    return () => { offStream(); offChanged(); };
  }, [bridge, refreshList, load]);

  useEffect(() => {
    bottom.current?.scrollIntoView({ block: "end" });
  }, [chat?.messages.length, stream]);

  useEffect(() => {
    if (!picker || !bridge) return;
    void bridge.chatItems().then((r) => { if (r.ok) setItems(r.result); });
  }, [picker, bridge]);

  const pickedItems = useMemo(() => items.filter((i) => context.ids.includes(i.id)), [items, context.ids]);
  const shownItems = useMemo(() => {
    const q = itemQuery.trim().toLowerCase();
    return items.filter((i) => !q || i.title.toLowerCase().includes(q)).slice(0, 200);
  }, [items, itemQuery]);

  if (!bridge) return null;

  async function updateContext(next: WhisperAshChatContext) {
    if (!chat || !bridge) { setDraftContext(next); return; }
    setChat({ ...chat, context: next });
    const r = await bridge.chatSetContext(chat.id, next);
    if (!r.ok) setMessage(r.error);
  }

  async function newChat() {
    setMessage("");
    setInput("");
    setDraftContext({ notes: true, diaries: true, meetings: true, web: false, from: null, to: null, ids: [] });
    await load(null);
  }

  async function send() {
    const text = input.trim();
    if (!text || !bridge || sending || pending) return;
    setSending(true);
    setMessage("");
    try {
      let id = chat?.id;
      if (!id) {
        const made = await bridge.chatCreate({ ...NEW_CHAT_CONTEXT, ...draftContext });
        if (!made.ok) { setMessage(made.error); return; }
        id = made.result.id;
        chatId.current = id;
        setChat(made.result);
      }
      setInput("");
      const r = await bridge.chatAsk(id, text);
      if (!r.ok) { setMessage(r.error); setInput(text); return; }
      await load(id);
      void refreshList();
    } catch (error) {
      setMessage(String(error));
    } finally { setSending(false); }
  }

  async function rename() {
    if (!renaming || !bridge) return;
    const title = renaming.title.trim();
    setRenaming(null);
    if (!title) return;
    const r = await bridge.chatRename(renaming.id, title);
    if (!r.ok) setMessage(r.error);
    await refreshList();
    if (chat?.id === renaming.id) await load(renaming.id);
  }

  async function remove(id: string) {
    if (!bridge || !window.confirm("Delete this chat from your synced devices?")) return;
    const r = await bridge.chatDelete(id);
    if (!r.ok) { setMessage(r.error); return; }
    if (chat?.id === id) await load(null);
    await refreshList();
  }

  const toggle = (key: "notes" | "diaries" | "meetings" | "web") =>
    void updateContext({ ...context, [key]: !context[key] });
  const togglePick = (id: string) =>
    void updateContext({
      ...context,
      ids: context.ids.includes(id) ? context.ids.filter((x) => x !== id) : [...context.ids, id].slice(0, 50),
    });
  const chip = (on: boolean) =>
    `inline-flex items-center gap-1.5 rounded-full border px-3 py-1 text-xs transition-colors ${
      on ? "border-primary/50 bg-primary/10 text-foreground" : "border-border text-muted-foreground hover:bg-muted/50"
    }`;

  return (
    <div className="grid h-full min-h-0 grid-cols-[minmax(200px,260px)_1fr]">
      <aside aria-label="Chats" className="flex min-h-0 flex-col border-r border-border">
        <div className="p-3">
          <Button className="w-full" onClick={() => void newChat()}><Plus size={16} /> New chat</Button>
        </div>
        <div className="min-h-0 flex-1 space-y-0.5 overflow-y-auto px-2 pb-3">
          {chats.length === 0 && <p className="px-2 text-sm text-muted-foreground">No chats yet.</p>}
          {chats.map((c) => (
            <div key={c.id} className={`group rounded-lg ${c.id === chat?.id ? "bg-muted" : "hover:bg-muted/50"}`}>
              {renaming?.id === c.id ? (
                <form className="flex items-center gap-1 p-1.5" onSubmit={(e) => { e.preventDefault(); void rename(); }}>
                  <Input autoFocus aria-label="Chat name" value={renaming.title} maxLength={120}
                    onChange={(e) => setRenaming({ ...renaming, title: e.target.value })}
                    onKeyDown={(e) => { if (e.key === "Escape") setRenaming(null); }} className="h-8 text-sm" />
                  <Button type="submit" size="icon" variant="ghost" aria-label="Save name"><Check size={14} /></Button>
                </form>
              ) : (
                <div className="flex items-center">
                  <button type="button" className="min-w-0 flex-1 px-3 py-2 text-left" onClick={() => void load(c.id)}>
                    <span className="block truncate text-sm font-medium">{c.title || "New chat"}</span>
                    <span className="block truncate text-xs text-muted-foreground">{shortDate(c.updatedAt)} · {c.preview || "No messages"}</span>
                  </button>
                  <div className="hidden pr-1 group-hover:flex">
                    <Button size="icon" variant="ghost" aria-label="Rename chat" className="h-7 w-7"
                      onClick={() => setRenaming({ id: c.id, title: c.title })}><Pencil size={13} /></Button>
                    <Button size="icon" variant="ghost" aria-label="Delete chat" className="h-7 w-7"
                      onClick={() => void remove(c.id)}><Trash2 size={13} /></Button>
                  </div>
                </div>
              )}
            </div>
          ))}
        </div>
      </aside>

      <section aria-label="Ask WhisperAsh" className="flex min-h-0 min-w-0 flex-col">
        <div className="space-y-2 border-b border-border px-5 py-3">
          <div className="flex items-center gap-2">
            <h2 className="truncate text-base font-semibold">{chat?.title || "Ask WhisperAsh"}</h2>
          </div>
          <div className="flex flex-wrap items-center gap-1.5" aria-label="What this chat can read">
            <button type="button" aria-pressed={context.notes} className={chip(context.notes)} onClick={() => toggle("notes")}>
              {context.notes && <Check size={12} />} Notes
            </button>
            <button type="button" aria-pressed={context.diaries} className={chip(context.diaries)} onClick={() => toggle("diaries")}>
              {context.diaries && <Check size={12} />} Diaries
            </button>
            <button type="button" aria-pressed={context.meetings} className={chip(context.meetings)} onClick={() => toggle("meetings")}>
              {context.meetings && <Check size={12} />} Meetings
            </button>
            <button type="button" aria-pressed={context.web} className={chip(context.web)} onClick={() => toggle("web")}>
              <Globe size={12} /> Web search
            </button>
            <span className="mx-1 h-4 w-px bg-border" />
            <button type="button" aria-expanded={picker} className={chip(context.ids.length > 0)} onClick={() => setPicker(!picker)}>
              <Search size={12} /> {context.ids.length ? `${context.ids.length} picked` : "Pick items"}
            </button>
            <label className={chip(context.from != null || context.to != null)}>
              <Calendar size={12} /> From
              <input type="date" aria-label="From date" className="bg-transparent text-xs outline-none" value={dayInput(context.from)}
                onChange={(e) => void updateContext({ ...context, from: dayMs(e.target.value, false) })} />
              to
              <input type="date" aria-label="To date" className="bg-transparent text-xs outline-none" value={dayInput(context.to)}
                onChange={(e) => void updateContext({ ...context, to: dayMs(e.target.value, true) })} />
            </label>
            {(context.from != null || context.to != null || context.ids.length > 0) && (
              <button type="button" className="text-xs text-muted-foreground underline"
                onClick={() => void updateContext({ ...context, from: null, to: null, ids: [] })}>Clear</button>
            )}
          </div>
          {picker && (
            <div className="rounded-lg border border-border bg-card p-2">
              <div className="mb-2 flex items-center gap-2">
                <Input autoFocus aria-label="Search items" placeholder="Search notes, diaries and meetings" value={itemQuery}
                  onChange={(e) => setItemQuery(e.target.value)} className="h-8 text-sm" />
                <Button size="icon" variant="ghost" aria-label="Close" onClick={() => setPicker(false)}><X size={14} /></Button>
              </div>
              {pickedItems.length > 0 && (
                <p className="mb-1 text-xs text-muted-foreground">Only the picked items are read; the toggles above are ignored.</p>
              )}
              <div className="max-h-56 space-y-0.5 overflow-y-auto">
                {shownItems.length === 0 && <p className="p-2 text-sm text-muted-foreground">Nothing to pick yet.</p>}
                {shownItems.map((i) => (
                  <label key={i.id} className="flex cursor-pointer items-center gap-2 rounded px-2 py-1 text-sm hover:bg-muted/50">
                    <input type="checkbox" checked={context.ids.includes(i.id)} onChange={() => togglePick(i.id)} />
                    <span className="w-16 shrink-0 text-xs text-muted-foreground">{TYPE_LABEL[i.type]}</span>
                    <span className="min-w-0 flex-1 truncate">{i.title || "Untitled"}</span>
                    <span className="shrink-0 text-xs text-muted-foreground">{shortDate(i.date)}</span>
                  </label>
                ))}
              </div>
            </div>
          )}
        </div>

        <div className="min-h-0 flex-1 overflow-y-auto px-5 py-4">
          <div className="mx-auto max-w-3xl space-y-5">
            {!chat?.messages.length && (
              <div className="pt-16 text-center">
                <Sparkles size={28} className="mx-auto text-muted-foreground" />
                <p className="mt-3 text-lg font-semibold">Ask about your notes, diaries and meetings</p>
                <p className="mt-1 text-sm text-muted-foreground">
                  Answers cite the items they used. Turn on Web search for anything outside your notes.
                </p>
              </div>
            )}
            {chat?.messages.map((m) => <Message key={m.id} m={m} streamText={stream[m.id]} />)}
            <div ref={bottom} />
          </div>
        </div>

        <div className="border-t border-border px-5 py-3">
          {message && <p role="status" className="mx-auto mb-2 max-w-3xl text-sm text-destructive">{message}</p>}
          <form className="mx-auto flex max-w-3xl items-end gap-2" onSubmit={(e) => { e.preventDefault(); void send(); }}>
            <textarea aria-label="Ask WhisperAsh" rows={1} placeholder="Ask anything… (Shift+Enter for a new line)"
              className="max-h-40 min-h-10 flex-1 resize-none rounded-xl border border-border bg-background px-3 py-2 text-sm outline-none focus:border-primary/60"
              value={input} onChange={(e) => setInput(e.target.value)}
              onKeyDown={(e) => { if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); void send(); } }} />
            {pending ? (
              <Button type="button" variant="outline" aria-label="Stop" onClick={() => chat && void bridge.chatStop(chat.id)}>
                <Square size={14} /> Stop
              </Button>
            ) : (
              <Button type="submit" aria-label="Send" disabled={!input.trim() || sending}><ArrowUp size={16} /></Button>
            )}
          </form>
        </div>
      </section>
    </div>
  );
}
