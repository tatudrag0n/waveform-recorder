import com.mct.waverec.Automation;
import com.mct.waverec.Handoff;
import com.mct.waverec.Takes;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Desktop JVM checks for the handoff format (PROJECT-FORMAT.md). */
public class HandoffTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void near(String name, double actual, double expected, double eps) {
        check(name + " (actual=" + actual + " expected=" + expected + ")",
                Math.abs(actual - expected) <= eps);
    }

    static Handoff.Project sampleProject() {
        Handoff.Project p = new Handoff.Project();
        p.title = "テスト曲";
        p.exportedAt = "2026-12-30T22:30:00+09:00";
        p.sampleRate = 48000;
        p.bpm = 132;
        p.targetLufs = -8.5;
        p.glue = 0.4;
        Handoff.TrackData t = new Handoff.TrackData();
        t.id = "t1";
        t.name = "ボーカル";
        t.role = "vocal";
        t.file = "tracks/t1.wav";
        t.offsetMs = 120;
        t.gainDb = -3;
        t.pan = 0.25;
        t.reverb = 0.3;
        t.eqLowDb = -2;
        t.pitchApplied = true;
        t.keyRoot = 5;
        t.scale = "minor";
        t.correction = 0.75;
        Handoff.BlobData b = new Handoff.BlobData();
        b.startSec = 0;
        b.endSec = 0.5;
        b.rawMidi = 65.2;
        b.targetMidi = 65;
        b.timingShiftSec = 0.03;
        b.timingStretch = 1.1;
        t.blobs.add(b);
        Automation.upsert(t.automation, Automation.Param.VOLUME_DB, 1, -6);
        Automation.upsert(t.automation, Automation.Param.PAN, 2, -0.5);
        t.takeCount = 3;
        t.compRegions.add(new Takes.Region(0.5, 1.5, 1));
        t.pcm = new short[48000];
        for (int i = 0; i < t.pcm.length; i++) {
            t.pcm[i] = (short) Math.round(
                    Math.sin(2 * Math.PI * 440 * i / 48000.0) * 16000);
        }
        p.tracks.add(t);
        Handoff.TrackData guide = new Handoff.TrackData();
        guide.id = "t2";
        guide.name = "ガイドメロディ";
        guide.role = "instrument";
        guide.file = "tracks/t2.wav";
        guide.pcm = new short[24000];
        p.tracks.add(guide);
        return p;
    }

    public static void main(String[] args) throws Exception {
        roundTrip();
        rejection();
        forwardCompat();
        wavVariants();
        System.out.println("HandoffTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static void roundTrip() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        Handoff.write(sampleProject(), bos);
        check("handoff zip written", bos.size() > 1000);
        Handoff.Project read = Handoff.read(
                new ByteArrayInputStream(bos.toByteArray()));
        check("handoff title", "テスト曲".equals(read.title));
        check("handoff sourceApp", "utaite-wr25".equals(read.sourceApp));
        near("handoff bpm", read.bpm, 132, 1e-6);
        near("handoff targetLufs", read.targetLufs, -8.5, 1e-6);
        check("handoff track count", read.tracks.size() == 2);
        Handoff.TrackData t = read.tracks.get(0);
        check("handoff track name", "ボーカル".equals(t.name));
        check("handoff track role", "vocal".equals(t.role));
        check("handoff offset", t.offsetMs == 120);
        near("handoff gain", t.gainDb, -3, 1e-6);
        near("handoff pan", t.pan, 0.25, 1e-6);
        near("handoff fx reverb", t.reverb, 0.3, 1e-6);
        check("handoff pitch applied", t.pitchApplied && t.keyRoot == 5);
        check("handoff blobs", t.blobs.size() == 1);
        near("handoff blob timing shift", t.blobs.get(0).timingShiftSec, 0.03, 1e-6);
        near("handoff blob stretch", t.blobs.get(0).timingStretch, 1.1, 1e-6);
        check("handoff automation points", t.automation.totalPoints() == 2);
        near("handoff automation value", Automation.valueAt(
                t.automation.volumeDb, 1, 0), -6, 1e-6);
        check("handoff takes count", t.takeCount == 3);
        check("handoff comp regions", t.compRegions.size() == 1
                && t.compRegions.get(0).takeIndex == 1);
        check("handoff pcm length", t.pcm.length == 48000);
        check("handoff pcm content", Math.abs(t.pcm[100]) > 0);
        check("handoff guide role", "instrument".equals(read.tracks.get(1).role));
        String json = Handoff.toJson(sampleProject());
        check("handoff json format field",
                json.contains("\"format\": \"utaite-handoff\""));
        check("handoff json version", json.contains("\"version\": 1"));
    }

    static byte[] zipOf(String entryName, String content) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zip = new ZipOutputStream(bos);
        zip.putNextEntry(new ZipEntry(entryName));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
        zip.finish();
        return bos.toByteArray();
    }

    static void rejection() throws Exception {
        boolean threw = false;
        try {
            Handoff.read(new ByteArrayInputStream(zipOf("project.json",
                    "{\"format\":\"other\",\"version\":1,\"tracks\":[]}")));
        } catch (Handoff.HandoffException e) {
            threw = true;
        }
        check("handoff wrong format rejected", threw);

        threw = false;
        try {
            Handoff.read(new ByteArrayInputStream(
                    zipOf("readme.txt", "hello")));
        } catch (Handoff.HandoffException e) {
            threw = true;
        }
        check("handoff missing project.json rejected", threw);

        threw = false;
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ZipOutputStream zip = new ZipOutputStream(bos);
            zip.putNextEntry(new ZipEntry("../evil.wav"));
            zip.write(new byte[10]);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("project.json"));
            zip.write("{\"format\":\"utaite-handoff\",\"version\":1,\"tracks\":[]}"
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.finish();
            Handoff.read(new ByteArrayInputStream(bos.toByteArray()));
        } catch (Handoff.HandoffException e) {
            threw = true;
        }
        check("handoff path traversal rejected", threw);

        threw = false;
        try {
            Handoff.fromJson("{\"format\":\"utaite-handoff\",\"tracks\":["
                    + "{\"id\":\"t1\",\"file\":\"../x.wav\"}]}");
        } catch (Handoff.HandoffException e) {
            threw = true;
        }
        check("handoff track path traversal rejected", threw);
    }

    static void forwardCompat() throws Exception {
        // Future version, unknown fields everywhere, missing optionals.
        String json = "{\"format\":\"utaite-handoff\",\"version\":99,"
                + "\"title\":\"未来\",\"futureField\":{\"x\":1},"
                + "\"master\":{\"targetLufs\":null,\"future\":true},"
                + "\"tracks\":[{\"id\":\"a\",\"name\":\"歌\",\"role\":\"unknown-role\","
                + "\"file\":\"tracks/a.wav\",\"futureFx\":3}]}";
        Handoff.Project p = Handoff.fromJson(json);
        check("handoff future version opens", "未来".equals(p.title));
        check("handoff unknown role -> vocal", "vocal".equals(p.tracks.get(0).role));
        check("handoff null targetLufs", p.targetLufs == null);
        near("handoff missing bpm defaults", p.bpm, 120, 1e-9);
        check("handoff missing fx defaults", p.tracks.get(0).reverb == 0);
    }

    static void wavVariants() throws Exception {
        // Stereo 44.1k WAV inside a handoff -> mono 48k out.
        Handoff.Project p = new Handoff.Project();
        p.sampleRate = 48000;
        p.title = "stereo";
        Handoff.TrackData t = new Handoff.TrackData();
        t.id = "t1";
        t.name = "伴奏";
        t.role = "instrument";
        t.file = "tracks/t1.wav";
        p.tracks.add(t);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zip = new ZipOutputStream(bos);
        zip.putNextEntry(new ZipEntry("project.json"));
        zip.write(Handoff.toJson(p).getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
        zip.putNextEntry(new ZipEntry("tracks/t1.wav"));
        short[] stereo = new short[44100 * 2];
        for (int i = 0; i < 44100; i++) {
            short v = (short) Math.round(
                    Math.sin(2 * Math.PI * 440 * i / 44100.0) * 12000);
            stereo[i * 2] = v;
            stereo[i * 2 + 1] = v;
        }
        Handoff.writeWav(zip, stereo, 44100, 2);
        zip.closeEntry();
        zip.finish();
        Handoff.Project read = Handoff.read(
                new ByteArrayInputStream(bos.toByteArray()));
        near("handoff stereo resampled length",
                read.tracks.get(0).pcm.length, 48000, 4);
        double sum = 0;
        for (short s : read.tracks.get(0).pcm) sum += (double) s * s;
        check("handoff stereo downmix level",
                Math.sqrt(sum / read.tracks.get(0).pcm.length) > 4000);

        // Trim window applied on read.
        Handoff.Project p2 = sampleProject();
        p2.tracks.get(0).trimStartMs = 250;
        p2.tracks.get(0).trimEndMs = 750L;
        ByteArrayOutputStream bos2 = new ByteArrayOutputStream();
        Handoff.write(p2, bos2);
        Handoff.Project read2 = Handoff.read(
                new ByteArrayInputStream(bos2.toByteArray()));
        near("handoff trim length", read2.tracks.get(0).pcm.length, 24000, 2);
        check("handoff trim offset folded",
                read2.tracks.get(0).offsetMs == 120 + 250);
    }
}
