package com.mct.waverec;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Project persistence: metadata as hand-rolled JSON (no external
 * libraries), track audio as mono WAV files under projects/&lt;id&gt;/.
 * Pure Java (no Android dependencies) so it is unit-tested on a desktop
 * JVM (see tests/ProjectStoreTest.java).
 *
 * <p>Robustness rules:
 * <ul>
 *   <li>Corrupt / partial / missing metadata never throws: parsing falls
 *       back to defaults field by field.</li>
 *   <li>Track file names from metadata are sanitised to a plain file
 *       name inside the project directory (no path traversal).</li>
 *   <li>Metadata is written to a temp file and renamed over the old one,
 *       so a crash mid-save cannot leave a half-written project.json.</li>
 * </ul>
 */
public final class ProjectStore {

    public static final String META_FILE = "project.json";
    public static final int FORMAT_VERSION = 1;

    private ProjectStore() {}

    /** Everything about one saved project except the PCM samples. */
    public static final class ProjectData {
        public String id = "";
        public String name = "";
        public long createdAtMs = 0;
        public long updatedAtMs = 0;
        public String title = "";
        public int trimStartPermille = 0;
        public int trimEndPermille = 1000;
        public int themeIndex = 0;
        /** Two-axis theme (v2.15.0). themeIndex is kept in sync as
         *  the closest legacy colorway for older builds. */
        public int baseIndex = 0;
        public int accentIndex = 0;
        public int aspectId = 100;
        public String audioFormatId = "wav";
        public String videoFormatId = "mp4";
        public boolean countIn = true;
        public boolean bgEffect = false;
        public boolean loop = false;
        // Master
        public boolean normalize = true;
        public double fadeInSec = 0;
        public double fadeOutSec = 0;
        public double glue = 0;
        public boolean limiter = false;
        public boolean loudness = false;
        public double targetLufs = -8.5;
        public double masterEqLowDb = 0;
        public double masterEqMidDb = 0;
        public double masterEqHighDb = 0;
        public double bpm = 120;
        public String videoStyle = "waveform";
        // 歌ってみたフロー (v2.13.0): step/lyrics/style/character.
        public int flowStep = 0;
        public String flowLyrics = "";
        /** Synced-lyrics LRC as imported (v2.15.0), "" when none. */
        public String flowLyricsSyncedLrc = "";
        public String flowLyricsSource = "";
        public String flowLyricsTrack = "";
        public String flowLyricsArtist = "";
        public boolean flowPitchOn = true;
        public boolean flowHarmonyOn = true;
        public boolean flowFinished = false;
        public String flowBgMode = "theme";
        public String flowBgImageFile = "";
        public double flowSubtitleOffsetSec = 0;
        public boolean flowSimpleMode = true;
        public double flowPitchStrength = 0.45;
        public boolean flowCharacterOn = true;
        public String flowCharacterFile = "";
        public final List<String> flowMouthFiles = new ArrayList<>();
        public String flowCharacterMask = "none";
        public String flowCharacterPosition = "center";
        public double flowCharacterScale = 1.0;
        public double flowCharacterOffsetX = 0;
        public double flowCharacterOffsetY = 0;
        public boolean flowCharacterShadow = true;
        public boolean flowCharacterOutline = false;
        public boolean flowLipSyncOn = true;
        public boolean flowSwayOn = true;
        // YouTubeカラオケ選択（v2.14.0）。旧プロジェクトには無い。
        public String flowYtVideoId = "";
        public String flowYtTitle = "";
        public String flowYtChannel = "";
        public int flowYtOffsetMs = 0;
        public final List<TrackData> tracks = new ArrayList<>();

        /** Timeline length in frames (longest track end), for the library list. */
        public long durationFrames(int sampleRate) {
            long max = 0;
            for (TrackData t : tracks) {
                long end = Math.round(t.offsetMs * (double) sampleRate / 1000.0) + t.frames;
                if (end > max) max = end;
            }
            return Math.max(0, max);
        }
    }

    /** One track's settings; {@code file} is a plain name inside the project dir. */
    public static final class TrackData {
        public String file = "";
        public String name = "";
        public long frames = 0;
        public double gainDb = 0;
        public double pan = 0;
        public int offsetMs = 0;
        public double eqLowDb = 0;
        public double eqMidDb = 0;
        public double eqHighDb = 0;
        public double comp = 0;
        public double reverb = 0;
        public String role = "vocal";
        public double deess = 0;
        public double saturation = 0;
        public double doubler = 0;
        public double delay = 0;
        public boolean mute = false;
        public boolean solo = false;
        /** Automation lanes, Automation.encode form ("" = none). */
        public String automation = "";
        /** Comp regions, Takes.encodeRegions form ("" = none). */
        public String compRegions = "";
        /** Alternate take WAV file names inside the project dir. */
        public final List<String> takeFiles = new ArrayList<>();
        public final List<String> takeNames = new ArrayList<>();
    }

    /** Library list entry: metadata plus on-disk size. */
    public static final class ProjectInfo {
        public final ProjectData data;
        public final File dir;
        public final long sizeBytes;

        ProjectInfo(ProjectData data, File dir, long sizeBytes) {
            this.data = data;
            this.dir = dir;
            this.sizeBytes = sizeBytes;
        }
    }

    // ------------------------------------------------------------ ids/names

    /** Filesystem-safe unique-ish id, e.g. p20261221_183045_123. */
    public static String newId(long nowMs) {
        java.text.SimpleDateFormat fmt =
                new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
        return "p" + fmt.format(new java.util.Date(nowMs)) + "_" + (nowMs % 1000);
    }

    /** Keep only [A-Za-z0-9._-]; anything else becomes '_'. Never empty, never "..". */
    public static String sanitizeId(String id) {
        if (id == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            sb.append(ok ? c : '_');
        }
        String out = sb.toString();
        while (out.startsWith(".") || out.startsWith("_")) out = out.substring(1);
        return out;
    }

    /** Plain file name only (strips any directory part), or "" if unusable. */
    public static String sanitizeFileName(String name) {
        if (name == null) return "";
        String base = name.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        base = sanitizeId(base);
        if (base.isEmpty() || base.equals(".") || base.equals("..")) return "";
        return base;
    }

    public static File projectDir(File projectsRoot, String id) {
        return new File(projectsRoot, sanitizeId(id));
    }

    // ------------------------------------------------------------- metadata

    public static String toJson(ProjectData d) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        field(sb, "version", FORMAT_VERSION, true);
        field(sb, "id", d.id, false);
        field(sb, "name", d.name, false);
        field(sb, "createdAtMs", d.createdAtMs, false);
        field(sb, "updatedAtMs", d.updatedAtMs, false);
        field(sb, "title", d.title, false);
        field(sb, "trimStartPermille", d.trimStartPermille, false);
        field(sb, "trimEndPermille", d.trimEndPermille, false);
        field(sb, "themeIndex", d.themeIndex, false);
        field(sb, "baseIndex", d.baseIndex, false);
        field(sb, "accentIndex", d.accentIndex, false);
        field(sb, "aspectId", d.aspectId, false);
        field(sb, "audioFormatId", d.audioFormatId, false);
        field(sb, "videoFormatId", d.videoFormatId, false);
        field(sb, "countIn", d.countIn, false);
        field(sb, "bgEffect", d.bgEffect, false);
        field(sb, "loop", d.loop, false);
        field(sb, "normalize", d.normalize, false);
        field(sb, "fadeInSec", d.fadeInSec, false);
        field(sb, "fadeOutSec", d.fadeOutSec, false);
        field(sb, "glue", d.glue, false);
        field(sb, "limiter", d.limiter, false);
        field(sb, "loudness", d.loudness, false);
        field(sb, "targetLufs", d.targetLufs, false);
        field(sb, "masterEqLowDb", d.masterEqLowDb, false);
        field(sb, "masterEqMidDb", d.masterEqMidDb, false);
        field(sb, "masterEqHighDb", d.masterEqHighDb, false);
        field(sb, "bpm", d.bpm, false);
        field(sb, "videoStyle", d.videoStyle, false);
        field(sb, "flowStep", d.flowStep, false);
        field(sb, "flowLyrics", d.flowLyrics, false);
        field(sb, "flowLyricsSyncedLrc", d.flowLyricsSyncedLrc, false);
        field(sb, "flowLyricsSource", d.flowLyricsSource, false);
        field(sb, "flowLyricsTrack", d.flowLyricsTrack, false);
        field(sb, "flowLyricsArtist", d.flowLyricsArtist, false);
        field(sb, "flowPitchOn", d.flowPitchOn, false);
        field(sb, "flowHarmonyOn", d.flowHarmonyOn, false);
        field(sb, "flowFinished", d.flowFinished, false);
        field(sb, "flowBgMode", d.flowBgMode, false);
        field(sb, "flowBgImageFile", d.flowBgImageFile, false);
        field(sb, "flowSubtitleOffsetSec", d.flowSubtitleOffsetSec, false);
        field(sb, "flowSimpleMode", d.flowSimpleMode, false);
        field(sb, "flowPitchStrength", d.flowPitchStrength, false);
        field(sb, "flowCharacterOn", d.flowCharacterOn, false);
        field(sb, "flowCharacterFile", d.flowCharacterFile, false);
        sb.append(",\n  \"flowMouthFiles\": [");
        for (int i = 0; i < d.flowMouthFiles.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(quote(d.flowMouthFiles.get(i)));
        }
        sb.append("]");
        field(sb, "flowCharacterMask", d.flowCharacterMask, false);
        field(sb, "flowCharacterPosition", d.flowCharacterPosition, false);
        field(sb, "flowCharacterScale", d.flowCharacterScale, false);
        field(sb, "flowCharacterOffsetX", d.flowCharacterOffsetX, false);
        field(sb, "flowCharacterOffsetY", d.flowCharacterOffsetY, false);
        field(sb, "flowCharacterShadow", d.flowCharacterShadow, false);
        field(sb, "flowCharacterOutline", d.flowCharacterOutline, false);
        field(sb, "flowLipSyncOn", d.flowLipSyncOn, false);
        field(sb, "flowSwayOn", d.flowSwayOn, false);
        field(sb, "flowYtVideoId", d.flowYtVideoId, false);
        field(sb, "flowYtTitle", d.flowYtTitle, false);
        field(sb, "flowYtChannel", d.flowYtChannel, false);
        field(sb, "flowYtOffsetMs", d.flowYtOffsetMs, false);
        sb.append(",\n  \"tracks\": [");
        for (int i = 0; i < d.tracks.size(); i++) {
            TrackData t = d.tracks.get(i);
            if (i > 0) sb.append(",");
            sb.append("\n    {");
            StringBuilder tb = new StringBuilder();
            field(tb, "file", t.file, true);
            field(tb, "name", t.name, false);
            field(tb, "frames", t.frames, false);
            field(tb, "gainDb", t.gainDb, false);
            field(tb, "pan", t.pan, false);
            field(tb, "offsetMs", t.offsetMs, false);
            field(tb, "eqLowDb", t.eqLowDb, false);
            field(tb, "eqMidDb", t.eqMidDb, false);
            field(tb, "eqHighDb", t.eqHighDb, false);
            field(tb, "comp", t.comp, false);
            field(tb, "reverb", t.reverb, false);
            field(tb, "role", t.role, false);
            field(tb, "deess", t.deess, false);
            field(tb, "saturation", t.saturation, false);
            field(tb, "doubler", t.doubler, false);
            field(tb, "delay", t.delay, false);
            field(tb, "mute", t.mute, false);
            field(tb, "solo", t.solo, false);
            field(tb, "automation", t.automation, false);
            field(tb, "compRegions", t.compRegions, false);
            tb.append(",\n    \"takeFiles\": [");
            for (int j = 0; j < t.takeFiles.size(); j++) {
                if (j > 0) tb.append(", ");
                tb.append(quote(t.takeFiles.get(j)));
            }
            tb.append("]");
            tb.append(",\n    \"takeNames\": [");
            for (int j = 0; j < t.takeNames.size(); j++) {
                if (j > 0) tb.append(", ");
                tb.append(quote(t.takeNames.get(j)));
            }
            tb.append("]");
            sb.append(tb).append("}");
        }
        if (!d.tracks.isEmpty()) sb.append("\n  ");
        sb.append("]\n}\n");
        return sb.toString();
    }

    private static void field(StringBuilder sb, String key, String value, boolean first) {
        if (!first) sb.append(",\n  ");
        else sb.append("\n  ");
        sb.append('"').append(key).append("\": ").append(quote(value == null ? "" : value));
    }

    private static void field(StringBuilder sb, String key, long value, boolean first) {
        if (!first) sb.append(",\n  ");
        else sb.append("\n  ");
        sb.append('"').append(key).append("\": ").append(value);
    }

    private static void field(StringBuilder sb, String key, double value, boolean first) {
        if (!first) sb.append(",\n  ");
        else sb.append("\n  ");
        double v = (Double.isNaN(value) || Double.isInfinite(value)) ? 0 : value;
        sb.append('"').append(key).append("\": ")
                .append(String.format(Locale.US, "%.6f", v));
    }

    private static void field(StringBuilder sb, String key, boolean value, boolean first) {
        if (!first) sb.append(",\n  ");
        else sb.append("\n  ");
        sb.append('"').append(key).append("\": ").append(value);
    }

    public static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    /**
     * Parse metadata. Any corruption yields defaults for the affected
     * fields; this method never throws and never returns null.
     */
    public static ProjectData fromJson(String json) {
        ProjectData d = new ProjectData();
        Object root;
        try {
            root = new JsonParser(json == null ? "" : json).parse();
        } catch (Exception e) {
            return d;
        }
        if (!(root instanceof Map)) return d;
        Map<?, ?> m = (Map<?, ?>) root;
        d.id = sanitizeId(str(m, "id", ""));
        d.name = str(m, "name", "");
        d.createdAtMs = lng(m, "createdAtMs", 0);
        d.updatedAtMs = lng(m, "updatedAtMs", 0);
        d.title = str(m, "title", "");
        d.trimStartPermille = clampInt((int) lng(m, "trimStartPermille", 0), 0, 1000);
        d.trimEndPermille = clampInt((int) lng(m, "trimEndPermille", 1000), 0, 1000);
        if (d.trimEndPermille < d.trimStartPermille) {
            int tmp = d.trimStartPermille;
            d.trimStartPermille = d.trimEndPermille;
            d.trimEndPermille = tmp;
        }
        d.themeIndex = clampInt((int) lng(m, "themeIndex", 0), 0, 64);
        if (m.containsKey("baseIndex") || m.containsKey("accentIndex")) {
            d.baseIndex = Themes.clampBase(
                    (int) lng(m, "baseIndex", 0));
            d.accentIndex = Themes.clampAccent(
                    (int) lng(m, "accentIndex", 0));
            d.themeIndex = Themes.legacyIndexFor(
                    d.baseIndex, d.accentIndex);
        } else {
            // Pre-v2.15.0 project: migrate the fixed colorway.
            d.baseIndex = Themes.legacyBase(d.themeIndex);
            d.accentIndex = Themes.legacyAccent(d.themeIndex);
        }
        d.aspectId = (int) lng(m, "aspectId", 100);
        d.audioFormatId = str(m, "audioFormatId", "wav");
        d.videoFormatId = str(m, "videoFormatId", "mp4");
        d.countIn = bool(m, "countIn", true);
        d.bgEffect = bool(m, "bgEffect", false);
        d.loop = bool(m, "loop", false);
        d.normalize = bool(m, "normalize", true);
        d.fadeInSec = clampDbl(dbl(m, "fadeInSec", 0), 0, 30);
        d.fadeOutSec = clampDbl(dbl(m, "fadeOutSec", 0), 0, 30);
        d.glue = clampDbl(dbl(m, "glue", 0), 0, 1);
        d.limiter = bool(m, "limiter", false);
        d.loudness = bool(m, "loudness", false);
        d.targetLufs = clampDbl(dbl(m, "targetLufs", -8.5), -24, -5);
        d.masterEqLowDb = clampDbl(dbl(m, "masterEqLowDb", 0), -12, 12);
        d.masterEqMidDb = clampDbl(dbl(m, "masterEqMidDb", 0), -12, 12);
        d.masterEqHighDb = clampDbl(dbl(m, "masterEqHighDb", 0), -12, 12);
        d.bpm = clampDbl(dbl(m, "bpm", 120), 20, 400);
        d.videoStyle = str(m, "videoStyle", "waveform");
        d.flowStep = clampInt((int) lng(m, "flowStep", 0), 0, 4);
        d.flowLyrics = str(m, "flowLyrics", "");
        d.flowLyricsSyncedLrc = capText(
                str(m, "flowLyricsSyncedLrc", ""), 500_000);
        d.flowLyricsSource = capText(str(m, "flowLyricsSource", ""), 32);
        d.flowLyricsTrack = capText(str(m, "flowLyricsTrack", ""), 300);
        d.flowLyricsArtist = capText(str(m, "flowLyricsArtist", ""), 300);
        d.flowPitchOn = bool(m, "flowPitchOn", true);
        d.flowHarmonyOn = bool(m, "flowHarmonyOn", true);
        d.flowFinished = bool(m, "flowFinished", false);
        d.flowBgMode = str(m, "flowBgMode", "theme");
        d.flowBgImageFile = sanitizeFileName(str(m, "flowBgImageFile", ""));
        d.flowSubtitleOffsetSec = clampDbl(
                dbl(m, "flowSubtitleOffsetSec", 0), -10, 10);
        d.flowCharacterOn = bool(m, "flowCharacterOn", true);
        d.flowCharacterFile = sanitizeFileName(
                str(m, "flowCharacterFile", ""));
        Object mouthFiles = m.get("flowMouthFiles");
        if (mouthFiles instanceof List) {
            for (Object fo : (List<?>) mouthFiles) {
                if (fo instanceof String) {
                    String f = sanitizeFileName((String) fo);
                    if (!f.isEmpty() && d.flowMouthFiles.size() < 4) {
                        d.flowMouthFiles.add(f);
                    }
                }
            }
        }
        d.flowCharacterMask = str(m, "flowCharacterMask", "none");
        d.flowCharacterPosition = str(m, "flowCharacterPosition", "center");
        d.flowCharacterScale = clampDbl(
                dbl(m, "flowCharacterScale", 1.0), 0.4, 1.6);
        d.flowCharacterOffsetX = clampDbl(
                dbl(m, "flowCharacterOffsetX", 0), -0.5, 0.5);
        d.flowCharacterOffsetY = clampDbl(
                dbl(m, "flowCharacterOffsetY", 0), -0.5, 0.5);
        d.flowCharacterShadow = bool(m, "flowCharacterShadow", true);
        d.flowCharacterOutline = bool(m, "flowCharacterOutline", false);
        d.flowLipSyncOn = bool(m, "flowLipSyncOn", true);
        d.flowSwayOn = bool(m, "flowSwayOn", true);
        String ytId = str(m, "flowYtVideoId", "");
        d.flowYtVideoId = YoutubeKaraoke.isValidVideoId(ytId) ? ytId : "";
        d.flowYtTitle = capText(str(m, "flowYtTitle", ""), 300);
        d.flowYtChannel = capText(str(m, "flowYtChannel", ""), 300);
        d.flowYtOffsetMs = YoutubeKaraoke.clampOffsetMs(
                (int) lng(m, "flowYtOffsetMs", 0));
        d.flowSimpleMode = bool(m, "flowSimpleMode", true);
        d.flowPitchStrength = clampDbl(
                dbl(m, "flowPitchStrength", 0.45), 0, 1);
        Object tracks = m.get("tracks");
        if (tracks instanceof List) {
            for (Object o : (List<?>) tracks) {
                if (!(o instanceof Map)) continue;
                Map<?, ?> tm = (Map<?, ?>) o;
                TrackData t = new TrackData();
                t.file = sanitizeFileName(str(tm, "file", ""));
                if (t.file.isEmpty()) continue;
                t.name = str(tm, "name", "");
                t.frames = Math.max(0, lng(tm, "frames", 0));
                t.gainDb = clampDbl(dbl(tm, "gainDb", 0), -60, 24);
                t.pan = clampDbl(dbl(tm, "pan", 0), -1, 1);
                t.offsetMs = clampInt((int) lng(tm, "offsetMs", 0), -60_000, 60_000);
                t.eqLowDb = clampDbl(dbl(tm, "eqLowDb", 0), -24, 24);
                t.eqMidDb = clampDbl(dbl(tm, "eqMidDb", 0), -24, 24);
                t.eqHighDb = clampDbl(dbl(tm, "eqHighDb", 0), -24, 24);
                t.comp = clampDbl(dbl(tm, "comp", 0), 0, 1);
                t.reverb = clampDbl(dbl(tm, "reverb", 0), 0, 1);
                t.role = str(tm, "role", "vocal");
                t.deess = clampDbl(dbl(tm, "deess", 0), 0, 1);
                t.saturation = clampDbl(dbl(tm, "saturation", 0), 0, 1);
                t.doubler = clampDbl(dbl(tm, "doubler", 0), 0, 1);
                t.delay = clampDbl(dbl(tm, "delay", 0), 0, 1);
                t.mute = bool(tm, "mute", false);
                t.solo = bool(tm, "solo", false);
                t.automation = str(tm, "automation", "");
                t.compRegions = str(tm, "compRegions", "");
                Object takeFiles = tm.get("takeFiles");
                if (takeFiles instanceof List) {
                    for (Object fo : (List<?>) takeFiles) {
                        if (fo instanceof String) {
                            String f = sanitizeFileName((String) fo);
                            if (!f.isEmpty()) t.takeFiles.add(f);
                        }
                    }
                }
                Object takeNames = tm.get("takeNames");
                if (takeNames instanceof List) {
                    for (Object no : (List<?>) takeNames) {
                        t.takeNames.add(no instanceof String ? (String) no : "");
                    }
                }
                d.tracks.add(t);
            }
        }
        return d;
    }

    private static String str(Map<?, ?> m, String key, String def) {
        Object v = m.get(key);
        return v instanceof String ? (String) v : def;
    }

    private static long lng(Map<?, ?> m, String key, long def) {
        Object v = m.get(key);
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) {
            try { return Long.parseLong(((String) v).trim()); } catch (Exception e) { return def; }
        }
        return def;
    }

    private static double dbl(Map<?, ?> m, String key, double def) {
        Object v = m.get(key);
        double out = def;
        if (v instanceof Number) out = ((Number) v).doubleValue();
        else if (v instanceof String) {
            try { out = Double.parseDouble(((String) v).trim()); } catch (Exception e) { out = def; }
        }
        return (Double.isNaN(out) || Double.isInfinite(out)) ? def : out;
    }

    private static boolean bool(Map<?, ?> m, String key, boolean def) {
        Object v = m.get(key);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof String) return Boolean.parseBoolean((String) v);
        if (v instanceof Number) return ((Number) v).doubleValue() != 0;
        return def;
    }

    private static String capText(String v, int max) {
        if (v == null) return "";
        return v.length() <= max ? v : v.substring(0, max);
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static double clampDbl(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ------------------------------------------------------------ file ops

    /** Write metadata atomically (temp file + rename). Creates the dir. */
    public static void writeMeta(File dir, ProjectData data) throws IOException {
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("cannot create " + dir);
        }
        File tmp = new File(dir, META_FILE + ".tmp");
        File dst = new File(dir, META_FILE);
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(tmp))) {
            out.write(toJson(data).getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(dst)) {
            // Some filesystems refuse rename-over; fall back to copy.
            copyFile(tmp, dst);
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    /** Read metadata; missing/corrupt file yields defaults (id/name from dir). */
    public static ProjectData readMeta(File dir) {
        ProjectData d = new ProjectData();
        File meta = new File(dir, META_FILE);
        if (meta.isFile()) {
            try {
                byte[] bytes = readAll(meta, 4 * 1024 * 1024);
                d = fromJson(new String(bytes, StandardCharsets.UTF_8));
            } catch (Exception ignored) {
                d = new ProjectData();
            }
        }
        if (d.id.isEmpty()) d.id = sanitizeId(dir.getName());
        if (d.name.isEmpty()) d.name = dir.getName();
        if (d.updatedAtMs <= 0) d.updatedAtMs = dir.lastModified();
        if (d.createdAtMs <= 0) d.createdAtMs = d.updatedAtMs;
        return d;
    }

    private static byte[] readAll(File file, int maxBytes) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > maxBytes) break;
            }
            return bos.toByteArray();
        }
    }

    /** All projects under root, newest first (or by name when byName). */
    public static List<ProjectInfo> listProjects(File projectsRoot, boolean byName) {
        List<ProjectInfo> out = new ArrayList<>();
        File[] dirs = projectsRoot == null ? null : projectsRoot.listFiles();
        if (dirs != null) {
            for (File dir : dirs) {
                if (!dir.isDirectory()) continue;
                if (!new File(dir, META_FILE).isFile()) continue;
                out.add(new ProjectInfo(readMeta(dir), dir, dirSize(dir)));
            }
        }
        sortProjects(out, byName);
        return out;
    }

    public static void sortProjects(List<ProjectInfo> list, boolean byName) {
        Comparator<ProjectInfo> cmp;
        if (byName) {
            cmp = Comparator.comparing((ProjectInfo p) -> p.data.name.toLowerCase(Locale.ROOT))
                    .thenComparing(p -> -p.data.updatedAtMs);
        } else {
            cmp = Comparator.comparingLong((ProjectInfo p) -> -p.data.updatedAtMs)
                    .thenComparing(p -> p.data.name.toLowerCase(Locale.ROOT));
        }
        list.sort(cmp);
    }

    /** Filter by case-insensitive substring of name/title; empty query = all. */
    public static List<ProjectInfo> filterProjects(List<ProjectInfo> list, String query) {
        if (query == null || query.trim().isEmpty()) return new ArrayList<>(list);
        String q = query.trim().toLowerCase(Locale.ROOT);
        List<ProjectInfo> out = new ArrayList<>();
        for (ProjectInfo p : list) {
            if (p.data.name.toLowerCase(Locale.ROOT).contains(q)
                    || p.data.title.toLowerCase(Locale.ROOT).contains(q)) {
                out.add(p);
            }
        }
        return out;
    }

    public static long dirSize(File dir) {
        if (dir == null || !dir.exists()) return 0;
        if (dir.isFile()) return dir.length();
        long total = 0;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) total += dirSize(f);
        }
        return total;
    }

    /** Delete a project directory recursively. Returns true if fully gone. */
    public static boolean deleteProject(File dir) {
        if (dir == null || !dir.exists()) return true;
        boolean ok = true;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) ok &= deleteProject(f);
                else ok &= f.delete();
            }
        }
        ok &= dir.delete();
        return ok;
    }

    /**
     * Copy a project to a new id with a new name. Returns the new data,
     * or null on failure (partial copy is cleaned up).
     */
    public static ProjectData duplicateProject(File projectsRoot, String srcId,
                                               String newId, String newName, long nowMs) {
        File src = projectDir(projectsRoot, srcId);
        File dst = projectDir(projectsRoot, newId);
        if (!src.isDirectory() || dst.exists()) return null;
        try {
            if (!dst.mkdirs()) return null;
            ProjectData data = readMeta(src);
            for (TrackData t : data.tracks) {
                File from = new File(src, t.file);
                if (from.isFile()) copyFile(from, new File(dst, t.file));
                for (String takeFile : t.takeFiles) {
                    File takeFrom = new File(src, takeFile);
                    if (takeFrom.isFile()) {
                        copyFile(takeFrom, new File(dst, takeFile));
                    }
                }
            }
            for (String img : new String[]{data.flowBgImageFile,
                    data.flowCharacterFile}) {
                if (img != null && !img.isEmpty()) {
                    File from = new File(src, img);
                    if (from.isFile()) copyFile(from, new File(dst, img));
                }
            }
            for (String img : data.flowMouthFiles) {
                File from = new File(src, img);
                if (from.isFile()) copyFile(from, new File(dst, img));
            }
            data.id = sanitizeId(newId);
            data.name = newName;
            data.createdAtMs = nowMs;
            data.updatedAtMs = nowMs;
            writeMeta(dst, data);
            return data;
        } catch (IOException e) {
            deleteProject(dst);
            return null;
        }
    }

    /** Rename in metadata only. Returns false if the project is missing. */
    public static boolean renameProject(File projectsRoot, String id,
                                        String newName, long nowMs) {
        File dir = projectDir(projectsRoot, id);
        if (!dir.isDirectory()) return false;
        try {
            ProjectData data = readMeta(dir);
            data.name = newName;
            data.updatedAtMs = nowMs;
            writeMeta(dir, data);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public static void copyFile(File from, File to) throws IOException {
        File parent = to.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (InputStream in = new BufferedInputStream(new FileInputStream(from));
             OutputStream out = new BufferedOutputStream(new FileOutputStream(to))) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /** Human-readable byte size, e.g. 512 B / 12.3 KB / 4.5 MB. */
    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB"};
        double v = bytes;
        int u = -1;
        while (v >= 1024 && u < units.length - 1) {
            v /= 1024;
            u++;
        }
        return String.format(Locale.US, "%.1f %s", v, units[u]);
    }

    // ------------------------------------------------------------------ WAV

    /** Mono PCM16 WAV. */
    public static void writeWavMono(File file, short[] pcm, int sampleRate)
            throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        int dataSize = pcm.length * 2;
        try (BufferedOutputStream out = new BufferedOutputStream(
                new FileOutputStream(file))) {
            writeAscii(out, "RIFF");
            writeIntLE(out, 36 + dataSize);
            writeAscii(out, "WAVE");
            writeAscii(out, "fmt ");
            writeIntLE(out, 16);
            writeShortLE(out, 1);           // PCM
            writeShortLE(out, 1);           // mono
            writeIntLE(out, sampleRate);
            writeIntLE(out, sampleRate * 2);
            writeShortLE(out, 2);
            writeShortLE(out, 16);
            writeAscii(out, "data");
            writeIntLE(out, dataSize);
            byte[] buffer = new byte[8192];
            int pos = 0;
            for (short s : pcm) {
                buffer[pos++] = (byte) (s & 0xff);
                buffer[pos++] = (byte) ((s >> 8) & 0xff);
                if (pos == buffer.length) {
                    out.write(buffer);
                    pos = 0;
                }
            }
            if (pos > 0) out.write(buffer, 0, pos);
        }
    }

    /**
     * Read a PCM16 WAV (mono, or stereo downmixed to mono). Tolerates
     * extra RIFF chunks. Returns null on anything unrecognised instead
     * of throwing, so one bad track file cannot crash project loading.
     * Sample rate is not resampled: callers only store their own rate.
     */
    public static short[] readWavMono(File file) {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] header = readExactly(in, 12);
            if (header == null || !"RIFF".equals(ascii(header, 0, 4))
                    || !"WAVE".equals(ascii(header, 8, 4))) {
                return null;
            }
            int channels = 1;
            int bitsPerSample = 16;
            int audioFormat = 1;
            while (true) {
                byte[] chunkHead = readExactly(in, 8);
                if (chunkHead == null) return null;
                String chunkId = ascii(chunkHead, 0, 4);
                long chunkSize = intLE(chunkHead, 4) & 0xffffffffL;
                if ("fmt ".equals(chunkId)) {
                    byte[] fmt = readExactly(in, (int) Math.min(chunkSize, 64));
                    if (fmt == null || fmt.length < 16) return null;
                    audioFormat = shortLE(fmt, 0);
                    channels = Math.max(1, shortLE(fmt, 2));
                    bitsPerSample = shortLE(fmt, 14);
                    skipFully(in, chunkSize - fmt.length + (chunkSize % 2));
                } else if ("data".equals(chunkId)) {
                    if (audioFormat != 1 || bitsPerSample != 16) return null;
                    long frames = chunkSize / (2L * channels);
                    if (frames > Integer.MAX_VALUE / 2) return null;
                    short[] out = new short[(int) frames];
                    byte[] buf = new byte[8192];
                    long remaining = frames * 2L * channels;
                    int frame = 0;
                    int acc = 0;
                    int accCount = 0;
                    while (remaining > 0) {
                        int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
                        if (n <= 0) break;
                        remaining -= n;
                        for (int i = 0; i + 1 < n; i += 2) {
                            int sample = (short) ((buf[i] & 0xff) | (buf[i + 1] << 8));
                            acc += sample;
                            if (++accCount == channels) {
                                out[frame++] = (short) (acc / channels);
                                acc = 0;
                                accCount = 0;
                            }
                        }
                    }
                    if (frame < out.length) {
                        short[] trimmed = new short[frame];
                        System.arraycopy(out, 0, trimmed, 0, frame);
                        return trimmed;
                    }
                    return out;
                } else {
                    skipFully(in, chunkSize + (chunkSize % 2));
                }
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] readExactly(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int pos = 0;
        while (pos < n) {
            int read = in.read(buf, pos, n - pos);
            if (read <= 0) return null;
            pos += read;
        }
        return buf;
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        long left = n;
        while (left > 0) {
            long skipped = in.skip(left);
            if (skipped <= 0) {
                if (in.read() < 0) return;
                skipped = 1;
            }
            left -= skipped;
        }
    }

    private static String ascii(byte[] b, int off, int len) {
        return new String(b, off, len, StandardCharsets.US_ASCII);
    }

    private static int intLE(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8)
                | ((b[off + 2] & 0xff) << 16) | ((b[off + 3] & 0xff) << 24);
    }

    private static int shortLE(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8);
    }

    private static void writeAscii(OutputStream out, String text) throws IOException {
        for (int i = 0; i < text.length(); i++) out.write(text.charAt(i));
    }

    private static void writeIntLE(OutputStream out, int value) throws IOException {
        out.write(value & 0xff);
        out.write((value >> 8) & 0xff);
        out.write((value >> 16) & 0xff);
        out.write((value >> 24) & 0xff);
    }

    private static void writeShortLE(OutputStream out, int value) throws IOException {
        out.write(value & 0xff);
        out.write((value >> 8) & 0xff);
    }

    // ----------------------------------------------------------- JSON parser

    /**
     * Minimal tolerant JSON parser: objects, arrays, strings (with
     * escapes incl. \\uXXXX), numbers, true/false/null. Throws
     * IllegalArgumentException on malformed input; callers catch it.
     */
    public static final class JsonParser {
        private final String s;
        private int pos;

        public JsonParser(String s) { this.s = s; }

        public Object parse() {
            Object v = value();
            skipWs();
            if (pos != s.length()) throw new IllegalArgumentException("trailing data");
            return v;
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }

        private Object value() {
            skipWs();
            if (pos >= s.length()) throw new IllegalArgumentException("unexpected end");
            char c = s.charAt(pos);
            switch (c) {
                case '{': return object();
                case '[': return array();
                case '"': return string();
                case 't': expect("true"); return Boolean.TRUE;
                case 'f': expect("false"); return Boolean.FALSE;
                case 'n': expect("null"); return null;
                default: return number();
            }
        }

        private void expect(String literal) {
            if (!s.startsWith(literal, pos)) {
                throw new IllegalArgumentException("bad literal at " + pos);
            }
            pos += literal.length();
        }

        private Map<String, Object> object() {
            Map<String, Object> map = new LinkedHashMap<>();
            pos++; // {
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return map; }
            while (true) {
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != '"') {
                    throw new IllegalArgumentException("expected key at " + pos);
                }
                String key = string();
                skipWs();
                if (pos >= s.length() || s.charAt(pos) != ':') {
                    throw new IllegalArgumentException("expected ':' at " + pos);
                }
                pos++;
                map.put(key, value());
                skipWs();
                if (pos >= s.length()) throw new IllegalArgumentException("unterminated object");
                char c = s.charAt(pos++);
                if (c == '}') return map;
                if (c != ',') throw new IllegalArgumentException("expected ',' at " + (pos - 1));
            }
        }

        private List<Object> array() {
            List<Object> list = new ArrayList<>();
            pos++; // [
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return list; }
            while (true) {
                list.add(value());
                skipWs();
                if (pos >= s.length()) throw new IllegalArgumentException("unterminated array");
                char c = s.charAt(pos++);
                if (c == ']') return list;
                if (c != ',') throw new IllegalArgumentException("expected ',' at " + (pos - 1));
            }
        }

        private String string() {
            StringBuilder sb = new StringBuilder();
            pos++; // opening quote
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) break;
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length()) {
                                throw new IllegalArgumentException("bad \\u escape");
                            }
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("bad escape \\" + e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Number number() {
            int start = pos;
            if (pos < s.length() && s.charAt(pos) == '-') pos++;
            boolean dot = false;
            boolean exp = false;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c >= '0' && c <= '9') pos++;
                else if (c == '.' && !dot && !exp) { dot = true; pos++; }
                else if ((c == 'e' || c == 'E') && !exp) {
                    exp = true;
                    pos++;
                    if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                } else break;
            }
            if (start == pos) throw new IllegalArgumentException("bad value at " + pos);
            String text = s.substring(start, pos);
            try {
                if (!dot && !exp) return Long.parseLong(text);
            } catch (NumberFormatException ignored) {
                // fall through to double
            }
            return Double.parseDouble(text);
        }
    }
}
