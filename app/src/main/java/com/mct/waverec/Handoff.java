package com.mct.waverec;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Handoff project format v1 (utAIte WR-25 &lt;-&gt; HanautAI), see
 * PROJECT-FORMAT.md. Pure Java parser/writer, separated from Android
 * so it is unit-tested on the desktop JVM.
 *
 * <p>Rules: {@code format} must be "utaite-handoff" or the file is
 * rejected; unknown fields are ignored and missing fields default
 * (forward compatible); zip entries with ".." are rejected.
 */
public final class Handoff {

    private Handoff() {}

    public static final String FORMAT = "utaite-handoff";
    public static final int VERSION = 1;
    public static final String SOURCE_APP = "utaite-wr25";

    public static final class HandoffException extends IOException {
        public HandoffException(String message) { super(message); }
    }

    public static final class BlobData {
        public double startSec;
        public double endSec;
        public double rawMidi;
        public double targetMidi;
        public double timingShiftSec;
        public double timingStretch = 1;
        public boolean muted;
    }

    public static final class TrackData {
        public String id = "";
        public String name = "";
        public String role = "vocal";
        public String file = "";
        public int offsetMs;
        public double gainDb;
        public double pan;
        public boolean mute;
        public boolean solo;
        public long trimStartMs;
        public Long trimEndMs;
        // fx (EQ in dB, the rest 0..1)
        public double eqLowDb, eqMidDb, eqHighDb;
        public double comp, deess, saturation, doubler, reverb, delay;
        // pitch edit summary
        public boolean pitchApplied;
        public int keyRoot;
        public String scale = "major";
        public double correction;
        public final List<BlobData> blobs = new ArrayList<>();
        // v1 extension fields (unknown to older readers: ignored there)
        public Automation.Lanes automation = new Automation.Lanes();
        public final List<Takes.Region> compRegions = new ArrayList<>();
        public int takeCount;
        /** Decoded audio (mono, project sample rate) after read. */
        public short[] pcm;
    }

    public static final class Project {
        public String title = "";
        public String sourceApp = SOURCE_APP;
        public String exportedAt = "";
        public int sampleRate = 48000;
        public double bpm = 120;
        // master
        public Double targetLufs = -8.5;
        public boolean limiter = true;
        public double glue;
        public double fadeInSec;
        public double fadeOutSec;
        public boolean normalize = true;
        public double masterEqLowDb, masterEqMidDb, masterEqHighDb;
        // export style (utAIte side; HanautAI may ignore)
        public String videoStyle = "waveform";
        public String aspect = "9:16";
        public final List<TrackData> tracks = new ArrayList<>();
    }

    // -------------------------------------------------------------- write

    public static void write(Project project, OutputStream out) throws IOException {
        ZipOutputStream zip = new ZipOutputStream(out);
        zip.putNextEntry(new ZipEntry("project.json"));
        zip.write(toJson(project).getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
        for (TrackData t : project.tracks) {
            String entry = t.file == null || t.file.isEmpty()
                    ? "tracks/" + t.id + ".wav" : t.file;
            zip.putNextEntry(new ZipEntry(entry));
            writeWav(zip, t.pcm == null ? new short[0] : t.pcm,
                    project.sampleRate, 1);
            zip.closeEntry();
        }
        zip.finish();
        zip.flush();
    }

    public static String toJson(Project p) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"format\": ").append(q(FORMAT)).append(",\n");
        sb.append("  \"version\": ").append(VERSION).append(",\n");
        sb.append("  \"title\": ").append(q(p.title)).append(",\n");
        sb.append("  \"sourceApp\": ").append(q(p.sourceApp)).append(",\n");
        sb.append("  \"exportedAt\": ").append(q(p.exportedAt)).append(",\n");
        sb.append("  \"sampleRate\": ").append(p.sampleRate).append(",\n");
        sb.append("  \"bpm\": ").append(num(p.bpm)).append(",\n");
        sb.append("  \"master\": {");
        sb.append("\"targetLufs\": ")
                .append(p.targetLufs == null ? "null" : num(p.targetLufs));
        sb.append(", \"limiter\": ").append(p.limiter);
        sb.append(", \"glue\": ").append(num(p.glue));
        sb.append(", \"fadeInSec\": ").append(num(p.fadeInSec));
        sb.append(", \"fadeOutSec\": ").append(num(p.fadeOutSec));
        sb.append(", \"normalize\": ").append(p.normalize);
        sb.append(", \"eqLowDb\": ").append(num(p.masterEqLowDb));
        sb.append(", \"eqMidDb\": ").append(num(p.masterEqMidDb));
        sb.append(", \"eqHighDb\": ").append(num(p.masterEqHighDb));
        sb.append("},\n");
        sb.append("  \"exportStyle\": {\"videoStyle\": ").append(q(p.videoStyle))
                .append(", \"aspect\": ").append(q(p.aspect)).append("},\n");
        sb.append("  \"tracks\": [");
        for (int i = 0; i < p.tracks.size(); i++) {
            TrackData t = p.tracks.get(i);
            if (i > 0) sb.append(",");
            sb.append("\n    {");
            sb.append("\"id\": ").append(q(t.id));
            sb.append(", \"name\": ").append(q(t.name));
            sb.append(", \"role\": ").append(q(t.role));
            sb.append(", \"file\": ").append(q(t.file));
            sb.append(", \"offsetMs\": ").append(t.offsetMs);
            sb.append(", \"gainDb\": ").append(num(t.gainDb));
            sb.append(", \"pan\": ").append(num(t.pan));
            sb.append(", \"mute\": ").append(t.mute);
            sb.append(", \"solo\": ").append(t.solo);
            sb.append(", \"trimStartMs\": ").append(t.trimStartMs);
            sb.append(", \"trimEndMs\": ")
                    .append(t.trimEndMs == null ? "null" : t.trimEndMs.toString());
            sb.append(", \"fx\": {");
            sb.append("\"eqLowDb\": ").append(num(t.eqLowDb));
            sb.append(", \"eqMidDb\": ").append(num(t.eqMidDb));
            sb.append(", \"eqHighDb\": ").append(num(t.eqHighDb));
            sb.append(", \"comp\": ").append(num(t.comp));
            sb.append(", \"deess\": ").append(num(t.deess));
            sb.append(", \"saturation\": ").append(num(t.saturation));
            sb.append(", \"doubler\": ").append(num(t.doubler));
            sb.append(", \"reverb\": ").append(num(t.reverb));
            sb.append(", \"delay\": ").append(num(t.delay));
            sb.append("}");
            sb.append(", \"pitchEdit\": {\"applied\": ").append(t.pitchApplied);
            sb.append(", \"keyRoot\": ").append(t.keyRoot);
            sb.append(", \"scale\": ").append(q(t.scale));
            sb.append(", \"correction\": ").append(num(t.correction));
            sb.append(", \"blobs\": [");
            for (int j = 0; j < t.blobs.size(); j++) {
                BlobData b = t.blobs.get(j);
                if (j > 0) sb.append(", ");
                sb.append("{\"startSec\": ").append(num(b.startSec));
                sb.append(", \"endSec\": ").append(num(b.endSec));
                sb.append(", \"rawMidi\": ").append(num(b.rawMidi));
                sb.append(", \"targetMidi\": ").append(num(b.targetMidi));
                sb.append(", \"timingShiftSec\": ").append(num(b.timingShiftSec));
                sb.append(", \"timingStretch\": ").append(num(b.timingStretch));
                sb.append(", \"muted\": ").append(b.muted).append("}");
            }
            sb.append("]}");
            if (t.automation != null && !t.automation.isEmpty()) {
                sb.append(", \"automation\": {");
                boolean first = true;
                for (Automation.Param param : Automation.Param.values()) {
                    List<Automation.Point> lane = t.automation.lane(param);
                    if (lane.isEmpty()) continue;
                    if (!first) sb.append(", ");
                    first = false;
                    sb.append(q(paramKey(param))).append(": [");
                    for (int j = 0; j < lane.size(); j++) {
                        if (j > 0) sb.append(", ");
                        sb.append("{\"timeSec\": ").append(num(lane.get(j).timeSec));
                        sb.append(", \"value\": ").append(num(lane.get(j).value));
                        sb.append("}");
                    }
                    sb.append("]");
                }
                sb.append("}");
            }
            if (!t.compRegions.isEmpty() || t.takeCount > 0) {
                sb.append(", \"takes\": {\"count\": ").append(t.takeCount);
                sb.append(", \"compRegions\": [");
                for (int j = 0; j < t.compRegions.size(); j++) {
                    Takes.Region r = t.compRegions.get(j);
                    if (j > 0) sb.append(", ");
                    sb.append("{\"startSec\": ").append(num(r.startSec));
                    sb.append(", \"endSec\": ").append(num(r.endSec));
                    sb.append(", \"takeIndex\": ").append(r.takeIndex).append("}");
                }
                sb.append("]}");
            }
            sb.append("}");
        }
        if (!p.tracks.isEmpty()) sb.append("\n  ");
        sb.append("]\n}\n");
        return sb.toString();
    }

    private static String paramKey(Automation.Param p) {
        switch (p) {
            case VOLUME_DB: return "volumeDb";
            case PAN: return "pan";
            case SEND_REVERB: return "sendReverb";
            default: return "sendDelay";
        }
    }

    private static String q(String s) {
        return ProjectStore.quote(s == null ? "" : s);
    }

    private static String num(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) v = 0;
        return String.format(Locale.US, "%.6f", v);
    }

    // --------------------------------------------------------------- read

    /**
     * Read a handoff zip. Track audio is decoded to mono at the
     * project sample rate (stereo is downmixed, other rates are
     * resampled linearly). Throws HandoffException on a format
     * mismatch or a path-traversal entry.
     */
    public static Project read(InputStream in) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        ZipInputStream zip = new ZipInputStream(in);
        ZipEntry entry;
        byte[] buf = new byte[16384];
        while ((entry = zip.getNextEntry()) != null) {
            String name = entry.getName();
            if (name.contains("..") || name.startsWith("/")
                    || name.startsWith("\\")) {
                throw new HandoffException("不正なエントリ名です: " + name);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            int n;
            while ((n = zip.read(buf)) > 0) bos.write(buf, 0, n);
            entries.put(name, bos.toByteArray());
        }
        byte[] jsonBytes = entries.get("project.json");
        if (jsonBytes == null) {
            throw new HandoffException("project.json がありません");
        }
        Project project = fromJson(new String(jsonBytes, StandardCharsets.UTF_8));
        for (TrackData t : project.tracks) {
            byte[] wav = entries.get(t.file);
            if (wav == null) {
                t.pcm = new short[0];
                continue;
            }
            WavData decoded = decodeWav(wav);
            t.pcm = toMonoAtRate(decoded, project.sampleRate);
            // Apply trim window if the sender set one.
            if (t.trimStartMs > 0 || t.trimEndMs != null) {
                int start = (int) Math.min(t.pcm.length,
                        t.trimStartMs * project.sampleRate / 1000);
                int end = t.trimEndMs == null ? t.pcm.length
                        : (int) Math.min(t.pcm.length,
                                t.trimEndMs * project.sampleRate / 1000);
                if (end > start) {
                    short[] trimmed = new short[end - start];
                    System.arraycopy(t.pcm, start, trimmed, 0, trimmed.length);
                    t.pcm = trimmed;
                    t.offsetMs += (int) t.trimStartMs;
                }
            }
        }
        return project;
    }

    public static Project fromJson(String json) throws HandoffException {
        Object root;
        try {
            root = new ProjectStore.JsonParser(json == null ? "" : json).parse();
        } catch (Exception e) {
            throw new HandoffException("project.json を読めませんでした");
        }
        if (!(root instanceof Map)) {
            throw new HandoffException("project.json の形式が不正です");
        }
        Map<?, ?> m = (Map<?, ?>) root;
        String format = str(m, "format", "");
        if (!FORMAT.equals(format)) {
            throw new HandoffException(
                    "受け渡し形式ではありません（format=" + format + "）");
        }
        Project p = new Project();
        p.title = str(m, "title", "");
        p.sourceApp = str(m, "sourceApp", "");
        p.exportedAt = str(m, "exportedAt", "");
        p.sampleRate = (int) clamp(lng(m, "sampleRate", 48000), 8000, 192000);
        p.bpm = clamp(dbl(m, "bpm", 120), 20, 400);
        Map<?, ?> master = map(m.get("master"));
        if (master != null) {
            Object tl = master.get("targetLufs");
            p.targetLufs = tl instanceof Number
                    ? clamp(((Number) tl).doubleValue(), -40, 0) : null;
            p.limiter = bool(master, "limiter", true);
            p.glue = clamp(dbl(master, "glue", 0), 0, 1);
            p.fadeInSec = clamp(dbl(master, "fadeInSec", 0), 0, 30);
            p.fadeOutSec = clamp(dbl(master, "fadeOutSec", 0), 0, 30);
            p.normalize = bool(master, "normalize", true);
            p.masterEqLowDb = clamp(dbl(master, "eqLowDb", 0), -12, 12);
            p.masterEqMidDb = clamp(dbl(master, "eqMidDb", 0), -12, 12);
            p.masterEqHighDb = clamp(dbl(master, "eqHighDb", 0), -12, 12);
        }
        Map<?, ?> style = map(m.get("exportStyle"));
        if (style != null) {
            p.videoStyle = str(style, "videoStyle", "waveform");
            p.aspect = str(style, "aspect", "9:16");
        }
        Object tracks = m.get("tracks");
        if (tracks instanceof List) {
            int autoId = 1;
            for (Object o : (List<?>) tracks) {
                Map<?, ?> tm = map(o);
                if (tm == null) continue;
                TrackData t = new TrackData();
                t.id = str(tm, "id", "t" + autoId);
                autoId++;
                t.name = str(tm, "name", "");
                String role = str(tm, "role", "vocal");
                t.role = isKnownRole(role) ? role : "vocal";
                t.file = str(tm, "file", "tracks/" + t.id + ".wav");
                if (t.file.contains("..")) {
                    throw new HandoffException("不正なトラックパスです: " + t.file);
                }
                t.offsetMs = (int) clamp(lng(tm, "offsetMs", 0), -60000, 600000);
                t.gainDb = clamp(dbl(tm, "gainDb", 0), -60, 24);
                t.pan = clamp(dbl(tm, "pan", 0), -1, 1);
                t.mute = bool(tm, "mute", false);
                t.solo = bool(tm, "solo", false);
                t.trimStartMs = Math.max(0, lng(tm, "trimStartMs", 0));
                Object te = tm.get("trimEndMs");
                t.trimEndMs = te instanceof Number
                        ? Math.max(0, ((Number) te).longValue()) : null;
                Map<?, ?> fx = map(tm.get("fx"));
                if (fx != null) {
                    t.eqLowDb = clamp(dbl(fx, "eqLowDb", 0), -24, 24);
                    t.eqMidDb = clamp(dbl(fx, "eqMidDb", 0), -24, 24);
                    t.eqHighDb = clamp(dbl(fx, "eqHighDb", 0), -24, 24);
                    t.comp = clamp(dbl(fx, "comp", 0), 0, 1);
                    t.deess = clamp(dbl(fx, "deess", 0), 0, 1);
                    t.saturation = clamp(dbl(fx, "saturation", 0), 0, 1);
                    t.doubler = clamp(dbl(fx, "doubler", 0), 0, 1);
                    t.reverb = clamp(dbl(fx, "reverb", 0), 0, 1);
                    t.delay = clamp(dbl(fx, "delay", 0), 0, 1);
                }
                Map<?, ?> pitch = map(tm.get("pitchEdit"));
                if (pitch != null) {
                    t.pitchApplied = bool(pitch, "applied", false);
                    t.keyRoot = (int) clamp(lng(pitch, "keyRoot", 0), 0, 11);
                    t.scale = str(pitch, "scale", "major");
                    t.correction = clamp(dbl(pitch, "correction", 0), 0, 1);
                    Object blobs = pitch.get("blobs");
                    if (blobs instanceof List) {
                        for (Object bo : (List<?>) blobs) {
                            Map<?, ?> bm = map(bo);
                            if (bm == null) continue;
                            BlobData b = new BlobData();
                            b.startSec = Math.max(0, dbl(bm, "startSec", 0));
                            b.endSec = Math.max(b.startSec, dbl(bm, "endSec", 0));
                            b.rawMidi = dbl(bm, "rawMidi", 0);
                            b.targetMidi = dbl(bm, "targetMidi", b.rawMidi);
                            b.timingShiftSec = clamp(
                                    dbl(bm, "timingShiftSec", 0), -0.5, 0.5);
                            b.timingStretch = clamp(
                                    dbl(bm, "timingStretch", 1), 0.5, 2);
                            b.muted = bool(bm, "muted", false);
                            t.blobs.add(b);
                        }
                    }
                }
                Map<?, ?> auto = map(tm.get("automation"));
                if (auto != null) {
                    for (Automation.Param param : Automation.Param.values()) {
                        Object lane = auto.get(paramKey(param));
                        if (!(lane instanceof List)) continue;
                        for (Object po : (List<?>) lane) {
                            Map<?, ?> pm = map(po);
                            if (pm == null) continue;
                            Automation.upsert(t.automation, param,
                                    dbl(pm, "timeSec", 0), dbl(pm, "value", 0));
                        }
                    }
                }
                Map<?, ?> takes = map(tm.get("takes"));
                if (takes != null) {
                    t.takeCount = (int) Math.max(0, lng(takes, "count", 0));
                    Object regions = takes.get("compRegions");
                    if (regions instanceof List) {
                        for (Object ro : (List<?>) regions) {
                            Map<?, ?> rm = map(ro);
                            if (rm == null) continue;
                            double start = Math.max(0, dbl(rm, "startSec", 0));
                            double end = dbl(rm, "endSec", 0);
                            int take = (int) lng(rm, "takeIndex", 0);
                            if (end > start && take >= 0) {
                                t.compRegions.add(
                                        new Takes.Region(start, end, take));
                            }
                        }
                    }
                }
                p.tracks.add(t);
            }
        }
        return p;
    }

    private static boolean isKnownRole(String role) {
        return "vocal".equals(role) || "harmony".equals(role)
                || "instrument".equals(role) || "bass".equals(role)
                || "drums".equals(role);
    }

    // ------------------------------------------------------------ WAV io

    static final class WavData {
        int sampleRate;
        int channels;
        short[] interleaved;
    }

    /** PCM16 WAV writer (mono or stereo interleaved). */
    public static void writeWav(OutputStream out, short[] interleaved,
                                int sampleRate, int channels)
            throws IOException {
        int dataBytes = interleaved.length * 2;
        writeAscii(out, "RIFF");
        writeIntLE(out, 36 + dataBytes);
        writeAscii(out, "WAVEfmt ");
        writeIntLE(out, 16);
        writeShortLE(out, 1); // PCM
        writeShortLE(out, channels);
        writeIntLE(out, sampleRate);
        writeIntLE(out, sampleRate * channels * 2);
        writeShortLE(out, channels * 2);
        writeShortLE(out, 16);
        writeAscii(out, "data");
        writeIntLE(out, dataBytes);
        byte[] chunk = new byte[8192];
        int pos = 0;
        for (short s : interleaved) {
            chunk[pos++] = (byte) (s & 0xff);
            chunk[pos++] = (byte) ((s >> 8) & 0xff);
            if (pos == chunk.length) {
                out.write(chunk);
                pos = 0;
            }
        }
        if (pos > 0) out.write(chunk, 0, pos);
    }

    /** Tolerant PCM16 WAV decoder (skips unknown chunks). */
    public static WavData decodeWav(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 44
                || !"RIFF".equals(ascii(bytes, 0, 4))
                || !"WAVE".equals(ascii(bytes, 8, 4))) {
            throw new HandoffException("WAVファイルとして読めませんでした");
        }
        WavData wav = new WavData();
        wav.sampleRate = 48000;
        wav.channels = 1;
        wav.interleaved = new short[0];
        int pos = 12;
        while (pos + 8 <= bytes.length) {
            String id = ascii(bytes, pos, 4);
            long size = intLE(bytes, pos + 4) & 0xffffffffL;
            int body = pos + 8;
            if ("fmt ".equals(id) && body + 16 <= bytes.length) {
                wav.channels = Math.max(1, shortLE(bytes, body + 2));
                wav.sampleRate = (int) intLE(bytes, body + 4);
            } else if ("data".equals(id)) {
                int avail = (int) Math.min(size, bytes.length - body);
                int samples = avail / 2;
                wav.interleaved = new short[samples];
                for (int i = 0; i < samples; i++) {
                    wav.interleaved[i] = (short) shortLE(bytes, body + i * 2);
                }
                break;
            }
            pos = (int) (body + size + (size % 2));
        }
        return wav;
    }

    /** Downmix to mono and resample (linear) to the project rate. */
    static short[] toMonoAtRate(WavData wav, int targetRate) {
        int channels = Math.max(1, wav.channels);
        int frames = wav.interleaved.length / channels;
        short[] mono = new short[frames];
        for (int i = 0; i < frames; i++) {
            long sum = 0;
            for (int c = 0; c < channels; c++) {
                sum += wav.interleaved[i * channels + c];
            }
            mono[i] = (short) (sum / channels);
        }
        if (wav.sampleRate <= 0 || wav.sampleRate == targetRate
                || frames == 0) {
            return mono;
        }
        int outLen = (int) Math.round(frames * (double) targetRate / wav.sampleRate);
        short[] out = new short[outLen];
        for (int i = 0; i < outLen; i++) {
            double src = i * (double) wav.sampleRate / targetRate;
            int i0 = Math.min(frames - 1, (int) Math.floor(src));
            int i1 = Math.min(frames - 1, i0 + 1);
            double frac = src - i0;
            out[i] = (short) Math.round(mono[i0] * (1 - frac) + mono[i1] * frac);
        }
        return out;
    }

    // ------------------------------------------------------------- helpers

    private static Map<?, ?> map(Object o) {
        return o instanceof Map ? (Map<?, ?>) o : null;
    }

    private static String str(Map<?, ?> m, String key, String def) {
        Object v = m.get(key);
        return v instanceof String ? (String) v : def;
    }

    private static long lng(Map<?, ?> m, String key, long def) {
        Object v = m.get(key);
        return v instanceof Number ? ((Number) v).longValue() : def;
    }

    private static double dbl(Map<?, ?> m, String key, double def) {
        Object v = m.get(key);
        double out = v instanceof Number ? ((Number) v).doubleValue() : def;
        return Double.isNaN(out) || Double.isInfinite(out) ? def : out;
    }

    private static boolean bool(Map<?, ?> m, String key, boolean def) {
        Object v = m.get(key);
        return v instanceof Boolean ? (Boolean) v : def;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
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

    private static void writeAscii(OutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.US_ASCII));
    }

    private static void writeIntLE(OutputStream out, int v) throws IOException {
        out.write(v & 0xff);
        out.write((v >> 8) & 0xff);
        out.write((v >> 16) & 0xff);
        out.write((v >> 24) & 0xff);
    }

    private static void writeShortLE(OutputStream out, int v) throws IOException {
        out.write(v & 0xff);
        out.write((v >> 8) & 0xff);
    }
}
