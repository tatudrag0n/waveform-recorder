package com.mct.waverec;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MIX presets for a single track channel strip: built-ins plus
 * user-saved presets serialised as JSON (stored in SharedPreferences
 * by the UI layer). Pure Java, unit-tested on a desktop JVM.
 *
 * <p>A preset only carries channel-strip settings (gain/pan/EQ/comp/
 * reverb). Applying one never touches the audio, offset, mute/solo or
 * master settings, and manual tweaks afterwards simply overwrite it.
 */
public final class Presets {

    private Presets() {}

    public static final class Preset {
        public String name = "";
        public double gainDb = 0;
        public double pan = 0;
        public double eqLowDb = 0;
        public double eqMidDb = 0;
        public double eqHighDb = 0;
        public double comp = 0;
        public double reverb = 0;
        public double deess = 0;
        public double saturation = 0;
        public double doubler = 0;
        public double delay = 0;

        public Preset() {}

        public Preset(String name, double gainDb, double pan,
                      double eqLowDb, double eqMidDb, double eqHighDb,
                      double comp, double reverb) {
            this.name = name;
            this.gainDb = gainDb;
            this.pan = pan;
            this.eqLowDb = eqLowDb;
            this.eqMidDb = eqMidDb;
            this.eqHighDb = eqHighDb;
            this.comp = comp;
            this.reverb = reverb;
        }

        public void applyTo(Mixer.Track t) {
            t.gainDb = gainDb;
            t.pan = pan;
            t.eqLowDb = eqLowDb;
            t.eqMidDb = eqMidDb;
            t.eqHighDb = eqHighDb;
            t.comp = comp;
            t.reverb = reverb;
            t.deess = deess;
            t.saturation = saturation;
            t.doubler = doubler;
            t.delay = delay;
        }

        public static Preset fromTrack(String name, Mixer.Track t) {
            Preset p = new Preset(name, t.gainDb, t.pan, t.eqLowDb, t.eqMidDb,
                    t.eqHighDb, t.comp, t.reverb);
            p.deess = t.deess;
            p.saturation = t.saturation;
            p.doubler = t.doubler;
            p.delay = t.delay;
            return p;
        }
    }

    /** Built-in presets, in display order. Values are deliberately mild. */
    public static List<Preset> builtIns() {
        List<Preset> list = new ArrayList<>();
        // name, gain, pan, eqLow, eqMid, eqHigh, comp, reverb
        list.add(fx(new Preset("標準", 0, 0, -2, 1, 3, 0.35, 0.12),
                0.3, 0.2, 0.2, 0.08));
        list.add(fx(new Preset("ハモリ用", -4, 0, -3, 0, 2, 0.25, 0.20),
                0.2, 0.1, 0.35, 0.1));
        list.add(fx(new Preset("リバーブ強", -1, 0, -2, 0, 2, 0.30, 0.55),
                0.2, 0.1, 0.2, 0.2));
        list.add(fx(new Preset("ラジオ風", 2, 0, -10, 6, -8, 0.70, 0.0),
                0, 0.6, 0, 0));
        list.add(fx(new Preset("迫力", 2, 0, 4, 1, 4, 0.80, 0.10),
                0.2, 0.4, 0.25, 0.05));
        list.add(new Preset("素のまま", 0, 0, 0, 0, 0, 0, 0));
        return list;
    }

    private static Preset fx(Preset p, double deess, double saturation,
                             double doubler, double delay) {
        p.deess = deess;
        p.saturation = saturation;
        p.doubler = doubler;
        p.delay = delay;
        return p;
    }

    // -------------------------------------------------------- serialisation

    public static String toJson(List<Preset> presets) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < presets.size(); i++) {
            Preset p = presets.get(i);
            if (i > 0) sb.append(",");
            sb.append("\n{\"name\": ").append(ProjectStore.quote(p.name));
            appendNum(sb, "gainDb", p.gainDb);
            appendNum(sb, "pan", p.pan);
            appendNum(sb, "eqLowDb", p.eqLowDb);
            appendNum(sb, "eqMidDb", p.eqMidDb);
            appendNum(sb, "eqHighDb", p.eqHighDb);
            appendNum(sb, "comp", p.comp);
            appendNum(sb, "reverb", p.reverb);
            appendNum(sb, "deess", p.deess);
            appendNum(sb, "saturation", p.saturation);
            appendNum(sb, "doubler", p.doubler);
            appendNum(sb, "delay", p.delay);
            sb.append("}");
        }
        if (!presets.isEmpty()) sb.append("\n");
        return sb.append("]").toString();
    }

    private static void appendNum(StringBuilder sb, String key, double value) {
        double v = (Double.isNaN(value) || Double.isInfinite(value)) ? 0 : value;
        sb.append(", \"").append(key).append("\": ")
                .append(String.format(Locale.US, "%.6f", v));
    }

    /** Parse user presets; corrupt input yields an empty list, never throws. */
    public static List<Preset> fromJson(String json) {
        List<Preset> out = new ArrayList<>();
        Object root;
        try {
            root = new ProjectStore.JsonParser(json == null ? "" : json).parse();
        } catch (Exception e) {
            return out;
        }
        if (!(root instanceof List)) return out;
        for (Object o : (List<?>) root) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) o;
            Object name = m.get("name");
            if (!(name instanceof String) || ((String) name).trim().isEmpty()) continue;
            Preset p = new Preset();
            p.name = (String) name;
            p.gainDb = clamp(num(m, "gainDb"), -24, 12);
            p.pan = clamp(num(m, "pan"), -1, 1);
            p.eqLowDb = clamp(num(m, "eqLowDb"), -12, 12);
            p.eqMidDb = clamp(num(m, "eqMidDb"), -12, 12);
            p.eqHighDb = clamp(num(m, "eqHighDb"), -12, 12);
            p.comp = clamp(num(m, "comp"), 0, 1);
            p.reverb = clamp(num(m, "reverb"), 0, 1);
            p.deess = clamp(num(m, "deess"), 0, 1);
            p.saturation = clamp(num(m, "saturation"), 0, 1);
            p.doubler = clamp(num(m, "doubler"), 0, 1);
            p.delay = clamp(num(m, "delay"), 0, 1);
            out.add(p);
        }
        return out;
    }

    private static double num(Map<?, ?> m, String key) {
        Object v = m.get(key);
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            return (Double.isNaN(d) || Double.isInfinite(d)) ? 0 : d;
        }
        return 0;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
