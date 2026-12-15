// WhisperAsh Diaries: how an entry's title and text are shown.
//
// The app stores a diary title as "15 Dec 2026 · Theme" (the date lets both apps tell a title they
// wrote, which "Add more" may rewrite, from one the user typed). The date already shows on the
// line under the title, so the title is shown without it.

const DATED_TITLE = /^\d{1,2} [A-Za-z]{3,4} \d{4}(?: · (.*))?$/;

/** "15 Dec 2026 · Starting a brief voice diary" → "Starting a brief voice diary"; "15 Dec 2026" → "". */
export function diaryDisplayTitle(title: string | null | undefined): string {
  const t = String(title || "").trim();
  const m = DATED_TITLE.exec(t);
  return m ? (m[1] || "").trim() : t;
}

/** The entry sections the diary prompt writes, in order. Headings stay in English in every language. */
export const DIARY_SECTIONS = [
  "In short",
  "Key points",
  "What happened",
  "What's next",
  "Thoughts and feelings",
  "To-dos",
  "People, places and projects",
  "In my own words",
] as const;

/**
 * An entry written in sections ("## Key points" …). Older entries are one or more plain paragraphs,
 * and can be regenerated in the new format.
 */
export function isSectionedDiaryEntry(summary: string | null | undefined): boolean {
  return /^##\s+\S/m.test(String(summary || ""));
}
