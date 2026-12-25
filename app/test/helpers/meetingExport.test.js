const test = require("node:test");
const assert = require("node:assert/strict");
const AdmZip = require("adm-zip");

const {
  exportFileName,
  markdownToHtml,
  markdownToDocxBody,
  markdownToDocx,
  exportMeeting,
} = require("../../src/helpers/meetingExport.js");

const MEETING = [
  "# Orders API review",
  "",
  "25 Dec 2026 · 32 min",
  "",
  "# Summary",
  "",
  "## In brief",
  "The team agreed to add a cache in front of the orders API.",
  "",
  "## Action items",
  "- [ ] **Rahul**: Try the cache on staging. (Due: Friday)",
  "",
  "# Key points",
  "",
  "## 1. Caching [02:10]",
  "- Pages take **4 seconds** to load at peak <times> & more.",
  "",
  "# Transcript",
  "",
  "[00:00] Speaker 1: Let's start.",
  "[00:05] Speaker 2: Okay.",
].join("\n");

test("file names drop characters Windows refuses and fall back to Meeting", () => {
  assert.equal(exportFileName('Q4: "plan" / review?', "pdf"), "Q4 plan review.pdf");
  assert.equal(exportFileName("   ", "docx"), "Meeting.docx");
  assert.equal(exportFileName("a".repeat(120), "pdf"), "a".repeat(80) + ".pdf");
});

test("HTML keeps headings, bold, task boxes and transcript lines, and escapes raw HTML", () => {
  const html = markdownToHtml(MEETING, "Orders <API>");
  assert.match(html, /<title>Orders &lt;API&gt;<\/title>/);
  assert.match(html, /<h1>Orders API review<\/h1>/);
  assert.match(html, /<h2>In brief<\/h2>/);
  assert.match(html, /<strong>4 seconds<\/strong>/);
  assert.match(html, /<li class="task">☐ <strong>Rahul<\/strong>/);
  assert.match(html, /Let's start\.<br>\s*\[00:05\]/);
  assert.match(html, /&lt;times&gt; &amp; more/);
});

test("Word body: title, headings, bullets with bold runs, task boxes, one paragraph per line", () => {
  const body = markdownToDocxBody(MEETING);
  assert.match(body, /<w:pStyle w:val="Title"\/><\/w:pPr><w:r><w:t xml:space="preserve">Orders API review</);
  assert.match(body, /<w:pStyle w:val="Heading1"\/><\/w:pPr><w:r><w:t xml:space="preserve">Summary</);
  assert.match(body, /<w:pStyle w:val="Heading2"\/><\/w:pPr><w:r><w:t xml:space="preserve">In brief</);
  assert.match(body, /<w:r><w:rPr><w:b\/><\/w:rPr><w:t xml:space="preserve">4 seconds<\/w:t><\/w:r>/);
  assert.match(body, /&lt;times&gt; &amp; more/);
  assert.match(body, /☐\u00a0\u00a0<\/w:t><\/w:r><w:r><w:rPr><w:b\/><\/w:rPr><w:t xml:space="preserve">Rahul/);
  assert.match(body, /Let's start\.<\/w:t><\/w:r><\/w:p><w:p><w:r><w:t xml:space="preserve">\[00:05\] Speaker 2: Okay\./);
});

test("the .docx is a valid package with document, styles and relationships", () => {
  const zip = new AdmZip(markdownToDocx(MEETING));
  const names = zip.getEntries().map((e) => e.entryName).sort();
  assert.deepEqual(names, [
    "[Content_Types].xml",
    "_rels/.rels",
    "word/_rels/document.xml.rels",
    "word/document.xml",
    "word/styles.xml",
  ]);
  const doc = zip.readAsText("word/document.xml");
  assert.match(doc, /^<\?xml/);
  assert.match(doc, /<w:sectPr>/);
});

test("export asks where to save, writes the file, and does nothing when cancelled", async () => {
  const written = [];
  const fs = { promises: { writeFile: async (p, data) => written.push([p, data]) } };
  const dialog = { showSaveDialog: async (opts) => ({ canceled: false, filePath: `C:\\out\\${opts.defaultPath}` }) };
  const res = await exportMeeting({ markdown: MEETING, title: "Orders API review", format: "docx" }, { dialog, fs });
  assert.deepEqual(res, { ok: true, path: "C:\\out\\Orders API review.docx" });
  assert.equal(written.length, 1);
  assert.ok(Buffer.isBuffer(written[0][1]));

  const cancel = { showSaveDialog: async () => ({ canceled: true }) };
  assert.deepEqual(await exportMeeting({ markdown: MEETING, title: "x", format: "pdf" }, { dialog: cancel, fs }), {
    ok: true,
    cancelled: true,
  });
  assert.equal(written.length, 1);
  await assert.rejects(exportMeeting({ markdown: MEETING, title: "x", format: "rtf" }, { dialog, fs }), /Unknown export format/);
  await assert.rejects(exportMeeting({ markdown: "  ", title: "x", format: "pdf" }, { dialog, fs }), /nothing to export/);
});
