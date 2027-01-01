/**
 * 録音した歌声からの文字起こし（端末内推論・外部送信なし）。
 *
 * 方式の選定: Tauri側ネイティブ（whisper.cpp等）はWindows実機での
 * ビルド・検証ができず重いため、既存Web資産で動く transformers.js
 * （ONNX Runtime Web / WASM）を採用。ライブラリとモデルは同梱せず、
 * 本人がボタンを押したときだけCDN/Hugging Faceから取得して
 * ブラウザキャッシュに残す。音声そのものは端末の外に出ない。
 *
 * モデル: OpenAI Whisper 多言語版のONNX量子化（q8）、Apache-2.0。
 *  - Xenova/whisper-base: 約81MB（日本語はこちらの方がましな見込み）
 *  - Xenova/whisper-tiny: 約45MB（軽いが日本語歌唱はかなり粗い見込み）
 * 日本語歌唱の精度は未検証。結果は下書きとして編集前提で入れる。
 */
import type { LyricTiming } from "./utaite";

export interface TranscribeModel {
  id: string; label: string; sizeMb: number; note: string;
}
export const TRANSCRIBE_MODELS: TranscribeModel[] = [
  { id: "Xenova/whisper-base", label: "標準", sizeMb: 81, note: "日本語向け。初回だけ約81MB取得" },
  { id: "Xenova/whisper-tiny", label: "軽量", sizeMb: 45, note: "速いが粗い。初回だけ約45MB取得" },
];

const TRANSFORMERS_CDN =
  "https://cdn.jsdelivr.net/npm/@huggingface/transformers@3.7.5/dist/transformers.min.js";

/** 複数チャンネルをモノラル16kHz（Whisper入力）に変換する。 */
export function toMono16k(channels: Float32Array[], sampleRate: number): Float32Array {
  const len = channels[0]?.length ?? 0;
  if (!len || sampleRate <= 0) return new Float32Array(0);
  const mono = new Float32Array(len);
  for (const ch of channels) {
    for (let i = 0; i < len; i++) mono[i] += (ch[i] ?? 0) / channels.length;
  }
  if (sampleRate === 16000) return mono;
  const outLen = Math.max(1, Math.floor((len / sampleRate) * 16000));
  const out = new Float32Array(outLen);
  const ratio = sampleRate / 16000;
  for (let i = 0; i < outLen; i++) {
    const pos = i * ratio;
    const lo = Math.floor(pos);
    const hi = Math.min(len - 1, lo + 1);
    out[i] = mono[lo] + (mono[hi] - mono[lo]) * (pos - lo);
  }
  return out;
}

export interface TranscribedChunk { text: string; timestamp: [number, number | null] }

/** Whisperのチャンク列を歌詞行タイミングへ。clipStartSec は曲内の開始位置。 */
export function chunksToTimings(
  chunks: TranscribedChunk[], clipStartSec: number,
): LyricTiming[] {
  const out: LyricTiming[] = [];
  for (const c of chunks) {
    const text = c.text.trim();
    if (!text) continue;
    out.push({ text, start: Math.max(0, clipStartSec + (c.timestamp[0] ?? 0)) });
  }
  out.sort((a, b) => a.start - b.start);
  return out;
}

/**
 * 既存の正しい歌詞行（LRCLIB等）に、文字起こしのタイミングを割り当てる。
 * 文字起こし側の累積文字数→時刻の対応を、歌詞行の累積文字数比で引く。
 */
export function alignLinesToTimings(
  lines: string[], timings: LyricTiming[],
): LyricTiming[] {
  const clean = lines.map((l) => l.trim()).filter(Boolean);
  if (!clean.length || !timings.length) return timings;
  const segWeights = timings.map((t) => Math.max(1, [...t.text].length));
  const segTotal = segWeights.reduce((a, b) => a + b, 0);
  const lineWeights = clean.map((l) => Math.max(1, [...l].length));
  const lineTotal = lineWeights.reduce((a, b) => a + b, 0);
  const timeAtFraction = (frac: number): number => {
    let acc = 0;
    for (let i = 0; i < timings.length; i++) {
      const w = segWeights[i] / segTotal;
      if (frac <= acc + w || i === timings.length - 1) {
        const within = w > 0 ? Math.max(0, Math.min(1, (frac - acc) / w)) : 0;
        const next = timings[i + 1]?.start ?? timings[i].start + 3;
        return timings[i].start + (next - timings[i].start) * within;
      }
      acc += w;
    }
    return timings[timings.length - 1].start;
  };
  let acc = 0;
  return clean.map((text, i) => {
    const start = timeAtFraction(acc / lineTotal);
    acc += lineWeights[i];
    return { text, start };
  });
}

/* ---- transformers.js 本体（押されたときだけ読み込む） ---- */

interface Transcriber {
  (audio: Float32Array, opts: Record<string, unknown>): Promise<{
    text: string; chunks?: TranscribedChunk[];
  }>;
}

const pipelineCache = new Map<string, Promise<Transcriber>>();

export function loadTranscriber(
  modelId: string,
  onProgress: (msg: string) => void,
): Promise<Transcriber> {
  const hit = pipelineCache.get(modelId);
  if (hit) return hit;
  const promise = (async (): Promise<Transcriber> => {
    onProgress("文字起こしの部品を読み込んでいます…");
    // CDNからの動的import（CSP script-src は cdn.jsdelivr.net のみ許可）
    const mod = await import(/* @vite-ignore */ TRANSFORMERS_CDN) as {
      pipeline: (task: string, model: string, opts: Record<string, unknown>) => Promise<Transcriber>;
      env: { allowLocalModels: boolean };
    };
    mod.env.allowLocalModels = false;
    onProgress("モデルを取得しています（初回だけ時間がかかります）…");
    return mod.pipeline("automatic-speech-recognition", modelId, {
      dtype: "q8",
      progress_callback: (p: { status?: string; file?: string; progress?: number }) => {
        if (p.status === "progress" && typeof p.progress === "number") {
          onProgress(`モデル取得中… ${Math.round(p.progress)}%`);
        }
      },
    });
  })();
  pipelineCache.set(modelId, promise);
  promise.catch(() => pipelineCache.delete(modelId));
  return promise;
}

/**
 * 歌声を文字起こしして行タイミングを返す。無音・失敗は例外で知らせる。
 * 音声は端末内で処理され、外部へは送られない。
 */
export async function transcribeVocal(
  channels: Float32Array[],
  sampleRate: number,
  clipStartSec: number,
  modelId: string,
  onProgress: (msg: string) => void,
): Promise<LyricTiming[]> {
  const audio = toMono16k(channels, sampleRate);
  if (audio.length < 16000 * 0.5) throw new Error("録音が短すぎます");
  let peak = 0;
  for (const v of audio) peak = Math.max(peak, Math.abs(v));
  if (peak < 0.003) throw new Error("歌声が聞こえません（無音のようです）");
  const transcriber = await loadTranscriber(modelId, onProgress);
  onProgress("文字起こし中…（曲の長さによっては数分かかります）");
  const out = await transcriber(audio, {
    language: "japanese",
    task: "transcribe",
    return_timestamps: true,
    chunk_length_s: 30,
    stride_length_s: 5,
  });
  const timings = chunksToTimings(out.chunks ?? [], clipStartSec);
  if (!timings.length && out.text.trim()) {
    return [{ text: out.text.trim(), start: clipStartSec }];
  }
  if (!timings.length) throw new Error("文字起こしできませんでした");
  return timings;
}
