const test = require("node:test");
const assert = require("node:assert/strict");

// Diaries: titles shown without their date, and telling sectioned entries from older ones.

let diary;
test.before(async () => {
  diary = await import("../../src/utils/whisperashDiary.ts");
});

test("diaryDisplayTitle drops the leading date the app adds", () => {
  assert.equal(diary.diaryDisplayTitle("15 Dec 2026 · Starting a brief voice diary"), "Starting a brief voice diary");
  assert.equal(diary.diaryDisplayTitle("3 Sept 2026 · Gym"), "Gym", "older Windows spelling");
  assert.equal(diary.diaryDisplayTitle("15 Dec 2026"), "");
  assert.equal(diary.diaryDisplayTitle("My gym day"), "My gym day", "a typed title stays");
  assert.equal(diary.diaryDisplayTitle("Trip on 15 Dec 2026"), "Trip on 15 Dec 2026");
  assert.equal(diary.diaryDisplayTitle(null), "");
});

test("isSectionedDiaryEntry: the new format has ## sections", () => {
  assert.equal(diary.isSectionedDiaryEntry("## In short\nI met Ravi.\n\n## Key points\n- One"), true);
  assert.equal(diary.isSectionedDiaryEntry("I started a diary.\n\nThen I went home."), false);
  assert.equal(diary.isSectionedDiaryEntry(""), false);
});
