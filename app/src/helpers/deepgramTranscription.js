const { net } = require("electron");
const debugLogger = require("./debugLogger");
const {
  PROVIDER_ERROR_CODES,
  providerHttpError,
  providerError,
  redactProviderBody,
} = require("./providerHttpErrors");

// WhisperAsh: last dictation backup, after Groq and Gemini. Nova-3 "multi" handles Hindi + English.
const DEEPGRAM_LISTEN_URL = "https://api.deepgram.com/v1/listen";
const DEEPGRAM_MODEL = "nova-3";
const MAX_KEYTERMS = 50;

async function transcribeWithDeepgram(
  { audioBuffer, contentType = "audio/webm", keyterms, apiKey, signal },
  fetchImpl
) {
  if (!apiKey?.trim()) {
    throw providerError(PROVIDER_ERROR_CODES.KEY_MISSING, {
      provider: "Deepgram",
      surface: "transcription",
    });
  }
  const query = new URLSearchParams({
    model: DEEPGRAM_MODEL,
    language: "multi",
    smart_format: "true",
    punctuate: "true",
  });
  for (const term of (keyterms || []).slice(0, MAX_KEYTERMS)) query.append("keyterm", term);

  const doFetch = fetchImpl || ((url, init) => net.fetch(url, init));
  const response = await doFetch(`${DEEPGRAM_LISTEN_URL}?${query}`, {
    method: "POST",
    headers: { Authorization: `Token ${apiKey.trim()}`, "Content-Type": contentType },
    body: Buffer.isBuffer(audioBuffer) ? audioBuffer : Buffer.from(audioBuffer),
    ...(signal ? { signal } : {}),
  });
  if (!response.ok) {
    const errorText = await response.text().catch(() => "");
    debugLogger.warn("Deepgram transcription failed", {
      status: response.status,
      body: redactProviderBody(errorText),
    });
    throw providerHttpError({
      provider: "Deepgram",
      model: DEEPGRAM_MODEL,
      status: response.status,
      body: errorText,
      headers: response.headers,
      surface: "transcription",
    });
  }
  const data = await response.json();
  const text = data?.results?.channels?.[0]?.alternatives?.[0]?.transcript || "";
  return { text, model: DEEPGRAM_MODEL };
}

module.exports = { transcribeWithDeepgram };
