package com.mct.waverec;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Takes / comping / punch-in / loop recording logic and crossfades.
 * Pure Java so the recording state machines are unit-tested on the
 * desktop JVM; the Activity only feeds captured PCM in and shows state.
 *
 * <p>Model: a track keeps alternate takes of the same passage. A comp
 * is a list of regions, each naming the take that sounds there; gaps
 * fall back to take 0 (the track's current PCM). Rendering a comp
 * crossfades region boundaries so joins do not click.
 */
public final class Takes {

    private Takes() {}

    public static final class Take {
        public String name;
        public short[] pcm;
        /** File inside the project dir once saved; null until then. */
        public String file;
        public boolean pcmDirty = true;

        public Take(String name, short[] pcm) {
            this.name = name;
            this.pcm = pcm;
        }
    }

    /** One comp region: [startSec, endSec) sounds take {@code takeIndex}. */
    public static final class Region {
        public double startSec;
        public double endSec;
        public int takeIndex;

        public Region(double startSec, double endSec, int takeIndex) {
            this.startSec = startSec;
            this.endSec = endSec;
            this.takeIndex = takeIndex;
        }
    }

    // ---------------------------------------------------------- crossfade

    /**
     * Equal-power crossfade from {@code a} to {@code b} over
     * [startFrame, startFrame+fadeFrames) written into {@code out}
     * (which must already hold a's material). Returns frames touched.
     */
    public static int crossfadeInto(short[] out, short[] b, int startFrame,
                                    int fadeFrames) {
        if (out == null || b == null) return 0;
        int fade = Math.max(1, fadeFrames);
        int touched = 0;
        for (int i = 0; i < fade; i++) {
            int pos = startFrame + i;
            if (pos < 0 || pos >= out.length) continue;
            double t = (i + 0.5) / fade;
            double ga = Math.cos(t * Math.PI / 2);
            double gb = Math.sin(t * Math.PI / 2);
            double bv = pos < b.length ? b[pos] : 0;
            double v = out[pos] * ga + bv * gb;
            out[pos] = (short) Math.round(
                    Math.max(-32768, Math.min(32767, v)));
            touched++;
        }
        return touched;
    }

    /** Blend two equal-length buffers with an equal-power crossfade. */
    public static short[] crossfadeMix(short[] a, short[] b, int fadeFrames) {
        int len = Math.max(a == null ? 0 : a.length, b == null ? 0 : b.length);
        short[] out = new short[len];
        if (a != null) System.arraycopy(a, 0, out, 0, a.length);
        if (b == null) return out;
        int fade = Math.min(Math.max(1, fadeFrames), Math.max(1, len));
        int start = Math.max(0, len - fade);
        // Before the fade: a. During: equal-power. (b has no tail here.)
        crossfadeInto(out, b, start, fade);
        return out;
    }

    // -------------------------------------------------------------- comp

    /**
     * Render a comp: base PCM with each region replaced by its take,
     * crossfaded at both edges (default 10 ms). Takes shorter than the
     * region contribute silence past their end.
     */
    public static short[] renderComp(short[] base, List<Take> takes,
                                     List<Region> regions, int sampleRate,
                                     double fadeSec) {
        short[] out = base == null ? new short[0] : base.clone();
        if (takes == null || regions == null || sampleRate <= 0) return out;
        List<Region> sorted = new ArrayList<>(regions);
        sorted.sort(Comparator.comparingDouble(r -> r.startSec));
        int fade = Math.max(1, (int) Math.round(sampleRate * fadeSec));
        for (Region r : sorted) {
            if (r.takeIndex < 0 || r.takeIndex >= takes.size()) continue;
            short[] take = takes.get(r.takeIndex).pcm;
            if (take == null) continue;
            int start = Math.max(0, (int) Math.round(r.startSec * sampleRate));
            int end = Math.min(out.length,
                    (int) Math.round(r.endSec * sampleRate));
            if (end <= start) continue;
            // Keep the outgoing material for the edge crossfades.
            short[] before = out.clone();
            for (int i = start; i < end; i++) {
                out[i] = i < take.length ? take[i] : 0;
            }
            // Fade in from before, fade out back to before.
            int fi = Math.min(fade, end - start);
            for (int i = 0; i < fi; i++) {
                double t = (i + 0.5) / fi;
                double gNew = Math.sin(t * Math.PI / 2);
                double gOld = Math.cos(t * Math.PI / 2);
                int pos = start + i;
                out[pos] = clamp16(before[pos] * gOld + out[pos] * gNew);
                int posEnd = end - 1 - i;
                if (posEnd > pos) {
                    out[posEnd] = clamp16(before[posEnd] * gOld
                            + out[posEnd] * gNew);
                }
            }
        }
        return out;
    }

    // ----------------------------------------------------------- punch-in

    /**
     * Punch-in: replace [startFrame, startFrame+recorded.length) of the
     * existing track with the newly recorded material, crossfaded at
     * both joins. The result keeps the longer of the two lengths.
     */
    public static short[] punchIn(short[] existing, short[] recorded,
                                  int startFrame, int sampleRate,
                                  double fadeSec) {
        if (recorded == null || recorded.length == 0) {
            return existing == null ? new short[0] : existing.clone();
        }
        int start = Math.max(0, startFrame);
        int existingLen = existing == null ? 0 : existing.length;
        int len = Math.max(existingLen, start + recorded.length);
        short[] out = new short[len];
        if (existing != null) {
            System.arraycopy(existing, 0, out, 0, existingLen);
        }
        int fade = Math.max(1, (int) Math.round(sampleRate * fadeSec));
        for (int i = 0; i < recorded.length; i++) {
            int pos = start + i;
            double gNew = 1;
            if (i < fade && start > 0) {
                gNew = Math.sin((i + 0.5) / fade * Math.PI / 2);
            } else if (i >= recorded.length - fade
                    && start + recorded.length < existingLen) {
                double t = (recorded.length - i - 0.5) / fade;
                gNew = Math.sin(Math.max(0, Math.min(1, t)) * Math.PI / 2);
            }
            double gOld = Math.sqrt(Math.max(0, 1 - gNew * gNew));
            out[pos] = clamp16(out[pos] * gOld + recorded[i] * gNew);
        }
        return out;
    }

    // ------------------------------------------------------ loop recording

    /**
     * Loop-recording state machine: the transport loops over
     * [loopStartFrame, loopEndFrame); captured audio is chopped into
     * one take per pass. Feed chunks with {@link #feed}; completed
     * passes appear in {@link #takes}. The final partial pass is
     * flushed by {@link #finish}.
     */
    public static final class LoopRecorder {
        public final int loopFrames;
        public final List<Take> takes = new ArrayList<>();
        private short[] current;
        private int filled;
        private int passNumber = 1;

        public LoopRecorder(int loopStartFrame, int loopEndFrame) {
            this.loopFrames = Math.max(1, loopEndFrame - loopStartFrame);
            this.current = new short[loopFrames];
        }

        /** Feed captured samples; returns how many passes completed. */
        public int feed(short[] chunk, int offset, int length) {
            int completed = 0;
            int pos = offset;
            int remaining = length;
            while (remaining > 0) {
                int n = Math.min(remaining, loopFrames - filled);
                System.arraycopy(chunk, pos, current, filled, n);
                filled += n;
                pos += n;
                remaining -= n;
                if (filled >= loopFrames) {
                    takes.add(new Take("テイク" + passNumber++, current));
                    current = new short[loopFrames];
                    filled = 0;
                    completed++;
                }
            }
            return completed;
        }

        /** Flush a partial final pass (kept only if non-trivial). */
        public boolean finish(int minFrames) {
            if (filled < Math.max(1, minFrames)) {
                filled = 0;
                return false;
            }
            short[] partial = new short[filled];
            System.arraycopy(current, 0, partial, 0, filled);
            takes.add(new Take("テイク" + passNumber++, partial));
            filled = 0;
            return true;
        }

        public int currentPass() { return passNumber; }
        public int filledFrames() { return filled; }
    }

    // ------------------------------------------------------- (de)serialise
    // Regions as "start-end:take;..." seconds, for project storage.

    public static String encodeRegions(List<Region> regions) {
        if (regions == null || regions.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Region r : regions) {
            if (sb.length() > 0) sb.append(';');
            sb.append(String.format(Locale.US, "%.3f-%.3f:%d",
                    r.startSec, r.endSec, r.takeIndex));
        }
        return sb.toString();
    }

    public static List<Region> decodeRegions(String text) {
        List<Region> out = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) return out;
        for (String part : text.split(";")) {
            try {
                int dash = part.indexOf('-');
                int colon = part.indexOf(':');
                if (dash <= 0 || colon <= dash) continue;
                double start = Double.parseDouble(part.substring(0, dash));
                double end = Double.parseDouble(part.substring(dash + 1, colon));
                int take = Integer.parseInt(part.substring(colon + 1));
                if (end > start && take >= 0) out.add(new Region(start, end, take));
            } catch (NumberFormatException ignored) {
                // Skip corrupt regions.
            }
        }
        return out;
    }

    private static short clamp16(double v) {
        return (short) Math.round(Math.max(-32768, Math.min(32767, v)));
    }
}
