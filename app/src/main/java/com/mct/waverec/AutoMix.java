package com.mct.waverec;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * おまかせMIX ported from HanautAI (src/audio/autoMix.ts): analyse each
 * track's peak/RMS, gain-stage to a common reference, then apply
 * role-based balance, EQ/comp/de-esser/saturation/doubler, spatial
 * sends, and gentle master glue + limiting + loudness.
 *
 * Pitch correction is deliberately NOT applied here — auto-mix never
 * touches audio, and PSOLA on a mis-roled backing track is exactly
 * the failure HanautAI's role system exists to prevent. The Edit
 * panel applies correction explicitly, vocal/harmony lanes only.
 */
public final class AutoMix {

    private AutoMix() {}

    private static final double SILENCE_DB = -70;
    private static final double STAGE_TARGET_RMS_DB = -18;

    public static final class Stats {
        public double peak;
        public double peakDb = Double.NEGATIVE_INFINITY;
        public double rmsDb = Double.NEGATIVE_INFINITY;
        public int samples;
    }

    public static Stats analyze(short[] pcm) {
        Stats st = new Stats();
        if (pcm == null || pcm.length == 0) return st;
        double peak = 0, sumSq = 0;
        for (short s : pcm) {
            double v = s / 32768.0;
            peak = Math.max(peak, Math.abs(v));
            sumSq += v * v;
        }
        st.samples = pcm.length;
        st.peak = peak;
        if (peak > 0) {
            st.peakDb = 20 * Math.log10(peak);
            st.rmsDb = 10 * Math.log10(sumSq / pcm.length);
        }
        return st;
    }

    private static double roleVolumeDb(String role) {
        if (TrackRole.HARMONY.equals(role)) return -4;
        if (TrackRole.BASS.equals(role)) return -3;
        if (TrackRole.DRUMS.equals(role)) return -2.5;
        if (TrackRole.INSTRUMENT.equals(role)) return -5;
        return 0; // vocal
    }

    private static double rolePan(String role, int indexAmongRole) {
        if (TrackRole.HARMONY.equals(role)) {
            return indexAmongRole % 2 == 0 ? -0.18 : 0.18;
        }
        if (TrackRole.INSTRUMENT.equals(role)) {
            return indexAmongRole % 2 == 0 ? -0.22 : 0.22;
        }
        return 0;
    }

    /** Role channel strip, mapped from HanautAI roleFx + ROLE_SENDS. */
    private static void applyRoleFx(Mixer.Track t, String role) {
        switch (role) {
            case TrackRole.HARMONY:
                t.eqLowDb = -2; t.eqMidDb = 1; t.eqHighDb = 1.5;
                t.comp = 0.45; t.deess = 0.2; t.saturation = 0.1;
                t.doubler = 0.35; t.reverb = 0.32; t.delay = 0.1;
                break;
            case TrackRole.INSTRUMENT:
                t.eqLowDb = -1; t.eqMidDb = -1.5; t.eqHighDb = 1;
                t.comp = 0.3; t.deess = 0; t.saturation = 0.15;
                t.doubler = 0; t.reverb = 0.16; t.delay = 0.05;
                break;
            case TrackRole.BASS:
                t.eqLowDb = 2; t.eqMidDb = -2; t.eqHighDb = 0;
                t.comp = 0.6; t.deess = 0; t.saturation = 0.15;
                t.doubler = 0; t.reverb = 0.05; t.delay = 0;
                break;
            case TrackRole.DRUMS:
                t.eqLowDb = 1; t.eqMidDb = -1; t.eqHighDb = 3;
                t.comp = 0.5; t.deess = 0; t.saturation = 0.2;
                t.doubler = 0; t.reverb = 0.12; t.delay = 0;
                break;
            default: // vocal
                t.eqLowDb = -2; t.eqMidDb = 2; t.eqHighDb = 2;
                t.comp = 0.5; t.deess = 0.3; t.saturation = 0.2;
                t.doubler = 0.2; t.reverb = 0.25; t.delay = 0.08;
                break;
        }
    }

    public static final class Result {
        public int mixedTracks;
        public String summary = "";
    }

    /**
     * Apply auto-mix in place. Returns null when no track has audible
     * audio. Master gets glue + limiter + loudness (-8.5 LUFS).
     */
    public static Result apply(List<Mixer.Track> tracks, Mixer.Master master) {
        if (tracks == null || tracks.isEmpty()) return null;
        Map<String, Integer> roleCounters = new HashMap<>();
        int mixed = 0;
        for (Mixer.Track t : tracks) {
            if (t == null || t.pcm == null || t.pcm.length == 0) continue;
            Stats stats = analyze(t.pcm);
            if (stats.rmsDb <= SILENCE_DB
                    || stats.rmsDb == Double.NEGATIVE_INFINITY) {
                continue;
            }
            String role = TrackRole.normalize(t.role);
            t.role = role;
            int roleIndex = roleCounters.getOrDefault(role, 0);
            roleCounters.put(role, roleIndex + 1);

            // Gain staging: RMS to the common reference, peak <= -1 dBFS,
            // then role balance on the fader.
            double trim = STAGE_TARGET_RMS_DB - stats.rmsDb;
            trim = Math.min(trim, -1 - stats.peakDb);
            trim = Math.max(-18, Math.min(18, trim));
            t.gainDb = Math.round((trim + roleVolumeDb(role)) * 10) / 10.0;
            t.pan = rolePan(role, roleIndex);
            applyRoleFx(t, role);
            mixed++;
        }
        if (mixed == 0) return null;
        if (master != null) {
            master.glue = 0.5;
            master.limiter = true;
            master.loudness = true;
        }
        Result r = new Result();
        r.mixedTracks = mixed;
        r.summary = mixed + "トラックを解析してバランス・EQ・コンプ・空間系を自動調整";
        return r;
    }
}
