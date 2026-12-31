package com.mct.waverec;

/**
 * Scale / key theory ported from HanautAI (src/dsp/musicTheory.ts).
 * Pure Java, unit-tested on a desktop JVM.
 */
public final class MusicTheory {

    private MusicTheory() {}

    public static final String[] NOTE_NAMES = {
            "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};

    public enum Scale {
        MAJOR("メジャー", new int[]{0, 2, 4, 5, 7, 9, 11}),
        MINOR("マイナー", new int[]{0, 2, 3, 5, 7, 8, 10}),
        HARMONIC_MINOR("ハーモニックマイナー", new int[]{0, 2, 3, 5, 7, 8, 11}),
        MAJOR_PENTATONIC("メジャーペンタ", new int[]{0, 2, 4, 7, 9}),
        MINOR_PENTATONIC("マイナーペンタ", new int[]{0, 3, 5, 7, 10}),
        HIRAJOSHI("平調子", new int[]{0, 2, 3, 7, 8}),
        CHROMATIC("クロマチック", new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11});

        public final String label;
        public final int[] intervals;

        Scale(String label, int[] intervals) {
            this.label = label;
            this.intervals = intervals;
        }
    }

    public static double midiToFreq(double midi) {
        return 440.0 * Math.pow(2.0, (midi - 69.0) / 12.0);
    }

    public static double freqToMidi(double freq) {
        if (freq <= 0) return 0;
        return 69.0 + 12.0 * (Math.log(freq / 440.0) / Math.log(2.0));
    }

    public static String midiToName(double midi) {
        int rounded = (int) Math.round(midi);
        int pc = ((rounded % 12) + 12) % 12;
        int octave = Math.floorDiv(rounded, 12) - 1;
        return NOTE_NAMES[pc] + octave;
    }

    /** 12-entry pitch-class mask for keyRoot + scale. */
    public static boolean[] scaleMask(int keyRoot, Scale scale) {
        boolean[] mask = new boolean[12];
        for (int iv : scale.intervals) {
            mask[(((keyRoot + iv) % 12) + 12) % 12] = true;
        }
        return mask;
    }

    public static boolean isInScale(int midiInt, int keyRoot, Scale scale) {
        int pc = ((midiInt % 12) + 12) % 12;
        return scaleMask(keyRoot, scale)[pc];
    }

    /** Nearest scale note (integer MIDI) to a float MIDI value. */
    public static int snapToScale(double midiFloat, int keyRoot, Scale scale) {
        if (scale == Scale.CHROMATIC) return (int) Math.round(midiFloat);
        boolean[] mask = scaleMask(keyRoot, scale);
        int center = (int) Math.round(midiFloat);
        int best = center;
        double bestDist = Double.POSITIVE_INFINITY;
        for (int m = center - 12; m <= center + 12; m++) {
            int pc = ((m % 12) + 12) % 12;
            if (!mask[pc]) continue;
            double dist = Math.abs(m - midiFloat);
            if (dist < bestDist) {
                bestDist = dist;
                best = m;
            }
        }
        return best;
    }

    /**
     * Diatonic interval: move {@code steps} scale degrees from a scale
     * note (steps=2 is a third, steps=4 is a fifth, negative goes down).
     * The starting note is snapped into the scale first.
     */
    public static int diatonicStep(int midi, int keyRoot, Scale scale, int steps) {
        int start = snapToScale(midi, keyRoot, scale);
        if (steps == 0) return start;
        boolean[] mask = scaleMask(keyRoot, scale);
        int dir = steps > 0 ? 1 : -1;
        int remaining = Math.abs(steps);
        int cur = start;
        while (remaining > 0) {
            cur += dir;
            int pc = ((cur % 12) + 12) % 12;
            if (mask[pc]) remaining--;
        }
        return cur;
    }

    // Krumhansl-Schmuckler tonal hierarchy weights (HanautAI).
    private static final double[] MAJOR_PROFILE = {
            6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88};
    private static final double[] MINOR_PROFILE = {
            6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17};
    private static final int[] MAJOR_MASK = {1, 0, 1, 0, 1, 1, 0, 1, 0, 1, 0, 1};
    private static final int[] MINOR_MASK = {1, 0, 1, 1, 0, 1, 0, 1, 1, 0, 1, 0};

    public static final class KeyResult {
        public final int keyRoot;      // 0..11 pitch class
        public final Scale scale;      // MAJOR or MINOR
        public final double confidence; // 0..1-ish

        KeyResult(int keyRoot, Scale scale, double confidence) {
            this.keyRoot = keyRoot;
            this.scale = scale;
            this.confidence = confidence;
        }

        public String label() {
            return NOTE_NAMES[keyRoot] + " " + scale.label;
        }
    }

    /**
     * Detect key/scale from note blobs (duration x energy weighted,
     * cadence emphasis on first/last note, final-note tonic bonus),
     * scored by profile correlation + scale coverage. Port of
     * HanautAI detectKeyAndScale.
     */
    public static KeyResult detectKey(java.util.List<PitchEdit.Blob> blobs) {
        double[] hist = new double[12];
        double total = 0;
        if (blobs != null) {
            for (int i = 0; i < blobs.size(); i++) {
                PitchEdit.Blob b = blobs.get(i);
                double dur = Math.max(0.02, b.endTime - b.startTime);
                int pc = ((int) Math.round(b.rawMidi) % 12 + 12) % 12;
                double cadence = (i == 0 || i == blobs.size() - 1) ? 1.35 : 1.0;
                double w = dur * Math.max(0.2, b.meanEnergy) * cadence;
                hist[pc] += w;
                total += w;
            }
            if (!blobs.isEmpty()) {
                PitchEdit.Blob last = blobs.get(blobs.size() - 1);
                int pc = ((int) Math.round(last.rawMidi) % 12 + 12) % 12;
                double w = Math.max(0.2, last.endTime - last.startTime)
                        * Math.max(0.2, last.meanEnergy) * 1.6;
                hist[pc] += w;
                total += w;
            }
        }
        if (total <= 1e-9) return new KeyResult(0, Scale.MAJOR, 0);

        int bestRoot = 0;
        Scale bestScale = Scale.MAJOR;
        double bestScore = Double.NEGATIVE_INFINITY;
        double secondScore = Double.NEGATIVE_INFINITY;
        for (int root = 0; root < 12; root++) {
            for (int s = 0; s < 2; s++) {
                double[] profile = s == 0 ? MAJOR_PROFILE : MINOR_PROFILE;
                int[] mask = s == 0 ? MAJOR_MASK : MINOR_MASK;
                double[] rotatedHist = new double[12];
                double inside = 0;
                for (int i = 0; i < 12; i++) {
                    rotatedHist[i] = hist[(root + i) % 12];
                    if (mask[i] != 0) inside += rotatedHist[i];
                }
                double coverage = inside / total;
                double corr = pearson(rotatedHist, profile);
                double score = corr * 0.7 + coverage * 0.6;
                if (score > bestScore) {
                    secondScore = bestScore;
                    bestScore = score;
                    bestRoot = root;
                    bestScale = s == 0 ? Scale.MAJOR : Scale.MINOR;
                } else if (score > secondScore) {
                    secondScore = score;
                }
            }
        }
        double confidence = Math.max(0, Math.min(1,
                0.5 + (bestScore - secondScore) * 1.5));
        return new KeyResult(bestRoot, bestScale, confidence);
    }

    private static double pearson(double[] a, double[] b) {
        int n = a.length;
        double meanA = 0, meanB = 0;
        for (int i = 0; i < n; i++) { meanA += a[i]; meanB += b[i]; }
        meanA /= n; meanB /= n;
        double num = 0, denA = 0, denB = 0;
        for (int i = 0; i < n; i++) {
            double da = a[i] - meanA;
            double db = b[i] - meanB;
            num += da * db;
            denA += da * da;
            denB += db * db;
        }
        double den = Math.sqrt(denA * denB);
        return den > 1e-9 ? num / den : 0;
    }
}
