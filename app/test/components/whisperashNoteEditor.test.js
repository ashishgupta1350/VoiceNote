const test = require("node:test");
const assert = require("node:assert/strict");

// The WhisperAsh note editor: the real extension list with line breaks on, in
// happy-dom. Markdown shortcuts typed at the start of a line become blocks, and
// what the editor saves stays the plain lines the Android app reads.

const DOM_GLOBALS = [
  "document",
  "navigator",
  "Node",
  "Element",
  "HTMLElement",
  "DOMParser",
  "MutationObserver",
  "getComputedStyle",
  "KeyboardEvent",
];

let happyWindow;
let Editor;
let createRichTextExtensions;
let toStoredNoteMarkdown;
let fallbackNoteTitle;
let toEditorNoteMarkdown;

test.before(async () => {
  const { Window } = await import("happy-dom");
  happyWindow = new Window();
  const define = (name, value) =>
    Object.defineProperty(globalThis, name, { value, configurable: true, writable: true });
  define("window", happyWindow);
  for (const name of DOM_GLOBALS) define(name, happyWindow[name]);
  for (const name of ["requestAnimationFrame", "cancelAnimationFrame"]) {
    define(name, happyWindow[name].bind(happyWindow));
  }
  ({ createRichTextExtensions } =
    await import("../../src/components/ui/RichTextEditorExtensions.ts"));
  ({ toStoredNoteMarkdown, fallbackNoteTitle, toEditorNoteMarkdown } =
    await import("../../src/utils/whisperashNoteMarkdown.ts"));
  ({ Editor } = require("@tiptap/core"));
});

test.after(async () => {
  await happyWindow.happyDOM.close();
});

const createEditor = (markdown = "") =>
  new Editor({
    element: happyWindow.document.createElement("div"),
    extensions: createRichTextExtensions("", { lineBreaks: true }),
    content: markdown,
  });

const stored = (editor) => toStoredNoteMarkdown(editor.storage.markdown.getMarkdown());

const pressKey = (editor, key, modifiers = {}) =>
  editor.view.someProp("handleKeyDown", (handler) =>
    handler(editor.view, new happyWindow.KeyboardEvent("keydown", { key, ...modifiers }))
  );

/** Types through the input rules, like a keyboard does; "\n" presses Enter. */
function type(editor, text) {
  const { view } = editor;
  for (const char of text) {
    if (char === "\n") {
      if (!pressKey(editor, "Enter")) editor.commands.enter();
      continue;
    }
    const { from, to } = view.state.selection;
    const insert = () => view.state.tr.insertText(char, from, to);
    const handled = view.someProp("handleTextInput", (handler) =>
      handler(view, from, to, char, insert)
    );
    if (!handled) view.dispatch(insert());
  }
}

test("dash + space starts a bullet list; Enter continues it, Enter on an empty item ends it", (t) => {
  const editor = createEditor();
  t.after(() => editor.destroy());
  type(editor, "- milk\nbread\n\nDone");
  assert.equal(stored(editor), "- milk\n- bread\n\nDone");
  assert.match(editor.getHTML(), /<ul[^>]*><li><p>milk<\/p><\/li><li><p>bread<\/p><\/li><\/ul><p>Done<\/p>/);
});

test("star, number, checkbox, heading, quote and divider shortcuts", (t) => {
  const cases = [
    ["* one\ntwo", "- one\n- two"],
    ["1. first\nsecond", "1. first\n2. second"],
    ["[] call Ravi\npay rent", "- [ ] call Ravi\n- [ ] pay rent"],
    ["# Plan", "# Plan"],
    ["## Week", "## Week"],
    ["> said it well", "> said it well"],
    ["above\n---below", "above\n\n---\n\nbelow"],
  ];
  for (const [typed, expected] of cases) {
    const editor = createEditor();
    t.after(() => editor.destroy());
    type(editor, typed);
    assert.equal(stored(editor), expected, JSON.stringify(typed));
  }
});

test("bold and italic shortcuts save as ** and *", (t) => {
  const editor = createEditor();
  t.after(() => editor.destroy());
  type(editor, "a **big** and *small* win");
  assert.equal(stored(editor), "a **big** and *small* win");
});

test("an Android note keeps its lines and markers through the editor", (t) => {
  const android = "Groceries\nfor the week\n- [ ] milk\n- [x] eggs\n- bread\n1. first\n**Total** 5_6 <ok> [link]";
  const editor = createEditor(toEditorNoteMarkdown(android));
  t.after(() => editor.destroy());
  const saved = stored(editor);
  assert.equal(
    saved,
    "Groceries\nfor the week\n\n- [ ] milk\n- [x] eggs\n- bread\n1. first\n\n**Total** 5_6 <ok> [link]"
  );
  // Loading what was saved gives the same note again.
  const again = createEditor(toEditorNoteMarkdown(saved));
  t.after(() => again.destroy());
  assert.equal(stored(again), saved);
});

test("a title is made from the first words when the AI gives none", () => {
  assert.equal(fallbackNoteTitle("- [ ] call **Ravi** about the invoice today please"), "call Ravi about the invoice today…");
  assert.equal(fallbackNoteTitle("# Plan\nship it."), "Plan ship it");
  assert.equal(fallbackNoteTitle("  \n "), "Untitled");
});

test("the note shows when it was written and last edited", async () => {
  const { noteTimeLine, formatNoteTime } = await import("../../src/utils/whisperashNoteLook.ts");
  const created = Date.UTC(2026, 11, 15, 6, 41);
  assert.equal(noteTimeLine(created, created + 20_000), formatNoteTime(created));
  assert.equal(noteTimeLine(created, created + 3_600_000), `${formatNoteTime(created)} · Edited ${formatNoteTime(created + 3_600_000)}`);
  assert.equal(noteTimeLine(null, created), `Edited ${formatNoteTime(created)}`);
  assert.equal(noteTimeLine(null, null), "");
});

test("note look settings default to sans and ignore bad saved values", async () => {
  const store = new Map();
  globalThis.localStorage = { getItem: (k) => store.get(k) ?? null, setItem: (k, v) => store.set(k, String(v)) };
  const seen = [];
  globalThis.window = { dispatchEvent: (e) => seen.push(e.type), addEventListener() {}, removeEventListener() {} };
  globalThis.CustomEvent ??= class { constructor(type) { this.type = type; } };
  const { readNoteLook, saveNoteLook, DEFAULT_NOTE_LOOK } = await import("../../src/utils/whisperashNoteLook.ts");
  assert.deepEqual(readNoteLook(), DEFAULT_NOTE_LOOK);
  assert.equal(DEFAULT_NOTE_LOOK.font, "sans");
  store.set("whisperashNoteLook", JSON.stringify({ font: "comic", size: "large", spacing: "x", width: "wide" }));
  assert.deepEqual(readNoteLook(), { font: "sans", size: "large", spacing: "normal", width: "wide" });
  saveNoteLook({ font: "serif", size: "small", spacing: "relaxed", width: "narrow" });
  assert.equal(readNoteLook().font, "serif");
  assert.deepEqual(seen, ["whisperash-note-look"]);
  store.set("whisperashNoteLook", "not json");
  assert.deepEqual(readNoteLook(), DEFAULT_NOTE_LOOK);
});
