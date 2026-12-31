package com.mct.waverec;

import java.util.Arrays;

/**
 * Vocal cleanup chain (offline), ported from HanautAI src/dsp/cleanup.ts
 * and integrated with the existing spectral noise reduction
 * (NoiseReduce): this module adds the parts NoiseReduce does not do —
 * expander/gate, breath reduction, stationary-noise frame pull-down,
 * silence gate — plus sibilance (歯擦音) segment editing, which is the
 * offline, segment-level counterpart of the real-time de-esser slider.
 * All amounts are 0..1; 0 is transparent. Pure Java, mono PCM16 in/out.
 */
public final class Cleanup {

    private Cleanup() {}

    public static final class Settings {
        /** Gate threshold in dBFS; <= -79 disables the gate. */
        public double gateThresholdDb = -79;
        public double breathReduction = 0;
        public double noiseReduction = 0;
        /** 歯擦音編集 amount: loud HF-heavy segments are pulled down. */
        public double sibilanceReduction = 0;
        public boolean silenceGate = false;

        public boolean isTransparent() {
            return gateThresholdDb <= -79 && breathReduction <= 0
                    && noiseReduction <= 0 && sibilanceReduction <= 0
                    && !silenceGate;
        }
    }

    public static final class Report {
        public double gatedRatio;
        public int breathSegments;
        public int sibilanceSegments;
        public double noiseFloorDb = Double.NEGATIVE_INFINITY;
    }

    public static final class Result {
        public short[] pcm;
        public final Report report = new Report();
    }

    /**
     * Apply cleanup. {@code voiced} may be null; when given it is a
     * per-frame (10 ms) voiced flag used to tell breaths from singing.
     */
    public static Result apply(short[] pcm, int sampleRate, Settings s,
                               boolean[] voiced) {
        Result result = new Result();
        if (pcm == null || pcm.length == 0 || sampleRate <= 0
                || s == null || s.isTransparent()) {
            result.pcm = pcm == null ? new short[0] : pcm.clone();
            return result;
        }
        int len = pcm.length;
        int frameLen = Math.max(64, (int) Math.round(sampleRate * 0.01));
        int frames = (len + frameLen - 1) / frameLen;
        double[] rmsDb = new double[frames];
        double[] hf = new double[frames];
        for (int f = 0; f < frames; f++) {
            int start = f * frameLen;
            int end = Math.min(len, start + frameLen);
            double sum = 0, hfSum = 0;
            for (int i = start; i < end; i++) {
                double v = pcm[i] / 32768.0;
                sum += v * v;
                if (i > 0) {
                    double d = v - pcm[i - 1] / 32768.0;
                    hfSum += d * d;
                }
            }
            double rms = Math.sqrt(sum / Math.max(1, end - start));
            rmsDb[f] = rms > 0 ? 20 * Math.log10(rms) : -120;
            hf[f] = sum > 0 ? hfSum / sum : 0;
        }
        double[] sorted = rmsDb.clone();
        Arrays.sort(sorted);
        double noiseFloorDb = sorted[Math.min(sorted.length - 1,
                (int) Math.floor(sorted.length * 0.1))];
        result.report.noiseFloorDb = noiseFloorDb;

        double breath = clamp01(s.breathReduction);
        double noise = clamp01(s.noiseReduction);
        double sib = clamp01(s.sibilanceReduction);
        double[] gains = new double[frames];
        boolean inBreath = false;
        boolean inSib = false;
        for (int f = 0; f < frames; f++) {
            double gain = 1;
            if (s.gateThresholdDb > -79 && rmsDb[f] < s.gateThresholdDb) {
                double below = s.gateThresholdDb - rmsDb[f];
                gain *= Math.pow(10, -Math.min(40, below) / 20.0);
            }
            if (noise > 0) {
                double margin = rmsDb[f] - noiseFloorDb;
                if (margin < 12) {
                    double t = Math.max(0, margin / 12);
                    gain *= 1 - noise * 0.85 * (1 - t);
                }
            }
            boolean isVoiced = voiced != null && f < voiced.length && voiced[f];
            if (breath > 0) {
                boolean isBreath = !isVoiced
                        && rmsDb[f] > noiseFloorDb + 3
                        && rmsDb[f] < -28
                        && hf[f] > 0.35;
                if (isBreath) {
                    gain *= 1 - breath * 0.8;
                    if (!inBreath) result.report.breathSegments++;
                }
                inBreath = isBreath;
            }
            if (sib > 0) {
                // Sibilance: loud, unvoiced (or HF-dominated), HF-heavy.
                boolean isSib = rmsDb[f] >= -28 && hf[f] > 0.9;
                if (isSib) {
                    gain *= 1 - sib * 0.75;
                    if (!inSib) result.report.sibilanceSegments++;
                }
                inSib = isSib;
            }
            if (s.silenceGate && rmsDb[f] < -65) gain = 0;
            gains[f] = gain;
        }
        // Smooth gains (fast attack, slow release, in frame units).
        double[] smoothed = new double[frames];
        double cur = 1;
        for (int f = 0; f < frames; f++) {
            double coeff = gains[f] < cur ? 0.5 : 0.08;
            cur += (gains[f] - cur) * coeff;
            smoothed[f] = cur;
        }
        short[] out = new short[len];
        long gated = 0;
        for (int i = 0; i < len; i++) {
            double g = smoothed[Math.min(frames - 1, i / frameLen)];
            if (g < 0.5) gated++;
            out[i] = (short) Math.round(
                    Math.max(-32768, Math.min(32767, pcm[i] * g)));
        }
        result.report.gatedRatio = (double) gated / len;
        result.pcm = out;
        return result;
    }

    /** Per-10ms voiced flags from a pitch analysis (for breath logic). */
    public static boolean[] voicedFlags(PitchEdit.Analysis a, int pcmLength,
                                        int sampleRate) {
        int frameLen = Math.max(64, (int) Math.round(sampleRate * 0.01));
        int frames = Math.max(0, (pcmLength + frameLen - 1) / frameLen);
        boolean[] out = new boolean[frames];
        if (a == null || a.frames.length == 0) return out;
        for (int f = 0; f < frames; f++) {
            double timeSec = (f * frameLen) / (double) sampleRate;
            int idx = Math.min(a.frames.length - 1,
                    Math.max(0, (int) Math.round(timeSec * a.sampleRate / a.hopSize)));
            out[f] = a.frames[idx].voiced;
        }
        return out;
    }

    private static double clamp01(double v) {
        return Math.max(0, Math.min(1, v));
    }
}
