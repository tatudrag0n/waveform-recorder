import com.mct.waverec.NoiseReduce;

import java.util.Arrays;
import java.util.Random;

/** Desktop JVM checks for NoiseReduce. Run via tests/run.sh. */
public class NoiseReduceTest {
    static int passed = 0, failed = 0;
    static final int FS = 48000;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    /**
     * Builds [0.5s noise only][tone + noise] and also returns the clean tone
     * (zero during the head) so SNR can be measured against ground truth.
     * Returns {noisy, clean}.
     */
    static short[][] tonePlusNoise(double freq, double toneAmp, double noiseSigma,
                                   double sec, long seed) {
        int n = (int) (FS * sec);
        int head = FS / 2;
        Random rnd = new Random(seed);
        short[] noisy = new short[n];
        short[] clean = new short[n];
        for (int i = 0; i < n; i++) {
            double tone = i >= head
                    ? toneAmp * Math.sin(2 * Math.PI * freq * (i - head) / FS) : 0;
            double noise = rnd.nextGaussian() * noiseSigma;
            clean[i] = (short) Math.round(tone * 32767);
            noisy[i] = clamp16((tone + noise) * 32767);
        }
        return new short[][]{noisy, clean};
    }

    static short clamp16(double v) {
        long r = Math.round(v);
        if (r > 32767) r = 32767;
        if (r < -32768) r = -32768;
        return (short) r;
    }

    /** SNR in dB of signal vs clean over [from, to): clean power / residual. */
    static double snrDb(short[] signal, short[] clean, int from, int to) {
        double sig = 0, res = 0;
        for (int i = from; i < to; i++) {
            sig += (double) clean[i] * clean[i];
            double d = signal[i] - clean[i];
            res += d * d;
        }
        return 10 * Math.log10(sig / Math.max(res, 1e-9));
    }

    static double rms(short[] x, int from, int to) {
        double s = 0;
        for (int i = from; i < to; i++) s += (double) x[i] * x[i];
        return Math.sqrt(s / (to - from)) / 32768.0;
    }

    public static void main(String[] args) {
        // 440 Hz tone amp 0.25 + white noise sigma 0.1 -> input SNR ~4 dB
        short[][] pair = tonePlusNoise(440, 0.25, 0.1, 2.5, 1234);
        short[] noisy = pair[0], clean = pair[1];
        int from = FS, to = noisy.length; // measure well past the head/onset
        double snrIn = snrDb(noisy, clean, from, to);
        System.out.printf("input SNR = %.2f dB%n", snrIn);

        short[] noisyCopy = noisy.clone();
        double[] strengths = {0.3, 0.6, 1.0};
        double[] improvements = new double[strengths.length];
        for (int i = 0; i < strengths.length; i++) {
            short[] out = NoiseReduce.process(noisy, FS, strengths[i]);
            double snrOut = snrDb(out, clean, from, to);
            improvements[i] = snrOut - snrIn;
            System.out.printf("strength %.1f: SNR %.2f -> %.2f dB (improvement %+.2f dB)%n",
                    strengths[i], snrIn, snrOut, improvements[i]);
            check("strength " + strengths[i] + " length same", out.length == noisy.length);
        }
        check("input not modified", Arrays.equals(noisy, noisyCopy));
        check("SNR improvement at 0.6 > 5 dB (" + improvements[1] + ")",
                improvements[1] > 5);
        check("SNR improvement at 1.0 > 7 dB (" + improvements[2] + ")",
                improvements[2] > 7);
        check("stronger strength improves more",
                improvements[2] >= improvements[0]);

        // tone itself survives: output RMS in the tone region stays close
        // to the clean tone RMS (not eaten by the subtraction)
        short[] outStrong = NoiseReduce.process(noisy, FS, 1.0);
        double cleanRms = rms(clean, from, to);
        double outRms = rms(outStrong, from, to);
        System.out.printf("clean RMS %.4f, output RMS %.4f%n", cleanRms, outRms);
        check("tone level preserved within 25%",
                outRms > cleanRms * 0.75 && outRms < cleanRms * 1.25);

        // noise-only head gets quieter
        double headIn = rms(noisy, FS / 4, FS / 2);
        double headOut = rms(outStrong, FS / 4, FS / 2);
        System.out.printf("head noise RMS %.4f -> %.4f%n", headIn, headOut);
        check("head noise reduced by > 8 dB", headOut < headIn * 0.4);

        // ---------- strength 0 = exact copy, clamping ----------
        short[] dry = NoiseReduce.process(noisy, FS, 0.0);
        check("strength 0 exact copy", Arrays.equals(dry, noisy) && dry != noisy);
        check("strength -1 clamps to dry",
                Arrays.equals(NoiseReduce.process(noisy, FS, -1), noisy));
        check("strength 2 clamps, same length",
                NoiseReduce.process(noisy, FS, 2).length == noisy.length);

        // ---------- harmonic (voice-like) + noise ----------
        int n = FS * 5 / 2, head = FS / 2;
        Random rnd = new Random(777);
        short[] harmNoisy = new short[n];
        short[] harmClean = new short[n];
        for (int i = 0; i < n; i++) {
            double v = 0;
            if (i >= head) {
                double t = (i - head) / (double) FS;
                for (int h = 1; h <= 6; h++) {
                    v += 0.18 / h * Math.sin(2 * Math.PI * 220 * h * t + 0.5 * h);
                }
            }
            harmClean[i] = clamp16(v * 32767);
            harmNoisy[i] = clamp16((v + rnd.nextGaussian() * 0.08) * 32767);
        }
        double harmIn = snrDb(harmNoisy, harmClean, FS, n);
        short[] harmOut = NoiseReduce.process(harmNoisy, FS, 0.8);
        double harmOutSnr = snrDb(harmOut, harmClean, FS, n);
        System.out.printf("harmonic: SNR %.2f -> %.2f dB (improvement %+.2f dB)%n",
                harmIn, harmOutSnr, harmOutSnr - harmIn);
        check("harmonic SNR improvement > 5 dB", harmOutSnr - harmIn > 5);

        // ---------- stereo ----------
        short[] stereo = new short[noisy.length * 2];
        for (int i = 0; i < noisy.length; i++) {
            stereo[i * 2] = noisy[i];
            stereo[i * 2 + 1] = noisy[i];
        }
        short[] stereoCopy = stereo.clone();
        short[] stereoOut = NoiseReduce.processStereo(stereo, FS, 0.8);
        check("stereo length same", stereoOut.length == stereo.length);
        check("stereo input not modified", Arrays.equals(stereo, stereoCopy));
        short[] leftOut = new short[noisy.length];
        for (int i = 0; i < noisy.length; i++) leftOut[i] = stereoOut[i * 2];
        double stereoSnr = snrDb(leftOut, clean, from, to);
        System.out.printf("stereo L SNR %.2f dB (improvement %+.2f dB)%n",
                stereoSnr, stereoSnr - snrIn);
        check("stereo SNR improvement > 5 dB", stereoSnr - snrIn > 5);
        check("stereo strength 0 exact copy",
                Arrays.equals(NoiseReduce.processStereo(stereo, FS, 0), stereo));
        check("stereo odd length kept",
                NoiseReduce.processStereo(new short[]{100, -100, 555}, FS, 0.8).length == 3);

        // ---------- edges ----------
        check("empty input", NoiseReduce.process(new short[0], FS, 0.8).length == 0);
        check("null input", NoiseReduce.process(null, FS, 0.8).length == 0);
        short[] tiny = new short[100];
        Arrays.fill(tiny, (short) 1000);
        check("tiny input length kept",
                NoiseReduce.process(tiny, FS, 0.8).length == 100);
        short[] silence = new short[FS];
        short[] silenceOut = NoiseReduce.process(silence, FS, 1.0);
        check("silence stays silent", rms(silenceOut, 0, FS) == 0);
        // no clipping blow-up on a loud clean tone after a silent head
        short[][] loud = tonePlusNoise(440, 0.9, 0.0, 1.5, 5);
        short[] loudOut = NoiseReduce.process(loud[0], FS, 1.0);
        int peak = 0;
        for (short v : loudOut) peak = Math.max(peak, Math.abs((int) v));
        check("loud tone peak bounded (" + peak + ")", peak <= 32767 && peak > 20000);

        System.out.println("---- " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
