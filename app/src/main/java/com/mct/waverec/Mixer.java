package com.mct.waverec;

import java.util.List;

/**
 * Pure-Java multi-track DSP mixer. No Android dependencies so it can be
 * unit-tested on a desktop JVM (see tests/DspTest.java).
 *
 * <p>Signal chain per track: mono PCM16 -&gt; 3-band EQ -&gt; compressor -&gt;
 * reverb (wet added) -&gt; gain (dB) -&gt; constant-power pan -&gt; stereo bus.
 * Master: fade in/out -&gt; optional peak normalize to 0.89 -&gt; clamp.
 *
 * <p>Notes / deliberate simplifications:
 * <ul>
 *   <li>Track PCM is mono; the reverb is mono too, so the wet signal is
 *       identical in both channels (pan still applies to the whole track).</li>
 *   <li>The reverb tail is truncated at the end of the track buffer
 *       ({@link #applyReverb} keeps the input length), so a track that ends
 *       abruptly cuts its own tail. Pad the track if a tail matters.</li>
 *   <li>Render length is the timeline end (offset + length) of the longest
 *       track, including muted / non-solo tracks, so muting never shortens
 *       the song.</li>
 *   <li>Constant-power pan means centre is -3 dB per channel (0.707).</li>
 *   <li>The compressor applies up to +3 dB of makeup gain (scaled by
 *       amount), so quiet material below threshold gets louder.</li>
 * </ul>
 */
public final class Mixer {

    private Mixer() {}

    /** One mono track with its channel-strip settings. Defaults: unity, centred, dry. */
    public static final class Track {
        public short[] pcm;
        public String name;
        public volatile double gainDb;
        public volatile double pan;       // -1 (left) .. 1 (right)
        public volatile double eqLowDb;
        public volatile double eqMidDb;
        public volatile double eqHighDb;
        public volatile double comp;      // 0..1
        public volatile double reverb;    // 0..1
        public volatile boolean mute;
        public volatile boolean solo;
        public volatile int offsetMs;     // negative trims the head
        // v2.6.0 HanautAI-derived channel strip (all 0..1 amounts).
        public volatile String role = TrackRole.VOCAL;
        public volatile double deess;       // de-esser amount
        public volatile double saturation;  // tube/tape drive amount
        public volatile double doubler;     // stereo doubler amount
        public volatile double delay;       // feedback delay send amount
        /** Automation lanes (volume/pan/sends); empty = static strip. */
        public Automation.Lanes automation = new Automation.Lanes();
        /** Alternate takes of this lane (comping); may be empty. */
        public final java.util.List<Takes.Take> takes = new java.util.ArrayList<>();
        /** Comp regions naming which take sounds where. */
        public final java.util.List<Takes.Region> compRegions =
                new java.util.ArrayList<>();
        /** WAV file name inside the project dir; null until first saved. */
        public String file;
        /** True when pcm has not been written to {@link #file} yet. */
        public boolean pcmDirty = true;

        public Track(String name, short[] pcm) {
            this.name = name;
            this.pcm = pcm;
        }
    }

    /** Master-bus settings. */
    public static final class Master {
        public volatile boolean normalize = true;
        public volatile double fadeInSec = 0;
        public volatile double fadeOutSec = 0;
        // v2.6.0 master bus (HanautAI): glue comp, limiter, loudness.
        public volatile double glue;          // 0..1 glue compressor
        public volatile boolean limiter;      // ceiling -1 dB
        public volatile boolean loudness;     // loudness-normalise on export
        public volatile double targetLufs = -8.5; // TP ceiling -1.0 dB
        // Master EQ set by AI mastering / reference matching (dB).
        public volatile double eqLowDb;
        public volatile double eqMidDb;
        public volatile double eqHighDb;
    }

    /**
     * Render tracks to interleaved stereo float (L,R,L,R...), -1..1.
     * Empty/null track list (or bad sample rate) yields length 0.
     * A null master means defaults (normalize on, no fades).
     */
    public static float[] render(List<Track> tracks, int sampleRate, Master master) {
        if (tracks == null || tracks.isEmpty() || sampleRate <= 0) return new float[0];
        if (master == null) master = new Master();

        boolean anySolo = false;
        int totalFrames = 0;
        for (Track t : tracks) {
            if (t == null) continue;
            if (t.solo) anySolo = true;
            int len = t.pcm == null ? 0 : t.pcm.length;
            int end = offsetFrames(t, sampleRate) + len;
            if (end > totalFrames) totalFrames = end;
        }
        if (totalFrames <= 0) return new float[0];

        float[] out = new float[totalFrames * 2];

        for (Track t : tracks) {
            if (t == null || t.pcm == null || t.pcm.length == 0) continue;
            if (t.mute) continue;
            if (anySolo && !t.solo) continue;

            float[] mono = new float[t.pcm.length];
            for (int i = 0; i < mono.length; i++) mono[i] = t.pcm[i] / 32768f;

            // Process the full buffer (even the part a negative offset will
            // trim) so filter/envelope state matches the untrimmed track.
            if (t.eqLowDb != 0 || t.eqMidDb != 0 || t.eqHighDb != 0) {
                applyEq(mono, sampleRate, t.eqLowDb, t.eqMidDb, t.eqHighDb);
            }
            if (t.deess > 0) applyDeesser(mono, sampleRate, t.deess);
            if (t.comp > 0) applyCompressor(mono, sampleRate, t.comp);
            if (t.saturation > 0) applySaturation(mono, t.saturation);
            // Wet sends are generated separately so automation can ride
            // the send amount per sample (same in live playback).
            boolean hasAuto = t.automation != null && !t.automation.isEmpty();
            double reverbGen = hasAuto
                    ? Automation.laneMax(t.automation.sendReverb, t.reverb)
                    : t.reverb;
            double delayGen = hasAuto
                    ? Automation.laneMax(t.automation.sendDelay, t.delay)
                    : t.delay;
            float[] wetReverb = null;
            float[] wetDelay = null;
            if (reverbGen > 0) {
                wetReverb = mono.clone();
                applyReverb(wetReverb, sampleRate, reverbGen);
                for (int i = 0; i < mono.length; i++) wetReverb[i] -= mono[i];
            }
            if (delayGen > 0) {
                wetDelay = mono.clone();
                applyDelay(wetDelay, sampleRate, delayGen);
                for (int i = 0; i < mono.length; i++) wetDelay[i] -= mono[i];
            }

            int offset = offsetFrames(t, sampleRate);
            int srcStart = Math.max(0, -offset);
            int dstStart = Math.max(0, offset);
            int n = Math.min(mono.length - srcStart, totalFrames - dstStart);
            double dbl = clamp01(t.doubler);
            int dblDelay = (int) Math.round(sampleRate * 0.012);
            double staticG = dbToGain(t.gainDb);
            double[] staticPg = panGains(t.pan);
            for (int i = 0; i < n; i++) {
                int src = srcStart + i;
                int dst = dstStart + i;
                double timeSec = dst / (double) sampleRate;
                float v = mono[src];
                if (wetReverb != null) {
                    double send = hasAuto ? Automation.trackValue(
                            t, Automation.Param.SEND_REVERB, timeSec) : t.reverb;
                    v += wetReverb[src] * (float) (send / reverbGen);
                }
                if (wetDelay != null) {
                    double send = hasAuto ? Automation.trackValue(
                            t, Automation.Param.SEND_DELAY, timeSec) : t.delay;
                    v += wetDelay[src] * (float) (send / delayGen);
                }
                double g = hasAuto ? dbToGain(Automation.trackValue(
                        t, Automation.Param.VOLUME_DB, timeSec)) : staticG;
                double[] pg = hasAuto ? panGains(Automation.trackValue(
                        t, Automation.Param.PAN, timeSec)) : staticPg;
                float gl = (float) (g * pg[0]);
                float gr = (float) (g * pg[1]);
                out[dst * 2] += v * gl;
                out[dst * 2 + 1] += v * gr;
                if (dbl > 0 && src - dblDelay >= 0) {
                    // Doubler: short delayed copy crossed to the other
                    // side, widening a centred mono vocal.
                    float d = mono[src - dblDelay];
                    float dg = (float) (dbl * 0.45);
                    out[dst * 2] += d * gr * dg;
                    out[dst * 2 + 1] += d * gl * dg;
                }
            }
        }

        applyFades(out, totalFrames, sampleRate, master);
        if (master.eqLowDb != 0 || master.eqMidDb != 0 || master.eqHighDb != 0) {
            applyMasterEq(out, sampleRate,
                    master.eqLowDb, master.eqMidDb, master.eqHighDb);
        }
        if (master.glue > 0) applyGlue(out, sampleRate, master.glue);
        if (master.loudness) {
            applyLoudness(out, sampleRate, master.targetLufs, -1.0);
        } else if (master.limiter) {
            applyLimiter(out, sampleRate, -1.0);
        }

        if (master.normalize && !master.loudness) {
            float peak = 0f;
            for (float v : out) {
                float a = Math.abs(v);
                if (a > peak) peak = a;
            }
            if (peak > 0f) {
                float scale = 0.89f / peak;
                for (int i = 0; i < out.length; i++) out[i] *= scale;
            }
        }

        for (int i = 0; i < out.length; i++) {
            if (out[i] > 1f) out[i] = 1f;
            else if (out[i] < -1f) out[i] = -1f;
        }
        return out;
    }

    private static int offsetFrames(Track t, int sampleRate) {
        return (int) Math.round(t.offsetMs * (double) sampleRate / 1000.0);
    }

    private static void applyFades(float[] out, int totalFrames, int sampleRate, Master m) {
        double inFrames = Math.max(0, m.fadeInSec) * sampleRate;
        double outFrames = Math.max(0, m.fadeOutSec) * sampleRate;
        if (inFrames <= 0 && outFrames <= 0) return;
        for (int i = 0; i < totalFrames; i++) {
            double g = 1.0;
            if (inFrames > 0) g *= Math.min(1.0, i / inFrames);
            if (outFrames > 0) g *= Math.min(1.0, (totalFrames - 1 - i) / outFrames);
            if (g != 1.0) {
                out[i * 2] *= (float) g;
                out[i * 2 + 1] *= (float) g;
            }
        }
    }

    // ------------------------------------------------------------------ EQ

    /**
     * 3-band EQ in place: lowshelf 200 Hz, peaking 1 kHz Q=0.9,
     * highshelf 4 kHz (RBJ Audio EQ Cookbook biquads, shelf slope S=1).
     * A band at exactly 0 dB is skipped, so all-zero is a bit-exact no-op.
     */
    public static void applyEq(float[] mono, int sampleRate,
                               double lowDb, double midDb, double highDb) {
        if (mono == null || mono.length == 0 || sampleRate <= 0) return;
        if (lowDb != 0) biquad(mono, shelfCoeffs(sampleRate, 200, lowDb, true));
        if (midDb != 0) biquad(mono, peakingCoeffs(sampleRate, 1000, 0.9, midDb));
        if (highDb != 0) biquad(mono, shelfCoeffs(sampleRate, 4000, highDb, false));
    }

    /** RBJ shelf coefficients {b0,b1,b2,a1,a2} (a0 normalised to 1). */
    private static double[] shelfCoeffs(int fs, double freq, double db, boolean low) {
        double f = Math.min(freq, fs * 0.45);
        double a = Math.pow(10, db / 40.0);
        double w0 = 2 * Math.PI * f / fs;
        double cos = Math.cos(w0);
        double alpha = Math.sin(w0) / 2 * Math.sqrt((a + 1 / a) * (1 / 1.0 - 1) + 2);
        double twoSqrtAAlpha = 2 * Math.sqrt(a) * alpha;
        double b0, b1, b2, a0, a1, a2;
        if (low) {
            b0 = a * ((a + 1) - (a - 1) * cos + twoSqrtAAlpha);
            b1 = 2 * a * ((a - 1) - (a + 1) * cos);
            b2 = a * ((a + 1) - (a - 1) * cos - twoSqrtAAlpha);
            a0 = (a + 1) + (a - 1) * cos + twoSqrtAAlpha;
            a1 = -2 * ((a - 1) + (a + 1) * cos);
            a2 = (a + 1) + (a - 1) * cos - twoSqrtAAlpha;
        } else {
            b0 = a * ((a + 1) + (a - 1) * cos + twoSqrtAAlpha);
            b1 = -2 * a * ((a - 1) + (a + 1) * cos);
            b2 = a * ((a + 1) + (a - 1) * cos - twoSqrtAAlpha);
            a0 = (a + 1) - (a - 1) * cos + twoSqrtAAlpha;
            a1 = 2 * ((a - 1) - (a + 1) * cos);
            a2 = (a + 1) - (a - 1) * cos - twoSqrtAAlpha;
        }
        return new double[]{b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0};
    }

    /** RBJ peaking coefficients {b0,b1,b2,a1,a2} (a0 normalised to 1). */
    private static double[] peakingCoeffs(int fs, double freq, double q, double db) {
        double f = Math.min(freq, fs * 0.45);
        double a = Math.pow(10, db / 40.0);
        double w0 = 2 * Math.PI * f / fs;
        double cos = Math.cos(w0);
        double alpha = Math.sin(w0) / (2 * q);
        double b0 = 1 + alpha * a;
        double b1 = -2 * cos;
        double b2 = 1 - alpha * a;
        double a0 = 1 + alpha / a;
        double a1 = -2 * cos;
        double a2 = 1 - alpha / a;
        return new double[]{b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0};
    }

    private static void biquad(float[] x, double[] c) {
        double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
        for (int i = 0; i < x.length; i++) {
            double in = x[i];
            double y = c[0] * in + c[1] * x1 + c[2] * x2 - c[3] * y1 - c[4] * y2;
            x2 = x1; x1 = in;
            y2 = y1; y1 = y;
            x[i] = (float) y;
        }
    }

    // ----------------------------------------------------------- compressor

    /**
     * Feed-forward compressor in place. amount 0 = no-op; amount 1 =
     * threshold -18 dB, ratio 4:1, +3 dB makeup. Ratio and makeup scale
     * linearly with amount. Envelope attack ~1 ms, release ~120 ms.
     * The first ~1 ms of a loud onset passes before the envelope catches
     * up, as with any feed-forward design without lookahead.
     */
    public static void applyCompressor(float[] mono, int sampleRate, double amount) {
        if (mono == null || mono.length == 0 || sampleRate <= 0) return;
        double amt = clamp01(amount);
        if (amt == 0) return;
        final double thresholdDb = -18.0;
        double ratio = 1.0 + 3.0 * amt;                 // 1..4
        double makeup = dbToGain(3.0 * amt);            // up to +3 dB
        double attackCoeff = Math.exp(-1.0 / (0.001 * sampleRate));
        double releaseCoeff = Math.exp(-1.0 / (0.120 * sampleRate));
        double env = 0;
        for (int i = 0; i < mono.length; i++) {
            double in = mono[i];
            double level = Math.abs(in);
            double coeff = level > env ? attackCoeff : releaseCoeff;
            env = coeff * env + (1 - coeff) * level;
            double gain = makeup;
            if (env > 0) {
                double envDb = 20 * Math.log10(env);
                if (envDb > thresholdDb) {
                    double grDb = -(envDb - thresholdDb) * (1 - 1 / ratio);
                    gain *= dbToGain(grDb);
                }
            }
            mono[i] = (float) (in * gain);
        }
    }

    // --------------------------------------------------------------- reverb

    /**
     * Schroeder reverb in place: 4 parallel damped combs into 2 series
     * allpasses (Freeverb-style tunings, delays scaled from 44.1 kHz).
     * amount 0 = no-op; wet is added at amount * 0.35, dry stays at unity.
     * Output length equals input length (tail truncated).
     */
    public static void applyReverb(float[] mono, int sampleRate, double amount) {
        if (mono == null || mono.length == 0 || sampleRate <= 0) return;
        double amt = clamp01(amount);
        if (amt == 0) return;
        double wetGain = amt * 0.35;

        int[] combDelays = scaleDelays(new int[]{1557, 1617, 1491, 1422}, sampleRate);
        int[] apDelays = scaleDelays(new int[]{225, 556}, sampleRate);
        final double combFeedback = 0.84;
        final double damp = 0.25;
        final double apFeedback = 0.5;

        float[][] combBuf = new float[combDelays.length][];
        int[] combIdx = new int[combDelays.length];
        double[] combStore = new double[combDelays.length];
        for (int c = 0; c < combDelays.length; c++) combBuf[c] = new float[combDelays[c]];

        float[][] apBuf = new float[apDelays.length][];
        int[] apIdx = new int[apDelays.length];
        for (int a = 0; a < apDelays.length; a++) apBuf[a] = new float[apDelays[a]];

        for (int i = 0; i < mono.length; i++) {
            double in = mono[i];
            double wet = 0;
            for (int c = 0; c < combBuf.length; c++) {
                float[] buf = combBuf[c];
                int idx = combIdx[c];
                double out = buf[idx];
                combStore[c] = out * (1 - damp) + combStore[c] * damp;
                buf[idx] = (float) (in + combStore[c] * combFeedback);
                combIdx[c] = idx + 1 == buf.length ? 0 : idx + 1;
                wet += out;
            }
            wet /= combBuf.length;
            for (int a = 0; a < apBuf.length; a++) {
                float[] buf = apBuf[a];
                int idx = apIdx[a];
                double bufOut = buf[idx];
                double out = -wet + bufOut;
                buf[idx] = (float) (wet + bufOut * apFeedback);
                apIdx[a] = idx + 1 == buf.length ? 0 : idx + 1;
                wet = out;
            }
            mono[i] = (float) (in + wet * wetGain);
        }
    }

    private static int[] scaleDelays(int[] base44k, int sampleRate) {
        int[] out = new int[base44k.length];
        for (int i = 0; i < base44k.length; i++) {
            out[i] = Math.max(1, (int) Math.round(base44k[i] * (double) sampleRate / 44100.0));
        }
        return out;
    }


    // ------------------------------------------- v2.6.0 channel FX

    /**
     * De-esser: split off the sibilance band (highpass ~6.5 kHz),
     * duck it when its envelope crosses threshold, recombine.
     * amount 0 = no-op.
     */
    public static void applyDeesser(float[] mono, int sampleRate, double amount) {
        if (mono == null || mono.length == 0 || sampleRate <= 0) return;
        double amt = clamp01(amount);
        if (amt == 0) return;
        // Phase-coherent split: high = x - lowpass(x), so ducking the
        // high band and recombining never phase-cancels the dry signal.
        double lpCoeff = 1 - Math.exp(-2 * Math.PI * 6500 / sampleRate);
        double threshold = dbToGain(-24);
        double attack = Math.exp(-1.0 / (0.001 * sampleRate));
        double release = Math.exp(-1.0 / (0.060 * sampleRate));
        double env = 0;
        double lp = 0;
        for (int i = 0; i < mono.length; i++) {
            double in = mono[i];
            lp += lpCoeff * (in - lp);
            double high = in - lp;
            double level = Math.abs(high);
            double coeff = level > env ? attack : release;
            env = coeff * env + (1 - coeff) * level;
            double reduction = 0;
            if (env > threshold) {
                double overDb = 20 * Math.log10(env / threshold);
                reduction = Math.min(1.0, overDb / 12.0) * amt;
            }
            mono[i] = (float) (lp + high * (1 - reduction * 0.9));
        }
    }

    private static double[] highpassCoeffs(int fs, double freq, double q) {
        double f = Math.min(freq, fs * 0.45);
        double w0 = 2 * Math.PI * f / fs;
        double cos = Math.cos(w0);
        double alpha = Math.sin(w0) / (2 * q);
        double b0 = (1 + cos) / 2;
        double b1 = -(1 + cos);
        double b2 = (1 + cos) / 2;
        double a0 = 1 + alpha;
        double a1 = -2 * cos;
        double a2 = 1 - alpha;
        return new double[]{b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0};
    }

    /**
     * Saturation: soft tanh drive with level compensation, mixed
     * against the dry signal. amount 0 = no-op.
     */
    public static void applySaturation(float[] mono, double amount) {
        if (mono == null || mono.length == 0) return;
        double amt = clamp01(amount);
        if (amt == 0) return;
        double drive = 1.0 + amt * 5.0;
        double comp = 1.0 / Math.tanh(drive * 0.7);
        double mix = 0.35 + amt * 0.55;
        for (int i = 0; i < mono.length; i++) {
            double wet = Math.tanh(mono[i] * drive) * comp * 0.7;
            mono[i] = (float) (mono[i] * (1 - mix) + wet * mix);
        }
    }

    /**
     * Feedback delay send (dotted-eighth-ish 280 ms, damped feedback),
     * wet added at amount * 0.4. Tail truncated at buffer end, like
     * the reverb. amount 0 = no-op.
     */
    public static void applyDelay(float[] mono, int sampleRate, double amount) {
        if (mono == null || mono.length == 0 || sampleRate <= 0) return;
        double amt = clamp01(amount);
        if (amt == 0) return;
        int delaySamples = Math.max(1, (int) Math.round(sampleRate * 0.28));
        float[] buf = new float[delaySamples];
        int idx = 0;
        double feedback = 0.32;
        double wetGain = amt * 0.4;
        double lpState = 0;
        double lpCoeff = 1 - Math.exp(-2 * Math.PI * 3800 / sampleRate);
        for (int i = 0; i < mono.length; i++) {
            double in = mono[i];
            double delayed = buf[idx];
            lpState += lpCoeff * (delayed - lpState);
            buf[idx] = (float) (in + lpState * feedback);
            idx = idx + 1 == buf.length ? 0 : idx + 1;
            mono[i] = (float) (in + delayed * wetGain);
        }
    }

    // --------------------------------------------- v2.6.0 master bus

    /** Stereo glue compressor: linked envelope, gentle ratio. */
    public static void applyGlue(float[] stereo, int sampleRate, double amount) {
        if (stereo == null || stereo.length < 2 || sampleRate <= 0) return;
        double amt = clamp01(amount);
        if (amt == 0) return;
        double thresholdDb = -12.0;
        double ratio = 1.0 + 1.5 * amt;
        double makeup = dbToGain(1.5 * amt);
        double attack = Math.exp(-1.0 / (0.010 * sampleRate));
        double release = Math.exp(-1.0 / (0.160 * sampleRate));
        double env = 0;
        for (int i = 0; i + 1 < stereo.length; i += 2) {
            double level = Math.max(Math.abs(stereo[i]), Math.abs(stereo[i + 1]));
            double coeff = level > env ? attack : release;
            env = coeff * env + (1 - coeff) * level;
            double gain = makeup;
            if (env > 0) {
                double envDb = 20 * Math.log10(env);
                if (envDb > thresholdDb) {
                    gain *= dbToGain(-(envDb - thresholdDb) * (1 - 1 / ratio));
                }
            }
            stereo[i] *= (float) gain;
            stereo[i + 1] *= (float) gain;
        }
    }

    /**
     * Lookahead peak limiter with the given ceiling in dBFS. Gain
     * reduction is computed from a sliding-window peak ahead of the
     * signal and smoothed, so the ceiling holds without hard clipping.
     */
    public static void applyLimiter(float[] stereo, int sampleRate, double ceilingDb) {
        if (stereo == null || stereo.length < 2 || sampleRate <= 0) return;
        double ceiling = dbToGain(ceilingDb);
        int frames = stereo.length / 2;
        int lookahead = Math.max(1, sampleRate / 200); // 5 ms
        float[] peakAhead = new float[frames];
        // Sliding maximum of |sample| over [i, i+lookahead].
        java.util.ArrayDeque<Integer> deque = new java.util.ArrayDeque<>();
        for (int i = frames - 1; i >= 0; i--) {
            float p = Math.max(Math.abs(stereo[i * 2]), Math.abs(stereo[i * 2 + 1]));
            while (!deque.isEmpty()) {
                int j = deque.peekLast();
                float pj = Math.max(Math.abs(stereo[j * 2]),
                        Math.abs(stereo[j * 2 + 1]));
                if (pj <= p) deque.pollLast();
                else break;
            }
            deque.addLast(i);
            while (!deque.isEmpty() && deque.peekFirst() > i + lookahead) {
                deque.pollFirst();
            }
            int j = deque.peekFirst();
            peakAhead[i] = Math.max(Math.abs(stereo[j * 2]),
                    Math.abs(stereo[j * 2 + 1]));
        }
        double release = Math.exp(-1.0 / (0.080 * sampleRate));
        double gain = 1.0;
        for (int i = 0; i < frames; i++) {
            double target = peakAhead[i] > ceiling
                    ? ceiling / peakAhead[i] : 1.0;
            if (target < gain) gain = target;
            else gain = release * gain + (1 - release) * target;
            stereo[i * 2] *= (float) gain;
            stereo[i * 2 + 1] *= (float) gain;
        }
    }

    /**
     * Integrated loudness (LUFS, BS.1770-style K-weighting + gating).
     * Returns -70 for silence.
     */
    public static double measureLufs(float[] stereo, int sampleRate) {
        if (stereo == null || stereo.length < 2 || sampleRate <= 0) return -70;
        int frames = stereo.length / 2;
        // K-weighting: high shelf pre-filter + highpass (RBJ approximations
        // of the BS.1770 stages at any sample rate).
        float[] l = new float[frames];
        float[] r = new float[frames];
        for (int i = 0; i < frames; i++) {
            l[i] = stereo[i * 2];
            r[i] = stereo[i * 2 + 1];
        }
        for (float[] ch : new float[][]{l, r}) {
            biquad(ch, shelfCoeffs(sampleRate, 1681, 4.0, false));
            biquad(ch, highpassCoeffs(sampleRate, 38, 0.5));
        }
        int block = Math.max(1, (int) Math.round(sampleRate * 0.4));
        int hop = Math.max(1, block / 4);
        java.util.List<Double> blockPowers = new java.util.ArrayList<>();
        for (int start = 0; start + block <= frames; start += hop) {
            double sum = 0;
            for (int i = start; i < start + block; i++) {
                sum += (double) l[i] * l[i] + (double) r[i] * r[i];
            }
            blockPowers.add(sum / block);
        }
        if (blockPowers.isEmpty()) {
            double sum = 0;
            for (int i = 0; i < frames; i++) {
                sum += (double) l[i] * l[i] + (double) r[i] * r[i];
            }
            double power = frames > 0 ? sum / frames : 0;
            return power > 0 ? -0.691 + 10 * Math.log10(power) : -70;
        }
        // Absolute gate -70 LUFS, then relative gate -10 LU.
        double absGatePower = Math.pow(10, (-70 + 0.691) / 10.0);
        double sum = 0;
        int count = 0;
        for (double p : blockPowers) {
            if (p > absGatePower) { sum += p; count++; }
        }
        if (count == 0) return -70;
        double ungated = -0.691 + 10 * Math.log10(sum / count);
        double relGatePower = Math.pow(10, (ungated - 10 + 0.691) / 10.0);
        sum = 0;
        count = 0;
        for (double p : blockPowers) {
            if (p > absGatePower && p > relGatePower) { sum += p; count++; }
        }
        if (count == 0) return ungated;
        return -0.691 + 10 * Math.log10(sum / count);
    }

    /**
     * Bring integrated loudness to targetLufs, then limit to the
     * true-peak-ish ceiling. If the ceiling prevents reaching the
     * target, the result lands below it rather than clipping.
     */
    public static void applyLoudness(float[] stereo, int sampleRate,
                                     double targetLufs, double ceilingDb) {
        if (stereo == null || stereo.length < 2) return;
        // Gain -> limiter, iterated: the limiter eats some loudness,
        // so re-measure and drive the residual until the target holds
        // under the ceiling (bounded, so peaks cannot run away).
        for (int iter = 0; iter < 4; iter++) {
            double current = measureLufs(stereo, sampleRate);
            if (current <= -69) return;
            double residual = targetLufs - current;
            if (Math.abs(residual) < 0.15) break;
            double gainDb = Math.max(-24, Math.min(12, residual));
            float gain = (float) dbToGain(gainDb);
            for (int i = 0; i < stereo.length; i++) stereo[i] *= gain;
            applyLimiter(stereo, sampleRate, ceilingDb);
        }
    }

    // -------------------------------------------------------------- helpers

    public static double dbToGain(double db) {
        return Math.pow(10, db / 20.0);
    }

    /** Constant-power pan gains {L, R}; pan -1 = {1,0}, 0 = {0.707,0.707}, 1 = {0,1}. */
    public static double[] panGains(double pan) {
        double p = Math.max(-1, Math.min(1, pan));
        double angle = (p + 1) * Math.PI / 4;
        return new double[]{Math.cos(angle), Math.sin(angle)};
    }

    /** Interleaved float stereo to PCM16, clamped, rounded. */
    public static short[] toPcm16(float[] stereo) {
        if (stereo == null) return new short[0];
        short[] out = new short[stereo.length];
        for (int i = 0; i < stereo.length; i++) {
            double v = Math.max(-1, Math.min(1, stereo[i]));
            out[i] = (short) Math.round(v * 32767);
        }
        return out;
    }

    /**
     * Detect leading/trailing silence in interleaved stereo PCM16.
     * A frame is silent when both channels are at or below thresholdDb.
     *
     * @return {startFrame, endFrame} of the kept region, keeping padMs of
     *         silence on each side. All-silent returns {0, totalFrames}
     *         (keep everything rather than deleting the take); empty/null
     *         returns {0, 0}.
     */
    public static int[] detectSilence(short[] stereoInterleaved, int sampleRate,
                                      double thresholdDb, int padMs) {
        if (stereoInterleaved == null || stereoInterleaved.length < 2) return new int[]{0, 0};
        int frames = stereoInterleaved.length / 2;
        double threshold = 32768.0 * dbToGain(thresholdDb);
        int first = -1, last = -1;
        for (int f = 0; f < frames; f++) {
            int l = Math.abs((int) stereoInterleaved[f * 2]);
            int r = Math.abs((int) stereoInterleaved[f * 2 + 1]);
            if (l > threshold || r > threshold) {
                if (first < 0) first = f;
                last = f;
            }
        }
        if (first < 0) return new int[]{0, frames};
        int pad = sampleRate > 0 ? (int) Math.round(Math.max(0, padMs) * (double) sampleRate / 1000.0) : 0;
        int start = Math.max(0, first - pad);
        int end = Math.min(frames, last + 1 + pad);
        return new int[]{start, end};
    }

    /** Master-bus 3-band EQ on interleaved stereo (AI mastering). */
    public static void applyMasterEq(float[] stereo, int sampleRate,
                                     double lowDb, double midDb, double highDb) {
        if (stereo == null || stereo.length < 2 || sampleRate <= 0) return;
        int frames = stereo.length / 2;
        float[] l = new float[frames];
        float[] r = new float[frames];
        for (int i = 0; i < frames; i++) {
            l[i] = stereo[i * 2];
            r[i] = stereo[i * 2 + 1];
        }
        applyEq(l, sampleRate, lowDb, midDb, highDb);
        applyEq(r, sampleRate, lowDb, midDb, highDb);
        for (int i = 0; i < frames; i++) {
            stereo[i * 2] = l[i];
            stereo[i * 2 + 1] = r[i];
        }
    }

    /** True-peak estimate (4x linear-interpolation oversampling), dBFS. */
    public static double measureTruePeakDb(float[] stereo) {
        if (stereo == null || stereo.length == 0) return -120;
        double peak = 0;
        for (int ch = 0; ch < 2; ch++) {
            double prev = 0;
            for (int i = ch; i < stereo.length; i += 2) {
                double cur = stereo[i];
                peak = Math.max(peak, Math.abs(cur));
                for (int k = 1; k < 4; k++) {
                    double v = prev + (cur - prev) * k / 4.0;
                    peak = Math.max(peak, Math.abs(v));
                }
                prev = cur;
            }
        }
        return peak > 0 ? 20 * Math.log10(peak) : -120;
    }

    /**
     * Normalised export: loudness to targetLufs under a -1 dBTP
     * ceiling, or peak-normalise to ceilingDb when targetLufs is NaN.
     * Returns the gain applied in dB.
     */
    public static double normalizeExport(float[] stereo, int sampleRate,
                                         double targetLufs, double ceilingDb) {
        if (stereo == null || stereo.length == 0) return 0;
        if (!Double.isNaN(targetLufs)) {
            double before = measureLufs(stereo, sampleRate);
            applyLoudness(stereo, sampleRate, targetLufs, ceilingDb);
            return before <= -69 ? 0 : targetLufs - before;
        }
        double tp = measureTruePeakDb(stereo);
        if (tp <= -119) return 0;
        double gainDb = ceilingDb - tp;
        float gain = (float) dbToGain(gainDb);
        for (int i = 0; i < stereo.length; i++) stereo[i] *= gain;
        return gainDb;
    }

    private static double clamp01(double v) {
        if (Double.isNaN(v)) return 0;
        return Math.max(0, Math.min(1, v));
    }
}
