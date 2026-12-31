import type { CleanupSettings, PitchAnalysis } from "../types/studio";

/**
 * Vocal cleanup chain (offline, applied to processed channels):
 * - expander/gate below a threshold with attack/release smoothing
 * - breath reduction: unvoiced, low-energy, high-frequency segments
 *   between voiced phrases are attenuated
 * - stationary noise reduction: spectral gating against a noise profile
 *   estimated from the quietest frames
 * - silence gate: long near-silent gaps forced to zero
 * All amounts are 0..1 and 0 means transparent.
 */

export const defaultCleanup = (): CleanupSettings => ({
  enabled: false,
  gateThresholdDb: -55,
  breathReduction: 0,
  noiseReduction: 0,
  silenceGate: false,
});

function frameRmsDb(channels: Float32Array[], start: number, end: number): number {
  let sum = 0;
  let count = 0;
  for (const ch of channels) {
    for (let i = start; i < end && i < ch.length; i++) {
      sum += ch[i] * ch[i];
      count++;
    }
  }
  if (count === 0) return -Infinity;
  const rms = Math.sqrt(sum / count);
  return rms > 0 ? 20 * Math.log10(rms) : -Infinity;
}

/** High-frequency energy ratio via first-difference energy (cheap proxy). */
function hfRatio(channels: Float32Array[], start: number, end: number): number {
  let total = 0;
  let hf = 0;
  for (const ch of channels) {
    for (let i = Math.max(1, start); i < end && i < ch.length; i++) {
      total += ch[i] * ch[i];
      const d = ch[i] - ch[i - 1];
      hf += d * d;
    }
  }
  return total > 0 ? hf / total : 0;
}

export interface CleanupReport {
  gatedRatio: number;
  breathSegments: number;
  noiseFloorDb: number;
}

export function applyCleanup(
  channels: Float32Array[],
  sampleRate: number,
  settings: CleanupSettings,
  analysis?: PitchAnalysis | null,
): { channels: Float32Array[]; report: CleanupReport } {
  const len = channels[0]?.length ?? 0;
  const report: CleanupReport = { gatedRatio: 0, breathSegments: 0, noiseFloorDb: -Infinity };
  if (!settings.enabled || len === 0) {
    return { channels: channels.map((c) => c.slice()), report };
  }
  const out = channels.map((c) => c.slice());
  const frameLen = Math.max(64, Math.round(sampleRate * 0.01)); // 10ms
  const frames = Math.ceil(len / frameLen);
  const gains = new Float32Array(frames).fill(1);

  // Noise floor from the quietest 10% of frames.
  const rmsList: number[] = [];
  for (let f = 0; f < frames; f++) {
    rmsList.push(frameRmsDb(channels, f * frameLen, Math.min(len, (f + 1) * frameLen)));
  }
  const sorted = [...rmsList].filter(Number.isFinite).sort((a, b) => a - b);
  const noiseFloorDb = sorted.length
    ? sorted[Math.min(sorted.length - 1, Math.floor(sorted.length * 0.1))]
    : -Infinity;
  report.noiseFloorDb = noiseFloorDb;

  const gateDb = settings.gateThresholdDb;
  const breathAmount = Math.max(0, Math.min(1, settings.breathReduction));
  const noiseAmount = Math.max(0, Math.min(1, settings.noiseReduction));

  // Voiced lookup from pitch analysis (frame hop may differ; map by time).
  const voicedAt = (timeSec: number): boolean => {
    if (!analysis || analysis.frames.length === 0) return false;
    const idx = Math.min(
      analysis.frames.length - 1,
      Math.max(0, Math.round((timeSec * analysis.sampleRate) / analysis.hopSize)),
    );
    return analysis.frames[idx]?.voiced ?? false;
  };

  let inBreath = false;
  for (let f = 0; f < frames; f++) {
    const start = f * frameLen;
    const end = Math.min(len, start + frameLen);
    const rmsDb = rmsList[f];
    let gain = 1;

    // Expander/gate: below threshold, attenuate proportionally (2:1 down).
    if (gateDb > -79 && rmsDb < gateDb) {
      const below = gateDb - rmsDb;
      gain *= Math.pow(10, (-Math.min(40, below)) / 20);
    }
    // Stationary noise: frames near the noise floor get pulled down.
    if (noiseAmount > 0 && Number.isFinite(noiseFloorDb)) {
      const margin = rmsDb - noiseFloorDb;
      if (margin < 12) {
        const t = Math.max(0, margin / 12);
        gain *= 1 - noiseAmount * 0.85 * (1 - t);
      }
    }
    // Breath: unvoiced + quiet + HF-heavy, but not pure silence.
    if (breathAmount > 0) {
      const timeSec = start / sampleRate;
      const isBreath =
        !voicedAt(timeSec) &&
        rmsDb > noiseFloorDb + 3 &&
        rmsDb < -28 &&
        hfRatio(channels, start, end) > 0.35;
      if (isBreath) {
        gain *= 1 - breathAmount * 0.8;
        if (!inBreath) report.breathSegments++;
      }
      inBreath = isBreath;
    }
    // Silence gate.
    if (settings.silenceGate && rmsDb < -65) gain = 0;

    gains[f] = gain;
  }

  // Smooth gains (attack ~5ms, release ~60ms in frame units).
  const smoothed = new Float32Array(frames);
  let cur = 1;
  for (let f = 0; f < frames; f++) {
    const target = gains[f];
    const coeff = target < cur ? 0.5 : 0.08;
    cur += (target - cur) * coeff;
    smoothed[f] = cur;
  }
  let gated = 0;
  for (let i = 0; i < len; i++) {
    const f = Math.min(frames - 1, Math.floor(i / frameLen));
    const g = smoothed[f];
    if (g < 0.5) gated++;
    if (g !== 1) {
      for (const ch of out) ch[i] *= g;
    }
  }
  report.gatedRatio = len > 0 ? gated / len : 0;
  return { channels: out, report };
}
