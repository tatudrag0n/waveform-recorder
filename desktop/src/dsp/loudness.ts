/**
 * BS.1770-style loudness measurement: K-weighting (shelf + high-pass),
 * gated integrated LUFS, momentary LUFS, and true-peak estimation via
 * 4x cubic oversampling. Pure functions, no Web Audio dependency so the
 * same code runs in tests, export, and MCP analysis.
 */

// K-weighting filter coefficients are sample-rate dependent; compute the
// two biquads from the analog prototypes (ITU-R BS.1770-4 shelf / RLB HP).
function shelfCoeffs(sr: number) {
  const f0 = 1681.974450955533;
  const G = 3.999843853973347;
  const Q = 0.7071752369554196;
  const K = Math.tan((Math.PI * f0) / sr);
  const Vh = Math.pow(10, G / 20);
  const Vb = Math.pow(Vh, 0.4996667741545416);
  const a0 = 1 + K / Q + K * K;
  return {
    b0: (Vh + (Vb * K) / Q + K * K) / a0,
    b1: (2 * (K * K - Vh)) / a0,
    b2: (Vh - (Vb * K) / Q + K * K) / a0,
    a1: (2 * (K * K - 1)) / a0,
    a2: (1 - K / Q + K * K) / a0,
  };
}

function highPassCoeffs(sr: number) {
  const f0 = 38.13547087602444;
  const Q = 0.5003270373238773;
  const K = Math.tan((Math.PI * f0) / sr);
  const a0 = 1 + K / Q + K * K;
  return {
    b0: 1 / a0,
    b1: -2 / a0,
    b2: 1 / a0,
    a1: (2 * (K * K - 1)) / a0,
    a2: (1 - K / Q + K * K) / a0,
  };
}

type Coeffs = ReturnType<typeof shelfCoeffs>;

function biquad(input: Float32Array, c: Coeffs): Float32Array {
  const out = new Float32Array(input.length);
  let x1 = 0, x2 = 0, y1 = 0, y2 = 0;
  for (let i = 0; i < input.length; i++) {
    const x = input[i];
    const y = c.b0 * x + c.b1 * x1 + c.b2 * x2 - c.a1 * y1 - c.a2 * y2;
    out[i] = y;
    x2 = x1; x1 = x; y2 = y1; y1 = y;
  }
  return out;
}

export function kWeighted(channels: Float32Array[], sampleRate: number): Float32Array[] {
  const shelf = shelfCoeffs(sampleRate);
  const hp = highPassCoeffs(sampleRate);
  return channels.map((ch) => biquad(biquad(ch, shelf), hp));
}

/** Integrated gated loudness (LUFS). Returns -Infinity for silence. */
export function integratedLufs(channels: Float32Array[], sampleRate: number): number {
  if (channels.length === 0 || channels[0].length === 0) return -Infinity;
  const weighted = kWeighted(channels, sampleRate);
  const len = Math.min(...weighted.map((c) => c.length));
  const blockLen = Math.max(1, Math.round(sampleRate * 0.4));
  const hop = Math.max(1, Math.round(sampleRate * 0.1));
  const blockEnergies: number[] = [];
  for (let start = 0; start + blockLen <= len; start += hop) {
    let sum = 0;
    for (const ch of weighted) {
      let s = 0;
      for (let i = start; i < start + blockLen; i++) s += ch[i] * ch[i];
      sum += s / blockLen;
    }
    blockEnergies.push(sum);
  }
  if (blockEnergies.length === 0) {
    // Shorter than one block: ungated mean square.
    let sum = 0;
    for (const ch of weighted) {
      let s = 0;
      for (let i = 0; i < len; i++) s += ch[i] * ch[i];
      sum += s / Math.max(1, len);
    }
    return sum > 0 ? -0.691 + 10 * Math.log10(sum) : -Infinity;
  }
  const loudness = (e: number) => -0.691 + 10 * Math.log10(e);
  // Absolute gate -70 LUFS, then relative gate -10 LU below ungated mean.
  const absGated = blockEnergies.filter((e) => e > 0 && loudness(e) > -70);
  if (absGated.length === 0) return -Infinity;
  const meanAbs = absGated.reduce((a, b) => a + b, 0) / absGated.length;
  const relThreshold = loudness(meanAbs) - 10;
  const relGated = absGated.filter((e) => loudness(e) > relThreshold);
  const mean = relGated.reduce((a, b) => a + b, 0) / relGated.length;
  return loudness(mean);
}

/** Momentary (400ms) loudness at a position, for meters. */
export function momentaryLufs(
  channels: Float32Array[],
  sampleRate: number,
  atSec?: number,
): number {
  if (channels.length === 0 || channels[0].length === 0) return -Infinity;
  const weighted = kWeighted(channels, sampleRate);
  const len = Math.min(...weighted.map((c) => c.length));
  const blockLen = Math.min(len, Math.round(sampleRate * 0.4));
  const end = atSec === undefined ? len : Math.min(len, Math.round(atSec * sampleRate));
  const start = Math.max(0, end - blockLen);
  let sum = 0;
  for (const ch of weighted) {
    let s = 0;
    for (let i = start; i < end; i++) s += ch[i] * ch[i];
    sum += s / Math.max(1, end - start);
  }
  return sum > 0 ? -0.691 + 10 * Math.log10(sum) : -Infinity;
}

/** Sample peak (linear). */
export function samplePeak(channels: Float32Array[]): number {
  let peak = 0;
  for (const ch of channels) {
    for (let i = 0; i < ch.length; i++) {
      const a = Math.abs(ch[i]);
      if (a > peak) peak = a;
    }
  }
  return peak;
}

/** True-peak estimate via 4x Catmull-Rom oversampling (linear). */
export function truePeak(channels: Float32Array[]): number {
  let peak = 0;
  for (const ch of channels) {
    const n = ch.length;
    for (let i = 0; i < n; i++) {
      const a = Math.abs(ch[i]);
      if (a > peak) peak = a;
      if (i + 2 < n && i > 0) {
        const p0 = ch[i - 1], p1 = ch[i], p2 = ch[i + 1], p3 = ch[i + 2];
        for (let k = 1; k < 4; k++) {
          const t = k / 4;
          const v =
            0.5 *
            (2 * p1 +
              (-p0 + p2) * t +
              (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t +
              (-p0 + 3 * p1 - 3 * p2 + p3) * t * t * t);
          const av = Math.abs(v);
          if (av > peak) peak = av;
        }
      }
    }
  }
  return peak;
}

export interface LoudnessReport {
  integratedLufs: number;
  truePeakDb: number;
  samplePeakDb: number;
}

export function measureLoudness(channels: Float32Array[], sampleRate: number): LoudnessReport {
  const tp = truePeak(channels);
  const sp = samplePeak(channels);
  return {
    integratedLufs: integratedLufs(channels, sampleRate),
    truePeakDb: tp > 0 ? 20 * Math.log10(tp) : -Infinity,
    samplePeakDb: sp > 0 ? 20 * Math.log10(sp) : -Infinity,
  };
}

/**
 * Gain (dB) to reach target LUFS without exceeding the true-peak ceiling.
 * Returns 0 for silence. Never boosts past the ceiling.
 */
export function normalizationGainDb(
  channels: Float32Array[],
  sampleRate: number,
  targetLufs: number,
  ceilingDbTp = -1,
): number {
  const report = measureLoudness(channels, sampleRate);
  if (!Number.isFinite(report.integratedLufs)) return 0;
  const wanted = targetLufs - report.integratedLufs;
  const maxGain = ceilingDbTp - report.truePeakDb;
  return Math.min(wanted, maxGain);
}

export function applyGainDb(channels: Float32Array[], gainDb: number): Float32Array[] {
  if (Math.abs(gainDb) < 1e-6) return channels.map((c) => c.slice());
  const g = Math.pow(10, gainDb / 20);
  return channels.map((ch) => {
    const out = new Float32Array(ch.length);
    for (let i = 0; i < ch.length; i++) out[i] = ch[i] * g;
    return out;
  });
}
