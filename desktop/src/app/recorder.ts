/**
 * Microphone capture via getUserMedia + AudioWorklet. The worklet module is
 * a static same-origin file (public/capture-worklet.js): loading it from a
 * Blob URL is blocked by the app CSP (script-src 'self') in WebView2, which
 * broke recording in v0.1.0. Falls back to ScriptProcessorNode when
 * AudioWorklet is unavailable or its module fails to load (deprecated, runs
 * on main thread — kept as a last resort so recording still works).
 * Capture is raw Float32 mono; monitoring is NOT routed to output (feedback).
 */
import { yinDetectWindow } from "../dsp/pitchAnalysis";

/** User-facing explanation + remedy for a microphone-open failure. */
export function micErrorMessage(e: unknown): string {
  const name = e instanceof DOMException ? e.name : "";
  const detail = e instanceof Error ? e.message : String(e);
  switch (name) {
    case "NotAllowedError":
    case "SecurityError":
      return "マイクの使用が許可されていません。Windowsの「設定 > プライバシーとセキュリティ > マイク」で、マイクへのアクセスとデスクトップアプリのアクセスがオンになっているか確認してください。";
    case "NotFoundError":
    case "OverconstrainedError":
      return "使えるマイクが見つかりません。マイクが接続されているか、Windowsのサウンド設定で入力デバイスが選ばれているか確認してください。";
    case "NotReadableError":
    case "AbortError":
      return "マイクを開けませんでした。他のアプリがマイクを使っていないか確認して、もう一度試してください。";
    default:
      return `マイクを開けませんでした: ${detail}`;
  }
}

export interface RecSession {
  stream: MediaStream;
  ctx: AudioContext;
  chunks: Float32Array[];
  stop: () => Promise<{ channels: Float32Array[]; sampleRate: number }>;
  /** Latest ~100ms for level/tuner display. */
  recent: () => Float32Array;
}

export async function startCapture(deviceId?: string): Promise<RecSession> {
  const stream = await navigator.mediaDevices.getUserMedia({
    audio: {
      deviceId: deviceId ? { exact: deviceId } : undefined,
      echoCancellation: false, noiseSuppression: false, autoGainControl: false,
    },
  });
  const ctx = new AudioContext({ sampleRate: 48000 });
  const source = ctx.createMediaStreamSource(stream);
  const chunks: Float32Array[] = [];
  let recentBuf = new Float32Array(0);
  const onChunk = (ch: Float32Array) => {
    chunks.push(ch);
    const merged = new Float32Array(Math.min(ctx.sampleRate / 5, recentBuf.length + ch.length));
    const keep = merged.length - ch.length;
    if (keep > 0) merged.set(recentBuf.subarray(recentBuf.length - keep), 0);
    merged.set(ch, Math.max(0, keep));
    recentBuf = merged;
  };
  let cleanup: () => void = () => {};
  let workletReady = false;
  if (ctx.audioWorklet) {
    try {
      await ctx.audioWorklet.addModule(`${import.meta.env.BASE_URL}capture-worklet.js`);
      const node = new AudioWorkletNode(ctx, "utaite-capture");
      node.port.onmessage = (e) => onChunk(e.data as Float32Array);
      source.connect(node);
      cleanup = () => { node.disconnect(); source.disconnect(); };
      workletReady = true;
    } catch {
      // Module load failed (CSP, old WebView, ...): fall through to the
      // ScriptProcessor path instead of failing the recording outright.
      workletReady = false;
    }
  }
  if (!workletReady) {
    // Fallback only: ScriptProcessorNode (deprecated).
    const node = ctx.createScriptProcessor(4096, 1, 1);
    node.onaudioprocess = (e) => onChunk(new Float32Array(e.inputBuffer.getChannelData(0)));
    source.connect(node); node.connect(ctx.destination);
    cleanup = () => { node.disconnect(); source.disconnect(); };
  }
  return {
    stream, ctx, chunks,
    recent: () => recentBuf,
    stop: async () => {
      cleanup();
      stream.getTracks().forEach((t) => t.stop());
      const total = chunks.reduce((a, c) => a + c.length, 0);
      const mono = new Float32Array(total);
      let off = 0;
      for (const c of chunks) { mono.set(c, off); off += c.length; }
      const sampleRate = ctx.sampleRate;
      await ctx.close().catch(() => {});
      return { channels: [mono], sampleRate };
    },
  };
}

export function levelDb(buf: Float32Array): number {
  if (buf.length === 0) return -Infinity;
  let peak = 0;
  for (const v of buf) peak = Math.max(peak, Math.abs(v));
  return peak > 0 ? 20 * Math.log10(peak) : -Infinity;
}

/** Tuner reading from a recent buffer; null when unvoiced. */
export function tunerReading(buf: Float32Array, sampleRate: number): { midi: number; cents: number } | null {
  if (buf.length < 2048) return null;
  const r = yinDetectWindow(buf, Math.max(0, buf.length - 2048), sampleRate);
  if (!r || r.freq <= 0) return null;
  const midi = 69 + 12 * Math.log2(r.freq / 440);
  return { midi, cents: Math.round((midi - Math.round(midi)) * 100) };
}

/** Count-in clicks (accent on 1). Resolves after the last beat. */
export async function countIn(bpm: number, beats: number, onBeat: (n: number) => void): Promise<void> {
  if (beats <= 0) return;
  const ctx = new AudioContext();
  const beatSec = 60 / bpm;
  for (let i = 0; i < beats; i++) {
    const t = ctx.currentTime + i * beatSec;
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.frequency.value = i === 0 ? 1568 : 1046;
    gain.gain.setValueAtTime(0.25, t);
    gain.gain.exponentialRampToValueAtTime(0.001, t + 0.09);
    osc.connect(gain).connect(ctx.destination);
    osc.start(t); osc.stop(t + 0.1);
    setTimeout(() => onBeat(beats - i), i * beatSec * 1000);
  }
  await new Promise((r) => setTimeout(r, beats * beatSec * 1000));
  await ctx.close().catch(() => {});
}
