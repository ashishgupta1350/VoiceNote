const { DatabaseSync } = require("node:sqlite");
const assert = require("node:assert/strict");
const test = require("node:test");
const A = require("../../src/helpers/whisperashAssistant");

const DAY = 86_400_000;
const NOW = Date.UTC(2026, 11, 15, 6);
const docs = [
  { type: "note", id: "n1", title: "Groceries", date: NOW - DAY, text: "- milk\n- eggs\n- atta" },
  { type: "note", id: "n2", title: "Trip plan", date: NOW - 40 * DAY, text: "Goa in January. Book flights and hotel near Baga." },
  { type: "diary", id: "d1", title: "14 Dec 2026 · Long day", date: NOW - DAY, text: "Aaj office mein bahut kaam tha. Ravi ke saath invoice discuss kiya." },
  { type: "meeting", id: "m1", title: "Client sync", date: NOW - 3 * DAY, text: "Summary: the client wants the invoice by Friday.\n\nTranscript:\n[00:01] Speaker 1: invoice Friday tak chahiye" },
];

test("context toggles, date range and picked items decide what the chat can read", () => {
  assert.deepEqual(A.filterDocs(docs, { notes: true }).map((d) => d.id), ["n1", "n2"]);
  assert.deepEqual(A.filterDocs(docs, { notes: false, diaries: true, meetings: true }).map((d) => d.id), ["d1", "m1"]);
  assert.deepEqual(A.filterDocs(docs, { notes: true, meetings: true, from: NOW - 7 * DAY, to: NOW }).map((d) => d.id), ["n1", "m1"]);
  // Picked items win over the type toggles.
  assert.deepEqual(A.filterDocs(docs, { notes: false, ids: ["d1"] }).map((d) => d.id), ["d1"]);
});

test("retrieval ranks by the question's words (Hinglish too) and numbers the sources", () => {
  const s = A.selectSources(docs, "What did the client say about the invoice?", { now: NOW });
  assert.ok(s.length >= 2);
  assert.equal(s[0].id, "m1", "title + body match ranks first");
  assert.ok(s.some((x) => x.id === "d1"), "Hinglish diary mentioning the invoice is found");
  assert.ok(!s.some((x) => x.id === "n2"));
  assert.deepEqual(s.map((x) => x.n), s.map((_, i) => i + 1));
  const milk = A.selectSources(docs, "doodh milk kitna lena hai", { now: NOW });
  assert.equal(milk[0].id, "n1");
});

test("retrieval falls back to the newest items when no word matches, and keeps to the budget", () => {
  const s = A.selectSources(docs, "summarise everything", { now: NOW });
  assert.equal(s[0].date, Math.max(...docs.map((d) => d.date)));
  const big = [{ type: "note", id: "big", title: "Log", date: NOW, text: ("invoice line. ".repeat(100) + "\n\n").repeat(200) }];
  const cut = A.selectSources(big, "invoice", { now: NOW, budget: 5000 });
  assert.equal(cut.length, 1);
  assert.ok(cut[0].text.length <= 5000);
});

test("chunking keeps passages under the size on paragraph boundaries", () => {
  const text = Array.from({ length: 30 }, (_, i) => `Paragraph ${i} ` + "word ".repeat(60)).join("\n\n");
  const chunks = A.chunkText(text, 1400);
  assert.ok(chunks.length > 5);
  assert.ok(chunks.every((c) => c.length <= 1400));
  assert.deepEqual(A.chunkText("short"), ["short"]);
  assert.deepEqual(A.chunkText(""), []);
});

test("the Gemini request carries sources, alternating turns, and google_search only when web is on", () => {
  const sources = A.selectSources(docs, "invoice", { now: NOW });
  const history = [
    { role: "assistant", text: "Hi" },
    { role: "user", text: "first" },
    { role: "assistant", text: "answer one" },
    { role: "assistant", text: "", error: "Stopped." },
  ];
  const req = A.buildGeminiRequest({ question: "When is the invoice due?", history, sources, context: { notes: true, meetings: true, web: true }, now: NOW });
  assert.deepEqual(req.contents.map((c) => c.role), ["user", "model", "user"]);
  assert.match(req.contents.at(-1).parts[0].text, /<sources>[\s\S]*\[S1\][\s\S]*Question: When is the invoice due\?/);
  assert.deepEqual(req.tools, [{ google_search: {} }]);
  assert.equal(req.generationConfig.thinkingConfig.thinkingLevel, "minimal");
  assert.match(req.systemInstruction.parts[0].text, /notes and meeting transcripts/);
  const off = A.buildGeminiRequest({ question: "x", sources: [], context: { notes: true } });
  assert.equal(off.tools, undefined);
  assert.match(off.contents[0].parts[0].text, /\(none\)/);
});

test("citations map [S#] to items; web sources come from grounding", () => {
  const sources = A.selectSources(docs, "invoice", { now: NOW });
  const cited = A.citedSources("Friday [S1]. Also [S1] and [S9].", sources);
  assert.equal(cited.length, 1);
  assert.equal(cited[0].id, sources[0].id);
  const web = A.webSources({ groundingChunks: [{ web: { uri: "https://a.test", title: "A" } }, { web: { uri: "https://a.test" } }, {}] });
  assert.deepEqual(web, [{ type: "web", url: "https://a.test", title: "A" }]);
});

test("auto title: AI answer is tidied, and without AI the first words are used", () => {
  assert.equal(A.cleanTitle('Title: "Client invoice follow-up."'), "Client invoice follow-up");
  assert.equal(A.cleanTitle("<think>hmm</think>\nGoa trip plan\nextra"), "Goa trip plan");
  assert.equal(A.cleanTitle(""), "");
  assert.equal(A.fallbackTitle("- [ ] call **Ravi** about the invoice today please now."), "call Ravi about the invoice today…");
  assert.equal(A.fallbackTitle("# Weekly review"), "Weekly review");
  assert.equal(A.fallbackTitle("   \n  "), "Untitled");
});

test("makeTitle uses Groq first, falls back to Gemini, then to the first words", async () => {
  const calls = [];
  const ok = (body) => ({ ok: true, json: async () => body });
  let fetchImpl = async (url, init) => {
    calls.push({ url, headers: init.headers });
    if (url.includes("groq")) return ok({ choices: [{ message: { content: "Invoice for the client" } }] });
    throw new Error("unexpected");
  };
  assert.equal(await A.makeTitle({ fetchImpl, keys: { groq: "gk-test" }, text: "the client invoice" }), "Invoice for the client");
  assert.equal(calls[0].headers.authorization, "Bearer gk-test");
  fetchImpl = async (url) => {
    if (url.includes("groq")) return { ok: false, json: async () => ({}) };
    return ok({ candidates: [{ content: { parts: [{ text: "Gemini title" }] } }] });
  };
  assert.equal(await A.makeTitle({ fetchImpl, keys: { groq: "g", gemini: "k" }, text: "x" }), "Gemini title");
  fetchImpl = async () => { throw new Error("offline"); };
  assert.equal(await A.makeTitle({ fetchImpl, keys: { groq: "g" }, text: "Buy milk and eggs on the way home" }), "Buy milk and eggs on the…");
  assert.equal(await A.makeTitle({ fetchImpl, keys: {}, account: null, text: "Plain words" }), "Plain words");
});

function sseBody(events) {
  const enc = new TextEncoder();
  const chunks = events.map((e) => enc.encode(`data: ${JSON.stringify(e)}\r\n\r\n`));
  // split one event across reads, as networks do
  const joined = Buffer.concat(chunks);
  const parts = [joined.subarray(0, 17), joined.subarray(17)];
  let i = 0;
  return { getReader: () => ({ read: async () => (i < parts.length ? { value: parts[i++], done: false } : { done: true }) }) };
}

test("answers stream from Gemini (own key first) and fall back to the lighter model when busy", async () => {
  const seen = [];
  const fetchImpl = async (url, init) => {
    seen.push({ url, headers: init.headers });
    if (url.includes("gemini-3.6-flash")) return { ok: false, status: 503, json: async () => ({ error: { message: "busy" } }) };
    return { ok: true, body: sseBody([
      { candidates: [{ content: { parts: [{ text: "Friday " }] } }] },
      { candidates: [{ content: { parts: [{ text: "[S1]." }] }, groundingMetadata: { groundingChunks: [{ web: { uri: "https://w.test", title: "W" } }] } }] },
    ]) };
  };
  const deltas = [];
  const out = await A.answer({ fetchImpl, keys: { gemini: "own-key" }, account: { base: "https://acct.test", token: "t" }, request: { contents: [] }, onDelta: (t) => deltas.push(t) });
  assert.equal(out.text, "Friday [S1].");
  assert.equal(out.model, "gemini-3.5-flash-lite");
  assert.equal(out.grounding.groundingChunks[0].web.uri, "https://w.test");
  assert.deepEqual(deltas, ["Friday ", "Friday [S1]."]);
  assert.ok(seen.every((s) => s.headers["x-goog-api-key"] === "own-key"), "own key goes direct");
  assert.ok(seen[0].url.startsWith("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.6-flash:streamGenerateContent?alt=sse"));
});

test("account mode uses the gateway with purpose assistant; limits are not retried; old servers fall back to Groq", async () => {
  const seen = [];
  let fetchImpl = async (url, init) => {
    seen.push({ url, headers: init.headers });
    return { ok: false, status: 429, json: async () => ({ error: { code: "assistant_limit", message: "You've asked WhisperAsh 100 questions today." } }) };
  };
  await assert.rejects(
    A.answer({ fetchImpl, keys: {}, account: { base: "https://acct.test/", token: "tok" }, request: { contents: [] } }),
    /100 questions/
  );
  assert.equal(seen.length, 1);
  assert.equal(seen[0].url, "https://acct.test/gemini/v1beta/models/gemini-3.6-flash:streamGenerateContent?alt=sse");
  assert.equal(seen[0].headers["x-whisperash-purpose"], "assistant");
  assert.equal(seen[0].headers.authorization, "Bearer tok");
  fetchImpl = async (url) => {
    if (url.includes("/gemini/")) return { ok: false, status: 404, json: async () => ({ error: { code: "not_found" } }) };
    return { ok: true, json: async () => ({ choices: [{ message: { content: "From Groq" } }] }) };
  };
  const out = await A.answer({
    fetchImpl, keys: {}, account: { base: "https://acct.test", token: "tok" },
    request: { systemInstruction: { parts: [{ text: "sys" }] }, contents: [{ role: "user", parts: [{ text: "q" }] }], tools: [{ google_search: {} }] },
  });
  assert.equal(out.text, "From Groq");
  assert.equal(out.noWeb, true);
  await assert.rejects(A.answer({ fetchImpl, keys: {}, account: null, request: { contents: [] } }), /Sign in to WhisperAsh/);
});

test("chats persist per account, sync as kind chats, and last write wins", () => {
  const db = new DatabaseSync(":memory:");
  const store = new A.WhisperAshChats(db);
  const chat = store.create("", { context: { notes: true, meetings: true } });
  store.claimLocal("owner-a");
  assert.equal(store.list("owner-b").length, 0);
  const saved = store.update("owner-a", chat.id, { messages: [{ id: "u1", role: "user", text: "hi", ts: 1 }] });
  assert.equal(saved.context.meetings, true);
  assert.equal(store.list("owner-a")[0].preview, "hi");
  const [row] = store.dirty("owner-a", 10);
  assert.equal(row.kind, "chats");
  assert.equal(JSON.parse(row.data).messages[0].text, "hi");
  store.clean("owner-a", row);
  assert.equal(store.pending("owner-a"), 0);
  // An older remote copy loses; a newer one wins; a rename is kept and marks the title as the user's.
  assert.equal(store.applyRemote("owner-a", { kind: "chats", id: chat.id, updated_at: row.updated_at - 5, data: { title: "old" } }), false);
  assert.equal(store.applyRemote("owner-a", { kind: "chats", id: chat.id, updated_at: row.updated_at + 5, data: { title: "From phone", messages: [], context: {} } }), true);
  assert.equal(store.get("owner-a", chat.id).title, "From phone");
  store.update("owner-a", chat.id, { title: "  " });
  assert.equal(store.get("owner-a", chat.id).title, "New chat");
  store.remove("owner-a", chat.id);
  assert.equal(store.get("owner-a", chat.id), null);
  assert.equal(store.dirty("owner-a", 10)[0].deleted, 1);
  db.close();
});

test("a chat too large to sync loses its oldest messages, never the newest", () => {
  const messages = Array.from({ length: 50 }, (_, i) => ({ id: "m" + i, role: "user", text: "x".repeat(20_000), ts: i }));
  const fitted = A.fitChatForSync({ title: "Long", messages }, 500_000);
  assert.ok(Buffer.byteLength(JSON.stringify(fitted)) <= 500_000);
  assert.equal(fitted.messages.at(-1).id, "m49");
  assert.equal(fitted.trimmed, true);
});

test("the assistant service saves the question and the streamed answer with cited sources", async () => {
  const db = new DatabaseSync(":memory:");
  const chats = new A.WhisperAshChats(db);
  const events = [];
  let resolveDone;
  const done = new Promise((r) => { resolveDone = r; });
  const fetchImpl = async (url) => {
    if (url.includes("streamGenerateContent")) {
      return { ok: true, body: sseBody([{ candidates: [{ content: { parts: [{ text: "Buy milk [S1]." }] } }] }]) };
    }
    return { ok: true, json: async () => ({ candidates: [{ content: { parts: [{ text: "Shopping list" }] } }] }) };
  };
  const svc = new A.WhisperAshAssistant({
    chats, getOwner: () => "o", getKeys: () => ({ gemini: "k" }), getDocs: () => docs, fetch: fetchImpl,
    broadcast: (ch, p) => { events.push(p); if (p.done) resolveDone(); },
  });
  const chat = svc.create({ context: { notes: true } });
  const { messageId } = svc.ask({ id: chat.id, text: "What should I buy?" });
  assert.throws(() => svc.ask({ id: chat.id, text: "again" }), /Wait/);
  await done;
  await new Promise((r) => setTimeout(r, 10));
  const saved = svc.get({ id: chat.id });
  assert.equal(saved.messages.length, 2);
  const reply = saved.messages.find((m) => m.id === messageId);
  assert.equal(reply.text, "Buy milk [S1].");
  assert.equal(reply.sources[0].id, "n1");
  assert.equal(reply.pending, undefined);
  assert.equal(saved.title, "Shopping list", "a new chat is titled after its first answer");
  assert.ok(events.at(-1).done);
  db.close();
});

test("on a server without the streaming route, the account answers with one ordinary Gemini call", async () => {
  const seen = [];
  const fetchImpl = async (url, init) => {
    seen.push({ url, purpose: init.headers["x-whisperash-purpose"], body: JSON.parse(init.body) });
    if (url.includes(":streamGenerateContent")) return { ok: false, status: 400, json: async () => ({ error: { code: "bad_request" } }) };
    if (url.includes(":generateContent")) {
      return { ok: true, json: async () => ({ candidates: [{ content: { parts: [{ text: "From Gemini" }] } }] }) };
    }
    throw new Error("Groq should not be called");
  };
  const deltas = [];
  const out = await A.answer({
    fetchImpl, keys: {}, account: { base: "https://acct.test", token: "tok" }, onDelta: (t) => deltas.push(t),
    request: { systemInstruction: { parts: [{ text: "sys" }] }, contents: [{ role: "user", parts: [{ text: "q" }] }], tools: [{ google_search: {} }] },
  });
  assert.equal(out.text, "From Gemini");
  assert.equal(out.provider, "gemini");
  assert.equal(out.noWeb, undefined, "web search goes with the ordinary call too");
  assert.deepEqual(deltas, ["From Gemini"]);
  assert.equal(seen.length, 2);
  assert.equal(seen[1].url, "https://acct.test/gemini/v1beta/models/gemini-3.6-flash:generateContent");
  assert.equal(seen[1].purpose, "dictation");
  assert.deepEqual(seen[1].body.tools, [{ google_search: {} }]);
});

test("a Groq answer gets a slice of the chat small enough for Groq's per-minute limit", async () => {
  let sent = null;
  const fetchImpl = async (url, init) => {
    if (url.includes("/gemini/")) return { ok: false, status: 404, json: async () => ({ error: { code: "not_found" } }) };
    sent = JSON.parse(init.body);
    return { ok: true, json: async () => ({ choices: [{ message: { content: "ok" } }] }) };
  };
  const big = "word ".repeat(12_000) + "Question: what next?";
  const contents = [];
  for (let i = 0; i < 10; i++) contents.push({ role: i % 2 ? "model" : "user", parts: [{ text: "turn " + i + " " + "x".repeat(3_000) }] });
  contents.push({ role: "user", parts: [{ text: big }] });
  await A.answer({ fetchImpl, keys: {}, account: { base: "https://acct.test", token: "tok" },
    request: { systemInstruction: { parts: [{ text: "sys" }] }, contents } });
  const chars = sent.messages.reduce((n, m) => n + m.content.length, 0);
  assert.ok(chars <= 14_100, `prompt kept small (${chars} chars)`);
  assert.equal(sent.messages[0].role, "system");
  assert.equal(sent.messages[1].role, "user", "turns start with the user");
  assert.ok(sent.messages.at(-1).content.endsWith("Question: what next?"), "the question itself is kept");
  assert.equal(sent.max_completion_tokens, 1500);
});

test("the assistant answers in English unless the user writes in another language", () => {
  const req = A.buildGeminiRequest({ question: "q", context: {} });
  assert.match(req.systemInstruction.parts[0].text, /Reply in English unless/);
  assert.match(req.systemInstruction.parts[0].text, /never switch to Devanagari/);
});
