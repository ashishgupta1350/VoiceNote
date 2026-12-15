/**
 * WhisperAsh notes are plain Markdown lines shared with the Android app, which
 * shows them as written. The Windows editor (tiptap-markdown) escapes characters
 * that could read as Markdown, writes a line break as a backslash before the
 * newline and writes < and > as entities. This turns its output back into the
 * plain lines Android expects; the editor reads them back the same way.
 */
const LOOSE_LIST_GAP = /^([ \t]*(?:[-*+]|\d{1,3}[.)]) .*)\n\n(?=[ \t]*(?:[-*+]|\d{1,3}[.)]) )/gm;

export function toStoredNoteMarkdown(markdown: string): string {
  return markdown
    .replace(/\\([\n`*\\~[\]_#>+\-.!|()])/g, "$1")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/[ \t]+$/gm, "")
    .replace(/\n{3,}/g, "\n\n")
    // Task lists are saved loose (a blank line between items) and a checklist
    // next to a bullet list is two lists; Android writes list lines one under
    // another, and Markdown reads them back the same either way.
    .replace(LOOSE_LIST_GAP, "$1\n")
    .trim();
}

/** The first words of a note, used as its title when the AI can't give one. */
export function fallbackNoteTitle(body: string): string {
  const words = body
    .replace(/^\s*(?:[-*•]\s+\[[ xX]\]\s+|[-*•]\s+|\d{1,3}[.)]\s+|#{1,6}\s+|>\s+)/gm, "")
    .replace(/[*_`~#>[\]]/g, " ")
    .split(/\s+/)
    .filter(Boolean);
  if (!words.length) return "Untitled";
  const title = words.slice(0, 6).join(" ").replace(/[.,;:!?-]+$/, "");
  return words.length > 6 ? `${title}…` : title;
}

const LIST_THEN_TEXT = /^([ \t]*(?:[-*+]|\d{1,3}[.)]) .*)\n(?![ \t\n]|$|(?:[-*+]|\d{1,3}[.)]) |#{1,6} |> )/gm;

/**
 * What the editor should load for a stored note. Android puts a plain line right
 * under a list item; Markdown would read that line as part of the item, so a
 * blank line keeps it a paragraph of its own.
 */
export function toEditorNoteMarkdown(body: string): string {
  return body.replace(/\r\n?/g, "\n").replace(LIST_THEN_TEXT, "$1\n\n");
}
