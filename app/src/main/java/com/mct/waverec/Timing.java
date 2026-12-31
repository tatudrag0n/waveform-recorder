package com.mct.waverec;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Note-level timing editing + guide alignment, ported from HanautAI
 * src/dsp/timing.ts. Each pitch blob may carry timingShiftSec /
 * timingStretch; warping cuts at blob boundaries, time-stretches each
 * note segment with overlap-add (pitch preserved), and overlap-adds
 * segments at their shifted positions with raised-cosine crossfades.
 */
public final class Timing {

    private Timing() {}

    public static boolean hasTimingEdits(List<PitchEdit.Blob> blobs) {
        if (blobs == null) return false;
        for (PitchEdit.Blob b : blobs) {
            if (Math.abs(b.timingShiftSec) > 0.001
                    || Math.abs(b.timingStretch - 1) > 0.01) return true;
        }
        return false;
    }

    public static final class WarpResult {
        public short[] pcm;
        public int warpedNotes;
    }

    public static WarpResult warp(short[] pcm, int sampleRate,
                                  List<PitchEdit.Blob> blobs) {
        WarpResult result = new WarpResult();
        if (pcm == null || pcm.length == 0 || sampleRate <= 0
                || blobs == null || blobs.isEmpty() || !hasTimingEdits(blobs)) {
            result.pcm = pcm == null ? new short[0] : pcm.clone();
            return result;
        }
        int len = pcm.length;
        List<PitchEdit.Blob> sorted = new ArrayList<>(blobs);
        sorted.sort(Comparator.comparingDouble(b -> b.startTime));
        double[] bounds = new double[sorted.size() + 1];
        bounds[0] = 0;
        for (int i = 0; i < sorted.size() - 1; i++) {
            bounds[i + 1] = (sorted.get(i).endTime + sorted.get(i + 1).startTime) / 2;
        }
        bounds[sorted.size()] = len / (double) sampleRate;

        float[] out = new float[len];
        float[] winSum = new float[len];
        int fade = Math.max(1, (int) Math.round(sampleRate * 0.01));
        int warped = 0;
        for (int i = 0; i < sorted.size(); i++) {
            PitchEdit.Blob blob = sorted.get(i);
            int segStart = Math.max(0, (int) Math.round(bounds[i] * sampleRate));
            int segEnd = Math.min(len, (int) Math.round(bounds[i + 1] * sampleRate));
            if (segEnd <= segStart) continue;
            double shift = Math.max(-0.5, Math.min(0.5, blob.timingShiftSec));
            double stretch = Math.max(0.5, Math.min(2, blob.timingStretch));
            if (Math.abs(shift) > 0.001 || Math.abs(stretch - 1) > 0.01) warped++;
            float[] segment = new float[segEnd - segStart];
            for (int n = 0; n < segment.length; n++) {
                segment[n] = pcm[segStart + n] / 32768f;
            }
            float[] stretched = Math.abs(stretch - 1) > 0.01
                    ? timeStretch(segment, stretch) : segment;
            int destStart = (int) Math.round(segStart + shift * sampleRate);
            for (int n = 0; n < stretched.length; n++) {
                int pos = destStart + n;
                if (pos < 0 || pos >= len) continue;
                double w = 1;
                if (n < fade) w = Math.min(w, 0.5 - 0.5 * Math.cos(Math.PI * n / fade));
                if (n > stretched.length - fade) {
                    w = Math.min(w, 0.5 - 0.5 * Math.cos(
                            Math.PI * (stretched.length - n) / fade));
                }
                out[pos] += stretched[n] * (float) w;
                winSum[pos] += (float) w;
            }
        }
        short[] resultPcm = new short[len];
        for (int i = 0; i < len; i++) {
            float v;
            if (winSum[i] > 0.35f) {
                v = out[i] * Math.min(1f / winSum[i], 2f);
            } else if (winSum[i] <= 0.001f) {
                v = pcm[i] / 32768f;
            } else {
                v = out[i];
            }
            resultPcm[i] = (short) Math.round(
                    Math.max(-1, Math.min(1, v)) * 32767);
        }
        result.pcm = resultPcm;
        result.warpedNotes = warped;
        return result;
    }

    /**
     * Overlap-add time stretch (pitch preserved). factor &gt; 1 = longer.
     * Grain 2048 samples, synthesis hop 512, analysis hop scaled.
     */
    public static float[] timeStretch(float[] input, double factor) {
        if (input == null || input.length == 0) return new float[0];
        double f = Math.max(0.5, Math.min(2, factor));
        int outLen = Math.max(1, (int) Math.round(input.length * f));
        if (Math.abs(f - 1) < 0.001) return input.clone();
        int grain = Math.min(2048, Math.max(256, input.length / 2));
        int synthHop = grain / 4;
        double anaHop = synthHop / f;
        float[] out = new float[outLen + grain];
        float[] winSum = new float[out.length];
        double anaPos = 0;
        for (int synthPos = 0; synthPos < outLen; synthPos += synthHop) {
            int src = (int) Math.round(anaPos);
            for (int n = 0; n < grain; n++) {
                int s = src + n;
                int d = synthPos + n;
                if (s < 0 || s >= input.length || d >= out.length) continue;
                double w = 0.5 - 0.5 * Math.cos(2 * Math.PI * n / grain);
                out[d] += input[s] * (float) w;
                winSum[d] += (float) w;
            }
            anaPos += anaHop;
            if (anaPos >= input.length) break;
        }
        float[] result = new float[outLen];
        for (int i = 0; i < outLen; i++) {
            result[i] = winSum[i] > 0.2f ? out[i] / winSum[i] : out[i];
        }
        return result;
    }

    public static final class AlignResult {
        public List<PitchEdit.Blob> blobs = new ArrayList<>();
        public int matched;
        public double meanShiftMs;
        public double maxShiftMs;
    }

    /**
     * Align target note onsets to a guide track's note onsets
     * (VocAlign-style). Returns copies; the inputs are not modified.
     */
    public static AlignResult alignToGuide(List<PitchEdit.Blob> target,
                                           List<PitchEdit.Blob> guide,
                                           double strength,
                                           double maxShiftSec,
                                           boolean alignEnds) {
        AlignResult result = new AlignResult();
        double s = Math.max(0, Math.min(1, strength));
        double maxShift = maxShiftSec > 0 ? maxShiftSec : 0.25;
        List<PitchEdit.Blob> guideSorted = new ArrayList<>();
        if (guide != null) guideSorted.addAll(guide);
        guideSorted.sort(Comparator.comparingDouble(b -> b.startTime));
        Set<PitchEdit.Blob> used = new HashSet<>();
        double shiftSum = 0;
        if (target == null) return result;
        for (PitchEdit.Blob blob : target) {
            PitchEdit.Blob copy = blob.copy();
            PitchEdit.Blob best = null;
            double bestDist = Double.POSITIVE_INFINITY;
            for (PitchEdit.Blob g : guideSorted) {
                if (used.contains(g)) continue;
                double dist = Math.abs(g.startTime - blob.startTime);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = g;
                }
            }
            if (best != null && bestDist <= maxShift) {
                used.add(best);
                double shift = Math.max(-maxShift, Math.min(maxShift,
                        (best.startTime - blob.startTime) * s));
                copy.timingShiftSec = shift;
                if (alignEnds) {
                    double targetDur = Math.max(0.05, blob.endTime - blob.startTime);
                    double guideDur = Math.max(0.05, best.endTime - best.startTime);
                    double ratio = guideDur / targetDur;
                    copy.timingStretch = Math.max(0.6, Math.min(1.6,
                            1 + (ratio - 1) * s));
                }
                result.matched++;
                shiftSum += Math.abs(shift);
                result.maxShiftMs = Math.max(result.maxShiftMs,
                        Math.abs(shift) * 1000);
            }
            result.blobs.add(copy);
        }
        result.meanShiftMs = result.matched > 0
                ? shiftSum / result.matched * 1000 : 0;
        return result;
    }
}
