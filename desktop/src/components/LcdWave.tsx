import { useEffect, useRef } from "react";
import { computeMinMaxPeaks } from "../dsp/pitchAnalysis";
import { projectDuration, type AppProject } from "../app/model";

/**
 * LCD overview: mixed peaks of all lanes, playhead, loop region,
 * selection (punch range) and trim handles of the selected lane.
 * Click = seek, drag = selection, drag edge handles = trim.
 */
export function LcdWave(props: {
  project: AppProject;
  playhead: number;
  selection: { start: number; end: number } | null;
  selectedLaneId: string | null;
  accent: string;
  onSeek: (sec: number) => void;
  onSelect: (sel: { start: number; end: number } | null) => void;
  onTrim: (laneId: string, startSec: number, endSec: number) => void;
}) {
  const ref = useRef<HTMLCanvasElement>(null);
  const drag = useRef<{ mode: "seek" | "sel" | "trimL" | "trimR"; startSec: number } | null>(null);
  const dur = Math.max(4, projectDuration(props.project) * 1.05);

  useEffect(() => {
    const canvas = ref.current; if (!canvas) return;
    const dpr = window.devicePixelRatio || 1;
    const w = canvas.clientWidth, h = canvas.clientHeight;
    if (canvas.width !== w * dpr) { canvas.width = w * dpr; canvas.height = h * dpr; }
    const g = canvas.getContext("2d")!;
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, w, h);
    const x = (sec: number) => (sec / dur) * w;
    // bar grid
    const beat = 60 / props.project.bpm;
    g.strokeStyle = "rgba(255,255,255,.09)"; g.lineWidth = 1;
    for (let t = 0; t < dur; t += beat * props.project.timeSig) {
      g.beginPath(); g.moveTo(x(t), 0); g.lineTo(x(t), h); g.stroke();
    }
    // loop region
    const loop = props.project.loop;
    if (loop.enabled && loop.endTime > loop.startTime) {
      g.fillStyle = "rgba(255,204,2,.13)";
      g.fillRect(x(loop.startTime), 0, x(loop.endTime) - x(loop.startTime), h);
    }
    // selection
    if (props.selection) {
      g.fillStyle = "rgba(255,90,90,.18)";
      g.fillRect(x(props.selection.start), 0, x(props.selection.end) - x(props.selection.start), h);
    }
    // peaks per lane, stacked translucent
    for (const lane of props.project.tracks) {
      const clip = lane.clips[0]; if (!clip) continue;
      const peaks = clip.waveformPeaks.length ? clip.waveformPeaks : computeMinMaxPeaks(clip.rawChannels, 1024);
      const bins = peaks.length / 2;
      g.fillStyle = lane.color;
      g.globalAlpha = lane.mute ? 0.25 : 0.85;
      for (let i = 0; i < bins; i++) {
        const t = clip.startTime + (i / bins) * clip.totalDuration;
        if (t < clip.startTime + clip.offset || t > clip.startTime + clip.offset + clip.duration) continue;
        const v = Math.max(0.03, Math.abs(peaks[i * 2 + 1]));
        g.fillRect(x(t), h / 2 - v * h * 0.46, Math.max(1, w / bins - 0.5), v * h * 0.92);
      }
      g.globalAlpha = 1;
    }
    // trim handles of selected lane
    const sel = props.project.tracks.find((t) => t.id === props.selectedLaneId);
    if (sel?.clips[0]) {
      const c = sel.clips[0];
      g.fillStyle = "#FFCC02";
      g.fillRect(x(c.startTime + c.offset) - 2, 0, 4, h);
      g.fillRect(x(c.startTime + c.offset + c.duration) - 2, 0, 4, h);
    }
    // playhead
    g.fillStyle = "#FFFFFF";
    g.fillRect(x(props.playhead) - 1, 0, 2, h);
  });

  const secAt = (e: React.PointerEvent) => {
    const r = ref.current!.getBoundingClientRect();
    return Math.max(0, Math.min(dur, ((e.clientX - r.left) / r.width) * dur));
  };
  const nearHandle = (sec: number): "trimL" | "trimR" | null => {
    const sel = props.project.tracks.find((t) => t.id === props.selectedLaneId);
    const c = sel?.clips[0]; if (!c) return null;
    const tol = dur * 0.012;
    if (Math.abs(sec - (c.startTime + c.offset)) < tol) return "trimL";
    if (Math.abs(sec - (c.startTime + c.offset + c.duration)) < tol) return "trimR";
    return null;
  };

  return (
    <canvas ref={ref} className="wave"
      onPointerDown={(e) => {
        (e.target as HTMLElement).setPointerCapture(e.pointerId);
        const sec = secAt(e);
        const handle = nearHandle(sec);
        drag.current = { mode: handle ?? "sel", startSec: sec };
        if (!handle) props.onSeek(sec);
      }}
      onPointerMove={(e) => {
        if (!drag.current) return;
        const sec = secAt(e);
        const d = drag.current;
        if (d.mode === "sel") {
          if (Math.abs(sec - d.startSec) > 0.05) {
            props.onSelect({ start: Math.min(d.startSec, sec), end: Math.max(d.startSec, sec) });
          }
        } else if (props.selectedLaneId) {
          const sel = props.project.tracks.find((t) => t.id === props.selectedLaneId);
          const c = sel?.clips[0]; if (!c) return;
          if (d.mode === "trimL") props.onTrim(sel.id, sec - c.startTime, c.offset + c.duration);
          else props.onTrim(sel.id, c.offset, sec - c.startTime);
        }
      }}
      onPointerUp={() => { drag.current = null; }}
      onDoubleClick={() => props.onSelect(null)}
    />
  );
}
