// WhisperAsh meetings: pure helpers for the meeting screen (Key points / Summary tabs and the
// Transcript pop-up). Unit-tested in test/components/whisperashMeetingNotes.test.js.

/** v1 section labels ("Summary:", "Key points:", …) the old SUMMARY prompt wrote. */
const LEGACY_LABEL =
  /^\s*(?:\*\*)?\s*(Summary|Key points|Decisions|Action items|Open questions|Next steps)\s*(?:\*\*)?\s*:\s*(?:\*\*)?\s*(.*)$/i;

/**
 * A stored summary as Markdown. Meetings written since notes v2 already are; older ones
 * ("Summary:\n…\nKey points:\n- …") get headings and blank lines so they render properly.
 */
export function summaryMarkdown(summary: string): string {
  const text = String(summary || "").replace(/\r\n/g, "\n").trim();
  if (!text) return "";
  if (/^#{1,3}\s/m.test(text)) return text;
  const out: string[] = [];
  for (const line of text.split("\n")) {
    const m = LEGACY_LABEL.exec(line);
    if (m) {
      const label = m[1].toLowerCase() === "summary" ? "overview" : m[1].toLowerCase();
      out.push("", `## ${label.charAt(0).toUpperCase() + label.slice(1)}`, "");
      if (m[2].trim()) out.push(m[2].trim());
      continue;
    }
    // "who → what → when" action items read better with the owner in bold.
    const action = /^\s*[-*]\s+([^→]+?)\s*→\s*(.+)$/.exec(line);
    if (action) {
      out.push(`- **${action[1].trim()}**: ${action[2].replace(/\s*→\s*/g, " · ")}`);
      continue;
    }
    out.push(line);
  }
  return out.join("\n").replace(/\n{3,}/g, "\n\n").trim();
}

export interface TranscriptTurn {
  kind: "turn";
  /** "Speaker 1", a name, or "" when the engine did not separate speakers. */
  speaker: string;
  /** "[mm:ss]" or "[h:mm:ss]" of the turn's first line, without brackets; "" when none. */
  time: string;
  seconds: number;
  text: string;
}

export interface TranscriptNote {
  kind: "note";
  text: string;
}

export type TranscriptBlock = TranscriptTurn | TranscriptNote;

// "[mm:ss] Speaker 2: text", "[mm:ss] Rahul: text" (a name of up to three capitalised words) or "[mm:ss] text".
const LINE_RE = /^\[(\d{1,2}:\d{2}(?::\d{2})?)\]\s*(?:(Speaker\s+\d+|\p{Lu}[\p{L}.'-]*(?:\s+\p{Lu}[\p{L}.'-]*){0,2}):\s+)?(.*)$/u;
// A new paragraph for the same speaker after this long, so a monologue isn't one wall of text.
const PARAGRAPH_SECONDS = 90;

function toSeconds(stamp: string): number {
  return stamp.split(":").reduce((acc, n) => acc * 60 + Number(n), 0);
}

/**
 * Transcript lines "[mm:ss] Speaker N: text" as paragraphs: consecutive lines of one speaker are
 * joined (a new paragraph every ~90 s). Lines in any other shape are notes (e.g. the
 * "Speakers not separated (backup engine)" marker) or plain text turns.
 */
export function transcriptBlocks(transcript: string): TranscriptBlock[] {
  const blocks: TranscriptBlock[] = [];
  let last: TranscriptTurn | null = null;
  for (const raw of String(transcript || "").replace(/\r\n/g, "\n").split("\n")) {
    const line = raw.trim();
    if (!line) continue;
    const m = LINE_RE.exec(line);
    if (!m) {
      if (/^[—–-]{1,2}\s.*\s[—–-]{1,2}$/.test(line)) {
        blocks.push({ kind: "note", text: line.replace(/^[—–-]+\s*|\s*[—–-]+$/g, "") });
        last = null;
      } else if (last) {
        last.text += ` ${line}`;
      } else {
        last = { kind: "turn", speaker: "", time: "", seconds: 0, text: line };
        blocks.push(last);
      }
      continue;
    }
    const [, time, speaker = "", text] = m;
    const seconds = toSeconds(time);
    const who = speaker.trim();
    if (last && last.speaker === who && seconds - last.seconds < PARAGRAPH_SECONDS && last.time) {
      last.text += ` ${text}`;
      continue;
    }
    last = { kind: "turn", speaker: who, time, seconds, text };
    blocks.push(last);
  }
  return blocks;
}

/** Distinct speakers in order of first appearance (for colours). */
export function transcriptSpeakers(blocks: TranscriptBlock[]): string[] {
  const seen: string[] = [];
  for (const b of blocks) if (b.kind === "turn" && b.speaker && !seen.includes(b.speaker)) seen.push(b.speaker);
  return seen;
}

/** Splits text around case-insensitive matches of query: [{ text, match }]. */
export function highlightParts(text: string, query: string): Array<{ text: string; match: boolean }> {
  const q = query.trim();
  if (!q) return [{ text, match: false }];
  const lower = text.toLowerCase();
  const needle = q.toLowerCase();
  const out: Array<{ text: string; match: boolean }> = [];
  let i = 0;
  for (;;) {
    const at = lower.indexOf(needle, i);
    if (at < 0) break;
    if (at > i) out.push({ text: text.slice(i, at), match: false });
    out.push({ text: text.slice(at, at + needle.length), match: true });
    i = at + needle.length;
  }
  if (i < text.length) out.push({ text: text.slice(i), match: false });
  return out;
}

/** How many times query occurs in the transcript blocks (speaker names included). */
export function countMatches(blocks: TranscriptBlock[], query: string): number {
  if (!query.trim()) return 0;
  return blocks.reduce((n, b) => {
    const parts = highlightParts(b.kind === "turn" ? `${b.speaker} ${b.text}` : b.text, query);
    return n + parts.filter((p) => p.match).length;
  }, 0);
}

/** The whole meeting as Markdown for Copy and Export: title, info line, Summary, Key points, Transcript. */
export function meetingMarkdown(m: {
  title: string;
  info: string;
  keyPoints?: string;
  summary?: string;
  transcript?: string;
}): string {
  const blocks = [`# ${m.title}`, m.info];
  const summary = summaryMarkdown(m.summary || "");
  if (summary) blocks.push(`# Summary\n\n${summary}`);
  if (m.keyPoints?.trim()) blocks.push(`# Key points\n\n${m.keyPoints.trim()}`);
  if (m.transcript?.trim()) blocks.push(`# Transcript\n\n${m.transcript.trim()}`);
  return blocks.filter(Boolean).join("\n\n");
}
