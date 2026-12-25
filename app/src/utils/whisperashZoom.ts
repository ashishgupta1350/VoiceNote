// Text size for the VoiceNote window on this computer: zooms everything (text, buttons, spacing).
// Kept in localStorage (this PC only, never synced). Electron's zoom stays in the window it is set on
// and resets when the page reloads, so the control panel applies it again each time it loads.

export const ZOOM_LEVELS = [0.8, 0.9, 1, 1.1, 1.25, 1.5, 1.75] as const;
export const DEFAULT_ZOOM = 1;

const KEY = "whisperashUiZoom";
const EVENT = "whisperash-ui-zoom";

/** The allowed level closest to `value`; the default for anything that isn't a number. */
export function normalizeZoom(value: unknown): number {
  const n = typeof value === "string" ? Number(value) : value;
  if (typeof n !== "number" || !Number.isFinite(n) || n <= 0) return DEFAULT_ZOOM;
  let best: number = DEFAULT_ZOOM;
  for (const level of ZOOM_LEVELS) if (Math.abs(level - n) < Math.abs(best - n)) best = level;
  return best;
}

/** One level bigger (1), smaller (-1) or back to 100% (0). Stops at the ends. */
export function stepZoom(current: number, direction: 1 | -1 | 0): number {
  if (direction === 0) return DEFAULT_ZOOM;
  const i = ZOOM_LEVELS.indexOf(normalizeZoom(current) as (typeof ZOOM_LEVELS)[number]);
  const next = Math.min(ZOOM_LEVELS.length - 1, Math.max(0, i + direction));
  return ZOOM_LEVELS[next];
}

/**
 * Ctrl (Cmd on a Mac) with plus / equals → 1, minus → -1, zero → 0; null for any other key.
 * Number-pad keys count too. Alt combinations are left alone (AltGr types characters).
 */
export function zoomShortcut(e: Pick<KeyboardEvent, "key" | "ctrlKey" | "metaKey" | "altKey">): 1 | -1 | 0 | null {
  if (!(e.ctrlKey || e.metaKey) || e.altKey) return null;
  if (e.key === "=" || e.key === "+") return 1;
  if (e.key === "-" || e.key === "_") return -1;
  if (e.key === "0") return 0;
  return null;
}

export function zoomLabel(level: number): string {
  return `${Math.round(level * 100)}%`;
}

export function readZoom(): number {
  try {
    return normalizeZoom(localStorage.getItem(KEY) ?? DEFAULT_ZOOM);
  } catch {
    return DEFAULT_ZOOM;
  }
}

/** Sizes this window. Only the control panel calls it, so the dictation pill keeps its size. */
export function applyZoom(level: number): void {
  try {
    const bridge = (window as unknown as { whisperash?: { setUiZoom?: (f: number) => Promise<boolean> } }).whisperash;
    void bridge?.setUiZoom?.(normalizeZoom(level))?.catch(() => {});
  } catch {
    // Outside Electron (tests, a browser preview): nothing to size.
  }
}

export function saveZoom(level: number): void {
  const value = normalizeZoom(level);
  try {
    localStorage.setItem(KEY, String(value));
  } catch {
    // Storage full or blocked: the window still changes for this session.
  }
  window.dispatchEvent(new CustomEvent(EVENT));
}

export function onZoomChange(callback: () => void): () => void {
  const onStorage = (e: StorageEvent) => {
    if (e.key === KEY) callback();
  };
  window.addEventListener(EVENT, callback);
  window.addEventListener("storage", onStorage);
  return () => {
    window.removeEventListener(EVENT, callback);
    window.removeEventListener("storage", onStorage);
  };
}
