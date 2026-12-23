// WhisperAsh: how long one speech request may take before the next engine is tried.
// Grows with the upload, so a slow connection (down to about 8 KB/s) is not mistaken for an outage.
const BASE_MS = 10000;
const MIN_BYTES_PER_MS = 8;

export function uploadTimeoutMs(bytes) {
  return BASE_MS + Math.ceil((Number(bytes) || 0) / MIN_BYTES_PER_MS);
}
