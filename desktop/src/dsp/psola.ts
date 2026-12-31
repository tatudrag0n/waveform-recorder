import type {
  PitchAnalysis,
  PitchBlob,
  PitchDrawPoint,
  PitchSettings,
} from "../types/studio";
import { midiToFreq, snapMidiToScale } from "./musicTheory";

export interface CompiledPitchCurve {
  targetMidis: Float32Array;
  formants: Float32Array;
  gains: Float32Array;
}

/**
 * Compile final target MIDI, formant shift, and gain per analysis frame,
 * combining PitchBlobs, global PitchSettings, Retune Speed smoothing, and freehand drawn pitch.
 */
export function compileTargetPitchCurve(
  analysis: PitchAnalysis,
  blobs: PitchBlob[],
  settings: PitchSettings,
  drawnPitch: PitchDrawPoint[] = [],
): CompiledPitchCurve {
  const frames = analysis.frames;
  const n = frames.length;
  const targetMidis = new Float32Array(n);
  const formants = new Float32Array(n);
  const gains = new Float32Array(n);
  gains.fill(1);

  if (n === 0) {
    return { targetMidis, formants, gains };
  }

  const hopDur = n > 1 ? frames[1].time - frames[0].time : analysis.hopSize / analysis.sampleRate;
  const sortedBlobs = [...blobs].sort((a, b) => a.startTime - b.startTime);
  const sortedDraw = [...drawnPitch].sort((a, b) => a.time - b.time);

  let blobPtr = 0;
  let drawPtr = 0;

  // First pass: compute raw desired delta per frame before retune smoothing
  const desiredDeltas = new Float32Array(n);
  const frameRetuneMs = new Float32Array(n).fill(settings.retuneSpeedMs);

  for (let i = 0; i < n; i++) {
    const f = frames[i];
    if (!f.voiced || f.midi <= 0) {
      targetMidis[i] = 0;
      // Sibilant/consonant editing: unvoiced material near a note takes
      // that note's sibilantGainDb (separate from the voiced gain).
      let nearest: PitchBlob | null = null;
      let nearestDist = Infinity;
      for (const b of sortedBlobs) {
        const dist = f.time < b.startTime ? b.startTime - f.time
          : f.time > b.endTime ? f.time - b.endTime : 0;
        if (dist < nearestDist) { nearestDist = dist; nearest = b; }
      }
      if (nearest && nearestDist <= 0.15 && Math.abs(nearest.sibilantGainDb ?? 0) > 0.01) {
        gains[i] = Math.pow(10, Math.max(-40, Math.min(12, nearest.sibilantGainDb ?? 0)) / 20);
      }
      continue;
    }

    const t = f.time;
    while (blobPtr < sortedBlobs.length && sortedBlobs[blobPtr].endTime < t - hopDur * 0.5) {
      blobPtr++;
    }
    const blob =
      blobPtr < sortedBlobs.length &&
      t >= sortedBlobs[blobPtr].startTime - hopDur * 0.5 &&
      t <= sortedBlobs[blobPtr].endTime + hopDur * 0.5
        ? sortedBlobs[blobPtr]
        : null;

    if (blob) {
      // -60 dB floor so agent-muted notes (gainDb -60) are effectively silent.
      gains[i] = Math.pow(10, Math.max(-60, Math.min(18, blob.gainDb)) / 20);
      formants[i] = blob.formantOverride ?? settings.formantShift;
    } else {
      formants[i] = settings.formantShift;
    }

    if (!settings.enabled || settings.bypass) {
      desiredDeltas[i] = 0;
      formants[i] = 0;
      targetMidis[i] = f.midi;
      continue;
    }

    if (blob?.retuneOverride != null) frameRetuneMs[i] = blob.retuneOverride;
    const corr = blob?.correctionOverride ?? settings.correction;
    const vibCut = blob?.vibratoScaleOverride ?? settings.vibratoCut;
    const vibScale = 1 - vibCut; // 0 = flattened, 1 = natural, >1 = exaggerated

    const rawCenter = blob ? blob.rawMidi : f.midi;
    const targetCenter = blob
      ? blob.targetMidi
      : snapMidiToScale(
          f.midi,
          settings.keyRoot,
          settings.scale,
          settings.customNotes,
        );

    const deviation = f.midi - rawCenter;
    // Flex-Tune: notes already within ~25 cents of target are corrected
    // less, ramping to full correction by ~75 cents off.
    const flex = Math.max(0, Math.min(1, settings.flexTune ?? 0));
    const offCents = Math.abs(targetCenter - rawCenter) * 100;
    const flexScale = flex > 0
      ? 1 - flex * Math.max(0, Math.min(1, (75 - offCents) / 50)) * 0.85
      : 1;
    const blendedCenter = rawCenter + (targetCenter - rawCenter) * corr * flexScale;
    let desiredMidi = blendedCenter + deviation * vibScale;

    // Apply freehand drawn pitch curve if near any drawn control point
    if (sortedDraw.length > 0) {
      while (drawPtr < sortedDraw.length - 1 && sortedDraw[drawPtr + 1].time < t) {
        drawPtr++;
      }
      const p0 = sortedDraw[drawPtr];
      const p1 = drawPtr + 1 < sortedDraw.length ? sortedDraw[drawPtr + 1] : null;
      if (p1 && t >= p0.time && t <= p1.time && p1.time - p0.time < 0.12) {
        const frac = (t - p0.time) / Math.max(1e-5, p1.time - p0.time);
        desiredMidi = p0.midi + (p1.midi - p0.midi) * frac;
      } else if (Math.abs(t - p0.time) < 0.03) {
        desiredMidi = p0.midi;
      }
    }

    desiredDeltas[i] = Math.max(-24, Math.min(24, desiredMidi - f.midi));
  }

  if (!settings.enabled || settings.bypass) {
    return { targetMidis, formants, gains };
  }

  // Second pass: Retune Speed smoothing on pitch shift delta.
  // Per-note retuneOverride (range-applied preset) wins over the global value.
  let prevDelta = 0;
  let wasVoiced = false;

  for (let i = 0; i < n; i++) {
    const f = frames[i];
    if (!f.voiced || f.midi <= 0) {
      targetMidis[i] = 0;
      wasVoiced = false;
      prevDelta = 0;
      continue;
    }
    const tau = Math.max(0, frameRetuneMs[i]) / 1000;
    const alpha = tau > 1e-4 ? Math.exp(-hopDur / tau) : 0;

    if (!wasVoiced) {
      // At phrase onset: hard-tune snaps immediately if alpha == 0,
      // otherwise smoothly pulls in from natural onset over retuneSpeedMs
      prevDelta = alpha === 0 ? desiredDeltas[i] : desiredDeltas[i] * (1 - alpha);
      wasVoiced = true;
    } else {
      prevDelta = prevDelta * alpha + desiredDeltas[i] * (1 - alpha);
    }

    targetMidis[i] = Math.max(24, Math.min(108, f.midi + prevDelta));
  }

  return { targetMidis, formants, gains };
}

function sampleLinear(buf: Float32Array, idx: number): number {
  if (idx <= 0) return buf[0] ?? 0;
  const max = buf.length - 1;
  if (idx >= max) return buf[max] ?? 0;
  const i0 = Math.floor(idx);
  const frac = idx - i0;
  return buf[i0] * (1 - frac) + buf[i0 + 1] * frac;
}

/**
 * TD-PSOLA pitch-synchronous overlap-add synthesizer with independent formant shifting
 * and window-energy normalization.
 */
export function synthesizePsola(
  rawChannels: Float32Array[],
  analysis: PitchAnalysis,
  blobs: PitchBlob[],
  settings: PitchSettings,
  drawnPitch: PitchDrawPoint[] = [],
): Float32Array[] {
  if (rawChannels.length === 0 || rawChannels[0].length === 0) {
    return rawChannels.map((ch) => new Float32Array(ch));
  }

  const hasPerBlobGain = blobs.some((b) => Math.abs(b.gainDb) > 0.05);
  const hasPerBlobFormant = blobs.some(
    (b) => b.formantOverride !== null && Math.abs(b.formantOverride) > 0.05,
  );
  const hasSibilantEdit = blobs.some((b) => Math.abs(b.sibilantGainDb ?? 0) > 0.01);
  const bypassAll =
    (!settings.enabled || settings.bypass) && !hasPerBlobGain && !hasPerBlobFormant && !hasSibilantEdit;

  if (bypassAll || analysis.marks.length === 0) {
    return rawChannels.map((ch) => new Float32Array(ch));
  }

  const len = rawChannels[0].length;
  const numCh = rawChannels.length;
  const sr = analysis.sampleRate;
  const hopSize = analysis.hopSize;
  const marks = analysis.marks;

  const { targetMidis, formants, gains } = compileTargetPitchCurve(
    analysis,
    blobs,
    settings,
    drawnPitch,
  );

  const outChannels = rawChannels.map(() => new Float32Array(len));
  const winSum = new Float32Array(len);

  let markPtr = 0;
  let tSyn = 0;

  while (tSyn < len) {
    // Advance markPtr to analysis mark closest to tSyn
    while (
      markPtr + 1 < marks.length &&
      Math.abs(marks[markPtr + 1].sample - tSyn) <=
        Math.abs(marks[markPtr].sample - tSyn)
    ) {
      markPtr++;
    }

    const mark = marks[markPtr];
    const frameIdx = Math.min(
      targetMidis.length - 1,
      Math.max(0, Math.round(tSyn / hopSize)),
    );
    const targetMidi = targetMidis[frameIdx];
    const gain = gains[frameIdx] ?? 1;
    const formantSt = formants[frameIdx] ?? 0;

    if (!mark.voiced || targetMidi <= 0) {
      // Unvoiced / consonant / breath region: copy the raw signal verbatim.
      // OLA-resynthesizing noise-like material adds comb roughness that
      // reads as hiss/buzz, and there is no pitch to correct here anyway.
      const halfW = Math.max(64, Math.round(mark.period));
      const startOut = Math.max(0, Math.round(tSyn) - halfW);
      const endOut = Math.min(len - 1, Math.round(tSyn) + halfW);
      for (let i = startOut; i <= endOut; i++) {
        for (let c = 0; c < numCh; c++) {
          outChannels[c][i] = rawChannels[c][i] * gain;
        }
        winSum[i] = 1;
      }
      tSyn += halfW;
      continue;
    }

    const targetFreq = Math.max(45, Math.min(1300, midiToFreq(targetMidi)));
    const tSynPeriod = sr / targetFreq;
    const tAnaPeriod = Math.max(24, mark.period);

    const formantRatio = Math.pow(2, Math.max(-12, Math.min(12, formantSt)) / 12);
    // Keep overlap continuous when shifting down while preserving formant window width
    const baseAnaHalf = Math.max(tAnaPeriod, tSynPeriod * 0.62);
    const halfWOut = Math.max(
      16,
      Math.round(Math.max(baseAnaHalf / formantRatio, tSynPeriod * 0.58)),
    );

    const centerOut = Math.round(tSyn);
    const startOut = Math.max(0, centerOut - halfWOut);
    const endOut = Math.min(len - 1, centerOut + halfWOut);

    for (let i = startOut; i <= endOut; i++) {
      const offset = i - centerOut;
      const norm = offset / halfWOut;
      if (Math.abs(norm) >= 1) continue;
      const w = 0.5 * (1 + Math.cos(Math.PI * norm));

      // Clamp source reading strictly within ±baseAnaHalf so formant stretching never steals neighboring cycles awkwardly
      const srcOffset = Math.max(
        -baseAnaHalf,
        Math.min(baseAnaHalf, offset * formantRatio),
      );
      const srcPos = mark.sample + srcOffset;

      for (let c = 0; c < numCh; c++) {
        outChannels[c][i] += sampleLinear(rawChannels[c], srcPos) * w * gain;
      }
      winSum[i] += w;
    }

    tSyn += tSynPeriod;
  }

  // Normalize by accumulated window weights to eliminate amplitude ripple.
  // Cap the gain: where coverage is thin (onsets, voiced/unvoiced seams)
  // 1/ws explodes and amplifies breath/noise into bursts.
  for (let i = 0; i < len; i++) {
    const ws = winSum[i];
    if (ws > 0.35) {
      const inv = Math.min(1 / ws, 2);
      for (let c = 0; c < numCh; c++) {
        outChannels[c][i] *= inv;
      }
    } else {
      for (let c = 0; c < numCh; c++) {
        outChannels[c][i] = rawChannels[c][i];
      }
    }
  }

  // Blend toward the raw signal where the correction is tiny. Full PSOLA
  // resynthesis of an already-in-tune note only adds grain duplication and
  // mark-error buzz; below ~10 cents there is nothing to fix, and the mix
  // fades in by ~50 cents of actual shift (formant shift counts too).
  const frames = analysis.frames;
  if (frames.length > 0) {
    const weight = new Float32Array(len);
    for (let i = 0; i < len; i++) {
      const frameIdx = Math.min(frames.length - 1, Math.floor(i / hopSize));
      const f = frames[frameIdx];
      if (!f.voiced || f.midi <= 0 || targetMidis[frameIdx] <= 0) {
        weight[i] = 0;
        continue;
      }
      const shiftCents = Math.abs(targetMidis[frameIdx] - f.midi) * 100;
      const formantCents = Math.abs(formants[frameIdx] ?? 0) * 100;
      // Flattening vibrato is an intentional edit even where the shift
      // crosses zero, so a high vibratoCut keeps full resynthesis.
      const amount = Math.max(shiftCents, formantCents, settings.vibratoCut * 60);
      weight[i] = Math.max(0, Math.min(1, (amount - 10) / 40));
    }
    // Smooth the weight (~5ms) so blend seams do not click.
    const smoothLen = Math.max(1, Math.round(sr * 0.005));
    let acc = 0;
    const smoothed = new Float32Array(len);
    for (let i = 0; i < len; i++) {
      acc += weight[i];
      if (i >= smoothLen) acc -= weight[i - smoothLen];
      smoothed[i] = acc / Math.min(i + 1, smoothLen);
    }
    for (let i = 0; i < len; i++) {
      const w = smoothed[i];
      if (w >= 1) continue;
      const gain = gains[Math.min(gains.length - 1, Math.floor(i / hopSize))] ?? 1;
      for (let c = 0; c < numCh; c++) {
        outChannels[c][i] =
          rawChannels[c][i] * gain * (1 - w) + outChannels[c][i] * w;
      }
    }
  }

  return outChannels;
}
