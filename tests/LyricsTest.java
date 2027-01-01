import com.mct.waverec.Lrclib;
import com.mct.waverec.ProjectStore;
import com.mct.waverec.UtaiteFlow;

import java.util.List;

/**
 * Lyrics acquisition checks with mock data only (no real lyrics):
 * LRCLIB search URL/response parsing, error classification, LRC
 * parsing, subtitle timing priority, project persistence.
 * Run via tests/run.sh.
 */
public class LyricsTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void near(String name, double actual, double expected,
                     double eps) {
        check(name + " (actual=" + actual + " expected=" + expected + ")",
                Math.abs(actual - expected) <= eps);
    }

    // Synthetic mock response; texts are invented placeholders.
    static final String MOCK_SEARCH = "["
            + "{\"id\":101,\"trackName\":\"テスト曲\","
            + "\"artistName\":\"テスト歌手\",\"albumName\":\"テスト盤\","
            + "\"duration\":213,\"instrumental\":false,"
            + "\"plainLyrics\":\"あさのひかり\\nうたをのせて\\n\","
            + "\"syncedLyrics\":\"[00:12.50] あさのひかり\\n"
            + "[00:16.00] うたをのせて\\n[00:20.00] \\n\"},"
            + "{\"id\":102,\"trackName\":\"テスト曲 (inst)\","
            + "\"artistName\":\"テスト歌手\",\"albumName\":\"\","
            + "\"duration\":213,\"instrumental\":true,"
            + "\"plainLyrics\":null,\"syncedLyrics\":null},"
            + "{\"id\":103,\"trackName\":\"別の曲\","
            + "\"artistName\":\"別人\",\"albumName\":\"別盤\","
            + "\"duration\":180.5,\"instrumental\":false,"
            + "\"plainLyrics\":\"plain only line\","
            + "\"syncedLyrics\":null}"
            + "]";

    public static void main(String[] args) {
        // --- URL building
        String url = Lrclib.searchUrl("テスト 曲", "歌手&名");
        check("search url base", url.startsWith(
                "https://lrclib.net/api/search?track_name="));
        check("search url encodes", url.contains("%")
                && url.contains("&artist_name=") && !url.contains("&名"));
        check("search url no artist",
                !Lrclib.searchUrl("曲", "").contains("artist_name"));
        check("user agent identifies app",
                Lrclib.USER_AGENT.contains("utAIte WR-25")
                        && Lrclib.USER_AGENT.contains("v2.15.1")
                        && Lrclib.USER_AGENT.contains("github.com"));

        // --- mock response parsing
        List<Lrclib.Record> records = Lrclib.parseSearchResponse(MOCK_SEARCH);
        check("mock parses 3", records.size() == 3);
        Lrclib.Record first = records.get(0);
        check("mock fields", first.id == 101
                && "テスト曲".equals(first.trackName)
                && "テスト歌手".equals(first.artistName)
                && "テスト盤".equals(first.albumName));
        near("mock duration", first.durationSec, 213, 0.01);
        check("mock synced usable", first.hasSynced() && first.usable());
        check("instrumental not usable", !records.get(1).usable());
        check("plain only usable", records.get(2).usable()
                && !records.get(2).hasSynced()
                && records.get(2).hasPlain());
        check("empty array", Lrclib.parseSearchResponse("[]").isEmpty());
        check("garbage response", Lrclib.parseSearchResponse(
                "<html>error</html>").isEmpty());
        check("null response", Lrclib.parseSearchResponse(null).isEmpty());
        check("object not array", Lrclib.parseSearchResponse(
                "{\"code\":404}").isEmpty());

        // --- error classification
        check("200 no error", Lrclib.errorForStatus(200, null) == null);
        Lrclib.LrclibException limited =
                Lrclib.errorForStatus(429, "30");
        check("429 rate limited", limited != null
                && limited.kind == Lrclib.ErrorKind.RATE_LIMITED
                && limited.retryAfterSec == 30);
        check("429 message waits",
                Lrclib.errorMessage(limited).contains("30"));
        Lrclib.LrclibException http = Lrclib.errorForStatus(503, null);
        check("503 http error", http != null
                && http.kind == Lrclib.ErrorKind.HTTP
                && http.httpStatus == 503);

        // --- LRC parsing
        String lrc = "[ti:テスト]\n[ar:歌手]\n[offset:+500]\n"
                + "[00:10.00] 一行目\n"
                + "[00:14.25][00:30.00] 繰り返し\n"
                + "[00:18.5] <00:18.50>ワード<00:19.00>タグ\n"
                + "[00:40] 最終行\n[00:44.00] \n";
        List<UtaiteFlow.LyricLine> lines = UtaiteFlow.parseLrc(lrc);
        check("lrc line count", lines.size() == 5);
        near("lrc offset applied", lines.get(0).startSec, 9.5, 0.001);
        check("lrc text", "一行目".equals(lines.get(0).text));
        near("lrc end is next start", lines.get(0).endSec, 13.75, 0.001);
        check("lrc multi stamp expands",
                "繰り返し".equals(lines.get(1).text)
                        && "繰り返し".equals(lines.get(3).text));
        check("lrc word tags stripped",
                "ワードタグ".equals(lines.get(2).text));
        near("lrc mm:ss stamp", lines.get(4).startSec, 39.5, 0.001);
        near("lrc empty marker ends line", lines.get(4).endSec, 43.5,
                0.001);
        check("lrc plain text", UtaiteFlow.lrcPlainText(lrc).equals(
                "一行目\n繰り返し\nワードタグ\n繰り返し\n最終行"));
        check("lrc empty", UtaiteFlow.parseLrc("").isEmpty()
                && UtaiteFlow.parseLrc(null).isEmpty()
                && UtaiteFlow.parseLrc("ただの歌詞\n二行目").isEmpty());
        // Long instrumental gap caps the display end at +8s.
        List<UtaiteFlow.LyricLine> gap = UtaiteFlow.parseLrc(
                "[00:05.00] 前\n[01:05.00] 後\n");
        near("lrc gap cap", gap.get(0).endSec, 13.0, 0.001);

        // --- subtitle timing priority
        UtaiteFlow.Settings settings = new UtaiteFlow.Settings();
        settings.lyrics = "あさのひかり\nうたをのせて";
        settings.lyricsSyncedLrc =
                "[00:12.50] あさのひかり\n[00:16.00] うたをのせて\n";
        List<UtaiteFlow.LyricLine> synced = UtaiteFlow.subtitleLines(
                settings, null, null, 48000, 0, 60);
        check("synced timing used", synced.size() == 2);
        near("synced start", synced.get(0).startSec, 12.5, 0.001);
        near("synced end", synced.get(0).endSec, 16.0, 0.001);
        settings.subtitleOffsetSec = 1.5;
        List<UtaiteFlow.LyricLine> shifted = UtaiteFlow.subtitleLines(
                settings, null, null, 48000, 0, 60);
        near("offset shifts synced", shifted.get(0).startSec, 14.0, 0.001);
        settings.subtitleOffsetSec = 0;
        // Editing the lyrics invalidates the synced timing.
        settings.lyrics = "あさのひかり\n書き換えた行";
        List<UtaiteFlow.LyricLine> estimated = UtaiteFlow.subtitleLines(
                settings, null, null, 48000, 0, 60);
        check("edited lyrics fall back to estimate",
                estimated.size() == 2
                        && Math.abs(estimated.get(0).startSec - 12.5) > 1);
        // No synced lyrics at all: plain estimate path.
        settings.lyricsSyncedLrc = "";
        check("plain lyrics estimate",
                UtaiteFlow.subtitleLines(settings, null, null,
                        48000, 0, 60).size() == 2);

        // --- project persistence of lyrics + timing + theme axes
        ProjectStore.ProjectData data = new ProjectStore.ProjectData();
        data.baseIndex = 3;
        data.accentIndex = 6;
        data.themeIndex = 4;
        data.flowLyrics = "あさのひかり\nうたをのせて";
        data.flowLyricsSyncedLrc = settings.lyricsSyncedLrc.isEmpty()
                ? "[00:12.50] あさのひかり\n[00:16.00] うたをのせて\n"
                : settings.lyricsSyncedLrc;
        data.flowLyricsSource = "lrclib";
        data.flowLyricsTrack = "テスト曲";
        data.flowLyricsArtist = "テスト歌手";
        String json = ProjectStore.toJson(data);
        check("json writes both theme forms",
                json.contains("\"baseIndex\": 3")
                        && json.contains("\"accentIndex\": 6")
                        && json.contains("\"themeIndex\": 4"));
        ProjectStore.ProjectData restored = ProjectStore.fromJson(json);
        check("roundtrip theme axes", restored.baseIndex == 3
                && restored.accentIndex == 6
                && restored.themeIndex == 4);
        check("roundtrip lyrics timing",
                restored.flowLyrics.equals(data.flowLyrics)
                        && restored.flowLyricsSyncedLrc
                                .equals(data.flowLyricsSyncedLrc)
                        && "lrclib".equals(restored.flowLyricsSource)
                        && "テスト曲".equals(restored.flowLyricsTrack)
                        && "テスト歌手".equals(restored.flowLyricsArtist));

        // Old project (themeIndex only) migrates.
        ProjectStore.ProjectData old = ProjectStore.fromJson(
                "{\"themeIndex\": 5, \"flowLyrics\": \"旧歌詞\"}");
        check("old project migrates theme", old.baseIndex == 0
                && old.accentIndex == 5 && old.themeIndex == 5);
        check("old project lyrics intact",
                "旧歌詞".equals(old.flowLyrics)
                        && old.flowLyricsSyncedLrc.isEmpty());
        ProjectStore.ProjectData oldBlack = ProjectStore.fromJson(
                "{\"themeIndex\": 1}");
        check("old black-purple migrates", oldBlack.baseIndex == 1
                && oldBlack.accentIndex == 0);
        // Out-of-range new indices clamp instead of crashing.
        ProjectStore.ProjectData wild = ProjectStore.fromJson(
                "{\"baseIndex\": 99, \"accentIndex\": -3}");
        check("wild indices clamp", wild.baseIndex == 3
                && wild.accentIndex == 0);

        System.out.println("LyricsTest: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
