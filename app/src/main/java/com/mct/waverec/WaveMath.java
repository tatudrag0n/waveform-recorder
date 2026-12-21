package com.mct.waverec;

/**
 * Pure-Java waveform / timing math. No Android dependencies so it can be
 * unit-tested on a desktop JVM (see tests/WaveMathTest.java).
 */
public final class WaveMath {

    private WaveMath() {}

    /**
     * Peak amplitude (0..1) per bucket over pcm[startFrame, endFrame).
     * Buckets split the range as evenly as possible; every sample belongs
     * to exactly one bucket. Empty range yields all-zero peaks.
     */
    public static float[] peaks(short[] pcm, int startFrame, int endFrame, int buckets) {
        float[] out = new float[Math.max(0, buckets)];
        if (pcm == null || buckets <= 0) return out;
        int start = clamp(startFrame, 0, pcm.length);
        int end = clamp(endFrame, start, pcm.length);
        int total = end - start;
        if (total <= 0) return out;
        for (int b = 0; b < buckets; b++) {
            int bStart = start + (int) ((long) total * b / buckets);
            int bEnd = start + (int) ((long) total * (b + 1) / buckets);
            if (bEnd <= bStart) bEnd = Math.min(end, bStart + 1);
            int max = 0;
            for (int i = bStart; i < bEnd; i++) {
                int v = pcm[i];
                if (v < 0) v = -v;
                if (v > max) max = v;
            }
            out[b] = Math.min(1f, max / 32768f);
        }
        return out;
    }

    /** RMS level (0..1) of pcm[start, end), for the live level meter. */
    public static float rms(short[] pcm, int start, int end) {
        if (pcm == null) return 0f;
        int s = clamp(start, 0, pcm.length);
        int e = clamp(end, s, pcm.length);
        if (e <= s) return 0f;
        double sum = 0;
        for (int i = s; i < e; i++) {
            double v = pcm[i] / 32768.0;
            sum += v * v;
        }
        return (float) Math.min(1.0, Math.sqrt(sum / (e - s)));
    }

    /**
     * Resolve trim slider positions (permille 0..1000 of the full length)
     * into frame indices. Guarantees 0 <= start < end <= totalFrames and
     * at least minFrames of audio when the recording is long enough.
     *
     * @return int[]{startFrame, endFrame}
     */
    public static int[] trimFrames(int totalFrames, int startPermille, int endPermille,
                                   int minFrames) {
        if (totalFrames <= 0) return new int[]{0, 0};
        int sp = clamp(startPermille, 0, 1000);
        int ep = clamp(endPermille, 0, 1000);
        int start = (int) ((long) totalFrames * sp / 1000);
        int end = (int) ((long) totalFrames * ep / 1000);
        int min = Math.min(Math.max(1, minFrames), totalFrames);
        if (end - start < min) {
            end = start + min;
            if (end > totalFrames) {
                end = totalFrames;
                start = end - min;
            }
        }
        start = clamp(start, 0, totalFrames - 1);
        end = clamp(end, start + 1, totalFrames);
        return new int[]{start, end};
    }

    /** Number of video frames for a duration at fps, at least 1. */
    public static int frameCount(double durationSec, int fps) {
        if (durationSec <= 0 || fps <= 0) return 1;
        return Math.max(1, (int) Math.ceil(durationSec * fps));
    }

    /** Presentation timestamp (microseconds) of video frame index at fps. */
    public static long framePtsUs(int frameIndex, int fps) {
        return (long) frameIndex * 1_000_000L / fps;
    }

    /** Progress fraction (0..1) of frameIndex within frameCount frames. */
    public static float frameProgress(int frameIndex, int frameCount) {
        if (frameCount <= 1) return 1f;
        float p = frameIndex / (float) (frameCount - 1);
        return Math.max(0f, Math.min(1f, p));
    }

    /** "m:ss" (or "h:mm:ss" past an hour) for a position in seconds. */
    public static String formatTime(double seconds) {
        if (seconds < 0 || Double.isNaN(seconds)) seconds = 0;
        long total = (long) Math.floor(seconds);
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        if (h > 0) return h + ":" + pad2(m) + ":" + pad2(s);
        return m + ":" + pad2(s);
    }

    private static String pad2(long v) {
        return v < 10 ? "0" + v : Long.toString(v);
    }

    public static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
