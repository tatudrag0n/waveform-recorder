package com.mct.waverec;

/**
 * Iterative radix-2 FFT. Pure Java, no Android dependencies, so it can be
 * unit-tested on a desktop JVM. Shared by {@link Pitch} (autocorrelation)
 * and {@link NoiseReduce} (STFT).
 */
public final class Fft {

    private Fft() {}

    /** In-place forward FFT. Lengths must be equal powers of two. */
    public static void fft(double[] re, double[] im) {
        transform(re, im, false);
    }

    /** In-place inverse FFT (includes the 1/n scaling). */
    public static void ifft(double[] re, double[] im) {
        transform(re, im, true);
    }

    private static void transform(double[] re, double[] im, boolean inverse) {
        int n = re.length;
        if (im.length != n || n == 0 || (n & (n - 1)) != 0) {
            throw new IllegalArgumentException("FFT length must be a power of two");
        }
        // Bit-reversal permutation.
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double tr = re[i]; re[i] = re[j]; re[j] = tr;
                double ti = im[i]; im[i] = im[j]; im[j] = ti;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = 2.0 * Math.PI / len * (inverse ? 1.0 : -1.0);
            double wRe = Math.cos(ang), wIm = Math.sin(ang);
            int half = len >> 1;
            for (int i = 0; i < n; i += len) {
                double curRe = 1.0, curIm = 0.0;
                for (int k = 0; k < half; k++) {
                    int a = i + k, b = i + k + half;
                    double vr = re[b] * curRe - im[b] * curIm;
                    double vi = re[b] * curIm + im[b] * curRe;
                    re[b] = re[a] - vr;
                    im[b] = im[a] - vi;
                    re[a] += vr;
                    im[a] += vi;
                    double nextRe = curRe * wRe - curIm * wIm;
                    curIm = curRe * wIm + curIm * wRe;
                    curRe = nextRe;
                }
            }
        }
        if (inverse) {
            for (int i = 0; i < n; i++) {
                re[i] /= n;
                im[i] /= n;
            }
        }
    }

    /** Smallest power of two &gt;= value (at least 1). */
    static int nextPow2(int value) {
        int p = 1;
        while (p < value) p <<= 1;
        return p;
    }
}
