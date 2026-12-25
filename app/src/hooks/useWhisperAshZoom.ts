import { useEffect } from "react";
import { applyZoom, onZoomChange, readZoom, saveZoom, stepZoom, zoomShortcut } from "../utils/whisperashZoom";

/**
 * The control panel's text size: applied on load (Electron drops it on reload), again whenever Settings
 * changes it, and stepped with Ctrl + plus / Ctrl + minus / Ctrl + 0. Mount it in the control panel only.
 */
export function useWhisperAshZoom(): void {
  useEffect(() => {
    applyZoom(readZoom());
    const stop = onZoomChange(() => applyZoom(readZoom()));
    const onKey = (e: KeyboardEvent) => {
      const direction = zoomShortcut(e);
      // A hotkey field that is recording keys gets Ctrl + minus as the shortcut itself.
      if (direction === null || e.defaultPrevented || document.querySelector("[data-capturing]")) return;
      e.preventDefault();
      saveZoom(stepZoom(readZoom(), direction));
    };
    window.addEventListener("keydown", onKey);
    return () => {
      stop();
      window.removeEventListener("keydown", onKey);
    };
  }, []);
}
