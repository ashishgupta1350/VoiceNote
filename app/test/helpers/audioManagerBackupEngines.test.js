const test = require("node:test");
const assert = require("node:assert/strict");
const { loadAudioManager } = require("./harness/audioManager");

const AUDIO = new Blob(["recording"], { type: "audio/webm" });

async function setup(t, { gemini, deepgram, deepgramKey = "dk" }) {
  const { window, createManager } = await loadAudioManager(t, {
    cachePrefix: "openwhispr-backup-engines-test-",
    settingsKey: "__backupEngineSettings",
    settings: {
      useLocalWhisper: false,
      cloudTranscriptionMode: "byok",
      cloudTranscriptionProvider: "groq",
      cloudTranscriptionModel: "whisper-large-v3",
      allowLocalFallback: false,
    },
  });
  const calls = [];
  window.electronAPI = {
    getGeminiKey: async () => "gk",
    getDeepgramKey: async () => deepgramKey,
    proxyGeminiTranscription: async () => (calls.push("gemini"), gemini()),
    proxyDeepgramTranscription: async (data) => (calls.push("deepgram"), deepgram(data)),
  };
  const manager = createManager({
    isProcessing: true,
    _processingCancellationGeneration: 0,
    _streamingCancellationGeneration: 0,
    _streamingStopPromise: null,
    _activeTranscriptionAbortController: null,
    _localSpeechGateState: null,
    _whisperAshGeminiEngineReady: async () => false,
    getEffectiveSttLanguage: () => "auto",
    getTranscriptionModel: () => "whisper-large-v3",
    getAPIKey: async () => "test-key",
    getTranscriptionEndpoint: () => "https://api.groq.com/openai/v1/audio/transcriptions",
    getWhisperPrompt: () => null,
    getKeyterms: () => [],
    isDictionaryEcho: () => false,
    processTranscription: async (text) => text,
    isReasoningAvailable: async () => false,
    onStateChange() {},
  });
  return { manager, calls };
}

const groqReplies = (t, status, body) => {
  const mock = t.mock.method(globalThis, "fetch", async () => new Response(JSON.stringify(body), { status }));
  return mock;
};
const limited = { error: { message: "Rate limit reached" } };

test("Groq working: no backup is used", async (t) => {
  const { manager, calls } = await setup(t, { gemini: () => ({ text: "g" }), deepgram: () => ({ text: "d" }) });
  groqReplies(t, 200, { text: "from groq" });
  assert.equal((await manager.processWithOpenAIAPI(AUDIO)).text, "from groq");
  assert.deepEqual(calls, []);
});

test("Groq limited: Gemini answers and Deepgram is left alone", async (t) => {
  const { manager, calls } = await setup(t, { gemini: () => ({ text: "from gemini" }), deepgram: () => ({ text: "d" }) });
  groqReplies(t, 429, limited);
  const result = await manager.processWithOpenAIAPI(AUDIO);
  assert.equal(result.text, "from gemini");
  assert.equal(result.source, "gemini-backup");
  assert.deepEqual(calls, ["gemini"]);
});

for (const [name, gemini] of [
  ["returns an error", () => ({ error: "quota" })],
  ["throws", () => { throw new Error("network"); }],
  ["hears nothing", () => ({ text: "" })],
]) {
  test(`Groq limited and Gemini ${name}: Deepgram answers`, async (t) => {
    const { manager, calls } = await setup(t, {
      gemini,
      deepgram: (data) => {
        assert.equal(data.contentType, "audio/webm");
        return { text: "from deepgram" };
      },
    });
    groqReplies(t, 429, limited);
    const result = await manager.processWithOpenAIAPI(AUDIO);
    assert.equal(result.text, "from deepgram");
    assert.equal(result.source, "deepgram-backup");
    assert.deepEqual(calls, ["gemini", "deepgram"]);
  });
}

test("all three fail: Groq's error is reported", async (t) => {
  const { manager } = await setup(t, { gemini: () => ({ error: "x" }), deepgram: () => ({ error: "y" }) });
  groqReplies(t, 429, limited);
  await assert.rejects(manager.processWithOpenAIAPI(AUDIO), (e) => e.name !== "AbortError");
});

const hang = (_url, init) =>
  new Promise((_, reject) =>
    init.signal.addEventListener("abort", () => reject(new DOMException("Aborted", "AbortError")))
  );
// Fires only the request time limit (10 s and up) at once.
const skipTimeLimit = (t) => {
  const real = globalThis.setTimeout;
  t.mock.method(globalThis, "setTimeout", (fn, ms, ...rest) => real(fn, ms >= 10000 && ms < 20000 ? 5 : ms, ...rest));
};

test("Groq hanging: the time limit moves on to the backup", async (t) => {
  const { manager, calls } = await setup(t, { gemini: () => ({ text: "from gemini" }), deepgram: () => ({}) });
  t.mock.method(globalThis, "fetch", hang);
  skipTimeLimit(t);
  assert.equal((await manager.processWithOpenAIAPI(AUDIO)).source, "gemini-backup");
  assert.deepEqual(calls, ["gemini"]);
});

test("the user's own cancel does not start a backup", async (t) => {
  const { manager, calls } = await setup(t, { gemini: () => ({ text: "g" }), deepgram: () => ({ text: "d" }) });
  t.mock.method(globalThis, "fetch", (url, init) => {
    queueMicrotask(() => manager._activeTranscriptionAbortController.abort());
    return hang(url, init);
  });
  await assert.rejects(manager.processWithOpenAIAPI(AUDIO), { name: "AbortError" });
  assert.deepEqual(calls, []);
});

test("a long recording refused by Groq goes to the backup without more uploads to Groq", async (t) => {
  const { manager, calls } = await setup(t, { gemini: () => ({ text: "from gemini" }), deepgram: () => ({}) });
  const fetchMock = groqReplies(t, 429, limited);
  const pcm = new Float32Array(60 * 16000).fill(0.1);
  const original = [globalThis.AudioContext, globalThis.OfflineAudioContext];
  globalThis.AudioContext = class {
    decodeAudioData = async () => ({ duration: 60 });
    close = async () => {};
  };
  globalThis.OfflineAudioContext = class {
    createBufferSource = () => ({ connect() {}, start() {} });
    startRendering = async () => ({ getChannelData: () => pcm });
  };
  t.after(() => ([globalThis.AudioContext, globalThis.OfflineAudioContext] = original));
  const result = await manager.processWithOpenAIAPI(AUDIO, { durationSeconds: 60 });
  assert.equal(result.source, "gemini-backup");
  assert.deepEqual(calls, ["gemini"]);
  assert.ok(fetchMock.mock.callCount() <= 3, `one try per piece, got ${fetchMock.mock.callCount()}`);
});
