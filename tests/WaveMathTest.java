import com.mct.waverec.WaveMath;

/** Desktop JVM checks for WaveMath. Run via tests/run.sh. */
public class WaveMathTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void near(String name, double actual, double expected, double eps) {
        check(name + " (actual=" + actual + " expected=" + expected + ")",
                Math.abs(actual - expected) <= eps);
    }

    public static void main(String[] args) {
        // peaks: known signal, 4 buckets over 8 samples
        short[] pcm = {0, 16384, -32768, 0, 8192, -8192, 0, 0};
        float[] p = WaveMath.peaks(pcm, 0, 8, 4);
        near("peaks[0]=0.5", p[0], 0.5, 1e-6);
        near("peaks[1]=1.0 (full-scale negative)", p[1], 1.0, 1e-6);
        near("peaks[2]=0.25", p[2], 0.25, 1e-6);
        near("peaks[3]=0", p[3], 0.0, 1e-6);

        // peaks over a sub-range only
        float[] sub = WaveMath.peaks(pcm, 4, 6, 1);
        near("peaks subrange", sub[0], 0.25, 1e-6);

        // peaks: more buckets than samples must not crash / exceed 1
        float[] many = WaveMath.peaks(new short[]{32767}, 0, 1, 10);
        boolean ok = many.length == 10;
        for (float v : many) ok &= v >= 0f && v <= 1f;
        check("peaks buckets>samples sane", ok);

        // peaks: empty / null
        check("peaks empty", WaveMath.peaks(new short[0], 0, 0, 5).length == 5);
        check("peaks null", WaveMath.peaks(null, 0, 0, 3).length == 3);
        // rmsPeaks: steady sine reads ~peak, silence reads 0, gaps show
        short[] sine = new short[4800];
        for (int i = 0; i < sine.length; i++) {
            sine[i] = (short) Math.round(16384
                    * Math.sin(2 * Math.PI * 440 * i / 48000.0));
        }
        float[] rms = WaveMath.rmsPeaks(sine, 10);
        near("rms sine ~0.5", rms[5], 0.5, 0.02);
        short[] halfGap = new short[4800];
        System.arraycopy(sine, 0, halfGap, 0, 2400);
        float[] rmsHalf = WaveMath.rmsPeaks(halfGap, 10);
        check("rms gap silent", rmsHalf[9] == 0f);
        check("rms gap sounding", rmsHalf[0] > 0.4f);
        check("rms empty", WaveMath.rmsPeaks(new short[0], 4).length == 4);
        check("rms null", WaveMath.rmsPeaks(null, 4).length == 4);

        // rms of constant half-scale signal = 0.5
        short[] half = new short[1000];
        java.util.Arrays.fill(half, (short) 16384);
        near("rms half-scale", WaveMath.rms(half, 0, 1000), 0.5, 1e-6);
        near("rms silence", WaveMath.rms(new short[100], 0, 100), 0.0, 1e-9);

        // trim: normal case 48kHz, 10s, 10%..90%
        int[] t = WaveMath.trimFrames(480000, 100, 900, 4800);
        check("trim start", t[0] == 48000);
        check("trim end", t[1] == 432000);

        // trim: inverted sliders still yield start<end with min length
        int[] inv = WaveMath.trimFrames(480000, 900, 100, 4800);
        check("trim inverted start<end", inv[0] < inv[1]);
        check("trim inverted min length", inv[1] - inv[0] >= 4800);
        check("trim inverted in range", inv[0] >= 0 && inv[1] <= 480000);

        // trim: both at the very end
        int[] tail = WaveMath.trimFrames(480000, 1000, 1000, 4800);
        check("trim tail in range", tail[0] >= 0 && tail[1] == 480000 && tail[0] < tail[1]);
        check("trim tail min length", tail[1] - tail[0] >= 4800);

        // trim: tiny recording shorter than min
        int[] tiny = WaveMath.trimFrames(100, 0, 1000, 4800);
        check("trim tiny", tiny[0] == 0 && tiny[1] == 100);

        // frame count / pts / progress at 30fps
        check("frameCount 10s@30", WaveMath.frameCount(10.0, 30) == 300);
        check("frameCount 0.01s@30 >=1", WaveMath.frameCount(0.01, 30) == 1);
        check("frameCount 0 ->1", WaveMath.frameCount(0, 30) == 1);
        check("pts frame0", WaveMath.framePtsUs(0, 30) == 0);
        check("pts frame30 = 1s", WaveMath.framePtsUs(30, 30) == 1_000_000L);
        near("progress first", WaveMath.frameProgress(0, 300), 0.0, 1e-6);
        near("progress last", WaveMath.frameProgress(299, 300), 1.0, 1e-6);
        near("progress single", WaveMath.frameProgress(0, 1), 1.0, 1e-6);

        // time formatting
        check("time 0", WaveMath.formatTime(0).equals("0:00"));
        check("time 65.9 floors", WaveMath.formatTime(65.9).equals("1:05"));
        check("time 600", WaveMath.formatTime(600).equals("10:00"));
        check("time 3661", WaveMath.formatTime(3661).equals("1:01:01"));
        check("time negative", WaveMath.formatTime(-5).equals("0:00"));

        System.out.println("---- " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
