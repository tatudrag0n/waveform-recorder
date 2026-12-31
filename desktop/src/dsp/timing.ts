import type { PitchBlob } from "../types/studio";
import { timeStretchChannels } from "./timeStretch";

/**
 * Note-level timing editing + guide alignment.
 *
 * Each blob may carry timingShiftSec / timingStretch. Warping is done by
 * cutting the clip at blob boundaries, time-stretching each note segment
 * with WSOLA, and overlap-adding segments at their shifted positions.
 * Material outside blobs (consonants, breaths) follows the nearest note.
 */

export interface TimingWarpResult {
  channels: Float32Array[];
  warpedNotes: number;
}

export function hasTimingEdits(blobs: PitchBlob[]): boolean {
  return blobs.some(
    (b) =>
      Math.abs(b.timingShiftSec ?? 0) > 0.001 ||
      Math.abs((b.timingStretch ?? 1) - 1) > 0.01,
  );
}

export function warpNoteTiming(
  channels: Float32Array[],
  sampleRate: number,
  blobs: PitchBlob[],
): TimingWarpResult {
  const len = channels[0]?.length ?? 0;
  if (len === 0 || !hasTimingEdits(blobs)) {
    return { channels: channels.map((c) => c.slice()), warpedNotes: 0 };
  }
  const sorted = [...blobs].sort((a, b) => a.startTime - b.startTime);
  // Segment boundaries at midpoints between consecutive blobs.
  const bounds: number[] = [0];
  for (let i = 0; i < sorted.length - 1; i++) {
    bounds.push((sorted[i].endTime + sorted[i + 1].startTime) / 2);
  }
  bounds.push(len / sampleRate);

  const out = channels.map(() => new Float32Array(len));
  const winSum = new Float32Array(len);
  const fade = Math.round(sampleRate * 0.01);
  let warped = 0;

  for (let i = 0; i < sorted.length; i++) {
    const blob = sorted[i];
    const segStart = Math.max(0, Math.round(bounds[i] * sampleRate));
    const segEnd = Math.min(len, Math.round(bounds[i + 1] * sampleRate));
    if (segEnd <= segStart) continue;
    const shift = Math.max(-0.5, Math.min(0.5, blob.timingShiftSec ?? 0));
    const stretch = Math.max(0.5, Math.min(2, blob.timingStretch ?? 1));
    if (Math.abs(shift) > 0.001 || Math.abs(stretch - 1) > 0.01) warped++;

    const segment = channels.map((ch) => ch.slice(segStart, segEnd));
    const stretched =
      Math.abs(stretch - 1) > 0.01 ? timeStretchChannels(segment, stretch) : segment;
    const destStart = Math.round(segStart + shift * sampleRate);
    const segLen = stretched[0].length;
    for (let n = 0; n < segLen; n++) {
      const pos = destStart + n;
      if (pos < 0 || pos >= len) continue;
      // Raised-cosine edges so shifted segments crossfade instead of click.
      let w = 1;
      if (n < fade) w = Math.min(w, 0.5 - 0.5 * Math.cos((Math.PI * n) / fade));
      if (n > segLen - fade) {
        w = Math.min(w, 0.5 - 0.5 * Math.cos((Math.PI * (segLen - n)) / fade));
      }
      for (let c = 0; c < channels.length; c++) out[c][pos] += stretched[c][n] * w;
      winSum[pos] += w;
    }
  }
  // Material before first / after last bound is covered because bounds span
  // the whole clip; normalize overlap, fall back to raw where uncovered.
  for (let i = 0; i < len; i++) {
    if (winSum[i] > 0.35) {
      const inv = Math.min(1 / winSum[i], 2);
      for (const ch of out) ch[i] *= inv;
    } else if (winSum[i] <= 0.001) {
      for (let c = 0; c < channels.length; c++) out[c][i] = channels[c][i];
    }
  }
  return { channels: out, warpedNotes: warped };
}

export interface AlignResult {
  blobs: PitchBlob[];
  matched: number;
  meanShiftMs: number;
  maxShiftMs: number;
}

/**
 * Align target note onsets to a guide track's note onsets (VocAlign-style).
 * Each target blob is matched to the nearest guide onset within the search
 * window; the shift is scaled by strength and clamped. Optional end
 * alignment also stretches toward the guide note end.
 */
export function alignBlobsToGuide(
  target: PitchBlob[],
  guide: PitchBlob[],
  options: { strength?: number; maxShiftSec?: number; alignEnds?: boolean } = {},
): AlignResult {
  const strength = Math.max(0, Math.min(1, options.strength ?? 1));
  const maxShift = options.maxShiftSec ?? 0.25;
  const guideSorted = [...guide].sort((a, b) => a.startTime - b.startTime);
  let matched = 0;
  let shiftSum = 0;
  let maxSeen = 0;
  const usedGuide = new Set<string>();

  const blobs = target.map((blob) => {
    let best: PitchBlob | null = null;
    let bestDist = Infinity;
    for (const g of guideSorted) {
      if (usedGuide.has(g.id)) continue;
      const dist = Math.abs(g.startTime - blob.startTime);
      if (dist < bestDist) {
        bestDist = dist;
        best = g;
      }
    }
    if (!best || bestDist > maxShift) return { ...blob };
    usedGuide.add(best.id);
    const shift = Math.max(-maxShift, Math.min(maxShift, (best.startTime - blob.startTime) * strength));
    matched++;
    shiftSum += Math.abs(shift);
    maxSeen = Math.max(maxSeen, Math.abs(shift));
    const next: PitchBlob = { ...blob, timingShiftSec: shift };
    if (options.alignEnds) {
      const targetDur = Math.max(0.05, blob.endTime - blob.startTime);
      const guideDur = Math.max(0.05, best.endTime - best.startTime);
      const ratio = guideDur / targetDur;
      next.timingStretch = Math.max(0.6, Math.min(1.6, 1 + (ratio - 1) * strength));
    }
    return next;
  });

  return {
    blobs,
    matched,
    meanShiftMs: matched ? (shiftSum / matched) * 1000 : 0,
    maxShiftMs: maxSeen * 1000,
  };
}
