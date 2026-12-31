import type {
  PitchAnalysis,
  PitchBlob,
  PitchFrame,
  PitchMark,
  ScaleType,
} from "../types/studio";
import { freqToMidi, snapMidiToScale } from "./musicTheory";

let blobCounter = 1;
export function nextBlobId(): string {
  return `blob_${blobCounter++}`;
}

export function mixToMono(channels: Float32Array[]): Float32Array {
  if (channels.length === 0) return new Float32Array(0);
  if (channels.length === 1) return channels[0];
  const len = channels[0].length;
  const mono = new Float32Array(len);
  const scale = 1 / channels.length;
  for (let i = 0; i < len; i++) {
    let sum = 0;
    for (let c = 0; c < channels.length; c++) {
      sum += channels[c][i];
    }
    mono[i] = sum * scale;
  }
  return mono;
}

export function computeWaveformPeaks(
  mono: Float32Array,
  bins = 600,
): Float32Array {
  const peaks = new Float32Array(bins);
  if (mono.length === 0) return peaks;
  const step = mono.length / bins;
  for (let b = 0; b < bins; b++) {
    const start = Math.floor(b * step);
    const end = Math.min(mono.length, Math.floor((b + 1) * step));
    let maxAbs = 0;
    for (let i = start; i < end; i++) {
      const a = Math.abs(mono[i]);
      if (a > maxAbs) maxAbs = a;
    }
    peaks[b] = maxAbs;
  }
  return peaks;
}

export function computeMinMaxPeaks(
  channels: Float32Array[],
  bins = 320,
): number[] {
  const mono = mixToMono(channels);
  const out = new Array<number>(bins * 2).fill(0);
  if (mono.length === 0) return out;
  const step = mono.length / bins;
  for (let b = 0; b < bins; b++) {
    const start = Math.floor(b * step);
    const end = Math.min(mono.length, Math.max(start + 1, Math.floor((b + 1) * step)));
    let min = 0;
    let max = 0;
    for (let i = start; i < end; i++) {
      const v = mono[i];
      if (v < min) min = v;
      if (v > max) max = v;
    }
    out[b * 2] = min;
    out[b * 2 + 1] = max;
  }
  return out;
}

// Reusable 2048-point Radix-2 FFT workspace for exact O(N log N) YIN
const YIN_N = 2048;
const YIN_W = 1024;
const fftBitRev = new Uint16Array(YIN_N);
const fftCos = new Float32Array(YIN_N / 2);
const fftSin = new Float32Array(YIN_N / 2);
{
  const logN = 11; // 2^11 = 2048
  for (let i = 0; i < YIN_N; i++) {
    let rev = 0;
    for (let b = 0; b < logN; b++) {
      rev = (rev << 1) | ((i >> b) & 1);
    }
    fftBitRev[i] = rev;
  }
  for (let i = 0; i < YIN_N / 2; i++) {
    const angle = (-2 * Math.PI * i) / YIN_N;
    fftCos[i] = Math.cos(angle);
    fftSin[i] = Math.sin(angle);
  }
}

function fftInPlace(re: Float32Array, im: Float32Array, inverse: boolean): void {
  for (let i = 0; i < YIN_N; i++) {
    const j = fftBitRev[i];
    if (i < j) {
      let tmp = re[i];
      re[i] = re[j];
      re[j] = tmp;
      tmp = im[i];
      im[i] = im[j];
      im[j] = tmp;
    }
  }

  const sign = inverse ? -1 : 1;
  for (let size = 2; size <= YIN_N; size <<= 1) {
    const half = size >> 1;
    const step = YIN_N / size;
    for (let start = 0; start < YIN_N; start += size) {
      for (let k = 0; k < half; k++) {
        const twIdx = k * step;
        const wr = fftCos[twIdx];
        const wi = sign * fftSin[twIdx];
        const even = start + k;
        const odd = even + half;
        const tr = wr * re[odd] - wi * im[odd];
        const ti = wr * im[odd] + wi * re[odd];
        re[odd] = re[even] - tr;
        im[odd] = im[even] - ti;
        re[even] += tr;
        im[even] += ti;
      }
    }
  }

  if (inverse) {
    const invN = 1 / YIN_N;
    for (let i = 0; i < YIN_N; i++) {
      re[i] *= invN;
      im[i] *= invN;
    }
  }
}

const wsZRe = new Float32Array(YIN_N);
const wsZIm = new Float32Array(YIN_N);
const wsCRe = new Float32Array(YIN_N);
const wsCIm = new Float32Array(YIN_N);
const wsDiff = new Float32Array(YIN_W + 2);
const wsCmndf = new Float32Array(YIN_W + 2);
const wsNd = new Float32Array(YIN_W + 2);

/**
 * Exact FFT-accelerated YIN pitch detector on a single window starting at `startSample`.
 */
export function yinDetectWindow(
  mono: Float32Array,
  startSample: number,
  sampleRate: number,
  frameSize = 2048,
  minFreq = 55,
  maxFreq = 1100,
  yinThreshold = 0.16,
): { freq: number; confidence: number; rms: number; zcr: number } {
  const N = frameSize === YIN_N ? YIN_N : YIN_N;
  const W = N >> 1;
  if (startSample + N > mono.length) {
    return { freq: 0, confidence: 0, rms: 0, zcr: 0 };
  }

  let sumSq = 0;
  let crossings = 0;
  let e0 = 0;
  for (let i = 0; i < N; i++) {
    const s = mono[startSample + i];
    const sq = s * s;
    sumSq += sq;
    if (i < W) e0 += sq;
    if (i > 0) {
      const prev = mono[startSample + i - 1];
      if ((prev >= 0 && s < 0) || (prev < 0 && s >= 0)) crossings++;
    }
    // Pack a (first W samples) into real, b (all N samples) into imag
    wsZRe[i] = i < W ? s : 0;
    wsZIm[i] = s;
  }

  const rms = Math.sqrt(sumSq / N);
  const zcr = crossings / N;

  if (rms < 1e-4) {
    return { freq: 0, confidence: 0, rms, zcr };
  }

  const tauMin = Math.max(2, Math.floor(sampleRate / maxFreq));
  const tauMax = Math.min(W - 2, Math.floor(sampleRate / minFreq));
  if (tauMax <= tauMin) {
    return { freq: 0, confidence: 0, rms, zcr };
  }

  // Compute cross-correlation r(tau) = sum_{j=0..W-1} a[j] * b[j + tau] via single packed FFT + IFFT
  fftInPlace(wsZRe, wsZIm, false);

  for (let k = 0; k < N; k++) {
    const kNeg = k === 0 ? 0 : N - k;
    const zkr = wsZRe[k];
    const zki = wsZIm[k];
    const znr = wsZRe[kNeg];
    const zni = wsZIm[kNeg];

    // A[k] = 0.5 * (Z[k] + conj(Z[-k]))
    const ar = 0.5 * (zkr + znr);
    const ai = 0.5 * (zki - zni);
    // B[k] = 0.5 * (-i) * (Z[k] - conj(Z[-k])) = 0.5 * (zki + zni, -(zkr - znr))
    const br = 0.5 * (zki + zni);
    const bi = -0.5 * (zkr - znr);

    // conj(A[k]) * B[k]
    wsCRe[k] = ar * br + ai * bi;
    wsCIm[k] = ar * bi - ai * br;
  }

  fftInPlace(wsCRe, wsCIm, true);

  // Prefix running window energy E(tau) and exact YIN difference d(tau)
  let eTau = e0;
  let runningSum = 0;
  wsCmndf[0] = 1;
  for (let tau = 1; tau <= tauMax + 1; tau++) {
    const outS = mono[startSample + tau - 1];
    const inS = mono[startSample + tau - 1 + W];
    eTau = eTau - outS * outS + inS * inS;
    const d = Math.max(0, e0 + eTau - 2 * wsCRe[tau]);
    wsDiff[tau] = d;
    wsNd[tau] = e0 + eTau > 1e-12 ? d / (e0 + eTau) : 1;
    runningSum += d;
    wsCmndf[tau] = runningSum > 1e-12 ? (d * tau) / runningSum : 1;
  }

  // Find first local minimum below threshold
  let tauEstimate = -1;
  for (let tau = tauMin; tau <= tauMax; tau++) {
    if (wsCmndf[tau] < yinThreshold) {
      while (tau + 1 <= tauMax && wsCmndf[tau + 1] < wsCmndf[tau]) {
        tau++;
      }
      tauEstimate = tau;
      break;
    }
  }

  // Fallback to global minimum in search range
  if (tauEstimate === -1) {
    let minVal = Infinity;
    for (let tau = tauMin; tau <= tauMax; tau++) {
      if (wsCmndf[tau] < minVal) {
        minVal = wsCmndf[tau];
        tauEstimate = tau;
      }
    }
  }

  if (tauEstimate <= 1) {
    return { freq: 0, confidence: 0, rms, zcr };
  }

  // 倍音誤判定の是正（サブハーモニック確認）。
  // 奇数倍音が弱い声（基音より 2 倍音が強い等）では半周期でも波形がほぼ重なり、
  // CMNDF が閾値を切って 1 オクターブ上に化ける。3 倍音が突出すれば T/3 でも起きる。
  // 候補 tau に対して 2tau / 3tau の近傍最小が「CMNDF で 0.55 倍未満」かつ
  // 「正規化差分 nd が絶対量で 0.002 以上小さい」なら、真の周期はそちら。
  // 本物の高音では nd[tau] 自体がほぼ 0 で絶対量の条件を満たさず、息混じりで
  // nd が全体に大きい場合は CMNDF 比の条件を満たさないため、誤って下げない。
  for (let iter = 0; iter < 3; iter++) {
    let jumped = false;
    for (const mult of [2, 3]) {
      const center = tauEstimate * mult;
      if (center > tauMax) continue;
      const rad = Math.max(2, Math.round(center * 0.02));
      let bestTau = -1;
      let bestVal = Infinity;
      for (
        let tau = Math.max(tauMin, center - rad);
        tau <= Math.min(tauMax, center + rad);
        tau++
      ) {
        if (wsCmndf[tau] < bestVal) {
          bestVal = wsCmndf[tau];
          bestTau = tau;
        }
      }
      if (bestTau <= 0) continue;
      if (
        bestVal < wsCmndf[tauEstimate] * 0.55 &&
        wsNd[tauEstimate] - wsNd[bestTau] > 0.002
      ) {
        tauEstimate = bestTau;
        jumped = true;
        break;
      }
    }
    if (!jumped) break;
  }

  const confidence = Math.max(0, Math.min(1, 1 - wsCmndf[tauEstimate]));

  // Parabolic interpolation around tauEstimate
  const s0 = wsCmndf[tauEstimate - 1];
  const s1 = wsCmndf[tauEstimate];
  const s2 = wsCmndf[tauEstimate + 1];
  const denom = 2 * (s0 - 2 * s1 + s2);
  let betterTau = tauEstimate;
  if (Math.abs(denom) > 1e-12) {
    const delta = (s0 - s2) / denom;
    if (Math.abs(delta) < 1) {
      betterTau = tauEstimate + delta;
    }
  }

  const freq = betterTau > 0 ? sampleRate / betterTau : 0;
  return { freq, confidence, rms, zcr };
}

function median(values: number[]): number {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  return sorted.length % 2 === 1
    ? sorted[mid]
    : (sorted[mid - 1] + sorted[mid]) * 0.5;
}

export function smoothPitchFrames(frames: PitchFrame[]): void {
  // 1. Bridge 1-2 frame unvoiced micro-dropouts inside sustained phrases
  for (let i = 1; i < frames.length - 1; i++) {
    if (!frames[i].voiced) {
      const prev = frames[i - 1];
      const next = frames[i + 1];
      if (
        prev.voiced &&
        next.voiced &&
        Math.abs(prev.midi - next.midi) < 2.0 &&
        frames[i].rms > prev.rms * 0.25
      ) {
        frames[i].voiced = true;
        frames[i].midi = (prev.midi + next.midi) * 0.5;
        frames[i].freq = 440 * Math.pow(2, (frames[i].midi - 69) / 12);
        frames[i].confidence = Math.min(prev.confidence, next.confidence);
      }
    }
  }

  // 2. 5-frame median filter for octave jumps (keep real vibrato smooth)
  const rawMidis = frames.map((f) => (f.voiced ? f.midi : 0));
  for (let i = 0; i < frames.length; i++) {
    if (!frames[i].voiced) continue;
    const neighborhood: number[] = [];
    for (let k = Math.max(0, i - 2); k <= Math.min(frames.length - 1, i + 2); k++) {
      if (rawMidis[k] > 0) neighborhood.push(rawMidis[k]);
    }
    if (neighborhood.length >= 3) {
      const med = median(neighborhood);
      // Correct gross octave error (> 8 semitones outlier)
      if (Math.abs(rawMidis[i] - med) > 7.5) {
        frames[i].midi = med;
        frames[i].freq = 440 * Math.pow(2, (med - 69) / 12);
      }
    }
  }

  // 3. オクターブ誤検出の折り返し。
  //    実唱は 1〜2 フレームだけ 2 倍/1/2 倍の周波数に化けることがあり、5 フレーム中央値
  //    では直りきらない（誤検出が連続すると中央値も引っ張られる）。9 フレームの
  //    局所中央値に対して「ほぼ正確な 12 半音単位のズレ」だけを畳み戻す。
  const med9 = new Array<number>(frames.length).fill(0);
  for (let i = 0; i < frames.length; i++) {
    if (!frames[i].voiced) continue;
    const win: number[] = [];
    for (let k = Math.max(0, i - 4); k <= Math.min(frames.length - 1, i + 4); k++) {
      if (frames[k].voiced && frames[k].midi > 0) win.push(frames[k].midi);
    }
    if (win.length >= 4) med9[i] = median(win);
  }
  for (let i = 0; i < frames.length; i++) {
    if (!frames[i].voiced || med9[i] <= 0) continue;
    const d = frames[i].midi - med9[i];
    const oct = Math.round(d / 12) * 12;
    if (oct !== 0 && Math.abs(d) >= 10 && Math.abs(d - oct) < 1.6) {
      frames[i].midi -= oct;
      frames[i].freq = 440 * Math.pow(2, (frames[i].midi - 69) / 12);
    }
  }

  // 4. 残った 1 フレームのジッタを 3 点中央値で均す（ビブラートはほぼ動かない）
  const afterFold = frames.map((f) => (f.voiced ? f.midi : 0));
  for (let i = 1; i < frames.length - 1; i++) {
    if (!frames[i].voiced) continue;
    const a = afterFold[i - 1];
    const b = afterFold[i];
    const c = afterFold[i + 1];
    if (a > 0 && c > 0) {
      const m = median([a, b, c]);
      if (Math.abs(m - b) > 0.4 && Math.abs(m - b) < 7) {
        frames[i].midi = m;
        frames[i].freq = 440 * Math.pow(2, (m - 69) / 12);
      }
    }
  }
  // 5. 孤立したトゲ落とし。前後 ±5 フレームがほぼ同じ音なのに自分だけ跳ねている
  //    フレームは倍音の誤検出なので、11 フレーム中央値へ寄せる（本物の音の移行は残す）。
  const stable = frames.map((f) => (f.voiced ? f.midi : 0));
  for (let i = 5; i < frames.length - 5; i++) {
    if (!frames[i].voiced) continue;
    const a = stable[i - 5];
    const b = stable[i + 5];
    if (a <= 0 || b <= 0) continue;
    if (Math.abs(a - b) > 2.5) continue; // 実際に音が動いている区間は触らない
    const win: number[] = [];
    for (let k = i - 5; k <= i + 5; k++) {
      if (stable[k] > 0) win.push(stable[k]);
    }
    if (win.length < 7) continue;
    const m = median(win);
    if (Math.abs(stable[i] - m) > 1.5) {
      frames[i].midi = m;
      frames[i].freq = 440 * Math.pow(2, (m - 69) / 12);
    }
  }
}

/**
 * 極端に短い断片ブロブを隣のノートへ吸収する（編集画面の「ちぎれ」を減らす）。
 */
function mergeTinyBlobs(blobs: PitchBlob[], minDur = 0.045): PitchBlob[] {
  if (blobs.length <= 1) return blobs;
  const out: PitchBlob[] = [];
  for (const b of blobs) {
    const prev = out[out.length - 1];
    const dur = b.endTime - b.startTime;
    if (prev) {
      const gap = b.startTime - prev.endTime;
      const sameNote = Math.abs(b.rawMidi - prev.rawMidi) <= 2;
      if (dur < 0.035 || (sameNote && gap < 0.03 && dur < minDur)) {
        prev.endTime = Math.max(prev.endTime, b.endTime);
        prev.meanEnergy = Math.max(prev.meanEnergy, b.meanEnergy);
        continue;
      }
    }
    out.push({ ...b });
  }
  return out;
}

/**
 * Extract pitch-synchronous marks for TD-PSOLA synthesis.
 * Uses a gently low-passed guide signal to lock phase cleanly to fundamental peaks.
 */
export function extractPitchMarks(
  mono: Float32Array,
  frames: PitchFrame[],
  sampleRate: number,
  hopSize: number,
): PitchMark[] {
  const len = mono.length;
  if (len === 0) return [];

  // 1-pole lowpass guide around ~900 Hz to stabilize fundamental glottal peak picking
  const guide = new Float32Array(len);
  const fc = 900;
  const rc = 1 / (2 * Math.PI * fc);
  const dt = 1 / sampleRate;
  const alpha = dt / (rc + dt);
  let y = 0;
  for (let i = 0; i < len; i++) {
    y += alpha * (mono[i] - y);
    guide[i] = y;
  }

  const marks: PitchMark[] = [];
  let pos = 0;

  while (pos < len) {
    const frameIdx = Math.min(
      frames.length - 1,
      Math.max(0, Math.round(pos / hopSize)),
    );
    const frame = frames[frameIdx];

    if (!frame || !frame.voiced || frame.freq <= 0) {
      marks.push({
        sample: pos,
        period: hopSize,
        f0: 0,
        voiced: false,
      });
      pos += hopSize;
      continue;
    }

    const period = Math.max(24, Math.min(2000, sampleRate / frame.freq));
    const searchRad = Math.max(4, Math.floor(period * 0.32));
    const sMin = Math.max(0, Math.floor(pos - searchRad));
    const sMax = Math.min(len - 1, Math.floor(pos + searchRad));

    let bestIdx = Math.min(len - 1, Math.round(pos));
    let bestVal = -Infinity;
    for (let i = sMin; i <= sMax; i++) {
      if (guide[i] > bestVal) {
        bestVal = guide[i];
        bestIdx = i;
      }
    }

    // Ensure strictly advancing marks
    if (marks.length > 0 && bestIdx <= marks[marks.length - 1].sample) {
      bestIdx = Math.min(
        len - 1,
        marks[marks.length - 1].sample + Math.max(12, Math.round(period * 0.6)),
      );
    }

    marks.push({
      sample: bestIdx,
      period,
      f0: frame.freq,
      voiced: true,
    });

    pos = bestIdx + period;
  }

  return marks;
}

/**
 * Note segmentation by optimal piecewise-constant fitting (dynamic
 * programming) over the pitch contour, with a boundary bonus at energy
 * dips so re-articulated same-pitch notes (E E, C C) still split.
 *
 * The previous greedy splitter compared against a recent-pitch median with
 * a 0.85-semitone threshold and bridged unvoiced gaps up to 55 ms, so
 * semitone steps sung flat (E -> F at -34 cents) and same-pitch repeats
 * merged into one blob and the correction center landed on the wrong note.
 */
export function segmentPitchBlobs(
  frames: PitchFrame[],
  keyRoot = 0,
  scale: ScaleType = "major",
  customNotes?: boolean[],
): PitchBlob[] {
  const blobs: PitchBlob[] = [];
  if (frames.length === 0) return blobs;

  const hopDur = frames.length > 1 ? frames[1].time - frames[0].time : 256 / 44100;
  const fps = 1 / hopDur;
  // Unvoiced gaps of 1-2 frames are micro-dropouts; 3+ frames is a real
  // note separation (release + attack) and always splits.
  const maxBridgeGap = 2;
  const minSegFrames = Math.max(4, Math.round(0.04 * fps));
  const maxSegFrames = Math.round(3.0 * fps);
  // Boundary penalty in semitone^2 * frames. A sustained 0.5-semitone step
  // between two 0.5 s notes gains ~11, vibrato-only splits gain far less.
  const penalty = 0.045 * fps;
  const dipBonusMax = 0.095 * fps;

  // Boundary bonus per frame index j (boundary sits before frame j):
  // deep RMS dip relative to the peaks on both sides = re-articulation.
  const dipWindow = Math.max(6, Math.round(0.15 * fps));
  const boundaryBonus = new Float64Array(frames.length);
  for (let j = 1; j < frames.length; j++) {
    let peakL = 0;
    let peakR = 0;
    for (let k = Math.max(0, j - dipWindow); k < j - 2; k++) {
      if (frames[k].rms > peakL) peakL = frames[k].rms;
    }
    for (let k = j + 3; k < Math.min(frames.length, j + dipWindow); k++) {
      if (frames[k].rms > peakR) peakR = frames[k].rms;
    }
    const peak = Math.min(peakL, peakR);
    if (peak <= 1e-6) continue;
    const dip = Math.min(frames[j - 1].rms, frames[j].rms);
    const ratio = dip / peak;
    if (ratio < 0.5) {
      const depth = (0.5 - ratio) / 0.5;
      boundaryBonus[j] = dipBonusMax * depth * depth;
    }
  }

  // Voiced runs, bridging only micro-dropouts.
  const runs: Array<[number, number]> = [];
  let runStart = -1;
  let gap = 0;
  for (let i = 0; i < frames.length; i++) {
    const voiced = frames[i].voiced && frames[i].midi > 0;
    if (voiced) {
      if (runStart === -1) runStart = i;
      gap = 0;
    } else if (runStart !== -1) {
      gap++;
      if (gap > maxBridgeGap) {
        runs.push([runStart, i - gap]);
        runStart = -1;
        gap = 0;
      }
    }
  }
  if (runStart !== -1) runs.push([runStart, frames.length - gap]);

  const pushBlob = (segFrames: PitchFrame[]) => {
    if (segFrames.length === 0) return;
    const startTime = segFrames[0].time - hopDur * 0.5;
    const endTime = segFrames[segFrames.length - 1].time + hopDur * 0.5;
    if (endTime - startTime < 0.035) return;
    const voiced = segFrames.filter((f) => f.voiced && f.midi > 0);
    if (voiced.length === 0) return;
    // Trimmed median: exclude scoop/transition edges, then outliers.
    const trim =
      voiced.length >= 16 ? Math.floor(voiced.length * 0.12) : 0;
    const core = voiced.slice(trim, voiced.length - trim || undefined);
    const firstMed = median(core.map((f) => f.midi));
    const inliers = core
      .map((f) => f.midi)
      .filter((m) => Math.abs(m - firstMed) <= 0.7);
    const rawMidi = inliers.length > 0 ? median(inliers) : firstMed;
    const meanEnergy =
      segFrames.reduce((s, f) => s + f.rms, 0) / segFrames.length;
    blobs.push({
      id: nextBlobId(),
      startTime,
      endTime,
      rawMidi,
      targetMidi: snapMidiToScale(rawMidi, keyRoot, scale, customNotes),
      correctionOverride: null,
      vibratoScaleOverride: null,
      formantOverride: null,
      retuneOverride: null,
      gainDb: 0,
      meanEnergy,
    });
  };

  for (const [runS, runE] of runs) {
    const n = runE - runS;
    if (n <= 0) continue;
    if (n < minSegFrames) {
      pushBlob(frames.slice(runS, runE));
      continue;
    }

    // Filled + median-smoothed pitch for the fitting cost (scoop spikes and
    // bridged dropouts should not dominate the SSE).
    const filled = new Float64Array(n);
    let lastMidi = frames[runS].midi;
    for (let i = 0; i < n; i++) {
      const f = frames[runS + i];
      if (f.voiced && f.midi > 0) lastMidi = f.midi;
      filled[i] = lastMidi;
    }
    // Back-fill any leading unvoiced (shouldn't happen, run starts voiced).
    const smoothed = new Float64Array(n);
    for (let i = 0; i < n; i++) {
      const lo = Math.max(0, i - 2);
      const hi = Math.min(n - 1, i + 2);
      const win: number[] = [];
      for (let k = lo; k <= hi; k++) win.push(filled[k]);
      smoothed[i] = median(win);
    }
    const prefix = new Float64Array(n + 1);
    const prefix2 = new Float64Array(n + 1);
    for (let i = 0; i < n; i++) {
      prefix[i + 1] = prefix[i] + smoothed[i];
      prefix2[i + 1] = prefix2[i] + smoothed[i] * smoothed[i];
    }
    const segCost = (a: number, b: number): number => {
      const len = b - a;
      const sum = prefix[b] - prefix[a];
      return Math.max(0, prefix2[b] - prefix2[a] - (sum * sum) / len);
    };

    const dp = new Float64Array(n + 1).fill(Infinity);
    const back = new Int32Array(n + 1).fill(-1);
    dp[0] = -penalty; // first segment pays no boundary penalty
    for (let i = minSegFrames; i <= n; i++) {
      const jMin = Math.max(0, i - maxSegFrames);
      for (let j = jMin; j <= i - minSegFrames; j++) {
        if (!Number.isFinite(dp[j])) continue;
        if (j > 0 && j < minSegFrames) continue;
        const bonus = j > 0 ? boundaryBonus[runS + j] : 0;
        const total = dp[j] + segCost(j, i) + penalty - bonus;
        if (total < dp[i]) {
          dp[i] = total;
          back[i] = j;
        }
      }
    }
    if (!Number.isFinite(dp[n]) || back[n] === -1) {
      pushBlob(frames.slice(runS, runE));
      continue;
    }
    const cuts: number[] = [];
    for (let i = n; i > 0; i = back[i]) cuts.push(i);
    cuts.push(0);
    cuts.reverse();
    for (let c = 0; c + 1 < cuts.length; c++) {
      pushBlob(frames.slice(runS + cuts[c], runS + cuts[c + 1]));
    }
  }

  // Absorb tiny transition fragments (< 70 ms) into an adjacent blob with
  // the same target note; they are scoop onsets, not separate notes.
  const merged: PitchBlob[] = [];
  for (const b of blobs) {
    const prev = merged[merged.length - 1];
    if (
      prev &&
      b.endTime - b.startTime < 0.07 &&
      b.targetMidi === prev.targetMidi &&
      b.startTime - prev.endTime < 0.05
    ) {
      prev.endTime = b.endTime;
      continue;
    }
    merged.push(b);
  }
  for (let i = merged.length - 2; i >= 0; i--) {
    const b = merged[i];
    const next = merged[i + 1];
    if (
      b.endTime - b.startTime < 0.07 &&
      b.targetMidi === next.targetMidi &&
      next.startTime - b.endTime < 0.05
    ) {
      next.startTime = b.startTime;
      merged.splice(i, 1);
    }
  }
  return merged;
}

export function splitPitchBlob(
  blobs: PitchBlob[],
  blobId: string,
  splitTime: number,
  frames: PitchFrame[],
): PitchBlob[] {
  const idx = blobs.findIndex((b) => b.id === blobId);
  if (idx === -1) return blobs;
  const target = blobs[idx];
  if (
    splitTime <= target.startTime + 0.03 ||
    splitTime >= target.endTime - 0.03
  ) {
    return blobs;
  }

  const calcStats = (start: number, end: number, fallbackMidi: number) => {
    const sub = frames.filter(
      (f) => f.voiced && f.time >= start && f.time <= end,
    );
    if (sub.length === 0) {
      return { rawMidi: fallbackMidi, meanEnergy: target.meanEnergy };
    }
    return {
      rawMidi: median(sub.map((f) => f.midi)),
      meanEnergy: sub.reduce((s, f) => s + f.rms, 0) / sub.length,
    };
  };

  const leftStats = calcStats(target.startTime, splitTime, target.rawMidi);
  const rightStats = calcStats(splitTime, target.endTime, target.rawMidi);

  const delta = target.targetMidi - target.rawMidi;

  const left: PitchBlob = {
    ...target,
    id: nextBlobId(),
    endTime: splitTime,
    rawMidi: leftStats.rawMidi,
    targetMidi: Math.round(leftStats.rawMidi + delta),
    meanEnergy: leftStats.meanEnergy,
  };
  const right: PitchBlob = {
    ...target,
    id: nextBlobId(),
    startTime: splitTime,
    rawMidi: rightStats.rawMidi,
    targetMidi: Math.round(rightStats.rawMidi + delta),
    meanEnergy: rightStats.meanEnergy,
  };

  const next = [...blobs];
  next.splice(idx, 1, left, right);
  return next;
}

export function analyzePitch(
  channels: Float32Array[],
  sampleRate: number,
  keyRoot = 0,
  scale: ScaleType = "major",
  customNotes?: boolean[],
): PitchAnalysis {
  const mono = mixToMono(channels);
  const frameSize = 2048;
  const hopSize = 256;
  const duration = mono.length / sampleRate;

  // Find peak RMS for adaptive noise floor
  let maxRms = 0;
  const totalFrames = Math.max(
    1,
    Math.floor(Math.max(0, mono.length - frameSize) / hopSize) + 1,
  );
  const rawResults: Array<{
    time: number;
    freq: number;
    confidence: number;
    rms: number;
    zcr: number;
  }> = new Array(totalFrames);

  for (let i = 0; i < totalFrames; i++) {
    const startSample = i * hopSize;
    const centerTime = (startSample + frameSize * 0.5) / sampleRate;
    const res = yinDetectWindow(mono, startSample, sampleRate, frameSize);
    if (res.rms > maxRms) maxRms = res.rms;
    rawResults[i] = {
      time: centerTime,
      ...res,
    };
  }

  const rmsGate = Math.max(0.004, maxRms * 0.045);
  const frames: PitchFrame[] = rawResults.map((r) => {
    const voiced =
      r.rms >= rmsGate &&
      r.confidence >= 0.75 &&
      r.freq >= 55 &&
      r.freq <= 1100 &&
      r.zcr < 0.22;
    const midi = voiced ? freqToMidi(r.freq) : 0;
    return {
      time: r.time,
      freq: voiced ? r.freq : 0,
      midi,
      confidence: r.confidence,
      rms: r.rms,
      voiced,
    };
  });

  smoothPitchFrames(frames);
  const marks = extractPitchMarks(mono, frames, sampleRate, hopSize);
  const blobs = mergeTinyBlobs(segmentPitchBlobs(frames, keyRoot, scale, customNotes));
  const waveformPeaks = computeWaveformPeaks(mono, 600);

  return {
    sampleRate,
    hopSize,
    frameSize,
    duration,
    frames,
    marks,
    blobs,
    waveformPeaks,
  };
}
