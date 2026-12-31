package com.mct.waverec;

import java.util.ArrayList;
import java.util.List;

/**
 * Real-time (block-based) mixer for playback preview.
 *
 * <p>Why this exists: the old preview re-rendered the whole mixdown on
 * every slider change, paused the AudioTrack, swapped the buffer and
 * restarted playback. That produced audible clicks / dropouts
 * ("プツプツ") while adjusting the mix during playback.
 *
 * <p>This mixer instead renders small blocks on the playback thread,
 * reading track parameters live:
 * <ul>
 *   <li>Gain / pan / mute / solo / comp amount / reverb wet / master
 *       gain are smoothed with a ~5 ms one-pole ramp, so parameter
 *       steps never become waveform steps (no zipper/click noise).</li>
 *   <li>EQ biquad state, compressor envelope and reverb buffers are
 *       persistent per channel; coefficient updates do not reset
 *       state, so tweaking EQ/comp/reverb mid-playback is click-free.</li>
 *   <li>Playback never stops or restarts for a parameter change.</li>
 * </ul>
 *
 * <p>Pure Java, unit-tested on a desktop JVM (tests/LiveMixerTest.java).
 * Not thread-safe: call from the single playback thread; parameter
 * fields on {@link Mixer.Track} are volatile so UI writes are visible.
 */
public final class LiveMixer {

    private final int sampleRate;
    private final List<Channel> channels = new ArrayList<>();
    private List<Mixer.Track> boundTracks = new ArrayList<>();

    /** Smoothed master gain (normalize on/off ramps instead of stepping). */
    private double masterGain = 1.0;
    /** Short fade-in after seek / start, to mask the position jump. */
    private int fadeInRemaining = 0;
    private int fadeInTotal = 1;

    public LiveMixer(int sampleRate) {
        this.sampleRate = sampleRate;
    }

    private static final class Channel {
        Mixer.Track track;
        // Smoothed parameters
        double gainL = 0, gainR = 0;
        double compAmt = 0;
        double reverbWet = 0;
        boolean primed = false;
        // EQ state (3 biquads)
        final double[][] eqState = new double[3][4]; // x1,x2,y1,y2
        double[][] eqCoeffs = null;
        double eqLow = Double.NaN, eqMid = Double.NaN, eqHigh = Double.NaN;
        // Compressor envelope
        double compEnv = 0;
        // v2.6.0 FX state: de-esser highpass + envelope, delay line,
        // doubler history ring (mono sample history for crossed delay).
        final double[] deessState = new double[4];
        double deessEnv = 0;
        float[] delayBuf;
        int delayIdx = 0;
        double delayLp = 0;
        float[] history;
        int historyIdx = 0;
        double fxAmt = 0; // smoothed deess/sat/doubler/delay scale
        // Reverb state
        float[][] combBuf;
        int[] combIdx;
        double[] combStore;
        float[][] apBuf;
        int[] apIdx;
    }

    /**
     * Bind to the current track list. Channels are kept for tracks that
     * are still present (identity match) so DSP state survives; new
     * tracks get fresh channels, removed tracks are dropped.
     * Call from the playback thread (or before starting it).
     */
    public void bind(List<Mixer.Track> tracks) {
        List<Channel> next = new ArrayList<>();
        for (Mixer.Track t : tracks) {
            Channel found = null;
            for (Channel c : channels) {
                if (c.track == t) { found = c; break; }
            }
            if (found == null) {
                found = new Channel();
                found.track = t;
                initReverb(found);
                found.delayBuf = new float[Math.max(1,
                        (int) Math.round(sampleRate * 0.28))];
                found.history = new float[Math.max(1,
                        (int) Math.round(sampleRate * 0.012))];
            }
            next.add(found);
        }
        channels.clear();
        channels.addAll(next);
        boundTracks = new ArrayList<>(tracks);
    }

    public boolean isBoundTo(List<Mixer.Track> tracks) {
        if (tracks.size() != boundTracks.size()) return false;
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i) != boundTracks.get(i)) return false;
        }
        return true;
    }

    /** Reset DSP state and fade in briefly (seek / playback start). */
    public void resetForSeek() {
        for (Channel c : channels) {
            for (double[] st : c.eqState) java.util.Arrays.fill(st, 0);
            c.compEnv = 0;
            c.deessEnv = 0;
            java.util.Arrays.fill(c.deessState, 0);
            if (c.delayBuf != null) java.util.Arrays.fill(c.delayBuf, 0f);
            if (c.history != null) java.util.Arrays.fill(c.history, 0f);
            c.delayLp = 0;
            if (c.combBuf != null) {
                for (float[] buf : c.combBuf) java.util.Arrays.fill(buf, 0f);
                java.util.Arrays.fill(c.combStore, 0);
            }
            if (c.apBuf != null) {
                for (float[] buf : c.apBuf) java.util.Arrays.fill(buf, 0f);
            }
            c.primed = false; // gains re-prime to target (fade covers it)
        }
        fadeInTotal = Math.max(1, sampleRate * 8 / 1000); // 8 ms
        fadeInRemaining = fadeInTotal;
    }

    /**
     * Render {@code frames} stereo frames starting at absolute timeline
     * position {@code startFrame} into {@code out} (interleaved L/R,
     * length &gt;= frames*2). Positions outside a track produce silence
     * for that track. {@code masterGainTarget} is the normalize gain
     * (1.0 when normalize is off); it is ramped, never stepped.
     * Fades are applied by absolute position within
     * [0, totalFrames).
     */
    public void renderBlock(List<Mixer.Track> tracks, Mixer.Master master,
                            double masterGainTarget,
                            int startFrame, int frames, int totalFrames,
                            short[] out) {
        if (!isBoundTo(tracks)) bind(tracks);
        boolean anySolo = false;
        for (Mixer.Track t : tracks) if (t.solo) { anySolo = true; break; }

        // One-pole smoothing coefficient, ~5 ms time constant.
        final double smooth = 1.0 - Math.exp(-1.0 / (0.005 * sampleRate));
        final double fadeInSec = master == null ? 0 : Math.max(0, master.fadeInSec);
        final double fadeOutSec = master == null ? 0 : Math.max(0, master.fadeOutSec);

        for (int i = 0; i < frames; i++) {
            int pos = startFrame + i;
            double mixL = 0, mixR = 0;
            for (Channel c : channels) {
                Mixer.Track t = c.track;
                boolean audible = !t.mute && (!anySolo || t.solo);
                // Automation rides volume/pan/sends at the playhead,
                // evaluated exactly as in the offline render.
                double timeSec = pos / (double) sampleRate;
                boolean hasAuto = t.automation != null
                        && !t.automation.isEmpty();
                double gainDb = hasAuto ? Automation.trackValue(
                        t, Automation.Param.VOLUME_DB, timeSec) : t.gainDb;
                double pan = hasAuto ? Automation.trackValue(
                        t, Automation.Param.PAN, timeSec) : t.pan;
                double reverbSend = hasAuto ? Automation.trackValue(
                        t, Automation.Param.SEND_REVERB, timeSec) : t.reverb;
                double g = audible ? Mixer.dbToGain(gainDb) : 0;
                double[] pg = Mixer.panGains(pan);
                double targetL = g * pg[0];
                double targetR = g * pg[1];
                double targetComp = clamp01(t.comp);
                double targetWet = clamp01(reverbSend) * 0.35;
                if (!c.primed) {
                    c.gainL = targetL;
                    c.gainR = targetR;
                    c.compAmt = targetComp;
                    c.reverbWet = targetWet;
                    c.primed = true;
                } else {
                    c.gainL += (targetL - c.gainL) * smooth;
                    c.gainR += (targetR - c.gainR) * smooth;
                    if (Math.abs(targetL - c.gainL) < 1e-4) c.gainL = targetL;
                    if (Math.abs(targetR - c.gainR) < 1e-4) c.gainR = targetR;
                    c.compAmt += (targetComp - c.compAmt) * smooth;
                    c.reverbWet += (targetWet - c.reverbWet) * smooth;
                }

                int offset = (int) Math.round(t.offsetMs * (double) sampleRate / 1000.0);
                int src = pos - offset;
                double sample = 0;
                if (t.pcm != null && src >= 0 && src < t.pcm.length) {
                    sample = t.pcm[src] / 32768.0;
                }
                // DSP runs even on silence so tails/envelopes decay
                // naturally instead of freezing and clicking back in.
                sample = applyEqSample(c, t, sample);
                sample = applyDeessSample(c, t, sample);
                sample = applyCompSample(c, sample);
                sample = applySaturationSample(t, sample);
                sample = applyReverbSample(c, sample);
                double delaySend = hasAuto ? Automation.trackValue(
                        t, Automation.Param.SEND_DELAY, timeSec) : t.delay;
                sample = applyDelaySample(c, delaySend, sample);
                mixL += sample * c.gainL;
                mixR += sample * c.gainR;
                // Doubler: history sample crossed to the opposite side.
                double dbl = clamp01(t.doubler);
                if (c.history != null) {
                    double delayed = c.history[c.historyIdx];
                    c.history[c.historyIdx] = (float) sample;
                    c.historyIdx = c.historyIdx + 1 == c.history.length
                            ? 0 : c.historyIdx + 1;
                    if (dbl > 0) {
                        mixL += delayed * c.gainR * dbl * 0.45;
                        mixR += delayed * c.gainL * dbl * 0.45;
                    }
                }
            }

            masterGain += (masterGainTarget - masterGain) * smooth;
            double fade = 1.0;
            if (fadeInSec > 0) {
                fade *= Math.min(1.0, pos / (fadeInSec * sampleRate));
            }
            if (fadeOutSec > 0 && totalFrames > 0) {
                fade *= Math.min(1.0,
                        Math.max(0, totalFrames - 1 - pos) / (fadeOutSec * sampleRate));
            }
            if (fadeInRemaining > 0) {
                fade *= 1.0 - (double) fadeInRemaining / fadeInTotal;
                fadeInRemaining--;
            }
            double gain = masterGain * fade;
            out[i * 2] = clamp16(mixL * gain);
            out[i * 2 + 1] = clamp16(mixR * gain);
        }
    }

    // ------------------------------------------------------------ DSP bits

    private double applyEqSample(Channel c, Mixer.Track t, double in) {
        if (t.eqLowDb == 0 && t.eqMidDb == 0 && t.eqHighDb == 0
                && c.eqCoeffs == null) {
            return in;
        }
        if (c.eqCoeffs == null || t.eqLowDb != c.eqLow
                || t.eqMidDb != c.eqMid || t.eqHighDb != c.eqHigh) {
            // Recompute coefficients only; state is preserved.
            c.eqCoeffs = new double[][]{
                    shelfCoeffs(sampleRate, 200, t.eqLowDb, true),
                    peakingCoeffs(sampleRate, 1000, 0.9, t.eqMidDb),
                    shelfCoeffs(sampleRate, 4000, t.eqHighDb, false)};
            c.eqLow = t.eqLowDb;
            c.eqMid = t.eqMidDb;
            c.eqHigh = t.eqHighDb;
        }
        double[] gains = {t.eqLowDb, t.eqMidDb, t.eqHighDb};
        double x = in;
        for (int band = 0; band < 3; band++) {
            if (gains[band] == 0) continue;
            double[] co = c.eqCoeffs[band];
            double[] st = c.eqState[band];
            double y = co[0] * x + co[1] * st[0] + co[2] * st[1]
                    - co[3] * st[2] - co[4] * st[3];
            st[1] = st[0]; st[0] = x;
            st[3] = st[2]; st[2] = y;
            x = y;
        }
        return x;
    }

    private double applyCompSample(Channel c, double in) {
        double amt = c.compAmt;
        if (amt <= 0.0001) {
            // Keep envelope tracking so re-enabling does not jump.
            double level = Math.abs(in);
            double coeff = level > c.compEnv
                    ? Math.exp(-1.0 / (0.001 * sampleRate))
                    : Math.exp(-1.0 / (0.120 * sampleRate));
            c.compEnv = coeff * c.compEnv + (1 - coeff) * level;
            return in;
        }
        final double thresholdDb = -18.0;
        double ratio = 1.0 + 3.0 * amt;
        double makeup = Mixer.dbToGain(3.0 * amt);
        double level = Math.abs(in);
        double coeff = level > c.compEnv
                ? Math.exp(-1.0 / (0.001 * sampleRate))
                : Math.exp(-1.0 / (0.120 * sampleRate));
        c.compEnv = coeff * c.compEnv + (1 - coeff) * level;
        double gain = makeup;
        if (c.compEnv > 0) {
            double envDb = 20 * Math.log10(c.compEnv);
            if (envDb > thresholdDb) {
                double grDb = -(envDb - thresholdDb) * (1 - 1 / ratio);
                gain *= Mixer.dbToGain(grDb);
            }
        }
        return in * gain;
    }


    private double applyDeessSample(Channel c, Mixer.Track t, double in) {
        double amt = clamp01(t.deess);
        // Phase-coherent split (high = x - lowpass(x)); state always
        // runs so enabling mid-playback is smooth.
        double lpCoeff = 1 - Math.exp(-2 * Math.PI * 6500 / sampleRate);
        c.deessState[0] += lpCoeff * (in - c.deessState[0]);
        double lp = c.deessState[0];
        double high = in - lp;
        double level = Math.abs(high);
        double coeff = level > c.deessEnv
                ? Math.exp(-1.0 / (0.001 * sampleRate))
                : Math.exp(-1.0 / (0.060 * sampleRate));
        c.deessEnv = coeff * c.deessEnv + (1 - coeff) * level;
        if (amt <= 0) return in;
        double threshold = Mixer.dbToGain(-24);
        double reduction = 0;
        if (c.deessEnv > threshold) {
            double overDb = 20 * Math.log10(c.deessEnv / threshold);
            reduction = Math.min(1.0, overDb / 12.0) * amt;
        }
        return lp + high * (1 - reduction * 0.9);
    }

    private double applySaturationSample(Mixer.Track t, double in) {
        double amt = clamp01(t.saturation);
        if (amt <= 0) return in;
        double drive = 1.0 + amt * 5.0;
        double comp = 1.0 / Math.tanh(drive * 0.7);
        double mix = 0.35 + amt * 0.55;
        double wet = Math.tanh(in * drive) * comp * 0.7;
        return in * (1 - mix) + wet * mix;
    }

    private double applyDelaySample(Channel c, double amount, double in) {
        if (c.delayBuf == null) return in;
        double delayed = c.delayBuf[c.delayIdx];
        double lpCoeff = 1 - Math.exp(-2 * Math.PI * 3800 / sampleRate);
        c.delayLp += lpCoeff * (delayed - c.delayLp);
        c.delayBuf[c.delayIdx] = (float) (in + c.delayLp * 0.32);
        c.delayIdx = c.delayIdx + 1 == c.delayBuf.length ? 0 : c.delayIdx + 1;
        return in + delayed * clamp01(amount) * 0.4;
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

    private void initReverb(Channel c) {
        int[] combDelays = scaleDelays(new int[]{1557, 1617, 1491, 1422});
        int[] apDelays = scaleDelays(new int[]{225, 556});
        c.combBuf = new float[combDelays.length][];
        c.combIdx = new int[combDelays.length];
        c.combStore = new double[combDelays.length];
        for (int i = 0; i < combDelays.length; i++) c.combBuf[i] = new float[combDelays[i]];
        c.apBuf = new float[apDelays.length][];
        c.apIdx = new int[apDelays.length];
        for (int i = 0; i < apDelays.length; i++) c.apBuf[i] = new float[apDelays[i]];
    }

    private double applyReverbSample(Channel c, double in) {
        // Always run the network (even at wet=0) so raising the amount
        // mid-playback fades in an already-developed tail.
        final double combFeedback = 0.84;
        final double damp = 0.25;
        final double apFeedback = 0.5;
        double wet = 0;
        for (int i = 0; i < c.combBuf.length; i++) {
            float[] buf = c.combBuf[i];
            int idx = c.combIdx[i];
            double out = buf[idx];
            c.combStore[i] = out * (1 - damp) + c.combStore[i] * damp;
            buf[idx] = (float) (in + c.combStore[i] * combFeedback);
            c.combIdx[i] = idx + 1 == buf.length ? 0 : idx + 1;
            wet += out;
        }
        wet /= c.combBuf.length;
        for (int i = 0; i < c.apBuf.length; i++) {
            float[] buf = c.apBuf[i];
            int idx = c.apIdx[i];
            double bufOut = buf[idx];
            double out = -wet + bufOut;
            buf[idx] = (float) (wet + bufOut * apFeedback);
            c.apIdx[i] = idx + 1 == buf.length ? 0 : idx + 1;
            wet = out;
        }
        return in + wet * c.reverbWet;
    }

    private int[] scaleDelays(int[] base44k) {
        int[] out = new int[base44k.length];
        for (int i = 0; i < base44k.length; i++) {
            out[i] = Math.max(1, (int) Math.round(base44k[i] * (double) sampleRate / 44100.0));
        }
        return out;
    }

    // RBJ coefficients, same formulas as Mixer (kept in sync deliberately;
    // Mixer's are private and operate on whole buffers).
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

    private static short clamp16(double v) {
        double c = Math.max(-1, Math.min(1, v));
        return (short) Math.round(c * 32767);
    }

    private static double clamp01(double v) {
        if (Double.isNaN(v)) return 0;
        return Math.max(0, Math.min(1, v));
    }

    // ------------------------------------------------------- playback math

    /**
     * Next playback position after advancing {@code step} frames from
     * {@code pos} inside [trimStart, trimEnd). With loop on, wraps to
     * trimStart (keeping overshoot); with loop off, clamps at trimEnd.
     * Returns -1 when playback should stop (non-loop end reached).
     */
    public static int advancePosition(int pos, int step, int trimStart, int trimEnd,
                                      boolean loop) {
        int len = Math.max(1, trimEnd - trimStart);
        int next = pos + step;
        if (next < trimEnd) return next;
        if (!loop) return -1;
        return trimStart + ((next - trimStart) % len);
    }

    /** Timeline length in frames for a track list (longest track end). */
    public static int totalFrames(List<Mixer.Track> tracks, int sampleRate) {
        int max = 0;
        for (Mixer.Track t : tracks) {
            int len = t.pcm == null ? 0 : t.pcm.length;
            int end = (int) Math.round(t.offsetMs * (double) sampleRate / 1000.0) + len;
            if (end > max) max = end;
        }
        return Math.max(0, max);
    }
}
