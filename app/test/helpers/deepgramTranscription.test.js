const test = require("node:test");
const assert = require("node:assert/strict");
const { transcribeWithDeepgram } = require("../../src/helpers/deepgramTranscription");

const reply = (status, body) => async () => new Response(JSON.stringify(body), { status });

test("posts the raw audio to Nova-3 multi with the key header and returns the transcript", async () => {
  let call;
  const result = await transcribeWithDeepgram(
    { audioBuffer: Buffer.from("audio"), contentType: "audio/webm", keyterms: ["WhisperAsh"], apiKey: " k " },
    async (url, init) => {
      call = { url: new URL(url), init };
      return new Response(
        JSON.stringify({ results: { channels: [{ alternatives: [{ transcript: "haan theek hai" }] }] } })
      );
    }
  );
  assert.equal(result.text, "haan theek hai");
  assert.equal(call.url.origin + call.url.pathname, "https://api.deepgram.com/v1/listen");
  assert.equal(call.url.searchParams.get("model"), "nova-3");
  assert.equal(call.url.searchParams.get("language"), "multi");
  assert.deepEqual(call.url.searchParams.getAll("keyterm"), ["WhisperAsh"]);
  assert.deepEqual(call.init.headers, { Authorization: "Token k", "Content-Type": "audio/webm" });
  assert.equal(call.init.body.toString(), "audio");
});

test("a refused key or a missing key is an error, silence is empty text", async () => {
  const args = { audioBuffer: Buffer.from("audio"), apiKey: "k" };
  await assert.rejects(transcribeWithDeepgram(args, reply(401, { err_msg: "bad key" })));
  await assert.rejects(transcribeWithDeepgram({ ...args, apiKey: "" }, reply(200, {})));
  assert.equal((await transcribeWithDeepgram(args, reply(200, { results: {} }))).text, "");
});
