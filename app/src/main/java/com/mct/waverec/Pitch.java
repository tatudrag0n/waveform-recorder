package com.mct.waverec;

/**
 * Monophonic pitch estimation by normalized autocorrelation. Pure Java, no
 * Android dependencies, so it can be unit-tested on a desktop JVM
 * (see tests/PitchTest.java).
 *
 * <p>Method: mean removal, then the autocorrelation numerator for every lag
 * via FFT (zero-padded to twice the frame), normalized per lag by the
 * geometric mean of the two overlapping segment energies (prefix sums), so
 * r(tau) is a true correlation coefficient in [-1, 1]. The search range is
 * 65..1200 Hz (lags 40..738 at 48 kHz). Frames below an RMS floor, or whose
 * best correlation is too weak, are reported unvoiced.
 *
 * <p>Octave-error guard: instead of taking the global maximum lag (which
 * tends to land on a multiple of the true period), the first local peak that
 * exceeds {@link #PEAK_RATIO} of the global maximum is chosen. A parabolic
 * interpolation around that peak gives sub-sample period precision.
 */
public final class Pitch {

    /** Default analysis frame length in samples (85 ms at 48 kHz). */
    public static final int FRAME_SIZE = 4096;
    /** Default hop for {@link #analyzeTrack} in samples (20 ms at 48 kHz). */
    public static final int DEFAULT_HOP = 960;
    /** Lowest detectable fundamental in Hz. */
    public static final double MIN_FREQ_HZ = 65.0;
    /** Highest detectable fundamental in Hz. */
    public static final double MAX_FREQ_HZ = 1200.0;

    /** First peak above this fraction of the global max wins (octave guard). */
    static final double PEAK_RATIO = 0.9;
    /** RMS below this (full scale = 1) is treated as silence: about -50 dBFS. */
    static final double RMS_FLOOR = 0.003;
    /** Best correlation below this is unvoiced (noise / polyphony / fricative). */
    static final double MIN_CONFIDENCE = 0.5;

    private static final String[] NOTE_NAMES =
            {"C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};

    private Pitch() {}

    /** One pitch estimate. Unvoiced results have freqHz 0 and noteName "--". */
    public static final class Result {
        /** Estimated fundamental in Hz, 0 when unvoiced. */
        public final double freqHz;
        /** Nearest note name with sharp spelling, e.g. "A4"; "--" when unvoiced. */
        public final String noteName;
        /** Nearest MIDI note number (69 = A4), -1 when unvoiced. */
        public final int midiNote;
        /** Deviation from the nearest note in cents, -50..+50; 0 when unvoiced. */
        public final double cents;
        /** Normalized autocorrelation at the chosen lag, 0..1. */
        public final double confidence;
        /** True when a pitch was found (loud enough and periodic enough). */
        public final boolean voiced;
        /** Frame RMS level, 0..1 (full scale), regardless of voicing. */
        public final double rms;

        Result(double freqHz, String noteName, int midiNote, double cents,
               double confidence, boolean voiced, double rms) {
            this.freqHz = freqHz;
            this.noteName = noteName;
            this.midiNote = midiNote;
            this.cents = cents;
            this.confidence = confidence;
            this.voiced = voiced;
            this.rms = rms;
        }

        static Result unvoiced(double confidence, double rms) {
            return new Result(0.0, "--", -1, 0.0,
                    clamp01(confidence), false, rms);
        }

        @Override
        public String toString() {
            if (!voiced) return "unvoiced(conf=" + confidence + ", rms=" + rms + ")";
            return noteName + " " + freqHz + "Hz " + (cents >= 0 ? "+" : "")
                    + cents + "cents conf=" + confidence;
        }
    }

    // ---------- note / frequency conversion ----------

    /** Fractional MIDI note number for a frequency (69 = A4 = 440 Hz). */
    public static double freqToMidi(double freqHz) {
        return 69.0 + 12.0 * (Math.log(freqHz / 440.0) / Math.log(2.0));
    }

    /** Frequency in Hz for a (possibly fractional) MIDI note number. */
    public static double midiToFreq(double midi) {
        return 440.0 * Math.pow(2.0, (midi - 69.0) / 12.0);
    }

    /** Note name for a MIDI note number, sharp spelling, e.g. 69 -&gt; "A4". */
    public static String noteNameForMidi(int midi) {
        int pc = ((midi % 12) + 12) % 12;
        int octave = Math.floorDiv(midi, 12) - 1;
        return NOTE_NAMES[pc] + octave;
    }

    /** Nearest note name for a frequency, e.g. 440 -&gt; "A4"; "--" if invalid. */
    public static String noteNameForFreq(double freqHz) {
        if (!(freqHz > 0) || !Double.isFinite(freqHz)) return "--";
        return noteNameForMidi((int) Math.round(freqToMidi(freqHz)));
    }

    /**
     * Deviation from the nearest equal-tempered note in cents (-50..+50).
     * Positive means sharp. Returns 0 for an invalid frequency.
     */
    public static double centsFromNearestNote(double freqHz) {
        if (!(freqHz > 0) || !Double.isFinite(freqHz)) return 0.0;
        double midi = freqToMidi(freqHz);
        return (midi - Math.round(midi)) * 100.0;
    }

    // ---------- estimation ----------

    /**
     * Estimates the pitch of one frame, pcm[offset, offset+length).
     * Length 4096 is the design point but any length works; very short
     * frames simply cannot reach the lowest frequencies (the lag search is
     * capped at half the frame). Out-of-range offset/length are clamped.
     * The input array is not modified.
     */
    public static Result estimate(short[] pcm, int offset, int length, int sampleRate) {
        if (pcm == null || sampleRate <= 0) return Result.unvoiced(0.0, 0.0);
        int start = clamp(offset, 0, pcm.length);
        int n = clamp(length, 0, pcm.length - start);
        int minLag = Math.max(2, (int) Math.round(sampleRate / MAX_FREQ_HZ));
        int maxLag = (int) Math.round(sampleRate / MIN_FREQ_HZ);
        maxLag = Math.min(maxLag, n / 2);
        if (n < 2 * minLag + 2 || maxLag <= minLag) return Result.unvoiced(0.0, 0.0);

        // Mean removal + RMS, samples scaled to full scale.
        double[] x = new double[n];
        double mean = 0;
        for (int i = 0; i < n; i++) mean += pcm[start + i] / 32768.0;
        mean /= n;
        double energy = 0;
        for (int i = 0; i < n; i++) {
            x[i] = pcm[start + i] / 32768.0 - mean;
            energy += x[i] * x[i];
        }
        double rms = Math.sqrt(energy / n);
        if (rms < RMS_FLOOR) return Result.unvoiced(0.0, rms);

        // Autocorrelation numerator for all lags via FFT.
        int fftSize = Fft.nextPow2(2 * n);
        double[] re = new double[fftSize];
        double[] im = new double[fftSize];
        System.arraycopy(x, 0, re, 0, n);
        Fft.fft(re, im);
        for (int i = 0; i < fftSize; i++) {
            re[i] = re[i] * re[i] + im[i] * im[i];
            im[i] = 0.0;
        }
        Fft.ifft(re, im); // re[tau] = sum_i x[i] * x[i+tau]

        // Prefix sums of squares for the per-lag normalization energies.
        double[] prefix = new double[n + 1];
        for (int i = 0; i < n; i++) prefix[i + 1] = prefix[i] + x[i] * x[i];

        // Normalized autocorrelation r(tau), one extra lag each side so the
        // parabolic interpolation also works at the search boundaries.
        int lo = minLag - 1;
        int hi = maxLag + 1;
        double[] r = new double[hi + 1];
        for (int tau = lo; tau <= hi; tau++) {
            double e1 = prefix[n - tau];            // sum x[0 .. n-tau)
            double e2 = prefix[n] - prefix[tau];    // sum x[tau .. n)
            double denom = Math.sqrt(e1 * e2);
            r[tau] = denom > 0 ? re[tau] / denom : 0.0;
        }

        double globalMax = Double.NEGATIVE_INFINITY;
        for (int tau = minLag; tau <= maxLag; tau++) {
            if (r[tau] > globalMax) globalMax = r[tau];
        }
        if (globalMax < MIN_CONFIDENCE) return Result.unvoiced(globalMax, rms);

        // First local peak reaching PEAK_RATIO of the global max. This picks
        // the true period instead of a multiple of it (octave-down error),
        // while a half-period peak from a strong 2nd harmonic only wins if
        // it is nearly as correlated as the true period.
        double threshold = PEAK_RATIO * globalMax;
        int lag = -1;
        for (int tau = minLag; tau <= maxLag; tau++) {
            if (r[tau] >= threshold && r[tau] >= r[tau - 1] && r[tau] >= r[tau + 1]) {
                lag = tau;
                break;
            }
        }
        if (lag < 0) { // global max sits on a slope edge; fall back to argmax
            lag = minLag;
            for (int tau = minLag; tau <= maxLag; tau++) {
                if (r[tau] > r[lag]) lag = tau;
            }
        }

        // Parabolic interpolation for sub-sample period precision.
        double a = r[lag - 1], b = r[lag], c = r[lag + 1];
        double denom = a - 2.0 * b + c;
        double shift = denom != 0 ? 0.5 * (a - c) / denom : 0.0;
        if (shift > 1.0) shift = 1.0;
        if (shift < -1.0) shift = -1.0;
        double freq = sampleRate / (lag + shift);
        double confidence = clamp01(b);

        int midi = (int) Math.round(freqToMidi(freq));
        return new Result(freq, noteNameForMidi(midi), midi,
                centsFromNearestNote(freq), confidence, true, rms);
    }

    /** Convenience overload: estimate over the whole array. */
    public static Result estimate(short[] pcm, int sampleRate) {
        return estimate(pcm, 0, pcm == null ? 0 : pcm.length, sampleRate);
    }

    /**
     * Pitch track over a whole recording: {@link #FRAME_SIZE}-sample frames
     * every {@code hop} samples (hop &lt;= 0 means {@link #DEFAULT_HOP}).
     * The last frame is anchored to the end of the buffer so the tail is
     * covered. Recordings shorter than one frame yield a single result.
     * Frame i starts at i*hop, except possibly the final anchored frame.
     */
    public static Result[] analyzeTrack(short[] pcm, int sampleRate, int hop) {
        if (pcm == null || pcm.length == 0) return new Result[0];
        if (hop <= 0) hop = DEFAULT_HOP;
        if (pcm.length <= FRAME_SIZE) {
            return new Result[]{estimate(pcm, 0, pcm.length, sampleRate)};
        }
        int lastStart = pcm.length - FRAME_SIZE;
        int count = lastStart / hop + 1;
        if (lastStart % hop != 0) count++; // anchored tail frame
        Result[] out = new Result[count];
        for (int i = 0; i < count; i++) {
            int start = Math.min(i * hop, lastStart);
            out[i] = estimate(pcm, start, FRAME_SIZE, sampleRate);
        }
        return out;
    }

    /** Pitch track with the default 20 ms hop (960 samples at 48 kHz). */
    public static Result[] analyzeTrack(short[] pcm, int sampleRate) {
        return analyzeTrack(pcm, sampleRate, DEFAULT_HOP);
    }

    private static double clamp01(double v) {
        if (!(v > 0)) return 0.0;
        return Math.min(1.0, v);
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
