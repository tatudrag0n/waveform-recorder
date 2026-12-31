import { useEffect, useRef } from "react";
import { ROLE_LABELS, type Lane } from "../app/model";
import type { TrackRole } from "../types/studio";
import { Key, Slider } from "./ui";

export function LaneRow(props: {
  lane: Lane; index: number; selected: boolean; playhead: number; duration: number;
  onSelect: () => void;
  onChange: (patch: Partial<Lane>, label?: string) => void;
  onDelete: () => void;
  onOpenPitch: () => void;
}) {
  const { lane } = props;
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const clip = lane.clips[0];

  useEffect(() => {
    const canvas = canvasRef.current; if (!canvas || !clip) return;
    const dpr = window.devicePixelRatio || 1;
    const w = canvas.clientWidth, h = canvas.clientHeight;
    if (!w || !h) return;
    if (canvas.width !== w * dpr) { canvas.width = w * dpr; canvas.height = h * dpr; }
    const g = canvas.getContext("2d")!;
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, w, h);
    const dur = Math.max(4, props.duration * 1.05);
    const peaks = clip.waveformPeaks;
    const bins = peaks.length / 2;
    for (let i = 0; i < bins; i++) {
      const t = clip.startTime + (i / bins) * clip.totalDuration;
      const inTrim = t >= clip.startTime + clip.offset && t <= clip.startTime + clip.offset + clip.duration;
      g.fillStyle = inTrim ? lane.color : "rgba(255,255,255,.18)";
      g.globalAlpha = lane.mute ? 0.3 : 1;
      const v = Math.max(0.03, Math.abs(peaks[i * 2 + 1] ?? 0));
      g.fillRect((t / dur) * w, h / 2 - v * h * 0.46, Math.max(1, w / bins - 0.5), v * h * 0.92);
    }
    g.globalAlpha = 1;
    g.fillStyle = "#FFFFFF";
    g.fillRect((props.playhead / dur) * w - 1, 0, 2, h);
  });

  return (
    <div className={`lane ${lane.armed ? "armed" : ""} ${props.selected ? "selected" : ""}`}
      onClick={props.onSelect}>
      <div className="lane-head">
        <div className="lane-name">
          <span className="dot" style={{ background: lane.color }} />
          <input value={lane.name} aria-label="トラック名"
            onChange={(e) => props.onChange({ name: e.target.value })}
            onClick={(e) => e.stopPropagation()} />
        </div>
        <div className="lane-row">
          <Key small variant={lane.armed ? "rec-on" : "rec"} title="RECアーム（録音先）"
            onClick={() => props.onChange({ armed: !lane.armed })}>● REC</Key>
          <Key small variant={lane.mute ? "accent-on" : ""} title="ミュート"
            onClick={() => props.onChange({ mute: !lane.mute })}>M</Key>
          <Key small variant={lane.solo ? "accent-on" : ""} title="ソロ"
            onClick={() => props.onChange({ solo: !lane.solo })}>S</Key>
          <select value={lane.role} title="役割" aria-label="役割"
            onChange={(e) => props.onChange({ role: e.target.value as TrackRole })}
            onClick={(e) => e.stopPropagation()}>
            {(Object.keys(ROLE_LABELS) as TrackRole[]).map((r) =>
              <option key={r} value={r}>{ROLE_LABELS[r]}</option>)}
          </select>
        </div>
        <div className="lane-row">
          <Key small disabled={!clip} onClick={props.onOpenPitch} title="ピッチ編集を開く">ピッチ編集</Key>
          <Key small onClick={props.onDelete} title="レーン削除（Undo可）">削除</Key>
          {lane.takes.length > 0 && <span className="silk">テイク{lane.takes.length}</span>}
        </div>
      </div>
      <div className="lane-wave">
        {clip ? <canvas ref={canvasRef} />
          : <div className="lane-empty">{lane.armed ? "● RECで録音 / 伴奏を取り込み" : "空きレーン"}</div>}
      </div>
      <div className="lane-ctl" onClick={(e) => e.stopPropagation()}>
        <Slider label="VOL" value={lane.volumeDb} min={-40} max={6} step={0.1}
          format={(v) => `${v.toFixed(1)}dB`}
          onChange={(v) => props.onChange({ volumeDb: v })} />
        <Slider label="PAN" value={lane.pan} min={-1} max={1} step={0.01}
          format={(v) => (v === 0 ? "C" : v < 0 ? `L${Math.round(-v * 100)}` : `R${Math.round(v * 100)}`)}
          onChange={(v) => props.onChange({ pan: v })} />
      </div>
    </div>
  );
}
