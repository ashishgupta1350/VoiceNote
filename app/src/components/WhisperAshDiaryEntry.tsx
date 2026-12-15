// WhisperAsh Diaries: the reading view of a diary entry and the small pieces the list uses.
// The entry is Markdown in sections (see DIARY_SECTIONS in utils/whisperashDiary.ts); each section
// heading gets an icon so the entry scans quickly. Older entries are plain paragraphs and show as is.
import type { ComponentType, ReactNode } from "react";
import Markdown, { type Components } from "react-markdown";
import remarkGfm from "remark-gfm";
import {
  ArrowRight,
  Brain,
  Calendar,
  CheckCircle,
  Clock,
  FileText,
  MessageCircle,
  NotebookPen,
  Sparkles,
  Users,
} from "./icons";
import type { WhisperAshMeetingSummary } from "../utils/whisperashSettingsSync";

type Icon = ComponentType<{ size?: number; className?: string }>;

const SECTION_ICONS: [RegExp, Icon, string][] = [
  [/^in short/i, NotebookPen, "text-sky-600 dark:text-sky-400"],
  [/^key points/i, Sparkles, "text-amber-600 dark:text-amber-400"],
  [/^what happened/i, Clock, "text-emerald-600 dark:text-emerald-400"],
  [/^what.s next/i, ArrowRight, "text-sky-600 dark:text-sky-400"],
  [/^thoughts/i, Brain, "text-violet-600 dark:text-violet-400"],
  [/^to-?dos?/i, CheckCircle, "text-rose-600 dark:text-rose-400"],
  [/^people/i, Users, "text-teal-600 dark:text-teal-400"],
  [/^in my own words/i, MessageCircle, "text-indigo-600 dark:text-indigo-400"],
];

function plainText(node: ReactNode): string {
  if (typeof node === "string" || typeof node === "number") return String(node);
  if (Array.isArray(node)) return node.map(plainText).join("");
  if (node && typeof node === "object" && "props" in node) {
    return plainText((node as { props: { children?: ReactNode } }).props.children);
  }
  return "";
}

function SectionHeading({ children }: { children?: ReactNode }) {
  const text = plainText(children).trim();
  const match = SECTION_ICONS.find(([re]) => re.test(text));
  const IconC = match ? match[1] : FileText;
  return (
    <h2 className="mt-8 mb-3 flex items-center gap-2 text-[15px] font-semibold tracking-tight text-foreground first:mt-0">
      <span className={`flex size-7 shrink-0 items-center justify-center rounded-lg bg-muted ${match ? match[2] : "text-muted-foreground"}`}>
        <IconC size={15} />
      </span>
      {children}
    </h2>
  );
}

const components: Components = {
  h1: ({ children }) => <SectionHeading>{children}</SectionHeading>,
  h2: ({ children }) => <SectionHeading>{children}</SectionHeading>,
  h3: ({ children }) => <h3 className="mt-5 mb-2 text-sm font-semibold">{children}</h3>,
  p: ({ children }) => <p className="mb-3 last:mb-0">{children}</p>,
  ul: ({ children, className }) =>
    className?.includes("contains-task-list") ? (
      <ul className="mb-4 space-y-2 ps-0">{children}</ul>
    ) : (
      <ul className="mb-4 list-disc space-y-1.5 ps-5 marker:text-muted-foreground/70">{children}</ul>
    ),
  ol: ({ children }) => <ol className="mb-4 list-decimal space-y-1.5 ps-5">{children}</ol>,
  li: ({ children, className }) =>
    className?.includes("task-list-item") ? (
      <li className="flex list-none items-start gap-2.5">{children}</li>
    ) : (
      <li className="ps-1">{children}</li>
    ),
  input: ({ checked }) => (
    <span
      aria-hidden
      className={`mt-[6px] inline-block size-4 shrink-0 rounded border ${checked ? "border-primary bg-primary" : "border-muted-foreground/50"}`}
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
  code: ({ children }) => <code className="rounded bg-muted px-1 py-0.5 font-mono text-[13px]">{children}</code>,
};

/** The diary entry itself: sections with icons, or an older entry's paragraphs. */
export function DiaryEntry({ content }: { content: string }) {
  return (
    <div className="text-[15px] leading-7 text-foreground/90 select-text">
      {/* Images never load (a fetched URL could leak what an injected transcript asks for). */}
      <Markdown remarkPlugins={[remarkGfm]} components={components} disallowedElements={["img"]} unwrapDisallowed>
        {content}
      </Markdown>
    </div>
  );
}

function length(ms: number) {
  if (ms < 60000) return `${Math.round(ms / 1000)} s`;
  const min = Math.round(ms / 60000);
  return min < 60 ? `${min} min` : `${Math.floor(min / 60)} h ${String(min % 60).padStart(2, "0")} min`;
}

/** Date and length of an entry, each with its icon. */
export function DiaryMeta({ entry, className = "" }: { entry: WhisperAshMeetingSummary; className?: string }) {
  const when = new Date(entry.createdMs).toLocaleString([], { dateStyle: "medium", timeStyle: "short" });
  return (
    <span className={`inline-flex min-w-0 items-center gap-3 ${className}`}>
      <span className="inline-flex min-w-0 items-center gap-1">
        <Calendar size={12} className="shrink-0" />
        <span className="truncate">{when}</span>
      </span>
      {entry.durationMs ? (
        <span className="inline-flex shrink-0 items-center gap-1">
          <Clock size={12} />
          {length(entry.durationMs)}
        </span>
      ) : null}
    </span>
  );
}

/** The icon at the start of a diary list row. */
export function DiaryListIcon({ failed = false }: { failed?: boolean }) {
  return (
    <span
      className={`flex size-9 shrink-0 items-center justify-center rounded-xl ${
        failed ? "bg-red-500/10 text-red-500" : "bg-primary/10 text-primary"
      }`}
    >
      <NotebookPen size={17} />
    </span>
  );
}

