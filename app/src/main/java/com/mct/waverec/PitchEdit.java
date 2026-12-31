package com.mct.waverec;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Vocal pitch editing ported from HanautAI (src/dsp/pitchAnalysis.ts +
 * src/dsp/psola.ts): frame pitch analysis, note-blob segmentation by
 * optimal piecewise-constant fitting, pitch marks, and TD-PSOLA
 * resynthesis for scale-snapped correction and diatonic harmony.
 *
 * Mono PCM16 in/out. Unvoiced regions (consonants, breath) are copied
 * verbatim — OLA-resynthesizing noise-like material only adds hiss.
 * Pure Java, unit-tested on a desktop JVM.
 */
public final class PitchEdit {

    private PitchEdit() {}

    public static final int FRAME_SIZE = 2048;
    public static final int HOP = 512;

    public static final class Frame {
        public double time;
        public double freq;
        public double midi;
        public double confidence;
        public double rms;
        public boolean voiced;
    }

    /** One sung note: raw centre, editable target centre. */
    public static final class Blob {
        public double startTime;
        public double endTime;
        public double rawMidi;
        public int targetMidi;
        public double meanEnergy;
        /** Fine detune of the target, -50..+50 cents. */
        public double centsOffset;
        /** Silenced by the user (rendered as a fade to zero). */
        public boolean muted;
        /** Note timing edit: onset shift in seconds (-0.5..0.5). */
        public double timingShiftSec;
        /** Note timing edit: duration stretch (0.5..2, 1 = unchanged). */
        public double timingStretch = 1;

        public Blob copy() {
            Blob b = new Blob();
            b.startTime = startTime;
            b.endTime = endTime;
            b.rawMidi = rawMidi;
            b.targetMidi = targetMidi;
            b.meanEnergy = meanEnergy;
            b.centsOffset = centsOffset;
            b.muted = muted;
            b.timingShiftSec = timingShiftSec;
            b.timingStretch = timingStretch;
            return b;
        }

        /** Effective target pitch including fine cents. */
        public double targetPitch() {
            return targetMidi + centsOffset / 100.0;
        }
    }

    static final class Mark {
        int sample;
        double period;
        boolean voiced;
    }

    public static final class Analysis {
        public int sampleRate;
        public int hopSize = HOP;
        public double duration;
        public Frame[] frames = new Frame[0];
        public List<Blob> blobs = new ArrayList<>();
        Mark[] marks = new Mark[0];

        /** Mean absolute cents deviation of blobs from their targets. */
        public double meanDeviationCents() {
            if (blobs.isEmpty()) return 0;
            double sum = 0, weight = 0;
            for (Blob b : blobs) {
                double dur = Math.max(0.01, b.endTime - b.startTime);
                sum += Math.abs(b.rawMidi - b.targetMidi) * 100.0 * dur;
                weight += dur;
            }
            return weight > 0 ? sum / weight : 0;
        }
    }

    // ------------------------------------------------------------- analysis

    /**
     * Analyse mono PCM: pitch frames (existing autocorrelation estimator),
     * smoothing/octave folding, blob segmentation snapped to the given
     * key/scale, and PSOLA marks.
     */
    public static Analysis analyze(short[] pcm, int sampleRate,
                                   int keyRoot, MusicTheory.Scale scale) {
        Analysis a = new Analysis();
        a.sampleRate = sampleRate;
        if (pcm == null || pcm.length == 0 || sampleRate <= 0) return a;
        a.duration = pcm.length / (double) sampleRate;

        int totalFrames = Math.max(1,
                (Math.max(0, pcm.length - FRAME_SIZE) / HOP) + 1);
        Frame[] frames = new Frame[totalFrames];
        double maxRms = 0;
        for (int i = 0; i < totalFrames; i++) {
            int start = i * HOP;
            int len = Math.min(FRAME_SIZE, pcm.length - start);
            Pitch.Result r = Pitch.estimate(pcm, start, len, sampleRate);
            Frame f = new Frame();
            f.time = (start + FRAME_SIZE * 0.5) / sampleRate;
            f.rms = r.rms;
            f.confidence = r.confidence;
            boolean voiced = r.voiced && r.confidence >= 0.6
                    && r.freqHz >= 55 && r.freqHz <= 1100;
            f.voiced = voiced;
            f.freq = voiced ? r.freqHz : 0;
            f.midi = voiced ? MusicTheory.freqToMidi(r.freqHz) : 0;
            frames[i] = f;
            if (r.rms > maxRms) maxRms = r.rms;
        }
        // Adaptive noise gate relative to the loudest frame.
        double gate = Math.max(0.004, maxRms * 0.045);
        for (Frame f : frames) {
            if (f.rms < gate) {
                f.voiced = false;
                f.freq = 0;
                f.midi = 0;
            }
        }
        smoothFrames(frames);
        a.frames = frames;
        a.blobs = mergeTinyBlobs(segmentBlobs(frames, keyRoot, scale));
        a.marks = extractMarks(pcm, frames, sampleRate);
        return a;
    }

    /** Re-snap blob targets after a key/scale change (raw centres kept). */
    public static void resnap(Analysis a, int keyRoot, MusicTheory.Scale scale) {
        if (a == null) return;
        for (Blob b : a.blobs) {
            b.targetMidi = MusicTheory.snapToScale(b.rawMidi, keyRoot, scale);
        }
    }

    /** HanautAI smoothPitchFrames: bridge dropouts, fold octave errors. */
    static void smoothFrames(Frame[] frames) {
        for (int i = 1; i < frames.length - 1; i++) {
            if (!frames[i].voiced) {
                Frame prev = frames[i - 1];
                Frame next = frames[i + 1];
                if (prev.voiced && next.voiced
                        && Math.abs(prev.midi - next.midi) < 2.0
                        && frames[i].rms > prev.rms * 0.25) {
                    frames[i].voiced = true;
                    frames[i].midi = (prev.midi + next.midi) * 0.5;
                    frames[i].freq = MusicTheory.midiToFreq(frames[i].midi);
                    frames[i].confidence = Math.min(prev.confidence, next.confidence);
                }
            }
        }
        double[] raw = new double[frames.length];
        for (int i = 0; i < frames.length; i++) {
            raw[i] = frames[i].voiced ? frames[i].midi : 0;
        }
        for (int i = 0; i < frames.length; i++) {
            if (!frames[i].voiced) continue;
            double[] win = window(raw, i - 2, i + 2);
            if (win.length >= 3) {
                double med = median(win);
                if (Math.abs(raw[i] - med) > 7.5) {
                    frames[i].midi = med;
                    frames[i].freq = MusicTheory.midiToFreq(med);
                }
            }
        }
        double[] med9 = new double[frames.length];
        for (int i = 0; i < frames.length; i++) {
            if (!frames[i].voiced) continue;
            double[] win = voicedWindow(frames, i - 4, i + 4);
            if (win.length >= 4) med9[i] = median(win);
        }
        for (int i = 0; i < frames.length; i++) {
            if (!frames[i].voiced || med9[i] <= 0) continue;
            double d = frames[i].midi - med9[i];
            double oct = Math.round(d / 12.0) * 12;
            if (oct != 0 && Math.abs(d) >= 10 && Math.abs(d - oct) < 1.6) {
                frames[i].midi -= oct;
                frames[i].freq = MusicTheory.midiToFreq(frames[i].midi);
            }
        }
        double[] after = new double[frames.length];
        for (int i = 0; i < frames.length; i++) {
            after[i] = frames[i].voiced ? frames[i].midi : 0;
        }
        for (int i = 1; i < frames.length - 1; i++) {
            if (!frames[i].voiced) continue;
            double x = after[i - 1], y = after[i], z = after[i + 1];
            if (x > 0 && z > 0) {
                double m = median(new double[]{x, y, z});
                if (Math.abs(m - y) > 0.4 && Math.abs(m - y) < 7) {
                    frames[i].midi = m;
                    frames[i].freq = MusicTheory.midiToFreq(m);
                }
            }
        }
    }

    private static double[] window(double[] raw, int lo, int hi) {
        List<Double> out = new ArrayList<>();
        for (int k = Math.max(0, lo); k <= Math.min(raw.length - 1, hi); k++) {
            if (raw[k] > 0) out.add(raw[k]);
        }
        double[] r = new double[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    private static double[] voicedWindow(Frame[] frames, int lo, int hi) {
        List<Double> out = new ArrayList<>();
        for (int k = Math.max(0, lo); k <= Math.min(frames.length - 1, hi); k++) {
            if (frames[k].voiced && frames[k].midi > 0) out.add(frames[k].midi);
        }
        double[] r = new double[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    static double median(double[] values) {
        if (values.length == 0) return 0;
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int mid = sorted.length / 2;
        return sorted.length % 2 == 1 ? sorted[mid]
                : (sorted[mid - 1] + sorted[mid]) / 2.0;
    }

    // ------------------------------------------------------- blob segmentation

    /**
     * Note segmentation by optimal piecewise-constant fitting (dynamic
     * programming) with an energy-dip boundary bonus so re-articulated
     * same-pitch notes still split. Port of HanautAI segmentPitchBlobs.
     */
    static List<Blob> segmentBlobs(Frame[] frames, int keyRoot,
                                   MusicTheory.Scale scale) {
        List<Blob> blobs = new ArrayList<>();
        if (frames.length == 0) return blobs;
        double hopDur = frames.length > 1
                ? frames[1].time - frames[0].time : HOP / 48000.0;
        double fps = 1.0 / hopDur;
        int maxBridgeGap = 2;
        int minSeg = Math.max(4, (int) Math.round(0.04 * fps));
        int maxSeg = (int) Math.round(3.0 * fps);
        double penalty = 0.045 * fps;
        double dipBonusMax = 0.095 * fps;

        int dipWindow = Math.max(6, (int) Math.round(0.15 * fps));
        double[] boundaryBonus = new double[frames.length];
        for (int j = 1; j < frames.length; j++) {
            double peakL = 0, peakR = 0;
            for (int k = Math.max(0, j - dipWindow); k < j - 2; k++) {
                peakL = Math.max(peakL, frames[k].rms);
            }
            for (int k = j + 3; k < Math.min(frames.length, j + dipWindow); k++) {
                peakR = Math.max(peakR, frames[k].rms);
            }
            double peak = Math.min(peakL, peakR);
            if (peak <= 1e-6) continue;
            double dip = Math.min(frames[j - 1].rms, frames[j].rms);
            double ratio = dip / peak;
            if (ratio < 0.5) {
                double depth = (0.5 - ratio) / 0.5;
                boundaryBonus[j] = dipBonusMax * depth * depth;
            }
        }

        // Voiced runs, bridging only micro-dropouts.
        List<int[]> runs = new ArrayList<>();
        int runStart = -1, gap = 0;
        for (int i = 0; i < frames.length; i++) {
            boolean voiced = frames[i].voiced && frames[i].midi > 0;
            if (voiced) {
                if (runStart == -1) runStart = i;
                gap = 0;
            } else if (runStart != -1) {
                gap++;
                if (gap > maxBridgeGap) {
                    runs.add(new int[]{runStart, i - gap});
                    runStart = -1;
                    gap = 0;
                }
            }
        }
        if (runStart != -1) runs.add(new int[]{runStart, frames.length - gap});

        for (int[] run : runs) {
            int runS = run[0], runE = run[1];
            int n = runE - runS;
            if (n <= 0) continue;
            if (n < minSeg) {
                pushBlob(blobs, frames, runS, runE, hopDur, keyRoot, scale);
                continue;
            }
            double[] filled = new double[n];
            double lastMidi = frames[runS].midi;
            for (int i = 0; i < n; i++) {
                Frame f = frames[runS + i];
                if (f.voiced && f.midi > 0) lastMidi = f.midi;
                filled[i] = lastMidi;
            }
            double[] smoothed = new double[n];
            for (int i = 0; i < n; i++) {
                int lo = Math.max(0, i - 2);
                int hi = Math.min(n - 1, i + 2);
                smoothed[i] = median(Arrays.copyOfRange(filled, lo, hi + 1));
            }
            double[] prefix = new double[n + 1];
            double[] prefix2 = new double[n + 1];
            for (int i = 0; i < n; i++) {
                prefix[i + 1] = prefix[i] + smoothed[i];
                prefix2[i + 1] = prefix2[i] + smoothed[i] * smoothed[i];
            }
            double[] dp = new double[n + 1];
            int[] back = new int[n + 1];
            Arrays.fill(dp, Double.POSITIVE_INFINITY);
            Arrays.fill(back, -1);
            dp[0] = -penalty;
            for (int i = minSeg; i <= n; i++) {
                int jMin = Math.max(0, i - maxSeg);
                for (int j = jMin; j <= i - minSeg; j++) {
                    if (!Double.isFinite(dp[j])) continue;
                    if (j > 0 && j < minSeg) continue;
                    double sum = prefix[i] - prefix[j];
                    double segCost = Math.max(0,
                            prefix2[i] - prefix2[j] - sum * sum / (i - j));
                    double bonus = j > 0 ? boundaryBonus[runS + j] : 0;
                    double total = dp[j] + segCost + penalty - bonus;
                    if (total < dp[i]) {
                        dp[i] = total;
                        back[i] = j;
                    }
                }
            }
            if (!Double.isFinite(dp[n]) || back[n] == -1) {
                pushBlob(blobs, frames, runS, runE, hopDur, keyRoot, scale);
                continue;
            }
            List<Integer> cuts = new ArrayList<>();
            for (int i = n; i > 0; i = back[i]) cuts.add(i);
            cuts.add(0);
            java.util.Collections.reverse(cuts);
            for (int c = 0; c + 1 < cuts.size(); c++) {
                pushBlob(blobs, frames, runS + cuts.get(c),
                        runS + cuts.get(c + 1), hopDur, keyRoot, scale);
            }
        }

        // Absorb tiny transition fragments into an adjacent same-target blob.
        List<Blob> merged = new ArrayList<>();
        for (Blob b : blobs) {
            Blob prev = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (prev != null && b.endTime - b.startTime < 0.07
                    && b.targetMidi == prev.targetMidi
                    && b.startTime - prev.endTime < 0.05) {
                prev.endTime = b.endTime;
                continue;
            }
            merged.add(b);
        }
        for (int i = merged.size() - 2; i >= 0; i--) {
            Blob b = merged.get(i);
            Blob next = merged.get(i + 1);
            if (b.endTime - b.startTime < 0.07
                    && b.targetMidi == next.targetMidi
                    && next.startTime - b.endTime < 0.05) {
                next.startTime = b.startTime;
                merged.remove(i);
            }
        }
        return merged;
    }

    private static void pushBlob(List<Blob> blobs, Frame[] frames, int from,
                                 int to, double hopDur, int keyRoot,
                                 MusicTheory.Scale scale) {
        if (to <= from) return;
        double startTime = frames[from].time - hopDur * 0.5;
        double endTime = frames[to - 1].time + hopDur * 0.5;
        if (endTime - startTime < 0.035) return;
        List<Double> voiced = new ArrayList<>();
        double energy = 0;
        for (int i = from; i < to; i++) {
            energy += frames[i].rms;
            if (frames[i].voiced && frames[i].midi > 0) voiced.add(frames[i].midi);
        }
        if (voiced.isEmpty()) return;
        int trim = voiced.size() >= 16 ? (int) (voiced.size() * 0.12) : 0;
        List<Double> core = voiced.subList(trim,
                trim > 0 ? voiced.size() - trim : voiced.size());
        double[] coreArr = new double[core.size()];
        for (int i = 0; i < coreArr.length; i++) coreArr[i] = core.get(i);
        double firstMed = median(coreArr);
        List<Double> inliers = new ArrayList<>();
        for (double m : core) if (Math.abs(m - firstMed) <= 0.7) inliers.add(m);
        double rawMidi = firstMed;
        if (!inliers.isEmpty()) {
            double[] arr = new double[inliers.size()];
            for (int i = 0; i < arr.length; i++) arr[i] = inliers.get(i);
            rawMidi = median(arr);
        }
        Blob b = new Blob();
        b.startTime = Math.max(0, startTime);
        b.endTime = endTime;
        b.rawMidi = rawMidi;
        b.targetMidi = MusicTheory.snapToScale(rawMidi, keyRoot, scale);
        b.meanEnergy = energy / (to - from);
        blobs.add(b);
    }

    static List<Blob> mergeTinyBlobs(List<Blob> blobs) {
        if (blobs.size() <= 1) return blobs;
        List<Blob> out = new ArrayList<>();
        for (Blob b : blobs) {
            Blob prev = out.isEmpty() ? null : out.get(out.size() - 1);
            double dur = b.endTime - b.startTime;
            if (prev != null) {
                double gap = b.startTime - prev.endTime;
                boolean sameNote = Math.abs(b.rawMidi - prev.rawMidi) <= 2;
                if (dur < 0.035 || (sameNote && gap < 0.03 && dur < 0.045)) {
                    prev.endTime = Math.max(prev.endTime, b.endTime);
                    prev.meanEnergy = Math.max(prev.meanEnergy, b.meanEnergy);
                    continue;
                }
            }
            out.add(b.copy());
        }
        return out;
    }

    // ---------------------------------------------------------------- marks

    /** Pitch-synchronous marks on a low-passed guide (HanautAI). */
    static Mark[] extractMarks(short[] pcm, Frame[] frames, int sampleRate) {
        int len = pcm.length;
        if (len == 0 || frames.length == 0) return new Mark[0];
        float[] guide = new float[len];
        double fc = 900;
        double rc = 1.0 / (2 * Math.PI * fc);
        double dt = 1.0 / sampleRate;
        double alpha = dt / (rc + dt);
        double y = 0;
        for (int i = 0; i < len; i++) {
            y += alpha * (pcm[i] / 32768.0 - y);
            guide[i] = (float) y;
        }
        List<Mark> marks = new ArrayList<>();
        double pos = 0;
        while (pos < len) {
            int frameIdx = Math.min(frames.length - 1,
                    Math.max(0, (int) Math.round(pos / HOP)));
            Frame frame = frames[frameIdx];
            Mark mark = new Mark();
            if (frame == null || !frame.voiced || frame.freq <= 0) {
                mark.sample = (int) Math.round(pos);
                mark.period = HOP;
                mark.voiced = false;
                marks.add(mark);
                pos += HOP;
                continue;
            }
            double period = Math.max(24,
                    Math.min(2000, sampleRate / frame.freq));
            int searchRad = Math.max(4, (int) Math.floor(period * 0.32));
            int sMin = Math.max(0, (int) Math.floor(pos - searchRad));
            int sMax = Math.min(len - 1, (int) Math.floor(pos + searchRad));
            int bestIdx = Math.min(len - 1, (int) Math.round(pos));
            float bestVal = Float.NEGATIVE_INFINITY;
            for (int i = sMin; i <= sMax; i++) {
                if (guide[i] > bestVal) {
                    bestVal = guide[i];
                    bestIdx = i;
                }
            }
            if (!marks.isEmpty() && bestIdx <= marks.get(marks.size() - 1).sample) {
                bestIdx = Math.min(len - 1, marks.get(marks.size() - 1).sample
                        + Math.max(12, (int) Math.round(period * 0.6)));
            }
            mark.sample = bestIdx;
            mark.period = period;
            mark.voiced = true;
            marks.add(mark);
            pos = bestIdx + period;
        }
        return marks.toArray(new Mark[0]);
    }

    // ---------------------------------------------------------------- PSOLA

    /**
     * Compile per-frame target MIDI: blob centre pulled toward target by
     * correction strength, vibrato deviation preserved (scaled), retune
     * smoothing on the shift delta. Port of compileTargetPitchCurve
     * (no drawn curve / formant / per-note gain in this app).
     */
    static double[] compileTargets(Analysis a, List<Blob> blobs,
                                   double correction, double retuneMs) {
        return compileTargets(a, blobs, correction, retuneMs, 0);
    }

    /**
     * Flex-Tune (HanautAI): notes already close to their target are
     * corrected less, so natural intonation survives. flexTune 0..1;
     * at 1, a note within ~15 cents keeps most of its deviation and
     * the correction ramps in as the error grows past ~50 cents.
     */
    public static double flexCorrection(double correction, double errorCents,
                                        double flexTune) {
        double flex = Math.max(0, Math.min(1, flexTune));
        if (flex <= 0) return correction;
        double err = Math.abs(errorCents);
        double ramp = Math.max(0, Math.min(1, (err - 15) / 35.0));
        double scale = (1 - flex) + flex * ramp;
        return correction * scale;
    }

    static double[] compileTargets(Analysis a, List<Blob> blobs,
                                   double correction, double retuneMs,
                                   double flexTune) {
        Frame[] frames = a.frames;
        int n = frames.length;
        double[] targets = new double[n];
        if (n == 0) return targets;
        double hopDur = n > 1 ? frames[1].time - frames[0].time
                : (double) HOP / a.sampleRate;
        List<Blob> sorted = new ArrayList<>(blobs);
        sorted.sort((x, y) -> Double.compare(x.startTime, y.startTime));
        double[] desiredDelta = new double[n];
        int blobPtr = 0;
        for (int i = 0; i < n; i++) {
            Frame f = frames[i];
            if (!f.voiced || f.midi <= 0) {
                targets[i] = 0;
                continue;
            }
            double t = f.time;
            while (blobPtr < sorted.size()
                    && sorted.get(blobPtr).endTime < t - hopDur * 0.5) {
                blobPtr++;
            }
            Blob blob = null;
            if (blobPtr < sorted.size()
                    && t >= sorted.get(blobPtr).startTime - hopDur * 0.5
                    && t <= sorted.get(blobPtr).endTime + hopDur * 0.5) {
                blob = sorted.get(blobPtr);
            }
            double rawCenter = blob != null ? blob.rawMidi : f.midi;
            double targetCenter = blob != null ? blob.targetPitch()
                    : Math.round(f.midi);
            double deviation = f.midi - rawCenter;
            double effCorrection = flexCorrection(correction,
                    (targetCenter - rawCenter) * 100, flexTune);
            double blended = rawCenter
                    + (targetCenter - rawCenter) * effCorrection;
            double desiredMidi = blended + deviation;
            desiredDelta[i] = Math.max(-24, Math.min(24, desiredMidi - f.midi));
        }
        double prevDelta = 0;
        boolean wasVoiced = false;
        for (int i = 0; i < n; i++) {
            Frame f = frames[i];
            if (!f.voiced || f.midi <= 0) {
                targets[i] = 0;
                wasVoiced = false;
                prevDelta = 0;
                continue;
            }
            double tau = Math.max(0, retuneMs) / 1000.0;
            double alpha = tau > 1e-4 ? Math.exp(-hopDur / tau) : 0;
            if (!wasVoiced) {
                prevDelta = alpha == 0 ? desiredDelta[i]
                        : desiredDelta[i] * (1 - alpha);
                wasVoiced = true;
            } else {
                prevDelta = prevDelta * alpha + desiredDelta[i] * (1 - alpha);
            }
            targets[i] = Math.max(24, Math.min(108, f.midi + prevDelta));
        }
        return targets;
    }

    private static float sampleLinear(float[] buf, double idx) {
        if (idx <= 0) return buf.length == 0 ? 0 : buf[0];
        int max = buf.length - 1;
        if (idx >= max) return buf[max];
        int i0 = (int) Math.floor(idx);
        double frac = idx - i0;
        return (float) (buf[i0] * (1 - frac) + buf[i0 + 1] * frac);
    }

    /**
     * TD-PSOLA resynthesis (mono). correction 0..1, retuneMs smoothing.
     * Returns new PCM16 the same length as the input; the input is
     * never modified (non-destructive editing keeps the original).
     */
    public static short[] synthesize(short[] pcm, Analysis a, List<Blob> blobs,
                                     double correction, double retuneMs) {
        return synthesize(pcm, a, blobs, correction, retuneMs, 0);
    }

    public static short[] synthesize(short[] pcm, Analysis a, List<Blob> blobs,
                                     double correction, double retuneMs,
                                     double flexTune) {
        if (pcm == null || pcm.length == 0) return new short[0];
        if (a == null) return pcm.clone();
        if (a.marks.length == 0 || correction <= 0) {
            // No pitch change, but muted notes and timing edits apply.
            short[] copy = pcm.clone();
            applyMutes(copy, a.sampleRate, blobs);
            if (Timing.hasTimingEdits(blobs)) {
                copy = Timing.warp(copy, a.sampleRate, blobs).pcm;
            }
            return copy;
        }
        int len = pcm.length;
        int sr = a.sampleRate;
        float[] raw = new float[len];
        for (int i = 0; i < len; i++) raw[i] = pcm[i] / 32768f;
        double[] targetMidis = compileTargets(a, blobs, correction, retuneMs, flexTune);
        float[] out = new float[len];
        float[] winSum = new float[len];
        Mark[] marks = a.marks;
        int markPtr = 0;
        double tSyn = 0;
        while (tSyn < len) {
            while (markPtr + 1 < marks.length
                    && Math.abs(marks[markPtr + 1].sample - tSyn)
                            <= Math.abs(marks[markPtr].sample - tSyn)) {
                markPtr++;
            }
            Mark mark = marks[markPtr];
            int frameIdx = Math.min(targetMidis.length - 1,
                    Math.max(0, (int) Math.round(tSyn / HOP)));
            double targetMidi = targetMidis.length == 0 ? 0 : targetMidis[frameIdx];
            if (!mark.voiced || targetMidi <= 0) {
                int halfW = Math.max(64, (int) Math.round(mark.period));
                int startOut = Math.max(0, (int) Math.round(tSyn) - halfW);
                int endOut = Math.min(len - 1, (int) Math.round(tSyn) + halfW);
                for (int i = startOut; i <= endOut; i++) {
                    out[i] = raw[i];
                    winSum[i] = 1;
                }
                tSyn += halfW;
                continue;
            }
            double targetFreq = Math.max(45,
                    Math.min(1300, MusicTheory.midiToFreq(targetMidi)));
            double tSynPeriod = sr / targetFreq;
            double tAnaPeriod = Math.max(24, mark.period);
            double baseAnaHalf = Math.max(tAnaPeriod, tSynPeriod * 0.62);
            int halfWOut = Math.max(16,
                    (int) Math.round(Math.max(baseAnaHalf, tSynPeriod * 0.58)));
            int centerOut = (int) Math.round(tSyn);
            int startOut = Math.max(0, centerOut - halfWOut);
            int endOut = Math.min(len - 1, centerOut + halfWOut);
            for (int i = startOut; i <= endOut; i++) {
                int offset = i - centerOut;
                double norm = offset / (double) halfWOut;
                if (Math.abs(norm) >= 1) continue;
                double w = 0.5 * (1 + Math.cos(Math.PI * norm));
                double srcOffset = Math.max(-baseAnaHalf,
                        Math.min(baseAnaHalf, offset));
                out[i] += sampleLinear(raw, mark.sample + srcOffset) * (float) w;
                winSum[i] += (float) w;
            }
            tSyn += tSynPeriod;
        }
        for (int i = 0; i < len; i++) {
            float ws = winSum[i];
            if (ws > 0.35f) {
                out[i] *= Math.min(1f / ws, 2f);
            } else {
                out[i] = raw[i];
            }
        }
        // Blend toward raw where the shift is tiny (<10 cents): full
        // resynthesis of an in-tune note only adds grain.
        Frame[] frames = a.frames;
        if (frames.length > 0) {
            float[] weight = new float[len];
            for (int i = 0; i < len; i++) {
                int frameIdx = Math.min(frames.length - 1, i / HOP);
                Frame f = frames[frameIdx];
                if (!f.voiced || f.midi <= 0 || targetMidis[frameIdx] <= 0) {
                    weight[i] = 0;
                    continue;
                }
                double shiftCents = Math.abs(targetMidis[frameIdx] - f.midi) * 100;
                weight[i] = (float) Math.max(0, Math.min(1, (shiftCents - 10) / 40));
            }
            int smoothLen = Math.max(1, (int) Math.round(sr * 0.005));
            float[] smoothed = new float[len];
            double acc = 0;
            for (int i = 0; i < len; i++) {
                acc += weight[i];
                if (i >= smoothLen) acc -= weight[i - smoothLen];
                smoothed[i] = (float) (acc / Math.min(i + 1, smoothLen));
            }
            for (int i = 0; i < len; i++) {
                float w = smoothed[i];
                if (w >= 1) continue;
                out[i] = raw[i] * (1 - w) + out[i] * w;
            }
        }
        short[] result = new short[len];
        for (int i = 0; i < len; i++) {
            double v = Math.max(-1, Math.min(1, out[i]));
            result[i] = (short) Math.round(v * 32767);
        }
        applyMutes(result, sr, blobs);
        if (Timing.hasTimingEdits(blobs)) {
            result = Timing.warp(result, sr, blobs).pcm;
        }
        return result;
    }

    /** Fade muted blob regions to silence (8 ms edges, no clicks). */
    static void applyMutes(short[] pcm, int sampleRate, List<Blob> blobs) {
        if (pcm == null || blobs == null || sampleRate <= 0) return;
        int fade = Math.max(1, (int) Math.round(sampleRate * 0.008));
        for (Blob b : blobs) {
            if (!b.muted) continue;
            int s = Math.max(0, (int) Math.round(b.startTime * sampleRate));
            int e = Math.min(pcm.length,
                    (int) Math.round(b.endTime * sampleRate));
            for (int i = s; i < e; i++) {
                double g = Math.min(1.0,
                        Math.min((i - s) / (double) fade,
                                (e - 1 - i) / (double) fade));
                pcm[i] = (short) Math.round(pcm[i] * (1.0 - Math.max(0, g)));
            }
        }
    }

    /**
     * Split a blob at a time inside it. Returns the new right-hand
     * blob (already inserted after {@code blob}), or null when the
     * split point is too close to an edge.
     */
    public static Blob splitBlob(List<Blob> blobs, Blob blob, double time) {
        if (blobs == null || blob == null) return null;
        if (time <= blob.startTime + 0.05 || time >= blob.endTime - 0.05) {
            return null;
        }
        Blob right = blob.copy();
        right.startTime = time;
        blob.endTime = time;
        int idx = blobs.indexOf(blob);
        if (idx < 0) return null;
        blobs.add(idx + 1, right);
        return right;
    }

    /**
     * Diatonic harmony: clone blobs with targets moved {@code steps}
     * scale degrees (2 = third, 4 = fifth) and resynthesize at full
     * correction so the harmony actually lands on the harmony notes.
     */
    public static short[] harmony(short[] pcm, Analysis a, int keyRoot,
                                  MusicTheory.Scale scale, int steps) {
        List<Blob> harmonyBlobs = harmonyBlobs(a, keyRoot, scale, steps);
        return synthesize(pcm, a, harmonyBlobs, 1.0, 25);
    }

    public static List<Blob> harmonyBlobs(Analysis a, int keyRoot,
                                          MusicTheory.Scale scale, int steps) {
        List<Blob> out = new ArrayList<>();
        if (a == null) return out;
        for (Blob b : a.blobs) {
            Blob h = b.copy();
            int snapped = MusicTheory.snapToScale(b.rawMidi, keyRoot, scale);
            h.targetMidi = MusicTheory.diatonicStep(snapped, keyRoot, scale, steps);
            out.add(h);
        }
        return out;
    }
}
