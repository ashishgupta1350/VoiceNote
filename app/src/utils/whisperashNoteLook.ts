// How notes read on this computer: typeface, text size, line spacing and page width.
// Kept in localStorage (this PC only); the Notes page and Settings share it through an event.

export type NoteFont = "serif" | "sans" | "mono";
export type NoteSize = "small" | "medium" | "large";
export type NoteSpacing = "compact" | "normal" | "relaxed";
export type NoteWidth = "narrow" | "wide";
export interface NoteLook {
  font: NoteFont;
  size: NoteSize;
  spacing: NoteSpacing;
  width: NoteWidth;
}

const KEY = "whisperashNoteLook";
const EVENT = "whisperash-note-look";
export const DEFAULT_NOTE_LOOK: NoteLook = { font: "sans", size: "medium", spacing: "normal", width: "narrow" };

const pick = <T extends string>(value: unknown, allowed: readonly T[], fallback: T): T =>
  allowed.includes(value as T) ? (value as T) : fallback;

export function readNoteLook(): NoteLook {
  let raw: Record<string, unknown> = {};
  try {
    raw = JSON.parse(localStorage.getItem(KEY) || "{}") || {};
  } catch {
    raw = {};
  }
  return {
    font: pick(raw.font, ["serif", "sans", "mono"] as const, DEFAULT_NOTE_LOOK.font),
    size: pick(raw.size, ["small", "medium", "large"] as const, DEFAULT_NOTE_LOOK.size),
    spacing: pick(raw.spacing, ["compact", "normal", "relaxed"] as const, DEFAULT_NOTE_LOOK.spacing),
    width: pick(raw.width, ["narrow", "wide"] as const, DEFAULT_NOTE_LOOK.width),
  };
}

export function saveNoteLook(look: NoteLook): void {
  localStorage.setItem(KEY, JSON.stringify(look));
  window.dispatchEvent(new CustomEvent(EVENT));
}

export function onNoteLookChange(callback: () => void): () => void {
  const onStorage = (e: StorageEvent) => { if (e.key === KEY) callback(); };
  window.addEventListener(EVENT, callback);
  window.addEventListener("storage", onStorage);
  return () => {
    window.removeEventListener(EVENT, callback);
    window.removeEventListener("storage", onStorage);
  };
}

/** "15 Dec 2026, 12:11 pm" in the user's locale. */
export function formatNoteTime(ms: number): string {
  return new Date(ms).toLocaleString(undefined, {
    day: "numeric", month: "short", year: "numeric", hour: "numeric", minute: "2-digit",
  });
}

/** The line under a note's title: when it was written and, if later, last edited. */
export function noteTimeLine(createdAt: number | null | undefined, updatedAt: number | null | undefined): string {
  const created = createdAt && createdAt > 0 ? createdAt : null;
  const updated = updatedAt && updatedAt > 0 ? updatedAt : null;
  if (!created && !updated) return "";
  if (!created) return `Edited ${formatNoteTime(updated as number)}`;
  if (!updated || updated - created < 60_000) return formatNoteTime(created);
  return `${formatNoteTime(created)} · Edited ${formatNoteTime(updated)}`;
}
