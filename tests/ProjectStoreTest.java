import com.mct.waverec.ProjectStore;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** Desktop JVM checks for ProjectStore. Run via tests/run.sh. */
public class ProjectStoreTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void near(String name, double actual, double expected, double eps) {
        check(name + " (actual=" + actual + " expected=" + expected + ")",
                Math.abs(actual - expected) <= eps);
    }

    static ProjectStore.ProjectData sample() {
        ProjectStore.ProjectData d = new ProjectStore.ProjectData();
        d.id = "p20261221_183045_123";
        d.name = "夜の女王 \"テスト\" \\ 改行\nタブ\t絵文字🎤";
        d.createdAtMs = 1_700_000_000_000L;
        d.updatedAtMs = 1_700_000_100_000L;
        d.title = "曲名 / スラッシュ";
        d.trimStartPermille = 120;
        d.trimEndPermille = 880;
        d.themeIndex = 3;
        d.baseIndex = 0;
        d.accentIndex = 3;
        d.aspectId = 101;
        d.audioFormatId = "m4a";
        d.videoFormatId = "webm";
        d.countIn = false;
        d.bgEffect = true;
        d.loop = true;
        d.normalize = false;
        d.fadeInSec = 1.5;
        d.fadeOutSec = 2.25;
        ProjectStore.TrackData t = new ProjectStore.TrackData();
        t.file = "track_1.wav";
        t.name = "メイン";
        t.frames = 48000L * 30;
        t.gainDb = -3.5;
        t.pan = 0.25;
        t.offsetMs = -120;
        t.eqLowDb = 2;
        t.eqMidDb = -1;
        t.eqHighDb = 4;
        t.comp = 0.4;
        t.reverb = 0.15;
        t.mute = true;
        t.solo = false;
        d.tracks.add(t);
        ProjectStore.TrackData t2 = new ProjectStore.TrackData();
        t2.file = "track_2.wav";
        t2.name = "ハモリ";
        t2.frames = 48000L * 10;
        t2.offsetMs = 500;
        t2.solo = true;
        d.tracks.add(t2);
        return d;
    }

    public static void main(String[] args) throws Exception {
        // ---- JSON round trip
        ProjectStore.ProjectData d = sample();
        String json = ProjectStore.toJson(d);
        ProjectStore.ProjectData r = ProjectStore.fromJson(json);
        check("roundtrip id", r.id.equals(d.id));
        check("roundtrip name escapes", r.name.equals(d.name));
        check("roundtrip title", r.title.equals(d.title));
        check("roundtrip timestamps", r.createdAtMs == d.createdAtMs
                && r.updatedAtMs == d.updatedAtMs);
        check("roundtrip trim", r.trimStartPermille == 120 && r.trimEndPermille == 880);
        check("roundtrip theme/aspect", r.themeIndex == 3 && r.baseIndex == 0
                && r.accentIndex == 3 && r.aspectId == 101);
        check("roundtrip formats", r.audioFormatId.equals("m4a")
                && r.videoFormatId.equals("webm"));
        check("roundtrip flags", !r.countIn && r.bgEffect && r.loop && !r.normalize);
        near("roundtrip fadeIn", r.fadeInSec, 1.5, 1e-9);
        near("roundtrip fadeOut", r.fadeOutSec, 2.25, 1e-9);
        check("roundtrip track count", r.tracks.size() == 2);
        ProjectStore.TrackData rt = r.tracks.get(0);
        check("roundtrip track file/name", rt.file.equals("track_1.wav")
                && rt.name.equals("メイン"));
        check("roundtrip track frames", rt.frames == 48000L * 30);
        near("roundtrip gain", rt.gainDb, -3.5, 1e-9);
        near("roundtrip pan", rt.pan, 0.25, 1e-9);
        check("roundtrip offset", rt.offsetMs == -120);
        near("roundtrip eq", rt.eqLowDb + rt.eqMidDb + rt.eqHighDb, 5, 1e-9);
        near("roundtrip comp/reverb", rt.comp + rt.reverb, 0.55, 1e-9);
        check("roundtrip mute/solo", rt.mute && !rt.solo && r.tracks.get(1).solo);
        check("durationFrames longest end",
                r.durationFrames(48000) == 48000L * 30 - 5760);

        // ---- corrupt metadata never throws, falls back to defaults
        check("corrupt empty", ProjectStore.fromJson("").tracks.isEmpty());
        check("corrupt null", ProjectStore.fromJson(null).name.isEmpty());
        check("corrupt garbage", ProjectStore.fromJson("{not json!!").tracks.isEmpty());
        check("corrupt truncated", ProjectStore.fromJson(json.substring(0, 40)).id.isEmpty());
        check("corrupt array root", ProjectStore.fromJson("[1,2,3]").tracks.isEmpty());
        ProjectStore.ProjectData partial = ProjectStore.fromJson(
                "{\"name\": 42, \"trimStartPermille\": \"300\", \"bgEffect\": \"true\","
                        + " \"tracks\": [{\"file\": \"../evil.wav\", \"pan\": 99},"
                        + " {\"name\": \"no file\"}, \"junk\","
                        + " {\"file\": \"ok.wav\", \"gainDb\": \"-6\"}]}");
        check("partial wrong-type name default", partial.name.isEmpty());
        check("partial string number", partial.trimStartPermille == 300);
        check("partial string bool", partial.bgEffect);
        check("partial tracks sanitised", partial.tracks.size() == 2
                && partial.tracks.get(0).file.equals("evil.wav")
                && partial.tracks.get(1).file.equals("ok.wav"));
        near("partial pan clamped", partial.tracks.get(0).pan, 1.0, 1e-9);
        near("partial string gain", partial.tracks.get(1).gainDb, -6, 1e-9);
        ProjectStore.ProjectData swapped = ProjectStore.fromJson(
                "{\"trimStartPermille\": 900, \"trimEndPermille\": 100}");
        check("trim swapped fixed", swapped.trimStartPermille == 100
                && swapped.trimEndPermille == 900);

        // ---- sanitisation
        check("sanitizeId traversal", ProjectStore.sanitizeId("../../etc").equals("etc"));
        check("sanitizeId spaces", ProjectStore.sanitizeId("a b/c").equals("a_b_c"));
        check("sanitizeFileName path", ProjectStore.sanitizeFileName("/tmp/x.wav")
                .equals("x.wav"));
        check("sanitizeFileName dotdot", ProjectStore.sanitizeFileName("..").isEmpty());
        check("newId shape", ProjectStore.newId(1_700_000_000_123L)
                .matches("p\\d{8}_\\d{6}_123"));

        // ---- formatBytes
        check("bytes B", ProjectStore.formatBytes(512).equals("512 B"));
        check("bytes KB", ProjectStore.formatBytes(1536).equals("1.5 KB"));
        check("bytes MB", ProjectStore.formatBytes(5L * 1024 * 1024).equals("5.0 MB"));
        check("bytes GB", ProjectStore.formatBytes(3L * 1024 * 1024 * 1024)
                .equals("3.0 GB"));

        // ---- file ops in a temp projects root
        File root = Files.createTempDirectory("waverec-projects").toFile();
        try {
            File dirA = ProjectStore.projectDir(root, "pa");
            ProjectStore.ProjectData a = sample();
            a.id = "pa";
            a.name = "Alpha";
            a.updatedAtMs = 1000;
            short[] pcm = new short[4800];
            for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (i - 2400);
            ProjectStore.writeWavMono(new File(dirA, "track_1.wav"), pcm, 48000);
            ProjectStore.writeWavMono(new File(dirA, "track_2.wav"),
                    new short[]{100, -100, 32767, -32768}, 48000);
            ProjectStore.writeMeta(dirA, a);

            ProjectStore.ProjectData readBack = ProjectStore.readMeta(dirA);
            check("meta file roundtrip", readBack.name.equals("Alpha")
                    && readBack.tracks.size() == 2);
            check("meta tmp cleaned", !new File(dirA, "project.json.tmp").exists());

            short[] wavBack = ProjectStore.readWavMono(new File(dirA, "track_1.wav"));
            check("wav roundtrip", Arrays.equals(wavBack, pcm));
            short[] wav2 = ProjectStore.readWavMono(new File(dirA, "track_2.wav"));
            check("wav extremes", Arrays.equals(wav2,
                    new short[]{100, -100, 32767, -32768}));
            check("wav missing null",
                    ProjectStore.readWavMono(new File(dirA, "nope.wav")) == null);
            File junk = new File(dirA, "junk.wav");
            Files.write(junk.toPath(), "not a wav at all".getBytes(StandardCharsets.UTF_8));
            check("wav junk null", ProjectStore.readWavMono(junk) == null);

            // corrupt meta on disk: list still works with dir-derived defaults
            File dirB = ProjectStore.projectDir(root, "pb");
            dirB.mkdirs();
            Files.write(new File(dirB, "project.json").toPath(),
                    "{broken".getBytes(StandardCharsets.UTF_8));
            // Corrupt meta falls back to dir mtime; pin it between pa and pc.
            dirB.setLastModified(3000);
            ProjectStore.ProjectData bData = ProjectStore.readMeta(dirB);
            check("corrupt meta file defaults", bData.id.equals("pb")
                    && bData.name.equals("pb") && bData.tracks.isEmpty());

            File dirC = ProjectStore.projectDir(root, "pc");
            ProjectStore.ProjectData c = sample();
            c.id = "pc";
            c.name = "beta song";
            c.title = "Beta";
            c.updatedAtMs = 5000;
            ProjectStore.writeMeta(dirC, c);
            // a non-project dir must be ignored
            new File(root, "random").mkdirs();

            List<ProjectStore.ProjectInfo> byUpdated =
                    ProjectStore.listProjects(root, false);
            check("list count", byUpdated.size() == 3);
            check("list newest first", byUpdated.get(0).data.id.equals("pc"));
            List<ProjectStore.ProjectInfo> byName = ProjectStore.listProjects(root, true);
            check("list by name", byName.get(0).data.name.equals("Alpha"));
            check("list size counted", byUpdated.get(2).sizeBytes > pcm.length * 2);
            check("filter by title",
                    ProjectStore.filterProjects(byUpdated, "beta").size() == 1);
            check("filter empty = all",
                    ProjectStore.filterProjects(byUpdated, "  ").size() == 3);
            check("filter no match",
                    ProjectStore.filterProjects(byUpdated, "zzz").isEmpty());

            // duplicate / rename / delete
            ProjectStore.ProjectData copy = ProjectStore.duplicateProject(
                    root, "pa", "pa_copy", "Alpha のコピー", 9000);
            check("duplicate created", copy != null && copy.name.equals("Alpha のコピー")
                    && copy.updatedAtMs == 9000);
            check("duplicate wav copied",
                    new File(root, "pa_copy/track_1.wav").isFile());
            check("duplicate existing id refused", ProjectStore.duplicateProject(
                    root, "pa", "pa_copy", "x", 1) == null);
            check("duplicate missing refused", ProjectStore.duplicateProject(
                    root, "nope", "pz", "x", 1) == null);
            check("rename ok", ProjectStore.renameProject(root, "pc", "Gamma", 6000));
            check("rename applied", ProjectStore.readMeta(dirC).name.equals("Gamma"));
            check("rename missing false",
                    !ProjectStore.renameProject(root, "nope", "x", 1));
            check("delete ok", ProjectStore.deleteProject(
                    ProjectStore.projectDir(root, "pa_copy")));
            check("delete gone", !new File(root, "pa_copy").exists());
            check("delete missing true",
                    ProjectStore.deleteProject(new File(root, "nope")));
            check("dirSize missing 0", ProjectStore.dirSize(new File(root, "nope")) == 0);
        } finally {
            ProjectStore.deleteProject(root);
        }

        System.out.println("---- " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
