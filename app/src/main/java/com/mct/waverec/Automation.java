package com.mct.waverec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Per-track automation lanes (volume / pan / reverb send / delay send),
 * ported from HanautAI src/dsp/automation.ts. Pure Java; the same
 * evaluation drives live playback (LiveMixer, per block) and offline
 * render/export (Mixer, per sample), so what you hear is what exports.
 */
public final class Automation {

    private Automation() {}

    public enum Param {
        VOLUME_DB("音量", -60, 6),
        PAN("パン", -1, 1),
        SEND_REVERB("リバーブ送り", 0, 1),
        SEND_DELAY("ディレイ送り", 0, 1);

        public final String label;
        public final double min;
        public final double max;

        Param(String label, double min, double max) {
            this.label = label;
            this.min = min;
            this.max = max;
        }
    }

    public static final class Point {
        public double timeSec;
        public double value;

        public Point(double timeSec, double value) {
            this.timeSec = timeSec;
            this.value = value;
        }

        public Point copy() { return new Point(timeSec, value); }
    }

    /** The four lanes of one track. Empty lane = static strip value. */
    public static final class Lanes {
        public final List<Point> volumeDb = new ArrayList<>();
        public final List<Point> pan = new ArrayList<>();
        public final List<Point> sendReverb = new ArrayList<>();
        public final List<Point> sendDelay = new ArrayList<>();

        public List<Point> lane(Param p) {
            switch (p) {
                case VOLUME_DB: return volumeDb;
                case PAN: return pan;
                case SEND_REVERB: return sendReverb;
                default: return sendDelay;
            }
        }

        public boolean isEmpty() {
            return volumeDb.isEmpty() && pan.isEmpty()
                    && sendReverb.isEmpty() && sendDelay.isEmpty();
        }

        public int totalPoints() {
            return volumeDb.size() + pan.size()
                    + sendReverb.size() + sendDelay.size();
        }

        public Lanes copy() {
            Lanes out = new Lanes();
            for (Param p : Param.values()) {
                for (Point pt : lane(p)) out.lane(p).add(pt.copy());
            }
            return out;
        }

        public void clear() {
            for (Param p : Param.values()) lane(p).clear();
        }
    }

    /** Insert or replace a point (within 30 ms), clamped to the range. */
    public static void upsert(Lanes lanes, Param param, double timeSec, double value) {
        if (lanes == null || param == null) return;
        double t = Math.max(0, timeSec);
        double v = Math.max(param.min, Math.min(param.max, value));
        List<Point> lane = lanes.lane(param);
        lane.removeIf(p -> Math.abs(p.timeSec - t) <= 0.03);
        lane.add(new Point(t, v));
        sort(lane);
    }

    public static void sort(List<Point> lane) {
        lane.removeIf(p -> !Double.isFinite(p.timeSec) || !Double.isFinite(p.value));
        Collections.sort(lane, (a, b) -> Double.compare(a.timeSec, b.timeSec));
    }

    /** Linear interpolation; holds first/last value outside the lane. */
    public static double valueAt(List<Point> lane, double timeSec, double fallback) {
        if (lane == null || lane.isEmpty()) return fallback;
        List<Point> sorted = new ArrayList<>(lane);
        sort(sorted);
        if (sorted.isEmpty()) return fallback;
        if (timeSec <= sorted.get(0).timeSec) return sorted.get(0).value;
        Point last = sorted.get(sorted.size() - 1);
        if (timeSec >= last.timeSec) return last.value;
        for (int i = 0; i < sorted.size() - 1; i++) {
            Point a = sorted.get(i);
            Point b = sorted.get(i + 1);
            if (timeSec >= a.timeSec && timeSec <= b.timeSec) {
                double span = Math.max(1e-9, b.timeSec - a.timeSec);
                return a.value + (b.value - a.value) * (timeSec - a.timeSec) / span;
            }
        }
        return fallback;
    }

    /** Value for a track parameter, falling back to the static strip. */
    public static double trackValue(Mixer.Track track, Param param, double timeSec) {
        double fallback;
        switch (param) {
            case VOLUME_DB: fallback = track.gainDb; break;
            case PAN: fallback = track.pan; break;
            case SEND_REVERB: fallback = track.reverb; break;
            default: fallback = track.delay; break;
        }
        if (track.automation == null) return fallback;
        return valueAt(track.automation.lane(param), timeSec, fallback);
    }

    /** Highest value in a lane (for sizing wet generation), or fallback. */
    public static double laneMax(List<Point> lane, double fallback) {
        double max = fallback;
        if (lane != null) {
            for (Point p : lane) max = Math.max(max, p.value);
        }
        return max;
    }

    // ------------------------------------------------------- (de)serialise
    // Compact text form for internal project storage:
    //   volumeDb:0.000=0.00,2.500=-6.00;pan:...  (empty string = none)

    private static String paramKey(Param p) {
        switch (p) {
            case VOLUME_DB: return "volumeDb";
            case PAN: return "pan";
            case SEND_REVERB: return "sendReverb";
            default: return "sendDelay";
        }
    }

    public static String encode(Lanes lanes) {
        if (lanes == null || lanes.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Param p : Param.values()) {
            List<Point> lane = lanes.lane(p);
            if (lane.isEmpty()) continue;
            if (sb.length() > 0) sb.append(';');
            sb.append(paramKey(p)).append(':');
            List<Point> sorted = new ArrayList<>(lane);
            sort(sorted);
            for (int i = 0; i < sorted.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(String.format(Locale.US, "%.3f=%.4f",
                        sorted.get(i).timeSec, sorted.get(i).value));
            }
        }
        return sb.toString();
    }

    public static Lanes decode(String text) {
        Lanes lanes = new Lanes();
        if (text == null || text.trim().isEmpty()) return lanes;
        for (String section : text.split(";")) {
            int colon = section.indexOf(':');
            if (colon <= 0) continue;
            String key = section.substring(0, colon).trim();
            Param param = null;
            for (Param p : Param.values()) {
                if (paramKey(p).equals(key)) param = p;
            }
            if (param == null) continue;
            for (String pair : section.substring(colon + 1).split(",")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                try {
                    double t = Double.parseDouble(pair.substring(0, eq));
                    double v = Double.parseDouble(pair.substring(eq + 1));
                    upsert(lanes, param, t, v);
                } catch (NumberFormatException ignored) {
                    // Skip corrupt points; the rest of the lane survives.
                }
            }
        }
        return lanes;
    }
}
