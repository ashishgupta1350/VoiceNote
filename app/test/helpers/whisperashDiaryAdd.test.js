// Diaries "Add more": record more into a finished entry, transcribe only the new audio, append it
// with continuing timestamps, rewrite the summary and title from the whole transcript.
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("fs");
const os = require("os");
const path = require("path");
const {
  WhisperAshMeetings,
  addedMarker,
  appendTranscript,
  partsCoverEntry,
  isAutoDiaryTitle,
  joinTranscript,
  DIARY_ENTRY_PROMPT,
} = require("../../src/helpers/whisperashMeetings");

function jsonResponse(status, body) {
  return { ok: status >= 200 && status < 300, status, json: async () => body };
}

function geminiAnswer(text) {
  return { candidates: [{ content: { parts: [{ text }] } }] };
}

/** Gemini only: audio answers come from audioAnswers in order, text answers from textAnswer(). */
function makeGemini({ audioAnswers, textAnswer }) {
  const calls = [];
  const fetchImpl = async (url, init) => {
    const kind = String(init.body).includes("inline_data") ? "audio" : "text";
    calls.push({ kind, url, body: String(init.body) });
    if (kind === "audio") {
      const next = audioAnswers.shift();
      return typeof next === "function" ? next() : jsonResponse(200, geminiAnswer(next));
    }
    return jsonResponse(200, geminiAnswer(textAnswer(String(init.body))));
  };
  return { fetchImpl, calls };
}

function tmpDir(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "wa-diary-add-"));
  // The test owns this directory, created by mkdtemp.
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function makeStore(dir, fetchImpl) {
  return new WhisperAshMeetings({
    dir, getOwner: () => "test-owner", environmentManager: { getGeminiKey: () => "test-key" }, fetch: fetchImpl,
  });
}

const waitFor = (store, id) => store.processing.get(id) || Promise.resolve();

async function recordEntry(store, id, chunks, durationMs) {
  for (const [part, partStartMs] of chunks) store.append({ id, part, data: Buffer.from("audio"), partStartMs });
  store.stop({ id, durationMs });
  await waitFor(store, id);
}

test("addedMarker: date and 24-hour time, the same text as on Android", () => {
  assert.equal(addedMarker(new Date(2026, 11, 15, 9, 5).getTime()), "(Added 15 Dec 2026, 09:05)");
  assert.equal(addedMarker(new Date(2026, 8, 3, 21, 40).getTime()), "(Added 3 Sep 2026, 21:40)");
});

test("joinTranscript puts the marker before an added part, with stamps from the entry's start", () => {
  const out = joinTranscript([
    { index: 0, startMs: 0, lines: ["[00:00] Pehla hissa"], engine: "gemini" },
    { index: 1, startMs: 65000, addedMs: new Date(2026, 11, 15, 12, 50).getTime(), lines: ["[00:02] Doosra"], engine: "gemini" },
  ]);
  assert.equal(out, "[00:00] Pehla hissa\n(Added 15 Dec 2026, 12:50)\n[01:07] Doosra");
  assert.equal(appendTranscript("a\n", "\nb"), "a\nb");
  assert.equal(appendTranscript("", "b"), "b");
});

test("partsCoverEntry: back-to-back parts that reach the entry's length", () => {
  const parts = [{ index: 0, startMs: 0, durationMs: 6000 }, { index: 1, startMs: 6000, durationMs: 4000 }];
  assert.equal(partsCoverEntry(parts, 10000), true);
  assert.equal(partsCoverEntry(parts, 70000), false, "another device added a minute");
  assert.equal(partsCoverEntry([{ index: 3, startMs: 60000, durationMs: 4000 }], 64000), false, "no audio for the start");
  assert.equal(partsCoverEntry([], 0), false);
});

test("isAutoDiaryTitle: the app's dated titles, not the user's", () => {
  assert.equal(isAutoDiaryTitle("15 Dec 2026"), true);
  assert.equal(isAutoDiaryTitle("15 Dec 2026 · Starting a brief voice diary"), true);
  assert.equal(isAutoDiaryTitle("3 Sept 2026 · Phone spelling differs"), true);
  assert.equal(isAutoDiaryTitle("My own title"), false);
  assert.equal(isAutoDiaryTitle("Trip on 15 Dec 2026"), false);
  assert.equal(isAutoDiaryTitle(""), true);
});

test("Add more: only the new audio is transcribed, appended with continuing stamps, summary and title rewritten", async (t) => {
  const dir = tmpDir(t);
  const summaries = [];
  const { fetchImpl, calls } = makeGemini({
    audioAnswers: ["[00:00] Ah, okay. Hi.", "[00:03] Aaj office mein meeting thi."],
    textAnswer: (body) => {
      summaries.push(body);
      return summaries.length === 1
        ? "Title: Starting a brief voice diary\nSummary:\nI started a diary."
        : "Title: Office meeting day\nSummary:\nI started a diary and talked about the office meeting.";
    },
  });
  const store = makeStore(dir, fetchImpl);
  const { id } = store.start({ kind: "diaries" });
  await recordEntry(store, id, [[0, 0]], 6000);
  const first = store.get({ id });
  assert.equal(first.status, "done");
  assert.match(first.title, / · Starting a brief voice diary$/);
  assert.equal(first.hasAudio, true);

  // Add more: the recorder numbers its parts from 0 again.
  assert.deepEqual(store.startAdd({ id }), { id });
  assert.equal(store.list({ kind: "diaries" }).length, 1, "the entry stays listed while adding");
  assert.equal(store.list({ kind: "diaries" })[0].adding, true);
  assert.equal(store.syncData(id), null, "not synced half-way");
  assert.equal(store.isPending(id), true);
  store.append({ id, part: 0, data: Buffer.from("more-audio"), partStartMs: 0 });
  assert.ok(fs.existsSync(path.join(dir, ".diaries", id, "part-2.webm")), "new audio beside the old");
  store.stop({ id, durationMs: 9000 });
  await waitFor(store, id);

  const added = store.get({ id });
  assert.equal(added.status, "done");
  assert.equal(calls.filter((c) => c.kind === "audio").length, 2, "the first part is not transcribed again");
  const lines = added.transcript.split("\n");
  assert.equal(lines[0], "[00:00] Ah, okay. Hi.");
  assert.match(lines[1], /^\(Added \d{1,2} [A-Z][a-z]{2} \d{4}, \d{2}:\d{2}\)$/);
  assert.equal(lines[2], "[00:09] Aaj office mein meeting thi.", "6 s + 3 s into the added part");
  assert.equal(added.durationMs, 15000);
  assert.match(added.title, / · Office meeting day$/);
  assert.equal(added.summary, "I started a diary and talked about the office meeting.");
  assert.match(summaries[1], /Ah, okay\. Hi\.[\s\S]*Aaj office mein meeting thi\./, "summary of the whole transcript");
  assert.equal(added.hasAudio, true, "Re-transcribe still covers every part");
  assert.ok(fs.existsSync(path.join(dir, ".diaries", id, "part-1.webm")));
  assert.equal(store.syncData(id).transcript, added.transcript);
  assert.equal(store.syncData(id).durationMs, 15000);
});

test("Re-transcribe after Add more redoes every part and keeps the marker", async (t) => {
  const dir = tmpDir(t);
  const { fetchImpl, calls } = makeGemini({
    audioAnswers: ["[00:01] one", "[00:01] two", "[00:01] ONE", "[00:01] TWO"],
    textAnswer: () => "Title: Theme\nSummary:\nS.",
  });
  const store = makeStore(dir, fetchImpl);
  const { id } = store.start({ kind: "diaries" });
  await recordEntry(store, id, [[0, 0]], 4000);
  store.startAdd({ id });
  await recordEntry(store, id, [[0, 0]], 2000);
  store.retranscribe({ id });
  await waitFor(store, id);
  const m = store.get({ id });
  assert.equal(calls.filter((c) => c.kind === "audio").length, 4);
  const lines = m.transcript.split("\n");
  assert.deepEqual([lines[0], lines[2]], ["[00:01] ONE", "[00:05] TWO"]);
  assert.match(lines[1], /^\(Added /);
});

test("Add more with nothing recorded, or cancelled, leaves the entry as it was", async (t) => {
  const dir = tmpDir(t);
  const { fetchImpl } = makeGemini({ audioAnswers: ["[00:00] Hello"], textAnswer: () => "Title: T\nSummary:\nS." });
  const store = makeStore(dir, fetchImpl);
  const { id } = store.start({ kind: "diaries" });
  await recordEntry(store, id, [[0, 0]], 3000);
  const before = store.get({ id });

  store.startAdd({ id });
  assert.throws(() => store.stop({ id, durationMs: 1000 }), /Nothing was recorded/);
  assert.equal(store.get({ id }).status, "done");
  assert.equal(store.get({ id }).durationMs, 3000);

  store.startAdd({ id });
  store.append({ id, part: 0, data: Buffer.from("x"), partStartMs: 0 });
  store.cancel({ id });
  const after = store.get({ id });
  assert.equal(after.status, "done");
  assert.equal(after.transcript, before.transcript);
  assert.ok(fs.existsSync(path.join(dir, ".diaries", id, "meeting.json")), "cancel never deletes the entry");
  assert.equal(fs.existsSync(path.join(dir, ".diaries", id, "part-2.webm")), false);
  assert.ok(fs.existsSync(path.join(dir, ".diaries", id, "part-1.webm")));
});

test("Add more refuses meetings, unfinished entries, and a second start", async (t) => {
  const dir = tmpDir(t);
  const { fetchImpl } = makeGemini({ audioAnswers: ["[00:00] Hi"], textAnswer: () => "Title: T\nSummary:\nS." });
  const store = makeStore(dir, fetchImpl);
  const meeting = store.start();
  assert.throws(() => store.startAdd({ id: meeting.id }), /not found/);
  const { id } = store.start({ kind: "diaries" });
  assert.throws(() => store.startAdd({ id }), /Wait until/);
  await recordEntry(store, id, [[0, 0]], 3000);
  store.startAdd({ id });
  assert.throws(() => store.startAdd({ id }), /Wait until/);
});

test("a failed addition keeps the earlier text; Retry transcribes only the new part", async (t) => {
  const dir = tmpDir(t);
  const { fetchImpl, calls } = makeGemini({
    audioAnswers: ["[00:00] Pehle", () => jsonResponse(500, {}), "[00:01] Baad mein"],
    textAnswer: () => "Title: T\nSummary:\nS.",
  });
  const store = makeStore(dir, fetchImpl);
  const { id } = store.start({ kind: "diaries" });
  await recordEntry(store, id, [[0, 0]], 2000);
  store.startAdd({ id });
  await recordEntry(store, id, [[0, 0]], 2000);
  let m = store.get({ id });
  assert.equal(m.status, "failed");
  assert.equal(m.transcript, "[00:00] Pehle", "the entry's text stays while the addition waits for Retry");
  store.retry({ id });
  await waitFor(store, id);
  m = store.get({ id });
  assert.equal(m.status, "done");
  assert.match(m.transcript, /^\[00:00\] Pehle\n\(Added [^)]+\)\n\[00:03\] Baad mein$/);
  assert.equal(calls.filter((c) => c.kind === "audio").length, 3, "Retry never redoes the first part");
});

test("an entry from another device: Add more appends after its text; no Re-transcribe without its audio", async (t) => {
  const dir = tmpDir(t);
  const { fetchImpl } = makeGemini({ audioAnswers: ["[00:02] Laptop se"], textAnswer: () => "Title: Both devices\nSummary:\nS." });
  const store = makeStore(dir, fetchImpl);
  const id = "3f2b1c9e-2222-4c2d-9a7b-abcdefabcdef";
  const createdMs = new Date(2026, 11, 15, 12, 40).getTime();
  assert.equal(store.applyRemote({
    kind: "diaries", id,
    data: { title: "15 Dec 2026 · Phone entry", summary: "s", transcript: "[00:00] Phone se\n[00:30] Aur", engine: "gemini", durationMs: 40000, createdMs, status: "done" },
  }), true);
  assert.equal(store.get({ id }).hasAudio, false);
  store.startAdd({ id });
  await recordEntry(store, id, [[0, 0]], 5000);
  const m = store.get({ id });
  assert.match(m.transcript, /^\[00:00\] Phone se\n\[00:30\] Aur\n\(Added [^)]+\)\n\[00:42\] Laptop se$/);
  assert.equal(m.title, "15 Dec 2026 · Both devices", "an app-written title from the phone is rewritten");
  assert.equal(m.durationMs, 45000);
  assert.equal(m.hasAudio, false, "the phone's part has no audio on this PC");

  // The phone adds more later: the entry grows past this PC's audio.
  store.applyRemote({ kind: "diaries", id, data: { ...store.syncData(id), transcript: `${m.transcript}\n(Added …)\n[00:50] Phone again`, durationMs: 60000 } });
  assert.match(store.get({ id }).transcript, /Phone again$/);
  assert.equal(store.get({ id }).hasAudio, false);
});

test("a title the user typed on another device is kept after Add more", async (t) => {
  const dir = tmpDir(t);
  const { fetchImpl } = makeGemini({ audioAnswers: ["[00:00] More"], textAnswer: () => "Title: New theme\nSummary:\nS." });
  const store = makeStore(dir, fetchImpl);
  const id = "3f2b1c9e-3333-4c2d-9a7b-abcdefabcdef";
  store.applyRemote({ kind: "diaries", id, data: { title: "Trip to Jaipur", summary: "s", transcript: "[00:00] x", durationMs: 1000, createdMs: 5, status: "done" } });
  store.startAdd({ id });
  await recordEntry(store, id, [[0, 0]], 1000);
  assert.equal(store.get({ id }).title, "Trip to Jaipur");
});

test("an Add more cut off by a quit: kept for Retry; with nothing recorded, the entry is unchanged", async (t) => {
  const dir = tmpDir(t);
  const { fetchImpl } = makeGemini({ audioAnswers: ["[00:00] A", "[00:00] B"], textAnswer: () => "Title: T\nSummary:\nS." });
  let store = makeStore(dir, fetchImpl);
  const { id } = store.start({ kind: "diaries" });
  await recordEntry(store, id, [[0, 0]], 2000);
  store.startAdd({ id });
  store.append({ id, part: 0, data: Buffer.from("x"), partStartMs: 0 });

  store = makeStore(dir, fetchImpl); // next launch
  let m = store.get({ id });
  assert.equal(m.status, "failed");
  assert.equal(m.transcript, "[00:00] A");
  store.retry({ id });
  await waitFor(store, id);
  m = store.get({ id });
  assert.equal(m.status, "done");
  assert.match(m.transcript, /^\[00:00\] A\n\(Added [^)]+\)\n\[00:02\] B$/);

  store.startAdd({ id });
  store = makeStore(dir, fetchImpl);
  m = store.get({ id });
  assert.equal(m.status, "done");
  assert.equal(m.error, null);
});

test("the diary entry prompt asks for sections and is word for word the one on Android", () => {
  for (const heading of ["## In short", "## Key points", "## What happened", "## What's next", "## Thoughts and feelings", "## To-dos", "## People, places and projects", "## In my own words"]) {
    assert.ok(DIARY_ENTRY_PROMPT.includes(heading), heading);
  }
  const kotlin = fs.readFileSync(path.join(__dirname, "../../../android/app/src/main/java/com/whisperash/android/Diaries.kt"), "utf8");
  const m = /const val SUMMARY = """([\s\S]*?)"""/.exec(kotlin);
  assert.ok(m, "DiaryPrompts.SUMMARY found");
  assert.equal(m[1].replace(/\r\n/g, "\n"), DIARY_ENTRY_PROMPT);
});

test("Regenerate entry: an older one-paragraph entry is written again in sections; the old one stays if it fails", async (t) => {
  const dir = tmpDir(t);
  let answer = "Title: First try\nSummary:\nI started a diary.";
  const { fetchImpl } = makeGemini({ audioAnswers: ["[00:00] Aaj Ravi se mila, 5 baje gym jaana hai."], textAnswer: () => answer });
  const store = makeStore(dir, fetchImpl);
  const { id } = store.start({ kind: "diaries" });
  await recordEntry(store, id, [[0, 0]], 6000);
  assert.equal(store.get({ id }).summary, "I started a diary.");

  answer = "Title: Meeting Ravi, gym at five\nSummary:\n## In short\nI met Ravi.\n\n## To-dos\n- [ ] Go to the gym at 5.";
  const before = store._read(id).updatedMs;
  store.regenerateDiary({ id });
  assert.throws(() => store.regenerateDiary({ id }), /Wait until/);
  await waitFor(store, id);
  const done = store.get({ id });
  assert.match(done.summary, /^## In short\nI met Ravi\./);
  assert.match(done.title, /^\d{1,2} [A-Z][a-z]{2} \d{4} · Meeting Ravi, gym at five$/);
  assert.ok(store._read(id).updatedMs > before, "changed, so it syncs");
  assert.equal(store.syncData(id).summary, done.summary);

  // A title the user typed stays; a failed call keeps the entry and says so.
  store.rename({ id, title: "My gym day" });
  answer = "";
  store.regenerateDiary({ id });
  await waitFor(store, id);
  const failed = store.get({ id });
  assert.equal(failed.title, "My gym day");
  assert.equal(failed.summary, done.summary);
  assert.match(failed.error, /earlier entry is kept/);

  assert.throws(() => store.regenerateDiary({ id: "nope" }), /not found/);
});
