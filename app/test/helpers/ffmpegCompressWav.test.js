const test = require("node:test");
const assert = require("node:assert/strict");
const { compressWavToOpus } = require("../../src/helpers/ffmpegUtils");

test("a 25 s WAV piece becomes a much smaller Ogg/Opus file", async () => {
  const { encodeWav } = await import("../../src/utils/audioChunks.js");
  const rate = 16000;
  const samples = Float32Array.from(
    { length: 25 * rate },
    (_, i) => 0.3 * Math.sin((2 * Math.PI * 220 * i) / rate) * Math.sin(i / 3000)
  );
  const wav = encodeWav(samples, rate);
  const opus = await compressWavToOpus(Buffer.from(wav));
  assert.equal(opus.subarray(0, 4).toString(), "OggS");
  assert.ok(opus.length * 7 < wav.byteLength, `${wav.byteLength} -> ${opus.length}`);
});

test("audio that cannot be read is an error, not an empty file", async () => {
  await assert.rejects(compressWavToOpus(Buffer.from("not audio")));
});
