/**
 * utAIte WR-25 ⇔ HanautAI 受け渡し形式 v1（PROJECT-FORMAT.md）の入出力。
 *
 * 両者は統合せず役割分担する（utAIte=歌唱の録音・編集・MIX、HanautAI=鼻歌からの作曲）。
 * このモジュールは DOM に依存しない純粋関数だけを持ち、Node（テスト）でも動く。
 *
 * 書き出しの判断:
 * - 複数クリップのあるトラックは、タイムライン配置（クリップ位置・トリム・
 *   クリップゲイン・フェード・ミュートした別テイクの除外）を保って 1 本の WAV に
 *   焼き込む。offsetMs は先頭クリップの開始位置。ピッチ補正済み音声
 *   (processedChannels) があればそれを焼き、pitchEdit.applied=true とする。
 * - クリップの無いトラックは 0.1 秒の無音 WAV で残す（受け取り側で録るための
 *   空トラック構造を保つため）。
 * - zip は外部依存を増やさず自前実装（書き出しは store 方式、読み込みは
 *   store / deflate 両対応）。
 *
 * 表現できず落とすもの（仕様どおり再書き出しで失われてよい）:
 * - 作曲データ・MIDI・オートメーション・クリップ分割・別テイク・空間系バス詳細・
 *   FX の詳細パラメータ（量 0..1 へ写像）・exportStyle（utAIte 側設定のため
 *   書き出さず、読み込みでも無視）・master のフェード（HanautAI に無いため 0）。
 */
import {
  cleanTrackFx,
  defaultMaster,
  defaultPitchSettings,
  defaultSpaceBus,
} from "../audio/presets";
import { encodeWav } from "../dsp/wavExport";
import type {
  AudioClip,
  MasterSettings,
  PitchBlob,
  PitchSettings,
  ScaleType,
  StudioProject,
  Track,
  TrackFxSettings,
  TrackRole,
} from "../types/studio";

export const HANDOFF_FORMAT = "utaite-handoff";
export const HANDOFF_VERSION = 1;

export class HandoffError extends Error {}

export interface HandoffFx {
  eqLowDb: number;
  eqMidDb: number;
  eqHighDb: number;
  comp: number;
  deess: number;
  saturation: number;
  doubler: number;
  reverb: number;
  delay: number;
}

export interface HandoffPitchBlob {
  startSec: number;
  endSec: number;
  rawMidi: number;
  targetMidi: number;
}

export interface HandoffPitchEdit {
  applied: boolean;
  keyRoot: number;
  scale: string;
  correction: number;
  blobs: HandoffPitchBlob[];
}

export interface HandoffMaster {
  targetLufs: number | null;
  limiter: boolean;
  glue: number;
  fadeInSec: number;
  fadeOutSec: number;
  normalize: boolean;
}

export interface HandoffTrackMeta {
  id: string;
  name: string;
  role: TrackRole;
  file: string;
  offsetMs: number;
  gainDb: number;
  pan: number;
  mute: boolean;
  solo: boolean;
  trimStartMs: number;
  trimEndMs: number | null;
  fx: HandoffFx;
  pitchEdit: HandoffPitchEdit;
}

export interface ParsedHandoffTrack extends HandoffTrackMeta {
  channels: Float32Array[];
  sampleRate: number;
}

export interface ParsedHandoff {
  title: string;
  bpm: number;
  sampleRate: number;
  sourceApp: string;
  version: number;
  master: HandoffMaster;
  tracks: ParsedHandoffTrack[];
  warnings: string[];
}

const ROLES: TrackRole[] = ["vocal", "harmony", "instrument", "bass", "drums"];
const SCALES: ScaleType[] = [
  "chromatic",
  "major",
  "minor",
  "harmonicMinor",
  "majorPentatonic",
  "minorPentatonic",
  "hirajoshi",
  "custom",
];

function clamp(v: number, lo: number, hi: number): number {
  return Math.min(hi, Math.max(lo, v));
}
function clamp01(v: number): number {
  return clamp(v, 0, 1);
}
function num(v: unknown, fallback: number): number {
  return typeof v === "number" && Number.isFinite(v) ? v : fallback;
}
function bool(v: unknown, fallback: boolean): boolean {
  return typeof v === "boolean" ? v : fallback;
}
function str(v: unknown, fallback: string): string {
  return typeof v === "string" && v.length > 0 ? v : fallback;
}
function isRecord(v: unknown): v is Record<string, unknown> {
  return typeof v === "object" && v !== null && !Array.isArray(v);
}

// ---------------------------------------------------------------------------
// zip（自前実装。書き出し store、読み込み store/deflate）
// ---------------------------------------------------------------------------

const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    table[n] = c >>> 0;
  }
  return table;
})();

export function crc32(data: Uint8Array): number {
  let c = 0xffffffff;
  for (let i = 0; i < data.length; i++) {
    c = CRC_TABLE[(c ^ data[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

export interface ZipEntryInput {
  name: string;
  data: Uint8Array;
  /** 事前に圧縮済みのデータと方式（テスト・将来の圧縮書き出し用）。 */
  compressedData?: Uint8Array;
  method?: 0 | 8;
}

function dosDateTime(d: Date): { time: number; date: number } {
  const year = clamp(d.getFullYear(), 1980, 2107);
  const date =
    ((year - 1980) << 9) | ((d.getMonth() + 1) << 5) | d.getDate();
  const time =
    (d.getHours() << 11) | (d.getMinutes() << 5) | Math.floor(d.getSeconds() / 2);
  return { time, date };
}

export function writeZip(entries: ZipEntryInput[], date = new Date()): Uint8Array {
  const encoder = new TextEncoder();
  const { time, date: dosDate } = dosDateTime(date);
  const chunks: Uint8Array[] = [];
  const central: Uint8Array[] = [];
  let offset = 0;

  for (const entry of entries) {
    const nameBytes = encoder.encode(entry.name);
    const method = entry.method ?? 0;
    const stored = entry.compressedData ?? entry.data;
    const crc = crc32(entry.data);

    const local = new DataView(new ArrayBuffer(30));
    local.setUint32(0, 0x04034b50, true);
    local.setUint16(4, 20, true); // version needed
    local.setUint16(6, 0x0800, true); // UTF-8 filename flag
    local.setUint16(8, method, true);
    local.setUint16(10, time, true);
    local.setUint16(12, dosDate, true);
    local.setUint32(14, crc, true);
    local.setUint32(18, stored.length, true);
    local.setUint32(22, entry.data.length, true);
    local.setUint16(26, nameBytes.length, true);
    local.setUint16(28, 0, true);
    chunks.push(new Uint8Array(local.buffer), nameBytes, stored);

    const cen = new DataView(new ArrayBuffer(46));
    cen.setUint32(0, 0x02014b50, true);
    cen.setUint16(4, 20, true); // version made by
    cen.setUint16(6, 20, true);
    cen.setUint16(8, 0x0800, true);
    cen.setUint16(10, method, true);
    cen.setUint16(12, time, true);
    cen.setUint16(14, dosDate, true);
    cen.setUint32(16, crc, true);
    cen.setUint32(20, stored.length, true);
    cen.setUint32(24, entry.data.length, true);
    cen.setUint16(28, nameBytes.length, true);
    // extra/comment/disk/attrs は 0
    cen.setUint32(42, offset, true);
    central.push(new Uint8Array(cen.buffer), nameBytes);

    offset += 30 + nameBytes.length + stored.length;
  }

  const centralSize = central.reduce((s, c) => s + c.length, 0);
  const eocd = new DataView(new ArrayBuffer(22));
  eocd.setUint32(0, 0x06054b50, true);
  eocd.setUint16(8, entries.length, true);
  eocd.setUint16(10, entries.length, true);
  eocd.setUint32(12, centralSize, true);
  eocd.setUint32(16, offset, true);

  const out = new Uint8Array(offset + centralSize + 22);
  let pos = 0;
  for (const chunk of [...chunks, ...central, new Uint8Array(eocd.buffer)]) {
    out.set(chunk, pos);
    pos += chunk.length;
  }
  return out;
}

const MAX_ZIP_ENTRIES = 1024;
const MAX_ZIP_TOTAL_BYTES = 2 * 1024 * 1024 * 1024;

function assertSafeZipPath(name: string): void {
  const normalized = name.replace(/\\/g, "/");
  if (
    normalized.startsWith("/") ||
    /^[a-zA-Z]:/.test(normalized) ||
    normalized.split("/").some((seg) => seg === "..")
  ) {
    throw new HandoffError(`zip内に不正なパスがあります: ${name}`);
  }
}

async function inflateRaw(data: Uint8Array): Promise<Uint8Array> {
  if (typeof DecompressionStream === "undefined") {
    throw new HandoffError("この環境では圧縮zipを展開できません");
  }
  const stream = new DecompressionStream("deflate-raw");
  const buf = await new Response(
    new Blob([data as BlobPart]).stream().pipeThrough(stream),
  ).arrayBuffer();
  return new Uint8Array(buf);
}

/** zip を読み、パス→中身の Map を返す。`..` を含むエントリは全体を拒否する。 */
export async function readZip(bytes: Uint8Array): Promise<Map<string, Uint8Array>> {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  // EOCD を末尾から探す（コメント最大 64KiB）
  let eocd = -1;
  const minPos = Math.max(0, bytes.length - 22 - 0xffff);
  for (let i = bytes.length - 22; i >= minPos; i--) {
    if (view.getUint32(i, true) === 0x06054b50) {
      eocd = i;
      break;
    }
  }
  if (eocd < 0) throw new HandoffError("zipファイルとして読み取れませんでした");
  const count = view.getUint16(eocd + 10, true);
  const centralOffset = view.getUint32(eocd + 16, true);
  if (count > MAX_ZIP_ENTRIES) {
    throw new HandoffError(`zip内のファイル数が多すぎます (${count})`);
  }

  const decoder = new TextDecoder("utf-8");
  const result = new Map<string, Uint8Array>();
  let totalBytes = 0;
  let pos = centralOffset;
  for (let i = 0; i < count; i++) {
    if (pos + 46 > bytes.length || view.getUint32(pos, true) !== 0x02014b50) {
      throw new HandoffError("zipの目次が壊れています");
    }
    const flags = view.getUint16(pos + 8, true);
    const method = view.getUint16(pos + 10, true);
    const crc = view.getUint32(pos + 16, true);
    const compSize = view.getUint32(pos + 20, true);
    const uncompSize = view.getUint32(pos + 24, true);
    const nameLen = view.getUint16(pos + 28, true);
    const extraLen = view.getUint16(pos + 30, true);
    const commentLen = view.getUint16(pos + 32, true);
    const localOffset = view.getUint32(pos + 42, true);
    const name = decoder.decode(bytes.subarray(pos + 46, pos + 46 + nameLen));
    pos += 46 + nameLen + extraLen + commentLen;

    if (name.endsWith("/")) continue; // ディレクトリエントリ
    assertSafeZipPath(name);
    if (flags & 0x1) throw new HandoffError("暗号化されたzipは読み込めません");
    totalBytes += uncompSize;
    if (totalBytes > MAX_ZIP_TOTAL_BYTES) {
      throw new HandoffError("zipの展開後サイズが大きすぎます");
    }
    if (
      localOffset + 30 > bytes.length ||
      view.getUint32(localOffset, true) !== 0x04034b50
    ) {
      throw new HandoffError("zipのエントリ位置が壊れています");
    }
    const localNameLen = view.getUint16(localOffset + 26, true);
    const localExtraLen = view.getUint16(localOffset + 28, true);
    const dataStart = localOffset + 30 + localNameLen + localExtraLen;
    const stored = bytes.subarray(dataStart, dataStart + compSize);
    if (stored.length !== compSize) {
      throw new HandoffError("zipのデータが途中で切れています");
    }
    let data: Uint8Array;
    if (method === 0) {
      data = new Uint8Array(stored);
    } else if (method === 8) {
      data = await inflateRaw(stored);
    } else {
      throw new HandoffError(`未対応のzip圧縮方式です (method=${method})`);
    }
    if (data.length !== uncompSize || crc32(data) !== crc) {
      throw new HandoffError(`zip内の ${name} が壊れています (CRC不一致)`);
    }
    result.set(name.replace(/\\/g, "/"), data);
  }
  return result;
}

// ---------------------------------------------------------------------------
// WAV 読み込み（PCM16 が正。PCM8/24/32・float32 も受け付ける）
// ---------------------------------------------------------------------------

export function decodeWav(bytes: Uint8Array): {
  channels: Float32Array[];
  sampleRate: number;
} {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const tag = (o: number) =>
    String.fromCharCode(bytes[o], bytes[o + 1], bytes[o + 2], bytes[o + 3]);
  if (bytes.length < 44 || tag(0) !== "RIFF" || tag(8) !== "WAVE") {
    throw new HandoffError("WAVファイルとして読み取れませんでした");
  }
  let format = 1;
  let numChannels = 1;
  let sampleRate = 48000;
  let bitsPerSample = 16;
  let dataStart = -1;
  let dataLength = 0;
  let pos = 12;
  while (pos + 8 <= bytes.length) {
    const id = tag(pos);
    const size = view.getUint32(pos + 4, true);
    const body = pos + 8;
    if (id === "fmt ") {
      format = view.getUint16(body, true);
      numChannels = view.getUint16(body + 2, true);
      sampleRate = view.getUint32(body + 4, true);
      bitsPerSample = view.getUint16(body + 14, true);
      if (format === 0xfffe && size >= 40) {
        // WAVE_FORMAT_EXTENSIBLE: SubFormat GUID の先頭2バイトが実形式
        format = view.getUint16(body + 24, true);
      }
    } else if (id === "data") {
      dataStart = body;
      dataLength = Math.min(size, bytes.length - body);
    }
    pos = body + size + (size % 2);
  }
  if (dataStart < 0 || numChannels < 1 || sampleRate <= 0) {
    throw new HandoffError("WAVの音声データが見つかりませんでした");
  }
  const outChannels = Math.min(2, numChannels);
  const bytesPerSample = Math.ceil(bitsPerSample / 8);
  const frameSize = bytesPerSample * numChannels;
  const frames = Math.floor(dataLength / frameSize);
  const channels: Float32Array[] = Array.from({ length: outChannels }, () =>
    new Float32Array(frames),
  );
  for (let i = 0; i < frames; i++) {
    for (let ch = 0; ch < outChannels; ch++) {
      const o = dataStart + i * frameSize + ch * bytesPerSample;
      let v: number;
      if (format === 3) {
        v = bitsPerSample === 64 ? view.getFloat64(o, true) : view.getFloat32(o, true);
      } else if (bitsPerSample === 8) {
        v = (bytes[o] - 128) / 128;
      } else if (bitsPerSample === 16) {
        v = view.getInt16(o, true) / 32768;
      } else if (bitsPerSample === 24) {
        const raw = bytes[o] | (bytes[o + 1] << 8) | (bytes[o + 2] << 16);
        v = ((raw << 8) >> 8) / 8388608;
      } else if (bitsPerSample === 32) {
        v = view.getInt32(o, true) / 2147483648;
      } else {
        throw new HandoffError(`未対応のWAVビット深度です (${bitsPerSample})`);
      }
      channels[ch][i] = Number.isFinite(v) ? clamp(v, -1, 1) : 0;
    }
  }
  return { channels, sampleRate };
}

// ---------------------------------------------------------------------------
// 書き出し: StudioProject → zip
// ---------------------------------------------------------------------------

function formatExportedAt(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  const offsetMin = -d.getTimezoneOffset();
  const sign = offsetMin >= 0 ? "+" : "-";
  const abs = Math.abs(offsetMin);
  return (
    `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}` +
    `T${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}` +
    `${sign}${pad(Math.floor(abs / 60))}:${pad(abs % 60)}`
  );
}

function sanitizeTrackId(raw: string, index: number, used: Set<string>): string {
  let id = raw.replace(/[^A-Za-z0-9_-]/g, "_");
  if (!id) id = `t${index + 1}`;
  let candidate = id;
  let n = 2;
  while (used.has(candidate)) candidate = `${id}_${n++}`;
  used.add(candidate);
  return candidate;
}

interface BakedTrack {
  channels: Float32Array[];
  sampleRate: number;
  offsetMs: number;
  pitchApplied: boolean;
  blobs: HandoffPitchBlob[];
}

/**
 * トラックの全クリップをタイムライン配置のまま 1 本に焼く。
 * ミュートした別テイクは含めない。クリップゲインと線形フェードは焼き込む。
 */
function bakeTrack(track: Track, projectSampleRate: number): BakedTrack {
  const clips = track.clips.filter((c) => !c.muted && c.duration > 0);
  if (clips.length === 0) {
    return {
      channels: [new Float32Array(Math.round(projectSampleRate * 0.1))],
      sampleRate: projectSampleRate,
      offsetMs: 0,
      pitchApplied: false,
      blobs: [],
    };
  }
  const sorted = [...clips].sort((a, b) => a.startTime - b.startTime);
  const base = Math.max(0, sorted[0].startTime);
  const sampleRate = sorted[0].sampleRate;
  const numChannels = clamp(
    Math.max(...clips.map((c) => (c.processedChannels ?? c.rawChannels).length)),
    1,
    2,
  );
  const endSec = Math.max(...clips.map((c) => c.startTime + c.duration));
  const frames = Math.max(1, Math.ceil((endSec - base) * sampleRate));
  const channels: Float32Array[] = Array.from({ length: numChannels }, () =>
    new Float32Array(frames),
  );
  let pitchApplied = false;
  const blobs: HandoffPitchBlob[] = [];

  for (const clip of clips) {
    const src = clip.processedChannels ?? clip.rawChannels;
    if (clip.processedChannels) pitchApplied = true;
    const gain = Math.pow(10, clip.gainDb / 20);
    const clipStartFrame = Math.round((clip.startTime - base) * sampleRate);
    const clipFrames = Math.round(clip.duration * sampleRate);
    for (let i = 0; i < clipFrames; i++) {
      const outIdx = clipStartFrame + i;
      if (outIdx < 0 || outIdx >= frames) continue;
      const t = i / sampleRate;
      // audioEngine のフェード意味論（0.005 秒以下は無効、線形）に合わせる
      let env = gain;
      if (clip.fadeIn > 0.005 && t < clip.fadeIn) env *= t / clip.fadeIn;
      if (clip.fadeOut > 0.005 && t > clip.duration - clip.fadeOut) {
        env *= Math.max(0, (clip.duration - t) / clip.fadeOut);
      }
      const srcPos = (clip.offset + t) * clip.sampleRate;
      const srcIdx = Math.floor(srcPos);
      const frac = srcPos - srcIdx;
      for (let ch = 0; ch < numChannels; ch++) {
        let sample: number;
        if (src.length === 1) {
          const a = src[0][srcIdx] ?? 0;
          const b = src[0][srcIdx + 1] ?? a;
          sample = a + (b - a) * frac;
        } else if (numChannels === 1) {
          const l = (src[0][srcIdx] ?? 0) + ((src[0][srcIdx + 1] ?? 0) - (src[0][srcIdx] ?? 0)) * frac;
          const r = (src[1][srcIdx] ?? 0) + ((src[1][srcIdx + 1] ?? 0) - (src[1][srcIdx] ?? 0)) * frac;
          sample = (l + r) / 2;
        } else {
          const a = src[ch][srcIdx] ?? 0;
          const b = src[ch][srcIdx + 1] ?? a;
          sample = a + (b - a) * frac;
        }
        channels[ch][outIdx] += sample * env;
      }
    }
    for (const blob of clip.blobs) {
      const audibleStart = clip.offset;
      const audibleEnd = clip.offset + clip.duration;
      if (blob.endTime <= audibleStart || blob.startTime >= audibleEnd) continue;
      const shift = clip.startTime - base - clip.offset;
      blobs.push({
        startSec: Math.max(blob.startTime, audibleStart) + shift,
        endSec: Math.min(blob.endTime, audibleEnd) + shift,
        rawMidi: blob.rawMidi,
        targetMidi: blob.targetMidi,
      });
    }
  }
  blobs.sort((a, b) => a.startSec - b.startSec);
  return {
    channels,
    sampleRate,
    offsetMs: Math.round(base * 1000),
    pitchApplied,
    blobs,
  };
}

function fxToHandoff(track: Track): HandoffFx {
  const { fx } = track;
  return {
    eqLowDb: fx.eq.enabled ? fx.eq.lowGain : 0,
    eqMidDb: fx.eq.enabled ? fx.eq.midGain : 0,
    eqHighDb: fx.eq.enabled ? fx.eq.highGain : 0,
    // コンプ詳細は量へ写像（ratio 1..8 → 0..1）。しきい値等は渡らない。
    comp: fx.comp.enabled ? clamp01((fx.comp.ratio - 1) / 7) : 0,
    deess: fx.comp.enabled ? clamp01(fx.comp.deEsserAmount) : 0,
    saturation: fx.sat.enabled ? clamp01(fx.sat.drive) : 0,
    doubler:
      fx.mod.enabled && fx.mod.mode === "doubler" ? clamp01(fx.mod.mix) : 0,
    reverb: clamp01(track.sendReverb),
    delay: clamp01(track.sendDelay),
  };
}

function masterToHandoff(master: MasterSettings): HandoffMaster {
  const targetLufs = master.targetLufs ?? null;
  return {
    targetLufs,
    limiter: master.limiterEnabled,
    glue: master.glueEnabled
      ? clamp01((master.glueRatio - 1.5) / 4.5)
      : 0,
    fadeInSec: 0,
    fadeOutSec: 0,
    normalize: targetLufs !== null,
  };
}

export function exportHandoffZip(
  project: StudioProject,
  options: { exportedAt?: Date } = {},
): Uint8Array {
  const exportedAt = options.exportedAt ?? new Date();
  const firstClip = project.tracks.flatMap((t) => t.clips)[0];
  const projectSampleRate = firstClip?.sampleRate ?? 48000;
  const usedIds = new Set<string>();
  const entries: ZipEntryInput[] = [];
  const trackMetas: HandoffTrackMeta[] = [];

  project.tracks.forEach((track, index) => {
    const id = sanitizeTrackId(track.id, index, usedIds);
    const baked = bakeTrack(track, projectSampleRate);
    const file = `tracks/${id}.wav`;
    entries.push({
      name: file,
      data: new Uint8Array(encodeWav(baked.channels, baked.sampleRate, 16)),
    });
    trackMetas.push({
      id,
      name: track.name,
      role: track.role,
      file,
      offsetMs: baked.offsetMs,
      // volumeDb -60 は -inf 扱い。trimDb は合算して渡す。
      gainDb: track.volumeDb <= -60 ? -60 : track.volumeDb + track.trimDb,
      pan: clamp(track.pan, -1, 1),
      mute: track.mute,
      solo: track.solo,
      trimStartMs: 0,
      trimEndMs: null,
      fx: fxToHandoff(track),
      pitchEdit: {
        applied: baked.pitchApplied,
        keyRoot: clamp(Math.round(track.pitch.keyRoot), 0, 11),
        scale: track.pitch.scale,
        correction: clamp01(track.pitch.correction),
        blobs: baked.blobs,
      },
    });
  });

  const projectJson = {
    format: HANDOFF_FORMAT,
    version: HANDOFF_VERSION,
    title: project.name,
    sourceApp: "hanautai",
    exportedAt: formatExportedAt(exportedAt),
    sampleRate: projectSampleRate,
    bpm: project.bpm,
    master: masterToHandoff(project.master),
    // exportStyle は utAIte 側の書き出し設定なので書かない（相手側の既定に任せる）
    tracks: trackMetas,
  };
  entries.unshift({
    name: "project.json",
    data: new TextEncoder().encode(JSON.stringify(projectJson, null, 2)),
  });
  return writeZip(entries, exportedAt);
}

// ---------------------------------------------------------------------------
// 読み込み: zip → ParsedHandoff（検証・既定値・未知フィールド無視）
// ---------------------------------------------------------------------------

function parseFx(raw: unknown): HandoffFx {
  const fx = isRecord(raw) ? raw : {};
  return {
    eqLowDb: clamp(num(fx.eqLowDb, 0), -24, 24),
    eqMidDb: clamp(num(fx.eqMidDb, 0), -24, 24),
    eqHighDb: clamp(num(fx.eqHighDb, 0), -24, 24),
    comp: clamp01(num(fx.comp, 0)),
    deess: clamp01(num(fx.deess, 0)),
    saturation: clamp01(num(fx.saturation, 0)),
    doubler: clamp01(num(fx.doubler, 0)),
    reverb: clamp01(num(fx.reverb, 0)),
    delay: clamp01(num(fx.delay, 0)),
  };
}

function parsePitchEdit(raw: unknown): HandoffPitchEdit {
  const pe = isRecord(raw) ? raw : {};
  const blobs: HandoffPitchBlob[] = [];
  if (Array.isArray(pe.blobs)) {
    for (const b of pe.blobs) {
      if (!isRecord(b)) continue;
      const startSec = num(b.startSec, NaN);
      const endSec = num(b.endSec, NaN);
      if (!Number.isFinite(startSec) || !Number.isFinite(endSec) || endSec <= startSec) {
        continue;
      }
      blobs.push({
        startSec: Math.max(0, startSec),
        endSec,
        rawMidi: num(b.rawMidi, 60),
        targetMidi: num(b.targetMidi, 60),
      });
    }
  }
  return {
    applied: bool(pe.applied, false),
    keyRoot: clamp(Math.round(num(pe.keyRoot, 0)), 0, 11),
    scale: str(pe.scale, "major"),
    correction: clamp01(num(pe.correction, 0)),
    blobs,
  };
}

function parseMaster(raw: unknown): HandoffMaster {
  const m = isRecord(raw) ? raw : {};
  const targetLufs =
    typeof m.targetLufs === "number" && Number.isFinite(m.targetLufs)
      ? m.targetLufs
      : null;
  return {
    targetLufs,
    limiter: bool(m.limiter, true),
    glue: clamp01(num(m.glue, 0)),
    fadeInSec: Math.max(0, num(m.fadeInSec, 0)),
    fadeOutSec: Math.max(0, num(m.fadeOutSec, 0)),
    normalize: bool(m.normalize, targetLufs !== null),
  };
}

export async function parseHandoffZip(bytes: Uint8Array): Promise<ParsedHandoff> {
  const files = await readZip(bytes);
  const jsonBytes = files.get("project.json");
  if (!jsonBytes) {
    throw new HandoffError(
      "project.json がありません。utAIteとの受け渡しzipか確認してください",
    );
  }
  let raw: unknown;
  try {
    raw = JSON.parse(new TextDecoder("utf-8").decode(jsonBytes));
  } catch {
    throw new HandoffError("project.json をJSONとして読み取れませんでした");
  }
  if (!isRecord(raw)) {
    throw new HandoffError("project.json の形式が不正です");
  }
  if (raw.format !== HANDOFF_FORMAT) {
    throw new HandoffError(
      `受け渡し形式ではありません (format=${JSON.stringify(raw.format ?? null)})`,
    );
  }
  if (
    typeof raw.version !== "number" ||
    !Number.isInteger(raw.version) ||
    raw.version < 1
  ) {
    throw new HandoffError("受け渡し形式の version が不正です");
  }
  // 知らない大きい version でも知っているフィールドだけ読んで開く（前方互換）

  const warnings: string[] = [];
  const tracks: ParsedHandoffTrack[] = [];
  const usedIds = new Set<string>();
  const rawTracks = Array.isArray(raw.tracks) ? raw.tracks : [];
  rawTracks.forEach((rt, index) => {
    if (!isRecord(rt)) {
      warnings.push(`トラック${index + 1}の形式が不正なため読み飛ばしました`);
      return;
    }
    const name = str(rt.name, `トラック ${index + 1}`);
    const file = typeof rt.file === "string" ? rt.file.replace(/\\/g, "/") : "";
    if (!file) {
      warnings.push(`「${name}」に音声ファイルの指定がないため読み飛ばしました`);
      return;
    }
    try {
      assertSafeZipPath(file);
    } catch {
      warnings.push(`「${name}」のファイルパスが不正なため読み飛ばしました`);
      return;
    }
    const wavBytes = files.get(file);
    if (!wavBytes) {
      warnings.push(`「${name}」の音声ファイル (${file}) がzip内にないため読み飛ばしました`);
      return;
    }
    let decoded: { channels: Float32Array[]; sampleRate: number };
    try {
      decoded = decodeWav(wavBytes);
    } catch (err) {
      warnings.push(
        `「${name}」のWAVを読み取れなかったため読み飛ばしました: ${err instanceof Error ? err.message : String(err)}`,
      );
      return;
    }
    const role = ROLES.includes(rt.role as TrackRole)
      ? (rt.role as TrackRole)
      : "vocal";
    const trimStartMs = Math.max(0, num(rt.trimStartMs, 0));
    let trimEndMs =
      typeof rt.trimEndMs === "number" && Number.isFinite(rt.trimEndMs)
        ? rt.trimEndMs
        : null;
    if (trimEndMs !== null && trimEndMs <= trimStartMs) trimEndMs = null;
    tracks.push({
      id: sanitizeTrackId(str(rt.id, `t${index + 1}`), index, usedIds),
      name,
      role,
      file,
      offsetMs: Math.max(0, num(rt.offsetMs, 0)),
      gainDb: num(rt.gainDb, 0),
      pan: clamp(num(rt.pan, 0), -1, 1),
      mute: bool(rt.mute, false),
      solo: bool(rt.solo, false),
      trimStartMs,
      trimEndMs,
      fx: parseFx(rt.fx),
      pitchEdit: parsePitchEdit(rt.pitchEdit),
      channels: decoded.channels,
      sampleRate: decoded.sampleRate,
    });
  });

  const bpmRaw = num(raw.bpm, 120);
  return {
    title: str(raw.title, "受け取ったプロジェクト"),
    bpm: bpmRaw > 0 ? clamp(bpmRaw, 20, 400) : 120,
    sampleRate: Math.max(8000, Math.round(num(raw.sampleRate, 48000))),
    sourceApp: str(raw.sourceApp, "unknown"),
    version: raw.version,
    master: parseMaster(raw.master),
    tracks,
    warnings,
  };
}

// ---------------------------------------------------------------------------
// 読み込み: ParsedHandoff → StudioProject
// ---------------------------------------------------------------------------

export function pitchSettingsFromHandoff(track: ParsedHandoffTrack): PitchSettings {
  const base = defaultPitchSettings(track.role);
  const isVocal = track.role === "vocal" || track.role === "harmony";
  return {
    ...base,
    // 補正済み音声が焼かれている場合は二重補正を避けて OFF で始める
    enabled: isVocal && !track.pitchEdit.applied && track.pitchEdit.correction > 0,
    bypass: false,
    keyRoot: track.pitchEdit.keyRoot,
    scale: SCALES.includes(track.pitchEdit.scale as ScaleType)
      ? (track.pitchEdit.scale as ScaleType)
      : "major",
    correction: track.pitchEdit.correction,
  };
}

export function fxSettingsFromHandoff(track: ParsedHandoffTrack): TrackFxSettings {
  const fx = cleanTrackFx(track.role);
  const h = track.fx;
  if (h.eqLowDb !== 0 || h.eqMidDb !== 0 || h.eqHighDb !== 0) {
    fx.eq = {
      ...fx.eq,
      enabled: true,
      lowGain: clamp(h.eqLowDb, -15, 15),
      midGain: clamp(h.eqMidDb, -15, 15),
      highGain: clamp(h.eqHighDb, -15, 15),
    };
  }
  if (h.comp > 0 || h.deess > 0) {
    fx.comp = {
      ...fx.comp,
      enabled: true,
      ratio: 1 + h.comp * 7,
      deEsserAmount: h.deess,
    };
  }
  if (h.saturation > 0) {
    fx.sat = { ...fx.sat, enabled: true, drive: h.saturation };
  }
  if (h.doubler > 0) {
    fx.mod = { ...fx.mod, enabled: true, mode: "doubler", mix: h.doubler };
  }
  return fx;
}

export function masterFromHandoff(master: HandoffMaster): MasterSettings {
  const base = defaultMaster();
  return {
    ...base,
    limiterEnabled: master.limiter,
    glueEnabled: master.glue > 0,
    glueRatio: 1.5 + master.glue * 4.5,
    // normalize=false のときは targetLufs があっても正規化しない
    targetLufs: master.normalize ? master.targetLufs : null,
  };
}

export interface HandoffClipBuildArgs {
  track: ParsedHandoffTrack;
  pitch: PitchSettings;
  startTime: number;
}

/**
 * ParsedHandoff を StudioProject へ変換する。クリップ生成（ピッチ解析・波形）は
 * 呼び出し側が buildClip で注入する（テストではスタブ、ストアでは実解析）。
 * 1 トラック = 1 クリップで、trim はクリップの offset/duration として保つ。
 */
export function studioProjectFromHandoff(
  parsed: ParsedHandoff,
  buildClip: (args: HandoffClipBuildArgs) => AudioClip,
  options: { colors?: string[] } = {},
): StudioProject {
  const colors = options.colors ?? ["#38bdf8", "#c084fc", "#34d399", "#fbbf24"];
  const tracks: Track[] = parsed.tracks.map((ht, index) => {
    const pitch = pitchSettingsFromHandoff(ht);
    const startTime = ht.offsetMs / 1000;
    const clip = buildClip({ track: ht, pitch, startTime });
    const wavDuration = (ht.channels[0]?.length ?? 0) / ht.sampleRate;
    const trimStartSec = Math.min(ht.trimStartMs / 1000, Math.max(0, wavDuration - 0.01));
    const trimEndSec =
      ht.trimEndMs !== null
        ? clamp(ht.trimEndMs / 1000, trimStartSec + 0.01, wavDuration)
        : wavDuration;
    clip.startTime = startTime;
    clip.offset = trimStartSec;
    clip.duration = Math.max(0.01, trimEndSec - trimStartSec);
    clip.totalDuration = wavDuration;
    if (ht.pitchEdit.blobs.length > 0) {
      clip.blobs = ht.pitchEdit.blobs.map(
        (b, i): PitchBlob => ({
          id: `${ht.id}_blob_${i + 1}`,
          startTime: b.startSec,
          endTime: b.endSec,
          rawMidi: b.rawMidi,
          targetMidi: b.targetMidi,
          correctionOverride: null,
          vibratoScaleOverride: null,
          formantOverride: null,
          gainDb: 0,
          meanEnergy: 0,
        }),
      );
    }
    // gainDb は volumeDb (-60..6) に収め、超過分は trimDb へ逃がす
    const volumeDb = clamp(ht.gainDb, -60, 6);
    const trimDb = ht.gainDb > 6 ? clamp(ht.gainDb - 6, 0, 18) : 0;
    return {
      id: ht.id,
      name: ht.name,
      role: ht.role,
      color: colors[index % colors.length],
      trimDb,
      phaseInvert: false,
      volumeDb,
      pan: ht.pan,
      mute: ht.mute,
      solo: ht.solo,
      armed: false,
      sendReverb: ht.fx.reverb,
      sendDelay: ht.fx.delay,
      pitch,
      fx: fxSettingsFromHandoff(ht),
      clips: [clip],
    };
  });
  const endTime = Math.max(
    16,
    ...tracks.flatMap((t) => t.clips.map((c) => c.startTime + c.duration)),
  );
  return {
    name: parsed.title,
    bpm: parsed.bpm,
    timeSig: 4,
    tracks,
    spaceBus: defaultSpaceBus(),
    master: masterFromHandoff(parsed.master),
    loop: { enabled: false, startTime: 0, endTime },
  };
}
