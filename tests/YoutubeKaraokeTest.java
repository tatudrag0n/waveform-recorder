import com.mct.waverec.ProjectStore;
import com.mct.waverec.UtaiteFlow;
import com.mct.waverec.YoutubeKaraoke;

/**
 * YouTubeカラオケ核の検証: URL/ID解析、検索クエリ・応答解析、
 * プレーヤーエラー文言、ずれ補正、クレジット、プロジェクト保存。
 * ネットワークは使わない（モック応答のみ）。
 */
public class YoutubeKaraokeTest {
    static int passed = 0, failed = 0;
    static final String ID = "dQw4w9WgXcQ";

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void eq(String name, Object actual, Object expected) {
        boolean ok = expected == null ? actual == null
                : expected.equals(actual);
        check(name + " (actual=" + actual + " expected=" + expected + ")",
                ok);
    }

    public static void main(String[] args) {
        // ---- URL / ID 解析
        eq("bare id", YoutubeKaraoke.parseVideoId(ID), ID);
        eq("watch", YoutubeKaraoke.parseVideoId(
                "https://www.youtube.com/watch?v=" + ID), ID);
        eq("watch extra params", YoutubeKaraoke.parseVideoId(
                "https://www.youtube.com/watch?list=PLx&v=" + ID + "&t=42s"),
                ID);
        eq("youtu.be", YoutubeKaraoke.parseVideoId(
                "https://youtu.be/" + ID + "?si=abc"), ID);
        eq("shorts", YoutubeKaraoke.parseVideoId(
                "https://www.youtube.com/shorts/" + ID + "?feature=share"),
                ID);
        eq("live", YoutubeKaraoke.parseVideoId(
                "https://www.youtube.com/live/" + ID), ID);
        eq("embed", YoutubeKaraoke.parseVideoId(
                "https://www.youtube.com/embed/" + ID + "?rel=0"), ID);
        eq("music", YoutubeKaraoke.parseVideoId(
                "https://music.youtube.com/watch?v=" + ID), ID);
        eq("m.youtube", YoutubeKaraoke.parseVideoId(
                "https://m.youtube.com/watch?v=" + ID), ID);
        eq("no scheme", YoutubeKaraoke.parseVideoId(
                "youtube.com/watch?v=" + ID), ID);
        eq("nocookie embed", YoutubeKaraoke.parseVideoId(
                "https://www.youtube-nocookie.com/embed/" + ID), ID);
        eq("share text", YoutubeKaraoke.parseVideoId(
                "曲名 https://youtu.be/" + ID + " 聴いて"), ID);
        eq("dash underscore id", YoutubeKaraoke.parseVideoId(
                "https://youtu.be/a-b_c123456"), "a-b_c123456");
        eq("null input", YoutubeKaraoke.parseVideoId(null), null);
        eq("empty input", YoutubeKaraoke.parseVideoId("  "), null);
        eq("plain text", YoutubeKaraoke.parseVideoId("カラオケ 曲名"), null);
        eq("short id", YoutubeKaraoke.parseVideoId("abc123"), null);
        eq("long id", YoutubeKaraoke.parseVideoId(ID + "x"), null);
        eq("other host", YoutubeKaraoke.parseVideoId(
                "https://example.com/watch?v=" + ID), null);
        eq("lookalike host", YoutubeKaraoke.parseVideoId(
                "https://youtube.com.evil.example/watch?v=" + ID), null);
        eq("lookalike host2", YoutubeKaraoke.parseVideoId(
                "https://evil-youtube.com/watch?v=" + ID), null);
        eq("watch no v", YoutubeKaraoke.parseVideoId(
                "https://www.youtube.com/watch?list=PLx"), null);
        eq("watch bad v", YoutubeKaraoke.parseVideoId(
                "https://www.youtube.com/watch?v=short"), null);
        eq("channel path", YoutubeKaraoke.parseVideoId(
                "https://www.youtube.com/@somechannel"), null);
        check("valid id", YoutubeKaraoke.isValidVideoId(ID));
        check("invalid id chars", !YoutubeKaraoke.isValidVideoId(
                "dQw4w9WgXc!"));
        eq("watch url", YoutubeKaraoke.watchUrl(ID),
                "https://www.youtube.com/watch?v=" + ID);
        eq("watch url bad", YoutubeKaraoke.watchUrl("x"), "");

        // ---- 検索クエリ
        eq("query karaoke on", YoutubeKaraoke.buildSearchQuery(
                "夜に駆ける", true), "夜に駆ける カラオケ");
        eq("query karaoke off", YoutubeKaraoke.buildSearchQuery(
                "夜に駆ける", false), "夜に駆ける");
        eq("query already karaoke", YoutubeKaraoke.buildSearchQuery(
                "夜に駆ける カラオケ音源", true), "夜に駆ける カラオケ音源");
        eq("query already english", YoutubeKaraoke.buildSearchQuery(
                "song karaoke", true), "song karaoke");
        eq("query empty", YoutubeKaraoke.buildSearchQuery("  ", true), "");
        eq("query collapse spaces", YoutubeKaraoke.buildSearchQuery(
                "  曲名   アーティスト ", false), "曲名 アーティスト");
        String url = YoutubeKaraoke.searchUrl("夜に駆ける", true);
        check("search url endpoint", url.startsWith(
                "https://utaite.mct-official.com/yt/search?q="));
        check("search url encoded", !url.contains("夜")
                && url.contains("%E5%A4%9C"));
        String page = YoutubeKaraoke.searchPageUrl("夜に駆ける", true);
        check("search page endpoint", page.startsWith(
                "https://www.youtube.com/results?search_query="));
        check("search page encoded", !page.contains("夜")
                && page.contains("%E5%A4%9C")
                && page.contains("%E3%82%AB")); // カラオケの「カ」
        eq("search page empty", YoutubeKaraoke.searchPageUrl("  ", true),
                "https://www.youtube.com/");
        String mobile = YoutubeKaraoke.mobileSearchPageUrl("夜に駆ける", true);
        check("mobile search page endpoint", mobile.startsWith(
                "https://m.youtube.com/results?search_query="));
        eq("video id from watch", YoutubeKaraoke.videoIdFromPageUrl(
                "https://m.youtube.com/watch?v=" + ID + "&t=10"), ID);
        eq("video id from shorts", YoutubeKaraoke.videoIdFromPageUrl(
                "https://www.youtube.com/shorts/" + ID), ID);
        eq("video id from live", YoutubeKaraoke.videoIdFromPageUrl(
                "https://www.youtube.com/live/" + ID), ID);
        check("search page is not a video",
                YoutubeKaraoke.videoIdFromPageUrl(mobile) == null);
        check("channel page is not a video",
                YoutubeKaraoke.videoIdFromPageUrl(
                        "https://m.youtube.com/@somechannel") == null);
        check("non-http rejected",
                YoutubeKaraoke.videoIdFromPageUrl(
                        "intent://www.youtube.com/watch?v=" + ID) == null);

        // ---- 検索応答解析（モック）
        String okJson = "{\"ok\":true,\"cached\":true,"
                + "\"nextPageToken\":\"tok123\",\"items\":["
                + "{\"videoId\":\"" + ID + "\",\"title\":\"曲名 カラオケ\","
                + "\"channelTitle\":\"カラオケチャンネル\","
                + "\"thumbnailUrl\":\"https://i.ytimg.com/vi/" + ID
                + "/mqdefault.jpg\",\"durationSec\":245},"
                + "{\"videoId\":\"bad\",\"title\":\"不正\"},"
                + "{\"videoId\":\"a-b_c123456\",\"title\":\"長さ不明\","
                + "\"channelTitle\":\"\",\"thumbnailUrl\":\"\","
                + "\"durationSec\":null}]}";
        YoutubeKaraoke.SearchResult ok =
                YoutubeKaraoke.parseSearchResponse(okJson);
        check("search ok", ok.ok && ok.cached);
        eq("search token", ok.nextPageToken, "tok123");
        check("search items filtered", ok.items.size() == 2);
        eq("search item title", ok.items.get(0).title, "曲名 カラオケ");
        check("search item duration", ok.items.get(0).durationSec == 245);
        check("search item duration unknown",
                ok.items.get(1).durationSec == -1);
        check("search thumb fallback",
                ok.items.get(1).thumbnailUrl.contains("a-b_c123456"));

        String[] errors = {"search_not_configured", "quota_exceeded",
                "rate_limited", "bad_query", "upstream"};
        for (String code : errors) {
            YoutubeKaraoke.SearchResult r =
                    YoutubeKaraoke.parseSearchResponse(
                            "{\"ok\":false,\"error\":\"" + code
                                    + "\",\"message\":\"理由です\"}");
            check("search error " + code,
                    !r.ok && code.equals(r.error)
                            && "理由です".equals(r.message));
            check("search error default " + code,
                    !YoutubeKaraoke.searchErrorMessage(code, "").isEmpty());
        }
        YoutubeKaraoke.SearchResult broken =
                YoutubeKaraoke.parseSearchResponse("<html>503</html>");
        check("search broken json", !broken.ok
                && "upstream".equals(broken.error)
                && !broken.message.isEmpty());
        YoutubeKaraoke.SearchResult empty =
                YoutubeKaraoke.parseSearchResponse(
                        "{\"ok\":true,\"cached\":false,"
                                + "\"nextPageToken\":null,\"items\":[]}");
        check("search empty ok", empty.ok && empty.items.isEmpty()
                && empty.nextPageToken == null);

        eq("duration m:ss", YoutubeKaraoke.formatDuration(245), "4:05");
        eq("duration h:mm:ss", YoutubeKaraoke.formatDuration(3723),
                "1:02:03");
        eq("duration unknown", YoutubeKaraoke.formatDuration(-1), "");

        // ---- プレーヤーエラー
        int[] codes = {2, 5, 100, 101, 150, 153, 999};
        for (int code : codes) {
            YoutubeKaraoke.PlayerError e =
                    YoutubeKaraoke.playerError(code);
            check("player error " + code, e.code == code
                    && !e.message.isEmpty() && !e.action.isEmpty());
        }
        check("player error embed wording",
                YoutubeKaraoke.playerError(101).message.contains("埋め込み")
                        && YoutubeKaraoke.playerError(150).message
                                .equals(YoutubeKaraoke.playerError(101)
                                        .message));

        // ---- ずれ補正
        check("offset clamp hi",
                YoutubeKaraoke.clampOffsetMs(5000) == 1000);
        check("offset clamp lo",
                YoutubeKaraoke.clampOffsetMs(-5000) == -1000);
        check("offset step", YoutubeKaraoke.stepOffsetMs(0, 50) == 50
                && YoutubeKaraoke.stepOffsetMs(1000, 50) == 1000
                && YoutubeKaraoke.stepOffsetMs(-1000, -50) == -1000);
        check("offset track sign",
                YoutubeKaraoke.vocalTrackOffsetMs(150) == -150
                        && YoutubeKaraoke.vocalTrackOffsetMs(-200) == 200
                        && YoutubeKaraoke.vocalTrackOffsetMs(0) == 0);
        check("offset label", YoutubeKaraoke.offsetLabel(100)
                .contains("+100ms")
                && YoutubeKaraoke.offsetLabel(-50).contains("-50ms")
                && "0ms".equals(YoutubeKaraoke.offsetLabel(0)));

        // ---- クレジット・投稿文
        String credit = YoutubeKaraoke.creditText(
                "曲名 カラオケ", "カラオケチャンネル", ID);
        check("credit title channel", credit.contains("曲名 カラオケ")
                && credit.contains("カラオケチャンネル")
                && credit.contains("https://www.youtube.com/watch?v=" + ID));
        eq("credit no video",
                YoutubeKaraoke.creditText("曲名", "ch", ""), "");
        check("credit url only",
                YoutubeKaraoke.creditText("", "", ID)
                        .contains("watch?v=" + ID));

        UtaiteFlow.Settings settings = new UtaiteFlow.Settings();
        check("settings no youtube", !settings.hasYoutube());
        String plain = UtaiteFlow.postText("曲名", settings);
        check("post plain no credit", !plain.contains("youtube.com")
                && plain.contains("#歌ってみた"));
        settings.ytVideoId = ID;
        settings.ytTitle = "曲名 カラオケ";
        settings.ytChannel = "カラオケチャンネル";
        settings.ytOffsetMs = 120;
        check("settings has youtube", settings.hasYoutube());
        String withCredit = UtaiteFlow.postText("曲名", settings);
        check("post with credit", withCredit.contains("伴奏:")
                && withCredit.contains("watch?v=" + ID)
                && withCredit.contains("#歌ってみた"));
        UtaiteFlow.Settings copied = settings.copy();
        check("settings copy yt", ID.equals(copied.ytVideoId)
                && copied.ytOffsetMs == 120
                && "カラオケチャンネル".equals(copied.ytChannel));

        // ---- 埋め込みHTML
        String html = YoutubeKaraoke.embedHtml(ID);
        check("embed html", html.contains("iframe_api")
                && html.contains("'" + ID + "'")
                && html.contains("https://utaite.mct-official.com")
                && html.contains("ytRestart")
                && html.contains("AndroidYt"));
        eq("embed html bad id", YoutubeKaraoke.embedHtml("x"), "");

        // ---- プロジェクト保存・旧互換
        ProjectStore.ProjectData data = new ProjectStore.ProjectData();
        data.flowYtVideoId = ID;
        data.flowYtTitle = "曲名 カラオケ";
        data.flowYtChannel = "カラオケチャンネル";
        data.flowYtOffsetMs = -250;
        ProjectStore.ProjectData back =
                ProjectStore.fromJson(ProjectStore.toJson(data));
        check("project yt roundtrip", ID.equals(back.flowYtVideoId)
                && "曲名 カラオケ".equals(back.flowYtTitle)
                && "カラオケチャンネル".equals(back.flowYtChannel)
                && back.flowYtOffsetMs == -250);
        ProjectStore.ProjectData old = ProjectStore.fromJson(
                "{\"id\":\"old\",\"flowStep\":1}");
        check("project old compat", old.flowYtVideoId.isEmpty()
                && old.flowYtOffsetMs == 0 && old.flowStep == 1);
        ProjectStore.ProjectData bad = ProjectStore.fromJson(
                "{\"flowYtVideoId\":\"bad!!\","
                        + "\"flowYtOffsetMs\":99999}");
        check("project yt sanitized", bad.flowYtVideoId.isEmpty()
                && bad.flowYtOffsetMs == 1000);

        System.out.println("YoutubeKaraokeTest: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
