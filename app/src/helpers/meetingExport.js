// Meeting export to PDF and Word (.docx). The renderer sends the meeting as Markdown (the same text
// Copy puts on the clipboard: title, info line, Summary, Key points, Transcript); this turns it into a
// file the user saves with the system dialog.
// - PDF: the Markdown as styled HTML, printed by a hidden window (webContents.printToPDF).
// - Word: a minimal Office Open XML package built here (adm-zip), with real headings, bullets and bold.
// The converters are pure and unit-tested in test/helpers/meetingExport.test.js.
const MarkdownIt = require("markdown-it");
const AdmZip = require("adm-zip");

// breaks: transcript lines ("[mm:ss] Speaker 1: …") are one per line, not one paragraph.
const md = new MarkdownIt({ html: false, linkify: false, breaks: true });

// "[12:34]" times point at the transcript in the app; in a file they are plain text.
const CHECKBOX = /^\[( |x|X)\]\s+/;

/** A file name from the meeting title: no characters Windows refuses, at most 80 characters. */
function exportFileName(title, ext) {
  const base =
    String(title || "")
      .replace(/[<>:"/\\|?*\u0000-\u001f]/g, " ")
      .replace(/\s+/g, " ")
      .trim()
      .replace(/[. ]+$/, "")
      .slice(0, 80) || "Meeting";
  return `${base}.${ext}`;
}

function escapeHtml(s) {
  return String(s).replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]);
}

/** The meeting Markdown as a printable HTML page. */
function markdownToHtml(markdown, title = "") {
  const body = md
    .render(String(markdown || ""))
    // Task-list items: "[ ] task" / "[x] task" at the start of a list item become boxes.
    .replace(/<li>\[( |x|X)\]\s*/g, (_m, mark) => `<li class="task">${mark.trim() ? "☑" : "☐"} `);
  return `<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>${escapeHtml(title)}</title>
<style>
  @page { size: A4; margin: 18mm 16mm; }
  body { font-family: "Segoe UI", Arial, sans-serif; font-size: 11pt; line-height: 1.5; color: #1f2328; }
  h1 { font-size: 20pt; margin: 0 0 4pt; }
  h1 + p { color: #59636e; margin-top: 0; }
  h1:not(:first-child) { font-size: 15pt; margin-top: 22pt; padding-bottom: 3pt; border-bottom: 1px solid #d0d7de; }
  h2 { font-size: 12.5pt; margin: 16pt 0 4pt; }
  h3 { font-size: 11.5pt; margin: 12pt 0 4pt; }
  p { margin: 0 0 7pt; }
  ul { margin: 0 0 8pt; padding-left: 18pt; }
  li { margin: 0 0 4pt; }
  li.task { list-style: none; margin-left: -14pt; }
  h2, h3 { break-after: avoid; }
  li, p { break-inside: avoid; }
</style></head><body>
${body}</body></html>`;
}

// ---------- Word ----------

function xmlText(s) {
  return String(s)
    .replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/g, "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;");
}

/** Text with **bold** spans as Word runs. Other Markdown marks (_, `) are dropped. */
function runs(text) {
  const out = [];
  const parts = String(text).replace(/`/g, "").split(/(\*\*[^*]+\*\*)/);
  for (const part of parts) {
    if (!part) continue;
    const bold = /^\*\*[^*]+\*\*$/.test(part);
    const t = bold ? part.slice(2, -2) : part;
    out.push(`<w:r>${bold ? "<w:rPr><w:b/></w:rPr>" : ""}<w:t xml:space="preserve">${xmlText(t)}</w:t></w:r>`);
  }
  return out.join("");
}

function paragraph(text, { style, indent } = {}) {
  const ppr = [];
  if (style) ppr.push(`<w:pStyle w:val="${style}"/>`);
  if (indent) ppr.push(`<w:ind w:left="${indent}" w:hanging="280"/>`);
  return `<w:p>${ppr.length ? `<w:pPr>${ppr.join("")}</w:pPr>` : ""}${runs(text)}</w:p>`;
}

/** Markdown (headings, bullets, task items, paragraphs, **bold**) as the body of word/document.xml. */
function markdownToDocxBody(markdown) {
  const lines = String(markdown || "")
    .replace(/\r\n/g, "\n")
    .split("\n");
  const out = [];
  let firstHeading = true;
  for (const raw of lines) {
    const line = raw.replace(/\s+$/, "");
    const heading = /^(#{1,3})\s+(.*)$/.exec(line);
    const bullet = /^(\s*)[-*+]\s+(.*)$/.exec(line);
    const numbered = /^(\s*)(\d{1,3})[.)]\s+(.*)$/.exec(line);
    if (!line.trim()) {
      continue;
    } else if (heading) {
      const level = heading[1].length;
      const style = level === 1 ? (firstHeading ? "Title" : "Heading1") : level === 2 ? "Heading2" : "Heading3";
      firstHeading = false;
      out.push(paragraph(heading[2], { style }));
    } else if (bullet) {
      const depth = Math.min(3, Math.floor(bullet[1].replace(/\t/g, "  ").length / 2));
      let text = bullet[2];
      const box = CHECKBOX.exec(text);
      const mark = box ? (box[1].trim() ? "☑" : "☐") : "•";
      if (box) text = text.slice(box[0].length);
      out.push(paragraph(`${mark}\u00a0\u00a0${text}`, { indent: 360 + depth * 360 }));
    } else if (numbered) {
      const depth = Math.min(3, Math.floor(numbered[1].length / 2));
      out.push(paragraph(`${numbered[2]}.\u00a0${numbered[3]}`, { indent: 360 + depth * 360 }));
    } else {
      // Every other line is its own paragraph (notes paragraphs are one line; so is each transcript line).
      out.push(paragraph(line.trim()));
    }
  }
  return out.join("");
}

const STYLES_XML = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:eastAsia="Calibri" w:cs="Calibri"/><w:sz w:val="22"/><w:szCs w:val="22"/></w:rPr></w:rPrDefault>
<w:pPrDefault><w:pPr><w:spacing w:after="120" w:line="276" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults>
<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:qFormat/></w:style>
<w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:spacing w:after="60"/></w:pPr><w:rPr><w:b/><w:sz w:val="40"/><w:szCs w:val="40"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:keepNext/><w:spacing w:before="360" w:after="120"/><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/><w:color w:val="1F3864"/><w:sz w:val="32"/><w:szCs w:val="32"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:keepNext/><w:spacing w:before="240" w:after="80"/><w:outlineLvl w:val="1"/></w:pPr><w:rPr><w:b/><w:sz w:val="26"/><w:szCs w:val="26"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:keepNext/><w:spacing w:before="200" w:after="60"/><w:outlineLvl w:val="2"/></w:pPr><w:rPr><w:b/><w:sz w:val="23"/><w:szCs w:val="23"/></w:rPr></w:style>
</w:styles>`;

/** The meeting Markdown as a .docx file (Buffer). */
function markdownToDocx(markdown) {
  const document = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>${markdownToDocxBody(markdown)}<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134" w:header="708" w:footer="708" w:gutter="0"/></w:sectPr></w:body></w:document>`;
  const zip = new AdmZip();
  zip.addFile(
    "[Content_Types].xml",
    Buffer.from(`<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>`)
  );
  zip.addFile(
    "_rels/.rels",
    Buffer.from(`<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>`)
  );
  zip.addFile(
    "word/_rels/document.xml.rels",
    Buffer.from(`<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>`)
  );
  zip.addFile("word/styles.xml", Buffer.from(STYLES_XML));
  zip.addFile("word/document.xml", Buffer.from(document));
  return zip.toBuffer();
}

/** Prints HTML to a PDF Buffer in a hidden, script-free window. */
async function htmlToPdf(html, BrowserWindow) {
  const win = new BrowserWindow({
    show: false,
    webPreferences: { javascript: false, sandbox: true, contextIsolation: true, nodeIntegration: false },
  });
  try {
    await win.loadURL(`data:text/html;charset=utf-8;base64,${Buffer.from(html, "utf8").toString("base64")}`);
    return await win.webContents.printToPDF({ pageSize: "A4", printBackground: true, preferCSSPageSize: true });
  } finally {
    win.destroy();
  }
}

/**
 * Asks where to save and writes the file. Returns { ok: true, path } or { ok: true, cancelled: true }.
 * electron: { dialog, BrowserWindow }; parent: the window the dialog belongs to.
 */
async function exportMeeting({ markdown, title, format }, { dialog, BrowserWindow, parent, fs }) {
  if (format !== "pdf" && format !== "docx") throw new Error("Unknown export format.");
  if (!String(markdown || "").trim()) throw new Error("This meeting has nothing to export yet.");
  const pdf = format === "pdf";
  const options = {
    title: pdf ? "Export meeting as PDF" : "Export meeting as Word",
    defaultPath: exportFileName(title, format),
    filters: [pdf ? { name: "PDF", extensions: ["pdf"] } : { name: "Word document", extensions: ["docx"] }],
  };
  const choice = parent ? await dialog.showSaveDialog(parent, options) : await dialog.showSaveDialog(options);
  if (choice.canceled || !choice.filePath) return { ok: true, cancelled: true };
  const data = pdf ? await htmlToPdf(markdownToHtml(markdown, title), BrowserWindow) : markdownToDocx(markdown);
  await fs.promises.writeFile(choice.filePath, data);
  return { ok: true, path: choice.filePath };
}

module.exports = { exportFileName, markdownToHtml, markdownToDocxBody, markdownToDocx, exportMeeting };
