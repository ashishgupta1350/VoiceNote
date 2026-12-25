// WhisperAsh: the Meetings page for "Record meeting" (microphone only). The recorder is in
// utils/whisperashMeetingRecorder.ts; the main process transcribes and writes the notes
// (src/helpers/whisperashMeetings.js).
//
// Layout: the list (with the recorder) fills the page; opening a meeting goes to its own
// full-width screen with a back button and two tabs, Key points (the default) and Summary. The
// transcript opens in a pop-up, as speaker paragraphs with times, searchable.
import { Children, createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react";
import type { ReactNode } from "react";
import Markdown, { type Components } from "react-markdown";
import remarkGfm from "remark-gfm";
import { Button } from "./ui/button";
import { Input } from "./ui/input";
import { Dialog, DialogContent, DialogDescription, DialogTitle } from "./ui/dialog";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "./ui/dropdown-menu";
import {
  ArrowLeft,
  ChevronRight,
  Copy,
  Download,
  FileText,
  Loader2,
  Mic,
  MoreHorizontal,
  RotateCcw,
  Search,
  Sparkles,
  Trash2,
  Undo2,
  WandSparkles,
} from "./icons";
import { useSettingsStore } from "../stores/settingsStore";
import type {
  WhisperAshMeetingDetail,
  WhisperAshMeetingProgress,
  WhisperAshMeetingSummary,
  WhisperAshPlan,
  WhisperAshRecordingKind,
} from "../utils/whisperashSettingsSync";
import {
  cancelMeeting,
  pauseMeeting,
  resumeMeeting,
  startMeeting,
  stopMeeting,
  takeLastStoppedId,
  useRecorder,
} from "../utils/whisperashMeetingRecorder";
import {
  countMatches,
  highlightParts,
  meetingMarkdown,
  summaryMarkdown,
  transcriptBlocks,
  transcriptSpeakers,
} from "../utils/whisperashMeetingNotes";
import { DiaryAddMore } from "./WhisperAshDiaryAddMore";
import { DiaryEntry, DiaryListIcon, DiaryMeta } from "./WhisperAshDiaryEntry";
import { diaryDisplayTitle, isSectionedDiaryEntry } from "../utils/whisperashDiary";

// ---------------------------------------------------------------------------------------
// Formatting
// ---------------------------------------------------------------------------------------

function clock(ms: number) {
  const s = Math.floor(ms / 1000);
  const h = Math.floor(s / 3600);
  const pad = (n: number) => String(n).padStart(2, "0");
  return h ? `${h}:${pad(Math.floor((s % 3600) / 60))}:${pad(s % 60)}` : `${pad(Math.floor(s / 60))}:${pad(s % 60)}`;
}

function duration(ms: number) {
  const min = Math.round(ms / 60000);
  if (ms < 60000) return `${Math.round(ms / 1000)} s`;
  if (min < 60) return `${min} min`;
  return `${Math.floor(min / 60)} h ${String(min % 60).padStart(2, "0")} min`;
}

const ENGINE_LABEL: Record<string, string> = {
  gemini: "Gemini",
  deepgram: "Deepgram",
  groq: "Groq (backup engine)",
  mixed: "Mixed engines",
};

function infoLine(m: WhisperAshMeetingSummary) {
  const date = new Date(m.createdMs).toLocaleString([], { dateStyle: "medium", timeStyle: "short" });
  const engine = ENGINE_LABEL[m.engine] || "";
  return [date, m.durationMs ? duration(m.durationMs) : "", engine].filter(Boolean).join(" · ");
}

function progressText(p: WhisperAshMeetingProgress | null | undefined) {
  if (!p) return "Transcribing…";
  if (p.stage === "summary" || p.stage === "notes") {
    const part = p.notesParts && p.notesParts > 1 ? ` (part ${p.notesPart} of ${p.notesParts})` : "";
    return `Writing the key points and summary${part}…`;
  }
  const verb = p.better ? "Re-transcribing" : "Transcribing";
  const model = p.better ? " with Gemini 3.6 Flash" : "";
  if (p.partsTotal) return `${verb} part ${Math.min((p.partsDone || 0) + 1, p.partsTotal)} of ${p.partsTotal}${model}…`;
  return "Transcribing…";
}

const SPEAKER_COLORS = [
  "text-sky-700 dark:text-sky-300",
  "text-emerald-700 dark:text-emerald-300",
  "text-amber-700 dark:text-amber-300",
  "text-violet-700 dark:text-violet-300",
  "text-rose-700 dark:text-rose-300",
  "text-teal-700 dark:text-teal-300",
];

// ---------------------------------------------------------------------------------------
// Markdown (reading view)
// ---------------------------------------------------------------------------------------

/** Clicking a topic's time opens the transcript there. */
const TimeClickContext = createContext<((seconds: number) => void) | null>(null);

const STAMP_AT_END = /^(.*?)\s*\[(\d{1,2}:\d{2}(?::\d{2})?)\]\s*$/;

function TopicHeading({ children }: { children?: ReactNode }) {
  const onTime = useContext(TimeClickContext);
  const parts = Array.isArray(children) ? children : [children];
  const last = parts[parts.length - 1];
  const m = typeof last === "string" ? STAMP_AT_END.exec(last) : null;
  const seconds = m ? m[2].split(":").reduce((a, n) => a * 60 + Number(n), 0) : 0;
  return (
    <h2 className="mt-9 mb-3 flex items-baseline gap-2 border-t border-border/60 pt-6 text-[17px] font-semibold leading-snug text-foreground first:mt-0 first:border-0 first:pt-0">
      <span className="min-w-0">
        {m ? [...parts.slice(0, -1), m[1]] : children}
      </span>
      {m ? (
        <button
          type="button"
          title="Open the transcript here"
          onClick={() => onTime?.(seconds)}
          className="shrink-0 rounded-md bg-muted px-1.5 py-0.5 font-mono text-[11px] font-medium text-muted-foreground tabular-nums hover:bg-primary/10 hover:text-primary"
        >
          {m[2]}
        </button>
      ) : null}
    </h2>
  );
}

/** A "- [ ] **Owner**: task" item: the checkbox, then the text as one run. */
function TaskItem({ children }: { children?: ReactNode }) {
  const [box, ...rest] = Children.toArray(children);
  return (
    <li className="flex list-none items-start gap-2.5">
      {box}
      <span className="min-w-0">{rest}</span>
    </li>
  );
}

const markdownComponents: Components = {
  h1: ({ children }) => <h2 className="mt-8 mb-3 text-lg font-semibold first:mt-0">{children}</h2>,
  h2: ({ children }) => <TopicHeading>{children}</TopicHeading>,
  h3: ({ children }) => <h3 className="mt-6 mb-2 text-[15px] font-semibold first:mt-0">{children}</h3>,
  h4: ({ children }) => <h4 className="mt-4 mb-1.5 text-sm font-semibold first:mt-0">{children}</h4>,
  p: ({ children }) => <p className="mb-3 last:mb-0">{children}</p>,
  ul: ({ children, className }) =>
    className?.includes("contains-task-list") ? (
      <ul className="mb-4 space-y-2.5 ps-0">{children}</ul>
    ) : (
      <ul className="mb-4 list-disc space-y-2 ps-5 marker:text-muted-foreground/70">{children}</ul>
    ),
  ol: ({ children }) => <ol className="mb-4 list-decimal space-y-2 ps-5">{children}</ol>,
  li: ({ children, className }) =>
    className?.includes("task-list-item") ? (
      <TaskItem>{children}</TaskItem>
    ) : (
      <li className="ps-1">{children}</li>
    ),
  input: ({ checked }) => (
    <span
      aria-hidden
      className={`mt-[5px] inline-block size-4 shrink-0 rounded border ${
        checked ? "border-primary bg-primary" : "border-muted-foreground/50"
      }`}
    />
  ),
  strong: ({ children }) => <strong className="font-semibold text-foreground">{children}</strong>,
  blockquote: ({ children }) => (
    <blockquote className="mb-4 border-s-2 border-border ps-4 text-muted-foreground">{children}</blockquote>
  ),
  hr: () => <hr className="my-6 border-border/60" />,
  a: ({ children, href }) => (
    <a href={href} target="_blank" rel="noopener noreferrer" className="text-link underline decoration-link/30">
      {children}
    </a>
  ),
  table: ({ children }) => (
    <div className="mb-4 overflow-x-auto">
      <table className="w-full border-collapse text-sm">{children}</table>
    </div>
  ),
  th: ({ children }) => <th className="border border-border px-2 py-1 text-start font-semibold">{children}</th>,
  td: ({ children }) => <td className="border border-border px-2 py-1 align-top">{children}</td>,
  code: ({ children }) => <code className="rounded bg-muted px-1 py-0.5 font-mono text-[13px]">{children}</code>,
};

function MeetingMarkdown({ content, onTime }: { content: string; onTime?: (seconds: number) => void }) {
  return (
    <TimeClickContext value={onTime || null}>
      <div className="text-[15px] leading-7 text-foreground/90 select-text">
        {/* Images never load (a fetched URL could leak what an injected transcript asks for). */}
        <Markdown remarkPlugins={[remarkGfm]} components={markdownComponents} disallowedElements={["img"]} unwrapDisallowed>
          {content}
        </Markdown>
      </div>
    </TimeClickContext>
  );
}

// ---------------------------------------------------------------------------------------
// Transcript pop-up
// ---------------------------------------------------------------------------------------

function TranscriptDialog({
  open,
  onOpenChange,
  title,
  transcript,
  jumpTo,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  transcript: string;
  /** Seconds to scroll to when it opens (a topic's time), or null. */
  jumpTo: number | null;
}) {
  const [query, setQuery] = useState("");
  const [hit, setHit] = useState(0);
  const bodyRef = useRef<HTMLDivElement>(null);
  const blocks = useMemo(() => transcriptBlocks(transcript), [transcript]);
  const speakers = useMemo(() => transcriptSpeakers(blocks), [blocks]);
  const matches = useMemo(() => countMatches(blocks, query), [blocks, query]);

  useEffect(() => {
    if (!open) setQuery("");
  }, [open]);

  // Scroll to the topic's time when opened from a Key points heading.
  useEffect(() => {
    if (!open || jumpTo == null) return;
    const t = setTimeout(() => {
      const rows = bodyRef.current?.querySelectorAll<HTMLElement>("[data-seconds]") || [];
      let target: HTMLElement | null = null;
      for (const row of rows) {
        if (Number(row.dataset.seconds) <= jumpTo) target = row;
        else break;
      }
      if (target) {
        target.scrollIntoView({ block: "start" });
        target.classList.add("bg-primary/5");
        setTimeout(() => target?.classList.remove("bg-primary/5"), 1800);
      }
    }, 60);
    return () => clearTimeout(t);
  }, [open, jumpTo]);

  const showHit = (index: number) => {
    const marks = bodyRef.current?.querySelectorAll<HTMLElement>("mark[data-hit]") || [];
    if (!marks.length) return;
    const i = ((index % marks.length) + marks.length) % marks.length;
    marks.forEach((m, j) => m.classList.toggle("ring-2", j === i));
    marks[i].scrollIntoView({ block: "center" });
    setHit(i);
  };

  useEffect(() => {
    setHit(0);
    if (query.trim()) {
      const t = setTimeout(() => showHit(0), 30);
      return () => clearTimeout(t);
    }
  }, [query]);

  const mark = (text: string) =>
    highlightParts(text, query).map((p, i) =>
      p.match ? (
        <mark key={i} data-hit className="rounded bg-yellow-200 px-0.5 text-foreground ring-amber-500 dark:bg-yellow-500/40">
          {p.text}
        </mark>
      ) : (
        <span key={i}>{p.text}</span>
      )
    );

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="flex h-[86vh] w-[94vw] max-w-4xl flex-col gap-0 p-0">
        <div className="border-b border-border/70 px-6 pt-5 pb-4 pe-14">
          <DialogTitle className="text-lg font-semibold">Transcript</DialogTitle>
          <DialogDescription className="truncate text-xs text-muted-foreground">{title}</DialogDescription>
          <div className="mt-3 flex items-center gap-2">
            <div className="relative flex-1">
              <Search size={14} className="pointer-events-none absolute start-3 top-1/2 -translate-y-1/2 text-muted-foreground" />
              <Input
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter") {
                    e.preventDefault();
                    showHit(hit + (e.shiftKey ? -1 : 1));
                  }
                }}
                placeholder="Search the transcript"
                aria-label="Search the transcript"
                className="h-9 ps-9"
              />
            </div>
            <div className="w-24 text-end text-xs text-muted-foreground tabular-nums">
              {query.trim() ? (matches ? `${Math.min(hit + 1, matches)} of ${matches}` : "No matches") : `${speakers.length || 1} speaker${speakers.length > 1 ? "s" : ""}`}
            </div>
            <Button size="sm" variant="outline" onClick={() => void navigator.clipboard.writeText(transcript)}>
              <Copy size={14} /> Copy
            </Button>
          </div>
        </div>
        <div ref={bodyRef} className="flex-1 overflow-y-auto px-6 py-4 select-text">
          {blocks.length === 0 ? (
            <div className="py-10 text-center text-sm text-muted-foreground">No transcript.</div>
          ) : (
            blocks.map((b, i) =>
              b.kind === "note" ? (
                <div key={i} className="my-3 text-center text-xs text-muted-foreground">
                  {b.text}
                </div>
              ) : (
                <div
                  key={i}
                  data-seconds={b.time ? b.seconds : undefined}
                  className="grid grid-cols-[56px_1fr] gap-3 rounded-lg px-2 py-2.5 transition-colors"
                >
                  <div className="pt-0.5 font-mono text-[11px] text-muted-foreground tabular-nums">{b.time}</div>
                  <div className="min-w-0">
                    {b.speaker ? (
                      <div className={`mb-0.5 text-xs font-semibold ${SPEAKER_COLORS[speakers.indexOf(b.speaker) % SPEAKER_COLORS.length]}`}>
                        {mark(b.speaker)}
                      </div>
                    ) : null}
                    <p className="text-[14px] leading-6 text-foreground/90">{mark(b.text)}</p>
                  </div>
                </div>
              )
            )
          )}
        </div>
      </DialogContent>
    </Dialog>
  );
}

// ---------------------------------------------------------------------------------------
// Meeting screen
// ---------------------------------------------------------------------------------------

type Tab = "keyPoints" | "summary";

function MeetingScreen({
  detail,
  progress,
  diary,
  onBack,
  onChanged,
  onDeleted,
  setMessage,
}: {
  detail: WhisperAshMeetingDetail;
  progress: WhisperAshMeetingProgress | null;
  diary: boolean;
  onBack: () => void;
  onChanged: (d?: WhisperAshMeetingDetail | null) => void;
  onDeleted: () => void;
  setMessage: (m: string | null) => void;
}) {
  const bridge = window.whisperash!;
  // A diary title is shown without its date (the date is on the line below).
  const shownTitle = diary ? diaryDisplayTitle(detail.title) : detail.title;
  const [titleDraft, setTitleDraft] = useState(shownTitle);
  const hasKeyPoints = !!detail.keyPoints?.trim();
  const hasSummary = !!detail.summary?.trim();
  // Notes written before notes v3 (on this PC or synced from the phone) have no "In brief" section.
  const olderNotes = hasKeyPoints && !/^##\s+In brief\s*$/im.test(detail.summary || "");
  // The summary (In brief, then In detail) comes first; key points are the topic-by-topic notes.
  const [tab, setTab] = useState<Tab>(diary || (!hasSummary && hasKeyPoints) ? "keyPoints" : "summary");
  const [transcriptOpen, setTranscriptOpen] = useState(false);
  const [jumpTo, setJumpTo] = useState<number | null>(null);
  const busy = detail.status === "transcribing" || !!progress?.stage;
  const notesBusy = progress?.stage === "notes" || progress?.stage === "summary";

  useEffect(() => setTitleDraft(shownTitle), [detail.id, shownTitle]);
  // A meeting that gets notes (new, or regenerated) opens on its summary.
  const prevHasKeyPoints = useRef(hasKeyPoints);
  useEffect(() => {
    if (hasKeyPoints && !prevHasKeyPoints.current && !diary) setTab("summary");
    prevHasKeyPoints.current = hasKeyPoints;
  }, [hasKeyPoints, diary]);

  const act = async (fn: () => Promise<{ ok: boolean; error?: string }>, ok?: string) => {
    setMessage(null);
    const res = await fn();
    if (!res.ok) setMessage(res.error || "Something went wrong.");
    else if (ok) setMessage(ok);
    onChanged();
    return res;
  };

  const saveTitle = async () => {
    if (titleDraft.trim() === shownTitle.trim()) return;
    const res = await bridge.meetingRename(detail.id, titleDraft.trim());
    if (res.ok && res.result) onChanged(res.result);
  };

  const regenerate = () => act(() => bridge.meetingRegenerateNotes(detail.id));
  const exportAs = async (format: "pdf" | "docx") => {
    setMessage(null);
    const res = await bridge.meetingExport({
      markdown: meetingMarkdown({
        title: detail.title,
        info: infoLine(detail),
        keyPoints: detail.keyPoints,
        summary: detail.summary,
        transcript: detail.transcript,
      }),
      title: shownTitle || detail.title,
      format,
    });
    if (!res.ok) setMessage(res.error || "Couldn't export.");
    else if (res.result?.path) setMessage(`Saved to ${res.result.path}`);
  };
  const openTranscript = (at: number | null = null) => {
    setJumpTo(at);
    setTranscriptOpen(true);
  };
  const summary = summaryMarkdown(detail.summary);
  const canRegenerate = !diary && detail.status !== "transcribing" && !!detail.transcript && !busy;
  // Diaries: write the entry again from the transcript (older entries get the sectioned format).
  const canRegenerateDiary = diary && detail.status === "done" && !!detail.transcript && !busy;
  const regenerateDiary = () => act(() => bridge.diaryRegenerate(detail.id));
  const oldDiaryEntry = diary && !!detail.summary?.trim() && !isSectionedDiaryEntry(detail.summary);

  return (
    <div className="h-full overflow-y-auto">
      {/* Top bar */}
      <div className="sticky top-0 z-10 flex items-center gap-2 border-b border-border/60 bg-background/90 px-6 py-2.5 backdrop-blur">
        <Button size="sm" variant="ghost" onClick={onBack} className="-ms-2">
          <ArrowLeft size={16} /> {diary ? "Diary" : "Meetings"}
        </Button>
        <div className="flex-1" />
        <Button size="sm" variant="outline" disabled={!detail.transcript} onClick={() => openTranscript()}>
          <FileText size={14} /> Transcript
        </Button>
        <Button
          size="sm"
          variant="outline"
          disabled={!detail.transcript && !detail.summary}
          onClick={async () => {
            await navigator.clipboard.writeText(
              meetingMarkdown({ title: detail.title, info: infoLine(detail), keyPoints: detail.keyPoints, summary: detail.summary, transcript: detail.transcript })
            );
            setMessage("Copied.");
          }}
        >
          <Copy size={14} /> Copy
        </Button>
        <DropdownMenu>
          <DropdownMenuTrigger asChild>
            <Button size="sm" variant="outline" disabled={!detail.transcript && !detail.summary}>
              <Download size={14} /> Export
            </Button>
          </DropdownMenuTrigger>
          <DropdownMenuContent align="end">
            <DropdownMenuItem onSelect={() => void exportAs("pdf")}>
              <FileText size={14} /> PDF (.pdf)
            </DropdownMenuItem>
            <DropdownMenuItem onSelect={() => void exportAs("docx")}>
              <FileText size={14} /> Word (.docx)
            </DropdownMenuItem>
          </DropdownMenuContent>
        </DropdownMenu>
        <DropdownMenu>
          <DropdownMenuTrigger asChild>
            <Button size="sm" variant="ghost" aria-label="More actions">
              <MoreHorizontal size={16} />
            </Button>
          </DropdownMenuTrigger>
          <DropdownMenuContent align="end">
            {!diary ? (
              <DropdownMenuItem disabled={!canRegenerate} onSelect={() => void regenerate()}>
                <WandSparkles size={14} /> Regenerate notes
              </DropdownMenuItem>
            ) : (
              <DropdownMenuItem disabled={!canRegenerateDiary} onSelect={() => void regenerateDiary()}>
                <WandSparkles size={14} /> Regenerate entry
              </DropdownMenuItem>
            )}
            {detail.status === "done" && detail.hasAudio ? (
              <DropdownMenuItem disabled={busy} onSelect={() => void act(() => bridge.meetingRetranscribe(detail.id))}>
                <Sparkles size={14} /> Re-transcribe with Gemini 3.6 Flash
              </DropdownMenuItem>
            ) : null}
            {detail.canUndoRetranscribe ? (
              <DropdownMenuItem
                disabled={busy}
                onSelect={() => void act(() => bridge.meetingUndoRetranscribe(detail.id), "Earlier transcript restored.")}
              >
                <Undo2 size={14} /> Undo re-transcribe
              </DropdownMenuItem>
            ) : null}
            <DropdownMenuSeparator />
            <DropdownMenuItem
              disabled={busy}
              className="text-red-600 focus:text-red-600"
              onSelect={() => {
                if (window.confirm(`Delete this ${diary ? "diary entry" : "meeting"}? This can't be undone.`)) {
                  void act(() => bridge.meetingDelete(detail.id)).then((r) => r.ok && onDeleted());
                }
              }}
            >
              <Trash2 size={14} /> Delete
            </DropdownMenuItem>
          </DropdownMenuContent>
        </DropdownMenu>
      </div>

      <div className="mx-auto w-full max-w-3xl px-8 pt-6 pb-16">
        <input
          className="w-full rounded-none border-0! bg-transparent! p-0! text-2xl font-semibold tracking-tight shadow-none! outline-none focus:ring-0 placeholder:text-muted-foreground"
          value={titleDraft}
          aria-label="Title"
          placeholder={diary ? "Untitled entry" : undefined}
          onChange={(e) => setTitleDraft(e.target.value)}
          onBlur={() => void saveTitle()}
          onKeyDown={(e) => {
            if (e.key === "Enter") (e.target as HTMLInputElement).blur();
          }}
        />
        {diary ? (
          <div className="mt-1.5 text-xs text-muted-foreground">
            <DiaryMeta entry={detail} />
          </div>
        ) : (
          <div className="mt-1 text-xs text-muted-foreground">{infoLine(detail)}</div>
        )}
        {diary ? <DiaryAddMore entry={detail} busy={busy} /> : null}

        {busy ? (
          <div className="mt-4 flex items-center gap-2 rounded-lg bg-muted/60 px-3 py-2 text-sm">
            <Loader2 size={14} className="animate-spin" />{" "}
            {diary && (progress?.stage === "summary" || progress?.stage === "notes") ? "Writing the entry…" : progressText(progress)}
          </div>
        ) : null}
        {detail.error ? (
          <div className="mt-4 rounded-lg border border-red-500/30 bg-red-500/5 px-3 py-2 text-xs text-red-600 dark:text-red-400">
            {detail.error}
            {detail.status === "failed" && detail.hasAudio ? (
              <Button size="sm" variant="outline" className="ms-3 h-7" onClick={() => void act(() => bridge.meetingRetry(detail.id))}>
                <RotateCcw size={13} /> Retry
              </Button>
            ) : null}
          </div>
        ) : null}

        {/* Tabs */}
        {!diary ? (
          <div role="tablist" aria-label="Meeting notes" className="mt-6 flex gap-1 border-b border-border/70">
            {(
              [
                ["summary", "Summary"],
                ["keyPoints", "Key points"],
              ] as const
            ).map(([id, label]) => (
              <button
                key={id}
                type="button"
                role="tab"
                aria-selected={tab === id}
                onClick={() => setTab(id)}
                className={`-mb-px border-b-2 px-3 pb-2 text-sm font-medium transition-colors ${
                  tab === id ? "border-primary text-foreground" : "border-transparent text-muted-foreground hover:text-foreground"
                }`}
              >
                {label}
              </button>
            ))}
          </div>
        ) : null}

        <div className="mt-6" role="tabpanel">
          {diary ? (
            detail.summary?.trim() ? (
              <>
                <DiaryEntry content={detail.summary} />
                {oldDiaryEntry && canRegenerateDiary ? (
                  <div className="mt-8 flex items-center gap-3 rounded-xl border border-dashed border-border px-4 py-3 text-sm text-muted-foreground">
                    <span className="flex-1">
                      This entry was written before the detailed format. Regenerate it to get key points, what happened, thoughts
                      and to-dos.
                    </span>
                    <Button size="sm" variant="outline" onClick={() => void regenerateDiary()}>
                      <WandSparkles size={14} /> Regenerate entry
                    </Button>
                  </div>
                ) : null}
              </>
            ) : (
              <EmptyNotes
                text={busy ? "The entry appears here when it is ready." : "No entry yet."}
                action={
                  canRegenerateDiary ? (
                    <Button size="sm" onClick={() => void regenerateDiary()}>
                      <WandSparkles size={14} /> Write entry
                    </Button>
                  ) : undefined
                }
              />
            )
          ) : tab === "keyPoints" ? (
            hasKeyPoints ? (
              <MeetingMarkdown content={detail.keyPoints || ""} onTime={(s) => openTranscript(s)} />
            ) : busy ? (
              <EmptyNotes text="The key points appear here when they are ready." />
            ) : detail.transcript ? (
              <EmptyNotes
                text={
                  summary
                    ? "This meeting was saved before detailed key points existed. Its earlier summary is on the Summary tab."
                    : "No key points yet."
                }
                action={
                  <Button size="sm" onClick={() => void regenerate()} disabled={!canRegenerate || notesBusy}>
                    <WandSparkles size={14} /> Regenerate notes
                  </Button>
                }
              />
            ) : (
              <EmptyNotes text="No transcript yet." />
            )
          ) : summary ? (
            <>
              <MeetingMarkdown content={summary} />
              {olderNotes && canRegenerate ? (
                <div className="mt-8 flex items-center gap-3 rounded-xl border border-dashed border-border px-4 py-3 text-sm text-muted-foreground">
                  <span className="flex-1">
                    These notes were written in the older, shorter style. Regenerate them for a brief summary, a detailed account of
                    the meeting and key points explained in full sentences.
                  </span>
                  <Button size="sm" variant="outline" onClick={() => void regenerate()}>
                    <WandSparkles size={14} /> Regenerate notes
                  </Button>
                </div>
              ) : null}
              {!hasKeyPoints && canRegenerate ? (
                <div className="mt-8 flex items-center gap-3 rounded-xl border border-dashed border-border px-4 py-3 text-sm text-muted-foreground">
                  <span className="flex-1">Want the detailed key points and a fresh summary for this older meeting?</span>
                  <Button size="sm" variant="outline" onClick={() => void regenerate()}>
                    <WandSparkles size={14} /> Regenerate notes
                  </Button>
                </div>
              ) : null}
            </>
          ) : (
            <EmptyNotes text={busy ? "The summary appears here when it is ready." : "No summary yet."} />
          )}
        </div>
      </div>

      <TranscriptDialog
        open={transcriptOpen}
        onOpenChange={setTranscriptOpen}
        title={shownTitle || "Diary entry"}
        transcript={detail.transcript}
        jumpTo={jumpTo}
      />
    </div>
  );
}

function EmptyNotes({ text, action }: { text: string; action?: ReactNode }) {
  return (
    <div className="flex flex-col items-center gap-3 rounded-xl border border-dashed border-border px-6 py-10 text-center text-sm text-muted-foreground">
      <div className="max-w-md">{text}</div>
      {action}
    </div>
  );
}

// ---------------------------------------------------------------------------------------
// Page
// ---------------------------------------------------------------------------------------

/** openMeeting: a meeting to select (a new object each time main asks, so the same id reopens). */
export default function WhisperAshMeetings({ openMeeting, kind = "meetings", onOpenRecorder }: {
  openMeeting?: { id: string } | null;
  kind?: WhisperAshRecordingKind;
  onOpenRecorder: (kind: WhisperAshRecordingKind) => void;
}) {
  const diary = kind === "diaries";
  const bridge = window.whisperash;
  const rec = useRecorder();
  const micId = useSettingsStore((s) => s.selectedMicDeviceId);
  const [meetings, setMeetings] = useState<WhisperAshMeetingSummary[]>([]);
  const [progress, setProgress] = useState<Record<string, WhisperAshMeetingProgress>>({});
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [detail, setDetail] = useState<WhisperAshMeetingDetail | null>(null);
  const [plan, setPlan] = useState<WhisperAshPlan | null>(null);
  const [signedIn, setSignedIn] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const selectedRef = useRef<string | null>(null);
  selectedRef.current = selectedId;

  const refreshList = useCallback(async () => {
    const res = await bridge?.meetingList(kind);
    if (res?.ok) setMeetings(res.result);
  }, [bridge, kind]);

  const refreshDetail = useCallback(
    async (id: string | null) => {
      if (!id) return setDetail(null);
      const res = await bridge?.meetingGet(id);
      if (res?.ok && selectedRef.current === id) setDetail(res.result);
    },
    [bridge]
  );

  useEffect(() => {
    if (!bridge) return;
    void refreshList();
    bridge.getState().then((s) => {
      setPlan(s.plan || null);
      setSignedIn(s.signedIn);
    });
    void bridge.refreshPlan?.();
    const offState = bridge.onState((s) => {
      setPlan(s.plan || null);
      setSignedIn(s.signedIn);
    });
    const offProgress = bridge.onMeetingProgress((p) => {
      if ((p.kind || "meetings") !== kind) return;
      if (p.id) setProgress((prev) => ({ ...prev, [p.id as string]: p }));
      void refreshList();
      if (p.id && p.id === selectedRef.current) {
        if (p.status === "deleted") setSelectedId(null);
        else if (p.done || !p.stage) void refreshDetail(p.id);
      }
      if (p.done) void bridge.refreshPlan?.();
    });
    return () => {
      offState();
      offProgress();
    };
  }, [bridge, refreshList, refreshDetail, kind]);

  useEffect(() => {
    setMessage(null);
    if (!selectedId) setDetail(null);
    void refreshDetail(selectedId);
  }, [selectedId, refreshDetail]);

  useEffect(() => {
    if (openMeeting?.id) setSelectedId(openMeeting.id);
  }, [openMeeting]);

  // Open the meeting that was just stopped.
  useEffect(() => {
    const stoppedId = rec.phase === "idle" ? takeLastStoppedId(kind) : null;
    if (stoppedId) {
      setSelectedId(stoppedId);
      void refreshList();
    }
  }, [rec.phase, refreshList, kind]);

  if (!bridge) return <div className="p-6 text-sm">VoiceNote bridge not available.</div>;

  const active = rec.phase === "recording" || rec.phase === "paused";
  const otherRecorder = rec.phase !== "idle" && rec.kind !== kind;
  const showMinutes = signedIn && plan && typeof plan.meetingLeftMin === "number" && typeof plan.meetingLimitMin === "number";

  // ---------- meeting screen ----------
  if (selectedId) {
    const p = detail ? progress[detail.id] : null;
    const live = p && !p.done ? p : detail?.progress || null;
    return (
      <div className="flex h-full flex-col">
        {active && rec.kind === kind && rec.addingTo !== selectedId ? (
          <div className="flex items-center gap-3 bg-red-500/10 px-6 py-1.5 text-xs">
            <span className={`size-2 rounded-full ${rec.phase === "recording" ? "animate-pulse bg-red-500" : "bg-amber-500"}`} />
            <span className="font-medium">{rec.phase === "paused" ? "Paused" : "Recording"} · {clock(rec.elapsedMs)}</span>
            <div className="flex-1" />
            <Button size="sm" variant="ghost" className="h-6" onClick={() => setSelectedId(null)}>
              Show recorder
            </Button>
          </div>
        ) : null}
        {message ? <div className="px-6 pt-2 text-xs text-muted-foreground">{message}</div> : null}
        <div className="min-h-0 flex-1">
          {detail && detail.id === selectedId ? (
            <MeetingScreen
              key={detail.id}
              detail={detail}
              progress={live}
              diary={diary}
              onBack={() => setSelectedId(null)}
              onChanged={(d) => {
                if (d) setDetail(d);
                else void refreshDetail(selectedId);
                void refreshList();
              }}
              onDeleted={() => setSelectedId(null)}
              setMessage={setMessage}
            />
          ) : (
            <div className="flex h-full items-center justify-center gap-2 text-sm text-muted-foreground">
              <Loader2 size={14} className="animate-spin" /> Loading…
            </div>
          )}
        </div>
      </div>
    );
  }

  // ---------- list ----------
  return (
    <div className="h-full overflow-y-auto">
      <div className="mx-auto w-full max-w-4xl space-y-6 px-6 py-6">
        {/* Recorder */}
        <div className="rounded-xl border border-border bg-card p-5 space-y-3">
          {otherRecorder ? (
            <Button variant="outline" onClick={() => onOpenRecorder(rec.kind)}>Open current recording</Button>
          ) : !active && rec.phase !== "stopping" ? (
            <div className="flex flex-col items-center gap-2 py-2">
              <Button
                size="lg"
                className="h-14 px-8 text-base"
                disabled={rec.phase === "starting"}
                onClick={() => void startMeeting(micId || "", kind)}
              >
                <span className="text-red-500 mr-1">●</span> {diary ? "Record diary entry" : "Record meeting"}
              </Button>
              <div className="text-xs text-muted-foreground text-center">
                {diary
                  ? "Record in Hindi, English or Hinglish. Pause and resume as you like; Gemini writes the entry with key points, what happened, thoughts and to-dos."
                  : "Records your microphone (up to 3 hours). You get detailed key points by topic, a summary with decisions and action items, and the full transcript."}
              </div>
            </div>
          ) : (
            <div className="flex flex-col items-center gap-3 py-2">
              {rec.addingTo ? (
                <button type="button" className="text-xs text-muted-foreground hover:underline" onClick={() => setSelectedId(rec.addingTo)}>
                  Adding to: {diaryDisplayTitle(meetings.find((m) => m.id === rec.addingTo)?.title) || "diary entry"}
                </button>
              ) : null}
              <div className="flex items-center gap-2 text-sm">
                <Mic size={16} className={rec.phase === "recording" ? "text-red-500" : "text-muted-foreground"} />
                <span>{rec.phase === "paused" ? "Paused" : rec.phase === "stopping" ? "Saving…" : "Recording"}</span>
              </div>
              <div className="text-4xl font-semibold tabular-nums">{clock(rec.elapsedMs)}</div>
              <div className="h-1.5 w-56 rounded-full bg-muted overflow-hidden">
                <div className="h-full bg-emerald-500 transition-[width] duration-200" style={{ width: `${Math.round(rec.level * 100)}%` }} />
              </div>
              <div className="flex gap-2">
                {rec.phase === "paused" ? (
                  <Button size="sm" variant="outline" onClick={resumeMeeting}>
                    Resume
                  </Button>
                ) : (
                  <Button size="sm" variant="outline" disabled={rec.phase !== "recording"} onClick={pauseMeeting}>
                    Pause
                  </Button>
                )}
                {/* A diary entry is made (or added to) on Finish, from everything said between pauses. */}
                <Button size="sm" disabled={rec.phase === "stopping"} onClick={() => void stopMeeting()}>
                  {diary ? "Finish" : "Stop"}
                </Button>
                <Button
                  size="sm"
                  variant="ghost"
                  disabled={rec.phase === "stopping"}
                  onClick={() => {
                    const ask = rec.addingTo
                      ? "Throw away what you just recorded? The entry stays as it was."
                      : "Cancel this recording? The audio is deleted.";
                    if (window.confirm(ask)) void cancelMeeting();
                  }}
                >
                  Cancel
                </Button>
              </div>
            </div>
          )}
          {rec.error && !otherRecorder ? <div className="text-xs text-red-500 text-center">{rec.error}</div> : null}
          {showMinutes && !diary ? (
            <div className="text-xs text-muted-foreground text-center">
              {plan!.meetingLeftMin!.toLocaleString()} of {plan!.meetingLimitMin!.toLocaleString()} meeting minutes left
              today
            </div>
          ) : null}
        </div>

        {message ? <div className="text-xs text-muted-foreground">{message}</div> : null}

        {/* List */}
        <div>
          <div className="mb-2 px-1 text-xs font-medium uppercase tracking-wide text-muted-foreground">
            {diary ? "Diary entries" : "Meetings"}
          </div>
          {meetings.length === 0 ? (
            <div className="rounded-xl border border-dashed border-border px-6 py-10 text-center text-sm text-muted-foreground">
              {diary ? "No diary entries yet." : "No meetings yet."}
            </div>
          ) : (
            <div className="divide-y divide-border/60 overflow-hidden rounded-xl border border-border bg-card">
              {meetings.map((m) => {
                const p = progress[m.id] && !progress[m.id].done ? progress[m.id] : m.progress;
                return (
                  <button
                    key={m.id}
                    type="button"
                    onClick={() => setSelectedId(m.id)}
                    className="flex w-full items-center gap-3 px-4 py-3 text-start hover:bg-muted/40"
                  >
                    {diary ? <DiaryListIcon failed={m.status === "failed"} /> : null}
                    <div className="min-w-0 flex-1">
                      <div className="truncate text-sm font-medium">
                        {diary ? diaryDisplayTitle(m.title) || <span className="text-muted-foreground">Untitled entry</span> : m.title}
                      </div>
                      <div className="truncate text-xs text-muted-foreground">
                        {m.status === "transcribing" || p?.stage === "notes" || (diary && p?.stage === "summary") ? (
                          <span className="inline-flex items-center gap-1">
                            <Loader2 size={12} className="animate-spin" /> {diary && (p?.stage === "summary" || p?.stage === "notes") ? "Writing the entry…" : progressText(p)}
                          </span>
                        ) : m.status === "failed" ? (
                          <span className="text-red-500">Failed · {infoLine(m)}</span>
                        ) : diary ? (
                          <DiaryMeta entry={m} className="mt-0.5" />
                        ) : (
                          infoLine(m)
                        )}
                      </div>
                    </div>
                    {!diary && m.status === "done" && !m.hasKeyPoints ? (
                      <span className="shrink-0 rounded-full bg-muted px-2 py-0.5 text-[10px] text-muted-foreground">Older format</span>
                    ) : null}
                    <ChevronRight size={16} className="shrink-0 text-muted-foreground" />
                  </button>
                );
              })}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
