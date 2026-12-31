import { useEffect, useMemo, useRef, useState } from "react";
import { ensureAnalysis } from "../app/engine";
import type { Lane } from "../app/model";
import { alignBlobsToGuide } from "../dsp/timing";
import { detectKeyAndScale, NOTE_NAMES, SCALE_LABELS, snapMidiToScale } from "../dsp/musicTheory";
import type { PitchBlob, ScaleType } from "../types/studio";
import { Key, Slider } from "./ui";

const SCALES: ScaleType[] = ["major", "minor", "harmonicMinor", "majorPentatonic", "minorPentatonic", "hirajoshi", "chromatic"];

/**
 * Full-screen pitch editor: note blobs over the analysis pitch line.
 * Drag blob vertically = semitone move (snaps to scale), Alt+drag =
 * timing shift, wheel = zoom, drag background = pan, double-click blob =
 * reset to raw. Auto-correct / key detection / harmony / guide align here.
 */
export function PitchEditor(props: {
  lane: Lane;
  guideLane: Lane | null;
  playhead: number;
  onChange: (lane: Lane, label?: string) => void;
  onHarmony: (preset: string, chord?: string) => void;
  onClose: () => void;
  notify: (msg: string) => void;
}) {
  const { lane } = props;
  const clip = lane.clips[0];
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const [view, setView] = useState({ startSec: 0, pxPerSec: 90, topMidi: 84, pxPerSemi: 13 });
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [chord, setChord] = useState("");
  const drag = useRef<{ mode: "blob" | "pan" | "timing"; id?: string; x: number; y: number; orig: PitchBlob | null; viewStart: number } | null>(null);

  const analysis = useMemo(() => (clip ? ensureAnalysis(clip, lane) : null), [clip, lane]);
  useEffect(() => {
    if (clip && clip.blobs.length) {
      const midis = clip.blobs.map((b) => b.rawMidi);
      const top = Math.ceil(Math.max(...midis)) + 3;
      const range = Math.max(14, top - Math.floor(Math.min(...midis)) + 3);
      const pxPerSemi = Math.max(11, Math.min(30, (window.innerHeight * 0.6) / range));
      setView((v) => ({ ...v, topMidi: top, pxPerSemi, pxPerSec: Math.max(40, 1100 / Math.max(4, clip.duration)) }));
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [clip?.id]);

  useEffect(() => {
    const canvas = canvasRef.current; if (!canvas || !clip || !analysis) return;
    const dpr = window.devicePixelRatio || 1;
    const w = canvas.clientWidth, h = canvas.clientHeight;
    if (!w || !h) return;
    if (canvas.width !== w * dpr) { canvas.width = w * dpr; canvas.height = h * dpr; }
    const g = canvas.getContext("2d")!;
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.fillStyle = "#141417"; g.fillRect(0, 0, w, h);
    const x = (sec: number) => (sec - view.startSec) * view.pxPerSec;
    const y = (midi: number) => (view.topMidi - midi) * view.pxPerSemi;
    // semitone rows; scale rows tinted, C rows labelled
    const bottomMidi = view.topMidi - h / view.pxPerSemi;
    for (let m = Math.floor(bottomMidi); m <= view.topMidi; m++) {
      const inScale = snapMidiToScale(m, lane.pitch.keyRoot, lane.pitch.scale, lane.pitch.customNotes) === m;
      g.fillStyle = m % 12 === 0 ? "rgba(255,255,255,.10)" : inScale ? "rgba(167,139,250,.07)" : "rgba(255,255,255,.015)";
      g.fillRect(0, y(m + 0.5), w, view.pxPerSemi);
      if (m % 12 === 0) {
        g.fillStyle = "#A3A3AB"; g.font = "10px monospace";
        g.fillText(`C${Math.floor(m / 12) - 1}`, 4, y(m) + 3);
      }
    }
    // analysis pitch line
    g.strokeStyle = "rgba(255,255,255,.45)"; g.lineWidth = 1.4; g.beginPath();
    let pen = false;
    for (const f of analysis.frames) {
      if (!f.voiced || f.midi <= 0) { pen = false; continue; }
      const px = x(f.time), py = y(f.midi);
      if (px < -20 || px > w + 20) continue;
      if (!pen) { g.moveTo(px, py); pen = true; } else g.lineTo(px, py);
    }
    g.stroke();
    // blobs
    for (const b of clip.blobs) {
      const bx = x(b.startTime + (b.timingShiftSec ?? 0));
      const bw = Math.max(8, (b.endTime - b.startTime) * (b.timingStretch ?? 1) * view.pxPerSec);
      const by = y(b.targetMidi);
      const sel = b.id === selectedId;
      g.fillStyle = sel ? "#FFCC02" : lane.color;
      g.globalAlpha = 0.92;
      g.beginPath();
      g.roundRect(bx, by - view.pxPerSemi * 0.42, bw, view.pxPerSemi * 0.84, 4);
      g.fill();
      g.globalAlpha = 1;
      if (Math.abs(b.targetMidi - b.rawMidi) > 0.45) {
        g.fillStyle = "rgba(255,255,255,.75)"; g.font = "9px monospace";
        g.fillText(`${b.targetMidi > b.rawMidi ? "+" : ""}${Math.round(b.targetMidi - b.rawMidi)}`, bx + 3, by + 3);
      }
    }
    // playhead
    g.fillStyle = "#FFFFFF";
    g.fillRect(x(props.playhead) - 1, 0, 2, h);
  });

  if (!clip || !analysis) {
    return (
      <div className="pitch-screen">
        <div className="pitch-bar"><strong>ピッチ編集</strong>
          <span className="note">音声のあるトラックを選んでください</span>
          <Key onClick={props.onClose}>戻る</Key></div>
      </div>
    );
  }

  const patchPitch = (patch: Partial<Lane["pitch"]>, label?: string) =>
    props.onChange({ ...lane, pitch: { ...lane.pitch, ...patch } }, label);
  const patchBlobs = (blobs: PitchBlob[], label: string) => {
    const nextClip = { ...clip, blobs, processedChannels: null };
    props.onChange({ ...lane, clips: [nextClip] }, label);
  };
  const autoCorrect = () => {
    const key = detectKeyAndScale(analysis.frames, clip.blobs);
    const blobs = clip.blobs.map((b) => ({
      ...b, targetMidi: snapMidiToScale(b.rawMidi, key.keyRoot, key.scale, lane.pitch.customNotes),
    }));
    props.onChange({
      ...lane,
      pitch: { ...lane.pitch, enabled: true, bypass: false, keyRoot: key.keyRoot, scale: key.scale },
      clips: [{ ...clip, blobs, processedChannels: null }],
    }, "自動補正");
    props.notify(`キー判定 ${NOTE_NAMES[key.keyRoot]} ${SCALE_LABELS[key.scale]}（信頼度${Math.round(key.confidence * 100)}%）で補正しました`);
  };
  const guideAlign = () => {
    const guideClip = props.guideLane?.clips[0];
    if (!props.guideLane || !guideClip) { props.notify("ガイドにできる他トラックがありません"); return; }
    ensureAnalysis(guideClip, props.guideLane);
    const result = alignBlobsToGuide(clip.blobs, guideClip.blobs, { strength: 0.85 });
    patchBlobs(result.blobs, "ガイド整列");
    props.notify(`ガイド「${props.guideLane.name}」へ${result.matched}音を整列しました`);
  };

  const blobAt = (px: number, py: number): PitchBlob | null => {
    for (const b of [...clip.blobs].reverse()) {
      const bx = (b.startTime + (b.timingShiftSec ?? 0) - view.startSec) * view.pxPerSec;
      const bw = Math.max(8, (b.endTime - b.startTime) * view.pxPerSec);
      const by = (view.topMidi - b.targetMidi) * view.pxPerSemi;
      if (px >= bx && px <= bx + bw && Math.abs(py - by) <= view.pxPerSemi * 0.6) return b;
    }
    return null;
  };

  return (
    <div className="pitch-screen">
      <div className="pitch-bar">
        <strong style={{ fontSize: 15 }}>ピッチ編集 — {lane.name}</strong>
        <Key variant={lane.pitch.enabled && !lane.pitch.bypass ? "accent-on" : ""}
          onClick={() => patchPitch({ enabled: true, bypass: !lane.pitch.bypass }, "補正ON/OFF")}>
          補正{lane.pitch.enabled && !lane.pitch.bypass ? "ON" : "OFF"}
        </Key>
        <Key variant="primary" onClick={autoCorrect}>自動補正（キー判定）</Key>
        <select value={lane.pitch.keyRoot} aria-label="キー"
          onChange={(e) => patchPitch({ keyRoot: Number(e.target.value) })}>
          {NOTE_NAMES.map((n, i) => <option key={n} value={i}>{n}</option>)}
        </select>
        <select value={lane.pitch.scale} aria-label="スケール"
          onChange={(e) => patchPitch({ scale: e.target.value as ScaleType })}>
          {SCALES.map((s) => <option key={s} value={s}>{SCALE_LABELS[s]}</option>)}
        </select>
        <Slider label="強さ" value={lane.pitch.correction} min={0} max={1}
          format={(v) => `${Math.round(v * 100)}%`}
          onChange={(v) => patchPitch({ correction: v, enabled: true })} />
        <Slider label="Flex" value={lane.pitch.flexTune ?? 0} min={0} max={1}
          format={(v) => `${Math.round(v * 100)}%`}
          onChange={(v) => patchPitch({ flexTune: v })} />
        <span style={{ flex: 1 }} />
        <Key onClick={guideAlign} title="他トラックの音符タイミングへ寄せる">ガイド整列</Key>
        <Key onClick={props.onClose}>スタジオへ戻る</Key>
      </div>
      <div className="pitch-canvas-wrap">
        <canvas ref={canvasRef}
          onWheel={(e) => {
            const r = canvasRef.current!.getBoundingClientRect();
            const px = e.clientX - r.left;
            const secAtCursor = view.startSec + px / view.pxPerSec;
            const next = Math.max(12, Math.min(600, view.pxPerSec * (e.deltaY < 0 ? 1.18 : 0.85)));
            setView({ ...view, pxPerSec: next, startSec: Math.max(0, secAtCursor - px / next) });
          }}
          onPointerDown={(e) => {
            (e.target as HTMLElement).setPointerCapture(e.pointerId);
            const r = canvasRef.current!.getBoundingClientRect();
            const px = e.clientX - r.left, py = e.clientY - r.top;
            const blob = blobAt(px, py);
            if (blob) {
              setSelectedId(blob.id);
              drag.current = { mode: e.altKey ? "timing" : "blob", id: blob.id, x: px, y: py, orig: { ...blob }, viewStart: view.startSec };
            } else {
              drag.current = { mode: "pan", x: px, y: py, orig: null, viewStart: view.startSec };
            }
          }}
          onPointerMove={(e) => {
            const d = drag.current; if (!d) return;
            const r = canvasRef.current!.getBoundingClientRect();
            const px = e.clientX - r.left, py = e.clientY - r.top;
            if (d.mode === "pan") {
              setView((v) => ({
                ...v,
                startSec: Math.max(0, d.viewStart - (px - d.x) / v.pxPerSec),
                topMidi: v.topMidi + (py - d.y) / v.pxPerSemi * 0.06,
              }));
            } else if (d.orig) {
              const blobs = clip.blobs.map((b) => {
                if (b.id !== d.id) return b;
                if (d.mode === "timing") {
                  return { ...b, timingShiftSec: Math.max(-0.5, Math.min(0.5, (d.orig!.timingShiftSec ?? 0) + (px - d.x) / view.pxPerSec)) };
                }
                const semis = Math.round((d.y - py) / view.pxPerSemi);
                const raw = Math.round(d.orig!.targetMidi) + semis;
                return { ...b, targetMidi: snapMidiToScale(raw, lane.pitch.keyRoot, lane.pitch.scale, lane.pitch.customNotes) };
              });
              patchBlobs(blobs, d.mode === "timing" ? "タイミング編集" : "音程移動");
              if (!lane.pitch.enabled) patchPitch({ enabled: true, bypass: false });
            }
          }}
          onPointerUp={() => { drag.current = null; }}
          onDoubleClick={(e) => {
            const r = canvasRef.current!.getBoundingClientRect();
            const blob = blobAt(e.clientX - r.left, e.clientY - r.top);
            if (blob) patchBlobs(clip.blobs.map((b) =>
              b.id === blob.id ? { ...b, targetMidi: b.rawMidi, timingShiftSec: 0 } : b), "音符リセット");
          }}
        />
      </div>
      <div className="pitch-bar">
        <span className="silk">ハモリ生成</span>
        <Key small onClick={() => props.onHarmony("upper3", chord || undefined)}>上3度</Key>
        <Key small onClick={() => props.onHarmony("lower3", chord || undefined)}>下3度</Key>
        <Key small onClick={() => props.onHarmony("sandwich", chord || undefined)}>上下</Key>
        <Key small onClick={() => props.onHarmony("full", chord || undefined)}>4声</Key>
        <Key small onClick={() => props.onHarmony("octave", chord || undefined)}>オクターブ</Key>
        <Key small onClick={() => props.onHarmony("chorus2")}>コーラス×2</Key>
        <Key small onClick={() => props.onHarmony("chorus4")}>コーラス×4</Key>
        <input className="full" style={{ width: 110 }} placeholder="コード例 Am" value={chord}
          onChange={(e) => setChord(e.target.value)} aria-label="コード指定" />
        <span className="note">ブロブ上下ドラッグ=半音移動 / Alt+ドラッグ=タイミング / ホイール=ズーム / 背景ドラッグ=パン / ダブルクリック=リセット</span>
      </div>
    </div>
  );
}
