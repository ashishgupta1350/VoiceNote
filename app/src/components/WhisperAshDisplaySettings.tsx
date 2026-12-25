import { useEffect, useState } from "react";
import { SettingsPanel, SettingsPanelRow, SectionHeader, SettingsRow } from "./ui/SettingsSection";
import { ZOOM_LEVELS, DEFAULT_ZOOM, onZoomChange, readZoom, saveZoom, zoomLabel } from "../utils/whisperashZoom";

/** Settings → Preferences → Display: how big everything in the VoiceNote window looks on this PC. */
export default function WhisperAshDisplaySettings() {
  const [zoom, setZoom] = useState<number>(readZoom);
  useEffect(() => onZoomChange(() => setZoom(readZoom())), []);
  const pick = (level: number) => {
    setZoom(level);
    saveZoom(level);
  };
  return (
    <div>
      <SectionHeader title="Display" description="How big VoiceNote looks on this computer. Your phone and other PCs keep their own size." />
      <SettingsPanel>
        <SettingsPanelRow>
          <SettingsRow
            label="Text size"
            description="Makes text, buttons and spacing bigger or smaller. Shortcuts: Ctrl + plus, Ctrl + minus, Ctrl + 0 for 100%."
          >
            <div
              role="radiogroup"
              aria-label="Text size"
              className="inline-flex flex-wrap items-center gap-px p-0.5 bg-muted/60 dark:bg-surface-2 rounded-md"
            >
              {ZOOM_LEVELS.map((level) => (
                <button
                  key={level}
                  type="button"
                  role="radio"
                  aria-checked={level === zoom}
                  onClick={() => pick(level)}
                  title={level === DEFAULT_ZOOM ? "Default size" : undefined}
                  className={`px-2 py-1 rounded-[5px] text-xs font-medium tabular-nums transition-colors duration-100 ${
                    level === zoom
                      ? "bg-background dark:bg-surface-raised text-foreground shadow-sm"
                      : "text-muted-foreground hover:text-foreground"
                  }`}
                >
                  {zoomLabel(level)}
                </button>
              ))}
            </div>
          </SettingsRow>
        </SettingsPanelRow>
      </SettingsPanel>
    </div>
  );
}
