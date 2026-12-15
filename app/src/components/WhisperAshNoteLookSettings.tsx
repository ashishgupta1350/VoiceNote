import { useEffect, useState } from "react";
import { SettingsPanel, SettingsPanelRow, SectionHeader, SettingsRow } from "./ui/SettingsSection";
import { type NoteLook, onNoteLookChange, readNoteLook, saveNoteLook } from "../utils/whisperashNoteLook";

function Choice<T extends string>({ value, options, onPick }: {
  value: T; options: Array<[T, string]>; onPick: (v: T) => void;
}) {
  return (
    <div className="inline-flex items-center gap-px p-0.5 bg-muted/60 dark:bg-surface-2 rounded-md">
      {options.map(([v, label]) => (
        <button key={v} type="button" onClick={() => onPick(v)}
          className={`px-2.5 py-1 rounded-[5px] text-xs font-medium transition-colors duration-100 ${
            v === value ? "bg-background dark:bg-surface-raised text-foreground shadow-sm" : "text-muted-foreground hover:text-foreground"
          }`}>
          {label}
        </button>
      ))}
    </div>
  );
}

/** Settings → General → Notes: how notes read on this computer. */
export default function WhisperAshNoteLookSettings() {
  const [look, setLook] = useState<NoteLook>(readNoteLook);
  useEffect(() => onNoteLookChange(() => setLook(readNoteLook())), []);
  const set = (patch: Partial<NoteLook>) => { const next = { ...look, ...patch }; setLook(next); saveNoteLook(next); };
  return (
    <div>
      <SectionHeader title="Notes" description="How your notes look on this computer." />
      <SettingsPanel>
        <SettingsPanelRow>
          <SettingsRow label="Font" description="Sans is clean and modern (the default), Serif reads like a book, Mono like code.">
            <Choice value={look.font} onPick={(font) => set({ font })}
              options={[["sans", "Sans"], ["serif", "Serif"], ["mono", "Mono"]]} />
          </SettingsRow>
        </SettingsPanelRow>
        <SettingsPanelRow>
          <SettingsRow label="Text size">
            <Choice value={look.size} onPick={(size) => set({ size })}
              options={[["small", "Small"], ["medium", "Medium"], ["large", "Large"]]} />
          </SettingsRow>
        </SettingsPanelRow>
        <SettingsPanelRow>
          <SettingsRow label="Line spacing">
            <Choice value={look.spacing} onPick={(spacing) => set({ spacing })}
              options={[["compact", "Compact"], ["normal", "Normal"], ["relaxed", "Relaxed"]]} />
          </SettingsRow>
        </SettingsPanelRow>
        <SettingsPanelRow>
          <SettingsRow label="Page width">
            <Choice value={look.width} onPick={(width) => set({ width })}
              options={[["narrow", "Narrow"], ["wide", "Wide"]]} />
          </SettingsRow>
        </SettingsPanelRow>
      </SettingsPanel>
    </div>
  );
}
