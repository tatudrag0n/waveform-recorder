import type { AudioClip, StudioProject, Track, TrackRole } from "../types/studio";
import { cleanTrackFx, defaultMaster, defaultPitchSettings, defaultSpaceBus } from "../audio/presets";
import { computeMinMaxPeaks } from "../dsp/pitchAnalysis";

export const MAX_TRACKS = 4;
export const SAMPLE_RATE = 48000;

export interface Take {
  id: string;
  name: string;
  channels: Float32Array[];
  sampleRate: number;
  createdAt: number;
}

/** A lane is a Track plus desktop-only take storage (not in handoff format). */
export type Lane = Track & { takes: Take[] };
export type AppProject = Omit<StudioProject, "tracks"> & {
  tracks: Lane[];
  /** 歌ってみたフローの状態（曲名・歌詞・立ち絵・動画設定）。旧保存には無い。 */
  utaite?: import("./utaite").UtaiteState;
};

let seq = 0;
export const uid = (p = "id") => `${p}-${Date.now().toString(36)}-${(seq++).toString(36)}`;

export const ROLE_LABELS: Record<TrackRole, string> = {
  vocal: "ボーカル", harmony: "ハモリ", instrument: "伴奏", bass: "ベース", drums: "ドラム",
};
export const ROLE_COLORS: Record<TrackRole, string> = {
  vocal: "#6D28D9", harmony: "#B84572", instrument: "#2B5EA7", bass: "#2E7D4F", drums: "#C05A1E",
};

export function clipFromChannels(
  name: string, channels: Float32Array[], sampleRate: number, startTime = 0,
): AudioClip {
  const len = channels[0]?.length ?? 0;
  const dur = sampleRate > 0 ? len / sampleRate : 0;
  return {
    id: uid("clip"), name, startTime, offset: 0, duration: dur, totalDuration: dur,
    gainDb: 0, fadeIn: 0, fadeOut: 0, rawChannels: channels, sampleRate,
    waveformPeaks: Array.from(computeMinMaxPeaks(channels, 1024)),
    analysis: null, blobs: [], drawnPitch: [], processedChannels: null,
  };
}

export function newLane(name: string, role: TrackRole = "vocal"): Lane {
  return {
    id: uid("track"), name, role, color: ROLE_COLORS[role],
    trimDb: 0, phaseInvert: false, volumeDb: 0, pan: 0, mute: false, solo: false,
    armed: false, sendReverb: role === "vocal" || role === "harmony" ? 0.25 : 0.05,
    sendDelay: 0, pitch: defaultPitchSettings(role), fx: cleanTrackFx(role),
    automation: {}, clips: [], takes: [],
  };
}

export function newProject(name = "無題のプロジェクト"): AppProject {
  const lane = newLane("ボーカル", "vocal");
  lane.armed = true;
  return {
    name, bpm: 120, timeSig: 4, tracks: [lane],
    spaceBus: defaultSpaceBus(), master: { ...defaultMaster(), targetLufs: -8.5 },
    loop: { enabled: false, startTime: 0, endTime: 0 },
  };
}

export const laneClip = (lane: Lane): AudioClip | null => lane.clips[0] ?? null;
export function projectDuration(p: AppProject): number {
  let d = 0;
  for (const t of p.tracks) for (const c of t.clips) d = Math.max(d, c.startTime + c.duration);
  return d;
}

/**
 * Undo snapshot: deep-copy plain metadata, share Float32Array / analysis
 * references (channel data is treated as immutable everywhere; edits always
 * allocate new arrays).
 */
export function snapshotProject(p: AppProject): AppProject {
  const copy = (v: unknown): unknown => {
    if (v instanceof Float32Array) return v;
    if (Array.isArray(v)) return v.map(copy);
    if (v && typeof v === "object") {
      const out: Record<string, unknown> = {};
      for (const [k, val] of Object.entries(v as Record<string, unknown>)) {
        if (k === "analysis" || k === "processedChannels") { out[k] = val; continue; }
        out[k] = copy(val);
      }
      return out;
    }
    return v;
  };
  return copy(p) as AppProject;
}

/** Replace [startSec,endSec) of main (mono/stereo) with the same span of take. Pure. */
export function spliceRange(
  main: Float32Array[], take: Float32Array[], sampleRate: number,
  startSec: number, endSec: number, crossfadeMs = 8,
): Float32Array[] {
  const start = Math.max(0, Math.floor(startSec * sampleRate));
  const end = Math.min(main[0]?.length ?? 0, Math.ceil(endSec * sampleRate));
  const fade = Math.max(1, Math.floor((crossfadeMs / 1000) * sampleRate));
  return main.map((ch, ci) => {
    const out = new Float32Array(ch);
    const src = take[Math.min(ci, take.length - 1)] ?? take[0];
    if (!src) return out;
    for (let i = start; i < end; i++) {
      const v = i < src.length ? src[i] : 0;
      const dIn = i - start, dOut = end - 1 - i;
      let w = 1;
      if (dIn < fade) w = Math.min(w, dIn / fade);
      if (dOut < fade) w = Math.min(w, dOut / fade);
      out[i] = ch[i] * (1 - w) + v * w;
    }
    return out;
  });
}

export function resampleChannels(channels: Float32Array[], fromRate: number, toRate: number): Float32Array[] {
  if (fromRate === toRate) return channels.map((c) => new Float32Array(c));
  const ratio = toRate / fromRate;
  return channels.map((ch) => {
    const n = Math.max(1, Math.round(ch.length * ratio));
    const out = new Float32Array(n);
    for (let i = 0; i < n; i++) {
      const pos = i / ratio;
      const i0 = Math.floor(pos), i1 = Math.min(ch.length - 1, i0 + 1);
      out[i] = ch[i0] * (1 - (pos - i0)) + ch[i1] * (pos - i0);
    }
    return out;
  });
}

export const dbToGain = (db: number) => (db <= -59.9 ? 0 : Math.pow(10, db / 20));
export const fmtTime = (sec: number) => {
  const s = Math.max(0, sec);
  const m = Math.floor(s / 60), ss = s - m * 60;
  return `${m}:${ss.toFixed(1).padStart(4, "0")}`;
};
