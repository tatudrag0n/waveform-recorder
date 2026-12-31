package com.mct.waverec;

/**
 * Stationary-noise reduction by spectral subtraction. Pure Java, no Android
 * dependencies, so it can be unit-tested on a desktop JVM
 * (see tests/NoiseReduceTest.java).
 *
 * <p>Method: STFT with a 2048-point radix-2 FFT ({@link Fft}), Hann window,
 * 50% overlap, overlap-add reconstruction normalized by the window power.
 * Per bin, a power-domain subtraction gain
 * {@code G = sqrt(max(1 - alpha * noisePow / signalPow, floor^2))} is
 * applied, where alpha (over-subtraction) and the gain floor both follow
 * the requested strength, and the gain is smoothed over time to suppress
 * musical noise.
 *
 * <p>Noise power per bin is estimated two ways and combined: the average
 * spectrum of the first {@link #HEAD_MS} ms (assumed to be noise only, the
 * usual pause before speaking/singing) and a simplified minimum-statistics
 * tracker (smoothed power with a fast-falling, slowly-rising minimum,
 * scaled by a bias factor). The effective estimate is the smaller of the
 * two, so speech contaminating the head is corrected once a pause lets the
 * tracker fall, while the head caps the tracker during long sustained
 * sounds. The head cap relaxes slowly over time in case the noise level
 * rises later in the recording.
 *
 * <p>Processing is non-destructive: the input array is never modified and
 * the result is a new array of the same length. Strength 0 returns an exact
 * copy. Note the inherent limit of spectral subtraction: a sustained tone
 * present from the very first sample, with no pause anywhere, is partly
 * treated as noise.
 */
public final class NoiseReduce {

    /** STFT frame size (FFT length). */
    public static final int FFT_SIZE = 2048;
    /** STFT hop: 50% overlap. */
    public static final int HOP = FFT_SIZE / 2;
    /** Head segment assumed to be noise only, in milliseconds. */
    public static final int HEAD_MS = 500;

    /** Bias correcting the minimum of smoothed power up to mean noise power. */
    private static final double MIN_BIAS = 2.0;
    /** Smoothing factor for the tracked power spectrum. */
    private static final double POWER_SMOOTH = 0.7;
    /** Temporal gain smoothing: weight of the previous frame's gain. */
    private static final double GAIN_SMOOTH = 0.35;

    private NoiseReduce() {}

    /**
     * Denoises mono PCM16. {@code strength} 0..1: 0 returns an exact copy,
     * 1 is the strongest reduction (over-subtraction alpha 3, gain floor
     * -20 dB). Values outside 0..1 are clamped. The input is not modified;
     * the result has the same length. Null/empty input yields an empty array.
     */
    public static short[] process(short[] pcm, int sampleRate, double strength) {
        if (pcm == null || pcm.length == 0) return new short[0];
        double s = clamp01(strength);
        if (s == 0.0 || sampleRate <= 0) return pcm.clone();

        int n = pcm.length;
        int bins = FFT_SIZE / 2 + 1;
        double[] window = hann(FFT_SIZE);

        // Pad both ends so edge samples get full window coverage in OLA.
        int pad = HOP;
        int paddedLen = n + 2 * pad;
        int frames = (paddedLen + HOP - 1) / HOP + 1;

        // ---- noise estimate from the head segment ----
        int headSamples = Math.min(n, sampleRate * HEAD_MS / 1000);
        double[] headPow = new double[bins];
        int headFrames = 0;
        double[] re = new double[FFT_SIZE];
        double[] im = new double[FFT_SIZE];
        for (int f = 0; f < frames; f++) {
            int start = f * HOP - pad; // frame start in original coordinates
            if (start >= headSamples) break;
            loadFrame(pcm, start, window, re, im);
            Fft.fft(re, im);
            for (int k = 0; k < bins; k++) {
                headPow[k] += re[k] * re[k] + im[k] * im[k];
            }
            headFrames++;
        }
        if (headFrames > 0) {
            for (int k = 0; k < bins; k++) headPow[k] /= headFrames;
        }

        // ---- strength mapping ----
        double alpha = 3.0 * s;                                // over-subtraction
        double floorDb = -4.0 - 16.0 * s;                      // -20 dB at s=1
        double floor = Math.pow(10.0, floorDb / 20.0);
        double floorSq = floor * floor;

        // ---- streaming subtraction + overlap-add ----
        double[] out = new double[paddedLen];
        double[] winPow = new double[paddedLen];
        double[] smoothPow = headPow.clone();
        double[] minPow = new double[bins];
        for (int k = 0; k < bins; k++) minPow[k] = headPow[k] / MIN_BIAS;
        double[] prevGain = new double[bins];
        java.util.Arrays.fill(prevGain, 1.0);

        for (int f = 0; f < frames; f++) {
            int start = f * HOP - pad;
            loadFrame(pcm, start, window, re, im);
            Fft.fft(re, im);

            // Head cap relaxes slowly so a later noise rise can be tracked.
            double tSec = Math.max(0.0, (double) start / sampleRate);
            double headCap = 1.0 + 0.2 * Math.max(0.0, tSec - 2.0);
            if (headCap > 3.0) headCap = 3.0;

            for (int k = 0; k < bins; k++) {
                double power = re[k] * re[k] + im[k] * im[k];
                smoothPow[k] = POWER_SMOOTH * smoothPow[k]
                        + (1.0 - POWER_SMOOTH) * power;
                // Minimum tracking: fall fast toward quieter power,
                // rise only slowly (about +10%/s) so speech is not chased.
                if (smoothPow[k] < minPow[k]) {
                    minPow[k] += 0.3 * (smoothPow[k] - minPow[k]);
                } else {
                    minPow[k] = Math.min(smoothPow[k], minPow[k] * 1.002);
                }
                double noisePow = Math.min(headPow[k] * headCap, MIN_BIAS * minPow[k]);

                double gainSq = power > 0
                        ? 1.0 - alpha * noisePow / power
                        : floorSq;
                if (gainSq < floorSq) gainSq = floorSq;
                if (gainSq > 1.0) gainSq = 1.0;
                double gain = Math.sqrt(gainSq);
                gain = GAIN_SMOOTH * prevGain[k] + (1.0 - GAIN_SMOOTH) * gain;
                prevGain[k] = gain;
                re[k] *= gain;
                im[k] *= gain;
                if (k > 0 && k < FFT_SIZE / 2) { // mirror bin
                    re[FFT_SIZE - k] *= gain;
                    im[FFT_SIZE - k] *= gain;
                }
            }

            Fft.ifft(re, im);
            int outStart = f * HOP;
            for (int i = 0; i < FFT_SIZE; i++) {
                int pos = outStart + i;
                if (pos >= paddedLen) break;
                out[pos] += re[i] * window[i];
                winPow[pos] += window[i] * window[i];
            }
        }

        short[] result = new short[n];
        for (int i = 0; i < n; i++) {
            double v = winPow[i + pad] > 1e-9 ? out[i + pad] / winPow[i + pad] : 0.0;
            long rounded = Math.round(v);
            if (rounded > 32767) rounded = 32767;
            if (rounded < -32768) rounded = -32768;
            result[i] = (short) rounded;
        }
        return result;
    }

    /**
     * Denoises interleaved stereo PCM16, processing L and R independently
     * (each channel gets its own noise estimate). Same contract as
     * {@link #process}: input unmodified, same length out, strength 0 is an
     * exact copy. A trailing odd sample is copied through unchanged.
     */
    public static short[] processStereo(short[] interleaved, int sampleRate,
                                        double strength) {
        if (interleaved == null || interleaved.length == 0) return new short[0];
        if (clamp01(strength) == 0.0) return interleaved.clone();
        int frames = interleaved.length / 2;
        short[] left = new short[frames];
        short[] right = new short[frames];
        for (int i = 0; i < frames; i++) {
            left[i] = interleaved[i * 2];
            right[i] = interleaved[i * 2 + 1];
        }
        short[] leftOut = process(left, sampleRate, strength);
        short[] rightOut = process(right, sampleRate, strength);
        short[] result = new short[interleaved.length];
        for (int i = 0; i < frames; i++) {
            result[i * 2] = leftOut[i];
            result[i * 2 + 1] = rightOut[i];
        }
        if (interleaved.length % 2 != 0) {
            result[interleaved.length - 1] = interleaved[interleaved.length - 1];
        }
        return result;
    }

    /** Loads one windowed frame; out-of-range samples are zero. */
    private static void loadFrame(short[] pcm, int start, double[] window,
                                  double[] re, double[] im) {
        for (int i = 0; i < FFT_SIZE; i++) {
            int pos = start + i;
            double v = (pos >= 0 && pos < pcm.length) ? pcm[pos] : 0.0;
            re[i] = v * window[i];
            im[i] = 0.0;
        }
    }

    private static double[] hann(int size) {
        double[] w = new double[size];
        for (int i = 0; i < size; i++) {
            w[i] = 0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / size);
        }
        return w;
    }

    private static double clamp01(double v) {
        if (!(v > 0)) return 0.0;
        return Math.min(1.0, v);
    }
}
