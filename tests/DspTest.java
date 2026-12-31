import com.mct.waverec.Mixer;
import com.mct.waverec.WaveMath;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Desktop JVM checks for Mixer + WaveMath.peaksStereo. Run via tests/run.sh. */
public class DspTest {
    static int passed = 0, failed = 0;
    static final int FS = 48000;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void near(String name, double actual, double expected, double eps) {
        check(name + " (actual=" + actual + " expected=" + expected + ")",
                Math.abs(actual - expected) <= eps);
    }

    static float[] sine(double freq, double amp, double sec) {
        float[] x = new float[(int) (FS * sec)];
        for (int i = 0; i < x.length; i++) {
            x[i] = (float) (amp * Math.sin(2 * Math.PI * freq * i / FS));
        }
        return x;
    }

    static double rms(float[] x, int from, int to) {
        double s = 0;
        for (int i = from; i < to; i++) s += (double) x[i] * x[i];
        return Math.sqrt(s / (to - from));
    }

    static double peak(float[] x, int from, int to) {
        double p = 0;
        for (int i = from; i < to; i++) p = Math.max(p, Math.abs(x[i]));
        return p;
    }

    static boolean allFinite(float[] x) {
        for (float v : x) if (!Float.isFinite(v)) return false;
        return true;
    }

    /** Constant-value mono PCM (exact levels for mix arithmetic). */
    static short[] constant(int value, int frames) {
        short[] pcm = new short[frames];
        Arrays.fill(pcm, (short) value);
        return pcm;
    }

    static Mixer.Master noNorm() {
        Mixer.Master m = new Mixer.Master();
        m.normalize = false;
        return m;
    }

    public static void main(String[] args) {
        // ---------- helpers ----------
        near("dbToGain 0dB", Mixer.dbToGain(0), 1.0, 1e-12);
        near("dbToGain -6.02dB ~0.5", Mixer.dbToGain(-6.0206), 0.5, 1e-3);
        near("dbToGain +20dB", Mixer.dbToGain(20), 10.0, 1e-9);
        double[] pl = Mixer.panGains(-1);
        near("pan -1 L=1", pl[0], 1.0, 1e-12);
        near("pan -1 R=0", pl[1], 0.0, 1e-12);
        double[] pc = Mixer.panGains(0);
        near("pan 0 L=0.707", pc[0], Math.sqrt(0.5), 1e-12);
        near("pan 0 R=0.707", pc[1], Math.sqrt(0.5), 1e-12);
        double[] pr = Mixer.panGains(1);
        near("pan +1 L=0", pr[0], 0.0, 1e-12);
        near("pan +1 R=1", pr[1], 1.0, 1e-12);
        check("pan clamps out of range", Mixer.panGains(-5)[1] == 0.0);

        // ---------- EQ ----------
        float[] low = sine(60, 0.5, 1.0);
        double lowBefore = rms(low, FS / 2, FS);
        Mixer.applyEq(low, FS, 12, 0, 0);
        double lowAfter = rms(low, FS / 2, FS);
        check("EQ low boost raises 60Hz RMS x>1.8 (" + lowBefore + " -> " + lowAfter + ")",
                lowAfter > lowBefore * 1.8 && allFinite(low));

        float[] high = sine(12000, 0.5, 1.0);
        double highBefore = rms(high, FS / 2, FS);
        Mixer.applyEq(high, FS, 0, 0, -12);
        double highAfter = rms(high, FS / 2, FS);
        check("EQ high cut lowers 12kHz RMS x<0.5 (" + highBefore + " -> " + highAfter + ")",
                highAfter < highBefore * 0.5 && allFinite(high));

        float[] mid = sine(1000, 0.3, 1.0);
        double midBefore = rms(mid, FS / 2, FS);
        Mixer.applyEq(mid, FS, 0, 12, 0);
        check("EQ mid boost raises 1kHz RMS", rms(mid, FS / 2, FS) > midBefore * 2);

        float[] flat = sine(440, 0.5, 0.25);
        float[] flatCopy = flat.clone();
        Mixer.applyEq(flat, FS, 0, 0, 0);
        check("EQ 0dB identity", Arrays.equals(flat, flatCopy));

        // shelf should barely touch the opposite end of the spectrum
        float[] hfVsLow = sine(12000, 0.5, 1.0);
        double hfBefore = rms(hfVsLow, FS / 2, FS);
        Mixer.applyEq(hfVsLow, FS, 12, 0, 0);
        near("EQ low boost leaves 12kHz alone", rms(hfVsLow, FS / 2, FS), hfBefore, hfBefore * 0.1);

        // ---------- compressor ----------
        float[] c0 = sine(440, 0.9, 0.25);
        float[] c0Copy = c0.clone();
        Mixer.applyCompressor(c0, FS, 0);
        check("comp amount0 identity", Arrays.equals(c0, c0Copy));

        float[] loud = sine(440, 0.9, 1.0);
        Mixer.applyCompressor(loud, FS, 1.0);
        // steady state after the ~1ms attack has caught up
        double loudPeak = peak(loud, FS / 10, FS);
        check("comp lowers loud steady peak (" + loudPeak + " < 0.6)",
                loudPeak < 0.6 && allFinite(loud));
        check("comp lowers loud RMS", rms(loud, FS / 10, FS) < 0.9 / Math.sqrt(2) * 0.8);

        float[] quiet = sine(440, 0.05, 1.0); // below -18dB threshold
        double quietBefore = rms(quiet, FS / 2, FS);
        Mixer.applyCompressor(quiet, FS, 1.0);
        double quietRatio = rms(quiet, FS / 2, FS) / quietBefore;
        check("comp quiet gets makeup only x~1.41 (" + quietRatio + ")",
                quietRatio > 1.25 && quietRatio < 1.6);

        float[] half = sine(440, 0.9, 1.0);
        Mixer.applyCompressor(half, FS, 0.5);
        check("comp amount0.5 between dry and full",
                peak(half, FS / 10, FS) > loudPeak && peak(half, FS / 10, FS) < 0.9);

        // ---------- reverb ----------
        float[] r0 = sine(440, 0.5, 0.25);
        float[] r0Copy = r0.clone();
        Mixer.applyReverb(r0, FS, 0);
        check("reverb amount0 identity", Arrays.equals(r0, r0Copy));

        float[] impulse = new float[FS]; // 1s
        impulse[0] = 1f;
        Mixer.applyReverb(impulse, FS, 1.0);
        check("reverb keeps length + finite", impulse.length == FS && allFinite(impulse));
        double tailEarly = rms(impulse, FS / 20, FS / 4);        // 50..250ms
        double tailLate = rms(impulse, FS * 3 / 4, FS);          // 750ms..1s
        check("reverb impulse has tail (" + tailEarly + ")", tailEarly > 1e-4);
        check("reverb tail decays, no divergence (" + tailLate + " < " + tailEarly + ")",
                tailLate < tailEarly && peak(impulse, 0, FS) < 2.0);

        float[] sustained = sine(440, 0.5, 1.0);
        Mixer.applyReverb(sustained, FS, 1.0);
        check("reverb sustained stays bounded", allFinite(sustained) && peak(sustained, 0, FS) < 1.5);

        // ---------- mix: gain / pan ----------
        Mixer.Track t1 = new Mixer.Track("a", constant(16384, 4800)); // 0.5 DC
        t1.pan = -1;
        float[] mix1 = Mixer.render(List.of(t1), FS, noNorm());
        check("mix length stereo", mix1.length == 9600);
        near("mix pan-left L=0.5", mix1[0], 0.5, 1e-6);
        boolean rSilent = true;
        for (int i = 1; i < mix1.length; i += 2) rSilent &= mix1[i] == 0f;
        check("mix pan-left all R zero", rSilent);

        Mixer.Track tGain = new Mixer.Track("g", constant(16384, 4800));
        tGain.pan = -1;
        tGain.gainDb = -6.0206;
        float[] mixGain = Mixer.render(List.of(tGain), FS, noNorm());
        near("mix -6dB halves level", mixGain[0], 0.25, 1e-3);

        Mixer.Track tCentre = new Mixer.Track("c", constant(16384, 100));
        float[] mixCentre = Mixer.render(List.of(tCentre), FS, noNorm());
        near("mix centre L=0.5*0.707", mixCentre[0], 0.5 * Math.sqrt(0.5), 1e-6);
        near("mix centre L==R", mixCentre[0], mixCentre[1], 0);

        // ---------- mix: mute / solo ----------
        Mixer.Track loud2 = new Mixer.Track("loud", constant(16384, 100));
        loud2.pan = -1;
        Mixer.Track muted = new Mixer.Track("muted", constant(16384, 100));
        muted.pan = -1;
        muted.mute = true;
        float[] mixMute = Mixer.render(List.of(muted), FS, noNorm());
        check("mute silent but length kept",
                mixMute.length == 200 && peak(mixMute, 0, mixMute.length) == 0);

        Mixer.Track soloT = new Mixer.Track("solo", constant(8192, 100)); // 0.25
        soloT.pan = -1;
        soloT.solo = true;
        float[] mixSolo = Mixer.render(List.of(loud2, soloT), FS, noNorm());
        near("solo silences others", mixSolo[0], 0.25, 1e-6);

        soloT.mute = true;
        float[] mixSoloMute = Mixer.render(List.of(loud2, soloT), FS, noNorm());
        check("muted solo = silence", peak(mixSoloMute, 0, mixSoloMute.length) == 0);
        soloT.mute = false;

        // ---------- mix: offset ----------
        Mixer.Track off = new Mixer.Track("off", constant(16384, 4800));
        off.pan = -1;
        off.offsetMs = 100; // 4800 frames at 48k
        float[] mixOff = Mixer.render(List.of(off), FS, noNorm());
        check("offset+ length grows", mixOff.length == (4800 + 4800) * 2);
        check("offset+ head silent", peak(mixOff, 0, 4800 * 2) == 0);
        near("offset+ signal starts at 100ms", mixOff[4800 * 2], 0.5, 1e-6);

        short[] ramp = new short[9600];
        for (int i = 0; i < ramp.length; i++) ramp[i] = (short) i;
        Mixer.Track neg = new Mixer.Track("neg", ramp);
        neg.pan = -1;
        neg.offsetMs = -50; // trim first 2400 frames
        float[] mixNeg = Mixer.render(List.of(neg), FS, noNorm());
        check("offset- length shrinks", mixNeg.length == (9600 - 2400) * 2);
        near("offset- starts at frame 2400", mixNeg[0], 2400 / 32768.0, 1e-6);

        // ---------- mix: normalize / clamp / fades / empty ----------
        Mixer.Track quietT = new Mixer.Track("q", constant(3277, 100)); // ~0.1
        quietT.pan = -1;
        float[] mixNorm = Mixer.render(List.of(quietT), FS, new Mixer.Master());
        near("normalize peak = 0.89", peak(mixNorm, 0, mixNorm.length), 0.89, 1e-6);

        Mixer.Track silentT = new Mixer.Track("s", constant(0, 100));
        float[] mixSilence = Mixer.render(List.of(silentT), FS, new Mixer.Master());
        check("normalize silence stays silent", peak(mixSilence, 0, mixSilence.length) == 0);

        Mixer.Track hot1 = new Mixer.Track("h1", constant(30000, 100));
        Mixer.Track hot2 = new Mixer.Track("h2", constant(30000, 100));
        float[] mixHot = Mixer.render(List.of(hot1, hot2), FS, noNorm());
        check("sum clamps to 1", peak(mixHot, 0, mixHot.length) <= 1.0 && mixHot[0] == 1f);

        Mixer.Master fade = noNorm();
        fade.fadeInSec = 0.1;  // 4800 frames
        fade.fadeOutSec = 0.1;
        Mixer.Track fadeT = new Mixer.Track("f", constant(16384, 48000));
        fadeT.pan = -1;
        float[] mixFade = Mixer.render(List.of(fadeT), FS, fade);
        near("fade-in starts at 0", mixFade[0], 0.0, 0);
        near("fade-in midpoint ~half", mixFade[2400 * 2], 0.25, 1e-3);
        near("fade middle full level", mixFade[24000 * 2], 0.5, 1e-6);
        near("fade-out ends at 0", mixFade[(48000 - 1) * 2], 0.0, 1e-6);
        near("fade-out midpoint ~half", mixFade[(48000 - 1 - 2400) * 2], 0.25, 1e-3);

        check("empty list renders empty",
                Mixer.render(Collections.emptyList(), FS, new Mixer.Master()).length == 0);
        check("null master uses defaults",
                peak(Mixer.render(List.of(quietT), FS, null), 0, 200) > 0.88);

        // full chain smoke test: EQ+comp+reverb together stay finite/bounded
        short[] tone = new short[FS];
        float[] toneF = sine(220, 0.8, 1.0);
        for (int i = 0; i < FS; i++) tone[i] = (short) (toneF[i] * 32767);
        Mixer.Track chain = new Mixer.Track("chain", tone);
        chain.eqLowDb = 6; chain.eqHighDb = -3; chain.comp = 0.7; chain.reverb = 0.6;
        chain.gainDb = -3; chain.pan = 0.3;
        float[] mixChain = Mixer.render(List.of(chain), FS, new Mixer.Master());
        check("full chain finite + normalized",
                allFinite(mixChain) && Math.abs(peak(mixChain, 0, mixChain.length) - 0.89) < 1e-6);

        // ---------- toPcm16 ----------
        short[] pcm16 = Mixer.toPcm16(new float[]{0f, 0.5f, -1f, 2f, -2f});
        check("toPcm16 values", pcm16[0] == 0 && pcm16[1] == 16384
                && pcm16[2] == -32767 && pcm16[3] == 32767 && pcm16[4] == -32767);

        // ---------- detectSilence ----------
        short[] stereo = new short[(4800 + 4800 + 4800) * 2];
        for (int f = 4800; f < 9600; f++) {
            stereo[f * 2] = 10000;
            stereo[f * 2 + 1] = -10000;
        }
        int[] det = Mixer.detectSilence(stereo, FS, -40, 10); // pad 480 frames
        check("silence detect with pad (" + det[0] + "," + det[1] + ")",
                det[0] == 4320 && det[1] == 10080);
        int[] det0 = Mixer.detectSilence(stereo, FS, -40, 0);
        check("silence detect no pad", det0[0] == 4800 && det0[1] == 9600);
        int[] detAll = Mixer.detectSilence(new short[2000], FS, -40, 10);
        check("silence all-silent keeps all", detAll[0] == 0 && detAll[1] == 1000);
        int[] detEmpty = Mixer.detectSilence(new short[0], FS, -40, 10);
        check("silence empty", detEmpty[0] == 0 && detEmpty[1] == 0);
        // signal below threshold (-40dB = ~328) counts as silence
        short[] whisper = new short[2000];
        Arrays.fill(whisper, (short) 100);
        int[] detWhisper = Mixer.detectSilence(whisper, FS, -40, 0);
        check("silence below-threshold treated silent", detWhisper[0] == 0 && detWhisper[1] == 1000);
        // one loud channel is enough
        short[] oneSide = new short[2000];
        oneSide[500 * 2 + 1] = 20000;
        int[] detOne = Mixer.detectSilence(oneSide, FS, -40, 0);
        check("silence one-channel loud", detOne[0] == 500 && detOne[1] == 501);

        // ---------- peaksStereo ----------
        short[] inter = {0, 16384, -32768, 0, 8192, -8192, 0, 0};
        float[] ps = WaveMath.peaksStereo(inter, 0, 4, 4);
        near("peaksStereo[0]=0.5 (R)", ps[0], 0.5, 1e-6);
        near("peaksStereo[1]=1.0 (L full neg)", ps[1], 1.0, 1e-6);
        near("peaksStereo[2]=0.25", ps[2], 0.25, 1e-6);
        near("peaksStereo[3]=0", ps[3], 0.0, 1e-6);
        float[] psSub = WaveMath.peaksStereo(inter, 2, 3, 1);
        near("peaksStereo subrange", psSub[0], 0.25, 1e-6);
        float[] psMany = WaveMath.peaksStereo(new short[]{100, -200}, 0, 1, 10);
        boolean sane = psMany.length == 10;
        for (float v : psMany) sane &= v >= 0f && v <= 1f;
        check("peaksStereo buckets>frames sane", sane);
        check("peaksStereo empty", WaveMath.peaksStereo(new short[0], 0, 0, 5).length == 5);
        check("peaksStereo null", WaveMath.peaksStereo(null, 0, 0, 3).length == 3);
        // frame indices, not sample indices: range past end clamps
        float[] psClamp = WaveMath.peaksStereo(inter, 3, 999, 1);
        near("peaksStereo clamps end", psClamp[0], 0.0, 1e-6);

        System.out.println("---- " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
