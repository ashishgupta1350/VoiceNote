// WhisperAsh Diaries "Add more": speak more into a finished diary entry. Recording works as for
// a new entry (Pause / Resume / Finish / Cancel, module-level recorder in
// utils/whisperashMeetingRecorder.ts); on Finish the main process transcribes only the new audio,
// adds it after the entry's transcript with times that continue from where it ended, and writes
// the summary and title again from the whole transcript (src/helpers/whisperashMeetings.js).
import { Button } from "./ui/button";
import { Loader2, Mic } from "./icons";
import { useSettingsStore } from "../stores/settingsStore";
import type { WhisperAshMeetingDetail } from "../utils/whisperashSettingsSync";
import {
  cancelMeeting,
  pauseMeeting,
  resumeMeeting,
  startMeeting,
  stopMeeting,
  useRecorder,
} from "../utils/whisperashMeetingRecorder";

function clock(ms: number) {
  const s = Math.floor(ms / 1000);
  const pad = (n: number) => String(n).padStart(2, "0");
  const h = Math.floor(s / 3600);
  return h ? `${h}:${pad(Math.floor((s % 3600) / 60))}:${pad(s % 60)}` : `${pad(Math.floor(s / 60))}:${pad(s % 60)}`;
}

/** Shown under a diary entry's date line: the Add more button, or its recorder while it records. */
export function DiaryAddMore({ entry, busy }: { entry: WhisperAshMeetingDetail; busy: boolean }) {
  const rec = useRecorder();
  const micId = useSettingsStore((s) => s.selectedMicDeviceId);

  if (rec.addingTo === entry.id && rec.phase !== "idle") {
    const paused = rec.phase === "paused";
    const stopping = rec.phase === "stopping";
    return (
      <div className="mt-4 flex flex-wrap items-center gap-x-5 gap-y-3 rounded-xl border border-red-500/30 bg-red-500/5 px-4 py-3">
        <div className="flex items-center gap-2 text-sm font-medium">
          {stopping ? (
            <Loader2 size={14} className="animate-spin" />
          ) : (
            <span className={`size-2.5 rounded-full ${paused ? "bg-amber-500" : "animate-pulse bg-red-500"}`} />
          )}
          {stopping ? "Saving…" : rec.phase === "starting" ? "Starting…" : paused ? "Paused" : "Adding more"}
        </div>
        <div className="text-2xl font-semibold tabular-nums">{clock(rec.elapsedMs)}</div>
        <div className="h-1.5 w-28 overflow-hidden rounded-full bg-muted">
          <div
            className="h-full bg-emerald-500 transition-[width] duration-200"
            style={{ width: `${Math.round((paused ? 0 : rec.level) * 100)}%` }}
          />
        </div>
        <div className="ms-auto flex gap-2">
          {paused ? (
            <Button size="sm" variant="outline" onClick={resumeMeeting}>
              Resume
            </Button>
          ) : (
            <Button size="sm" variant="outline" disabled={rec.phase !== "recording"} onClick={pauseMeeting}>
              Pause
            </Button>
          )}
          <Button size="sm" disabled={stopping || rec.phase === "starting"} onClick={() => void stopMeeting()}>
            Finish
          </Button>
          <Button
            size="sm"
            variant="ghost"
            disabled={stopping}
            onClick={() => {
              if (window.confirm("Throw away what you just recorded? The entry stays as it was.")) void cancelMeeting();
            }}
          >
            Cancel
          </Button>
        </div>
      </div>
    );
  }

  const otherRecording = rec.phase !== "idle";
  const canAdd = entry.status === "done" && !busy && !otherRecording;
  const hint = otherRecording
    ? "Finish the recording that is running first."
    : entry.status === "failed"
      ? "Retry this entry before adding to it."
      : "Speak more into this entry. Pause and resume as you like; on Finish only the new part is transcribed, then the entry and title are written again.";
  return (
    <div className="mt-4 space-y-1.5">
      <div className="flex flex-wrap items-center gap-3">
        <Button size="sm" disabled={!canAdd} onClick={() => void startMeeting(micId || "", "diaries", entry.id)}>
          <Mic size={14} /> Add more
        </Button>
        <span className="text-xs text-muted-foreground">{hint}</span>
      </div>
      {rec.error && rec.kind === "diaries" && !otherRecording ? (
        <div className="text-xs text-red-500">{rec.error}</div>
      ) : null}
    </div>
  );
}
