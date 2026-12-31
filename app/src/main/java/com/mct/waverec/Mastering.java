package com.mct.waverec;

import java.util.Locale;

/**
 * AI mastering / reference matching, ported from HanautAI
 * src/audio/mastering.ts and integrated with the existing auto-mix
 * (AutoMix balances tracks; this plans the master bus): analyse a
 * reference track (or a built-in target profile) for band balance and
 * loudness, then derive master EQ / glue / loudness target that move
 * the mix toward it. Pure analysis; the caller applies the plan.
 */
public final class Mastering {

    private Mastering() {}

    public static final class BandProfile {
        public double lowDb;
        public double midDb;
        public double highDb;
        public double lufs;
        public double truePeakDb;
        public double crestDb;
    }

    /** One-pole crossover band energies: low &lt;250Hz, mid, high &gt;4kHz. */
    public static BandProfile analyzeProfile(float[] stereo, int sampleRate) {
        BandProfile p = new BandProfile();
        if (stereo == null || stereo.length < 2 || sampleRate <= 0) {
            p.lowDb = p.midDb = p.highDb = -120;
            p.lufs = -70;
            p.truePeakDb = -120;
            return p;
        }
        double aLow = 1 - Math.exp(-2 * Math.PI * 250 / sampleRate);
        double aHigh = 1 - Math.exp(-2 * Math.PI * 4000 / sampleRate);
        double low = 0, mid = 0, high = 0;
        long count = 0;
        for (int ch = 0; ch < 2; ch++) {
            double lpLow = 0, lpHigh = 0;
            for (int i = ch; i < stereo.length; i += 2) {
                double x = stereo[i];
                lpLow += aLow * (x - lpLow);
                lpHigh += aHigh * (x - lpHigh);
                double lo = lpLow;
                double hi = x - lpHigh;
                double mi = lpHigh - lpLow;
                low += lo * lo;
                mid += mi * mi;
                high += hi * hi;
                count++;
            }
        }
        p.lowDb = toDb(low, count);
        p.midDb = toDb(mid, count);
        p.highDb = toDb(high, count);
        p.lufs = Mixer.measureLufs(stereo, sampleRate);
        p.truePeakDb = Mixer.measureTruePeakDb(stereo);
        p.crestDb = p.truePeakDb - p.lufs;
        return p;
    }

    private static double toDb(double energy, long count) {
        return energy > 0 && count > 0
                ? 10 * Math.log10(energy / count) : -120;
    }

    public static final class Plan {
        public double eqLowDb;
        public double eqMidDb;
        public double eqHighDb;
        public double glue;
        public double targetLufs;
        public String summary = "";
        public BandProfile mix;
        public BandProfile reference;
    }

    /** Built-in target profiles when no reference track is given. */
    public static final String[] PROFILE_IDS = {"loud", "streaming", "natural"};
    public static final String[] PROFILE_LABELS = {
            "歌ってみた投稿 (-8.5 LUFS)", "配信 (-14 LUFS)", "ナチュラル (-16 LUFS)"};
    private static final double[] PROFILE_LUFS = {-8.5, -14, -16};
    private static final double[] PROFILE_LOW_REL = {-1, -2, -3};
    private static final double[] PROFILE_HIGH_REL = {-4, -6, -8};

    public static Plan planProfile(float[] mixStereo, int sampleRate,
                                   Mixer.Master current, String profileId,
                                   double strength) {
        int idx = 0;
        for (int i = 0; i < PROFILE_IDS.length; i++) {
            if (PROFILE_IDS[i].equals(profileId)) idx = i;
        }
        BandProfile mix = analyzeProfile(mixStereo, sampleRate);
        BandProfile ref = new BandProfile();
        ref.midDb = mix.midDb;
        ref.lowDb = mix.midDb + PROFILE_LOW_REL[idx];
        ref.highDb = mix.midDb + PROFILE_HIGH_REL[idx];
        ref.lufs = PROFILE_LUFS[idx];
        ref.truePeakDb = -1;
        ref.crestDb = PROFILE_LUFS[idx] + 9;
        Plan plan = planFromProfiles(mix, ref, current, strength,
                PROFILE_LUFS[idx]);
        plan.summary = String.format(Locale.US, "%s: 現在 %.1f LUFS → 目標 %.1f LUFS",
                PROFILE_LABELS[idx], mix.lufs, PROFILE_LUFS[idx]);
        return plan;
    }

    /** Reference matching against an actual reference render. */
    public static Plan planReference(float[] mixStereo, float[] refStereo,
                                     int sampleRate, Mixer.Master current,
                                     double strength) {
        BandProfile mix = analyzeProfile(mixStereo, sampleRate);
        BandProfile ref = analyzeProfile(refStereo, sampleRate);
        double target = ref.lufs > -69 ? ref.lufs : -8.5;
        Plan plan = planFromProfiles(mix, ref, current, strength, target);
        plan.summary = String.format(Locale.US,
                "リファレンス %.1f LUFS / 現在 %.1f LUFS、EQ 低音 %+.1fdB 高音 %+.1fdB、目標 %.1f LUFS",
                ref.lufs, mix.lufs, plan.eqLowDb, plan.eqHighDb, target);
        return plan;
    }

    private static Plan planFromProfiles(BandProfile mix, BandProfile ref,
                                         Mixer.Master current, double strength,
                                         double targetLufs) {
        double s = Math.max(0, Math.min(1, strength));
        Plan plan = new Plan();
        plan.mix = mix;
        plan.reference = ref;
        // Band balance relative to mid, so level differences don't skew EQ.
        double mixLowRel = mix.lowDb - mix.midDb;
        double mixHighRel = mix.highDb - mix.midDb;
        double refLowRel = ref.lowDb - ref.midDb;
        double refHighRel = ref.highDb - ref.midDb;
        plan.eqLowDb = clampEq(current.eqLowDb + (refLowRel - mixLowRel) * s);
        plan.eqHighDb = clampEq(current.eqHighDb + (refHighRel - mixHighRel) * s);
        plan.eqMidDb = clampEq(current.eqMidDb);
        // Denser reference (lower crest) -> a bit more glue.
        double crestDelta = mix.crestDb - ref.crestDb;
        plan.glue = Math.max(0, Math.min(1,
                Math.max(current.glue, 0.3) + Math.max(0, crestDelta) * 0.03 * s));
        plan.targetLufs = Math.max(-24, Math.min(-5, targetLufs));
        return plan;
    }

    /** Apply a plan to the master bus (loudness + limiter engaged). */
    public static void applyPlan(Mixer.Master master, Plan plan) {
        if (master == null || plan == null) return;
        master.eqLowDb = plan.eqLowDb;
        master.eqMidDb = plan.eqMidDb;
        master.eqHighDb = plan.eqHighDb;
        master.glue = plan.glue;
        master.targetLufs = plan.targetLufs;
        master.loudness = true;
        master.limiter = true;
    }

    private static double clampEq(double v) {
        return Math.max(-6, Math.min(6, v));
    }
}
