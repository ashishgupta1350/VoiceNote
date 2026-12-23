const test = require("node:test");
const assert = require("node:assert/strict");
const { loadAudioManager } = require("./harness/audioManager");

const ALWAYS = 604800;

async function setup(t) {
  const { window, createManager } = await loadAudioManager(t, {
    cachePrefix: "openwhispr-gemini-live-test-",
    settingsKey: "__geminiLiveSettings",
    settings: { useLocalWhisper: false, cloudTranscriptionMode: "byok", cloudTranscriptionProvider: "groq" },
  });
  return { window, createManager };
}

test("Gemini Live runs beside the recording and is used only when nothing is missing", async (t) => {
  const { window, createManager } = await setup(t);
  const frame = Int16Array.of(1, 2, 3, 4);
  const run = async ({ stop, start = { success: true }, captured = true, manager = {}, seconds = 1 }) => {
    const log = [];
    window.electronAPI = {
      getGeminiKey: async () => "gk",
      proxyGeminiTranscription: async () => ({}),
      geminiStreamingStart: async (o) => (log.push(["start", o.model]), start),
      geminiStreamingSend: (b) => log.push(["send", b.byteLength]),
      geminiStreamingStop: async () => (log.push(["stop"]), stop),
    };
    const m = createManager({
      _batchPcmTap: { forward: (cb) => { for (let i = 0; i < seconds; i++) cb(frame); }, close() {} },
      getKeyterms: () => [],
      ...manager,
    });
    m._startGeminiLive();
    const live = m._geminiLive;
    return { log, m, text: live ? await m._finishGeminiLive(live, captured) : undefined };
  };
  const ok = { success: true, complete: true, audioBytesSent: 8, text: " hello " };

  const good = await run({ stop: ok });
  assert.equal(good.text, "hello");
  assert.deepEqual(good.log, [["start", "gemini-transcribe-live-1"], ["send", 8], ["stop"]]);

  assert.equal((await run({ stop: { ...ok, audioBytesSent: 4 } })).text, null, "lost audio");
  assert.equal((await run({ stop: { ...ok, complete: false } })).text, null, "final text never came");
  assert.equal((await run({ stop: ok, captured: false })).text, null, "capture had a gap");
  assert.equal((await run({ stop: ok, start: { success: false } })).text, null, "did not connect");
  assert.equal((await run({ stop: ok, manager: { translationRequested: true } })).text, undefined);
  assert.equal((await run({ stop: ok, manager: { preciseDictationRequested: true } })).text, undefined);

  // A cancelled dictation closes its session.
  const cancelled = await run({ stop: ok });
  cancelled.log.length = 0;
  cancelled.m._batchPcmTap = { forward() {}, close() {} };
  cancelled.m._startGeminiLive();
  cancelled.m._closeBatchPcmTap();
  await cancelled.m._geminiLiveClosing;
  assert.equal(cancelled.m._geminiLive, null);
});

test("the live text is pasted without another request; if it failed, Groq is next", async (t) => {
  const { window, createManager } = await setup(t);
  const calls = [];
  window.electronAPI = {
    getGeminiKey: async () => "gk",
    proxyGeminiTranscription: async () => (calls.push("gemini file"), { text: "slow" }),
  };
  t.mock.method(globalThis, "fetch", async () => {
    calls.push("groq");
    return new Response(JSON.stringify({ text: "from groq" }), { status: 200 });
  });
  const manager = createManager({
    _processingCancellationGeneration: 0,
    _activeTranscriptionAbortController: null,
    getEffectiveSttLanguage: () => "auto",
    getTranscriptionModel: () => "whisper-large-v3",
    getAPIKey: async () => "k",
    getTranscriptionEndpoint: () => "https://api.groq.com/openai/v1/audio/transcriptions",
    getWhisperPrompt: () => null,
    getKeyterms: () => [],
    isDictionaryEcho: () => false,
    processTranscription: async (text) => text,
    isReasoningAvailable: async () => false,
  });
  const audio = new Blob(["recording"], { type: "audio/webm" });
  const live = await manager.processWithOpenAIAPI(audio, { geminiLive: { text: "live text", ms: 500 } });
  assert.equal(live.text, "live text");
  assert.ok(live.timings.transcriptionProcessingDurationMs >= 500);
  assert.deepEqual(calls, []);
  const failed = await manager.processWithOpenAIAPI(audio, { geminiLive: { text: null, ms: 0 } });
  assert.equal(failed.text, "from groq");
  assert.deepEqual(calls, ["groq"]);
});

test("Always keeps the mic open, releases it when nobody is there, and backs off on failure", async (t) => {
  const { window, createManager } = await setup(t);
  let idle = 0;
  window.electronAPI = { getSystemIdleSeconds: async () => idle };
  const hold = { ready: false, active: false, drops: 0, drop() { this.drops++; this.ready = false; } };
  let opens = 0;
  let fail = false;
  const make = (seconds) =>
    createManager({
      _micHoldSeconds: seconds,
      micStreamHold: hold,
      isRecordingAllowedByPolicy: () => true,
      getAudioConstraints: async () => ({ audio: true }),
      _acquireCaptureStream: async () => {
        opens++;
        if (fail) throw new Error("no mic");
        hold.ready = true;
        return { getTracks: () => [{ stop() {} }] };
      },
    });
  await make(900)._checkMicReady();
  assert.equal(opens, 0, "15 minutes: opened only by a dictation");
  const manager = make(ALWAYS);
  await manager._checkMicReady();
  await manager._checkMicReady();
  assert.equal(opens, 1);
  idle = 601;
  await manager._checkMicReady();
  assert.equal(hold.drops, 1);
  manager.isRecording = true;
  await manager._checkMicReady();
  assert.equal(hold.drops, 1, "never during a recording");
  manager.isRecording = false;
  idle = 0;
  fail = true;
  await manager._checkMicReady();
  await manager._checkMicReady();
  assert.equal(opens, 2, "one failed try, then a pause");
});
