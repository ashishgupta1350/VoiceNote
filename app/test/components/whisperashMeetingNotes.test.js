const test = require("node:test");
const assert = require("node:assert/strict");

// The meeting screen's pure helpers: old summaries as Markdown, transcript paragraphs and search.

let notes;
test.before(async () => {
  notes = await import("../../src/utils/whisperashMeetingNotes.ts");
});

test("summaryMarkdown: an old v1 summary gets headings; a v2 summary stays as is", () => {
  const old = "Summary:\nWe met.\nKey points:\n- one\nDecisions:\n- None\nAction items:\n- Ravi → send deck → Friday";
  assert.equal(
    notes.summaryMarkdown(old),
    "## Overview\n\nWe met.\n\n## Key points\n\n- one\n\n## Decisions\n\n- None\n\n## Action items\n\n- **Ravi**: send deck · Friday"
  );
  const v2 = "Overview.\n\n## Decisions\n- None recorded.";
  assert.equal(notes.summaryMarkdown(v2), v2);
  assert.equal(notes.summaryMarkdown(""), "");
});

test("transcriptBlocks: speaker paragraphs with times, notes kept apart", () => {
  const t = [
    "[00:01] Speaker 1: Namaste.",
    "[00:04] Speaker 1: Chalo shuru karte hain.",
    "[00:09] Speaker 2: Haan.",
    "— Speakers not separated (backup engine) —",
    "[15:00] baaki baat",
    "[1:02:03] Speaker 1: Done.",
    "[1:05:00] Speaker 1: Bye.",
  ].join("\n");
  const blocks = notes.transcriptBlocks(t);
  assert.deepEqual(blocks, [
    { kind: "turn", speaker: "Speaker 1", time: "00:01", seconds: 1, text: "Namaste. Chalo shuru karte hain." },
    { kind: "turn", speaker: "Speaker 2", time: "00:09", seconds: 9, text: "Haan." },
    { kind: "note", text: "Speakers not separated (backup engine)" },
    { kind: "turn", speaker: "", time: "15:00", seconds: 900, text: "baaki baat" },
    { kind: "turn", speaker: "Speaker 1", time: "1:02:03", seconds: 3723, text: "Done." },
    // more than 90 s later: a new paragraph for the same speaker
    { kind: "turn", speaker: "Speaker 1", time: "1:05:00", seconds: 3900, text: "Bye." },
  ]);
  assert.deepEqual(notes.transcriptSpeakers(blocks), ["Speaker 1", "Speaker 2"]);
  // "[mm:ss] Rahul ne kaha: …" is not a speaker label (lower-case words).
  assert.equal(notes.transcriptBlocks("[00:01] Rahul ne kaha: ok")[0].speaker, "");
  assert.equal(notes.transcriptBlocks("[00:01] Rahul: ok")[0].speaker, "Rahul");
});

test("highlightParts and countMatches find every case-insensitive match", () => {
  assert.deepEqual(notes.highlightParts("Rent rent RENT", "rent").filter((p) => p.match).length, 3);
  assert.deepEqual(notes.highlightParts("abc", ""), [{ text: "abc", match: false }]);
  const blocks = notes.transcriptBlocks("[00:01] Speaker 1: lease aur lease\n[00:05] Speaker 2: Lease?");
  assert.equal(notes.countMatches(blocks, "lease"), 3);
  assert.equal(notes.countMatches(blocks, "speaker 2"), 1);
});

test("meetingMarkdown: Copy puts title, info, Summary, Key points and Transcript in order", () => {
  const md = notes.meetingMarkdown({
    title: "T",
    info: "1 Jan · 5 min",
    keyPoints: "## 1. A [00:00]\n- a",
    summary: "Summary:\nOld.",
    transcript: "[00:00] Speaker 1: a",
  });
  assert.equal(md, "# T\n\n1 Jan · 5 min\n\n# Summary\n\n## Overview\n\nOld.\n\n# Key points\n\n## 1. A [00:00]\n- a\n\n# Transcript\n\n[00:00] Speaker 1: a");
});
