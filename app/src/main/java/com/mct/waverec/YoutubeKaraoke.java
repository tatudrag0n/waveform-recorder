package com.mct.waverec;

import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * YouTubeカラオケ録音の純Java核（Android非依存・単体テスト対象）。
 *
 * <p>方針: YouTube音源のダウンロード・抽出・保存は一切しない。
 * 公式IFrame Player埋め込みで再生しながらマイク録音し、録音される
 * のは歌声だけ。伴奏は書き出しに含まれない。動画探しはYouTubeの
 * 検索ページをブラウザで開き、見つけた動画のURLを貼る導線にする
 * （APIキーは取得しない方針）。リレーの {@code GET /yt/search}
 * 実装は将来用に残すが、現行UIからは呼ばない。
 */
public final class YoutubeKaraoke {

    private YoutubeKaraoke() {}

    /** 検索リレーのエンドポイント（キー未設定の間は503が返る）。 */
    public static final String SEARCH_ENDPOINT =
            "https://utaite.mct-official.com/yt/search";
    /** IFrame Playerへ渡すorigin。埋め込み可否判定に使われる。 */
    public static final String PLAYER_ORIGIN =
            "https://utaite.mct-official.com";

    public static final int OFFSET_MIN_MS = -1000;
    public static final int OFFSET_MAX_MS = 1000;
    public static final int OFFSET_STEP_MS = 50;

    // ------------------------------------------------------------ video id

    public static boolean isValidVideoId(String id) {
        if (id == null || id.length() != 11) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    /**
     * 貼られた文字列から動画IDを取り出す。watch?v= / youtu.be /
     * shorts / live / embed / v / music.youtube.com / 素の11文字IDに
     * 対応し、共有テキストにURLが混ざっていても拾う。不正なら null。
     */
    public static String parseVideoId(String input) {
        if (input == null) return null;
        String s = input.trim();
        if (s.isEmpty()) return null;
        if (isValidVideoId(s)) return s;
        // 共有テキスト（タイトル＋URL等）ならURLらしいトークンを探す。
        if (containsWhitespace(s)) {
            for (String token : s.split("\\s+")) {
                String id = parseSingle(token);
                if (id != null) return id;
            }
            return null;
        }
        return parseSingle(s);
    }

    private static boolean containsWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return true;
        }
        return false;
    }

    private static String parseSingle(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        // 貼り付けで付きがちな囲み記号を落とす。
        while (!s.isEmpty() && "<>\"'()[]".indexOf(s.charAt(0)) >= 0) {
            s = s.substring(1);
        }
        while (!s.isEmpty()
                && "<>\"'()[]。、".indexOf(s.charAt(s.length() - 1)) >= 0) {
            s = s.substring(0, s.length() - 1);
        }
        if (isValidVideoId(s)) return s;

        String rest = s;
        String lower = rest.toLowerCase(Locale.US);
        if (lower.startsWith("https://")) rest = rest.substring(8);
        else if (lower.startsWith("http://")) rest = rest.substring(7);
        else if (rest.startsWith("//")) rest = rest.substring(2);

        int slash = rest.indexOf('/');
        String host = (slash < 0 ? rest : rest.substring(0, slash))
                .toLowerCase(Locale.US);
        // ポート・ユーザー情報付きは受け付けない（なりすまし回避）。
        if (host.contains(":") || host.contains("@")) return null;
        String pathAndQuery = slash < 0 ? "" : rest.substring(slash);

        boolean shortHost = host.equals("youtu.be")
                || host.equals("www.youtu.be");
        boolean mainHost = host.equals("youtube.com")
                || host.equals("www.youtube.com")
                || host.equals("m.youtube.com")
                || host.equals("music.youtube.com")
                || host.equals("youtube-nocookie.com")
                || host.equals("www.youtube-nocookie.com");
        if (!shortHost && !mainHost) return null;

        String path = pathAndQuery;
        String query = "";
        int q = path.indexOf('?');
        if (q >= 0) {
            query = path.substring(q + 1);
            path = path.substring(0, q);
        }
        int hash = path.indexOf('#');
        if (hash >= 0) path = path.substring(0, hash);
        int qHash = query.indexOf('#');
        if (qHash >= 0) query = query.substring(0, qHash);

        if (shortHost) {
            return idFromPathSegment(path, 0);
        }
        if (path.equals("/watch") || path.equals("/watch/")) {
            for (String pair : query.split("&", -1)) {
                int eq = pair.indexOf('=');
                if (eq > 0 && pair.substring(0, eq).equals("v")) {
                    String v = pair.substring(eq + 1);
                    return isValidVideoId(v) ? v : null;
                }
            }
            return null;
        }
        String[] prefixes = {"/shorts/", "/live/", "/embed/", "/v/"};
        for (String prefix : prefixes) {
            if (path.startsWith(prefix)) {
                return idFromPathSegment(
                        path.substring(prefix.length()), 0);
            }
        }
        return null;
    }

    /** パスの先頭セグメントがちょうど11文字のIDなら返す。 */
    private static String idFromPathSegment(String path, int from) {
        String seg = path;
        if (seg.startsWith("/")) seg = seg.substring(1);
        int slash = seg.indexOf('/');
        if (slash >= 0) seg = seg.substring(0, slash);
        return isValidVideoId(seg) ? seg : null;
    }

    public static String watchUrl(String videoId) {
        return isValidVideoId(videoId)
                ? "https://www.youtube.com/watch?v=" + videoId : "";
    }

    /** 検索結果にサムネイルが無いときの公式サムネイルURL。 */
    public static String thumbnailUrl(String videoId) {
        return isValidVideoId(videoId)
                ? "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg"
                : "";
    }

    // -------------------------------------------------------------- search

    /**
     * 検索クエリを組み立てる。カラオケ優先ONなら「カラオケ」を足す。
     * 既にカラオケ／karaoke を含む場合は重複させない。
     */
    public static String buildSearchQuery(String input,
                                          boolean karaokeFirst) {
        if (input == null) return "";
        String q = input.trim().replaceAll("\\s+", " ");
        if (q.isEmpty()) return "";
        if (karaokeFirst && !q.contains("カラオケ")
                && !q.toLowerCase(Locale.US).contains("karaoke")) {
            q = q + " カラオケ";
        }
        return q;
    }

    public static String searchUrl(String input, boolean karaokeFirst) {
        String q = buildSearchQuery(input, karaokeFirst);
        return SEARCH_ENDPOINT + "?q=" + percentEncode(q);
    }

    /**
     * YouTubeの検索ページURL（ブラウザで開く）。曲名が空なら
     * 検索トップを返す。見つけた動画のURLを貼る導線の入口。
     */
    public static String searchPageUrl(String input,
                                       boolean karaokeFirst) {
        String q = buildSearchQuery(input, karaokeFirst);
        if (q.isEmpty()) return "https://www.youtube.com/";
        return "https://www.youtube.com/results?search_query="
                + percentEncode(q);
    }

    /**
     * アプリ内検索（WebView）用のモバイル版検索ページURL。
     * 表示と、ユーザーがタップした動画IDの受け取りだけに使う。
     * ページ内容のスクレイピングはしない。
     */
    public static String mobileSearchPageUrl(String input,
                                             boolean karaokeFirst) {
        String q = buildSearchQuery(input, karaokeFirst);
        if (q.isEmpty()) return "https://m.youtube.com/";
        return "https://m.youtube.com/results?search_query="
                + percentEncode(q);
    }

    /**
     * 遷移先URLが動画ページ（watch/shorts/live/embed）なら動画ID、
     * そうでなければnull。アプリ内検索の遷移検出に使う。
     */
    public static String videoIdFromPageUrl(String url) {
        if (url == null) return null;
        String lower = url.trim().toLowerCase(Locale.US);
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            return null;
        }
        return parseVideoId(url.trim());
    }

    static String percentEncode(String s) {
        try {
            byte[] bytes = s.getBytes("UTF-8");
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) {
                int v = b & 0xFF;
                boolean unreserved = (v >= 'A' && v <= 'Z')
                        || (v >= 'a' && v <= 'z')
                        || (v >= '0' && v <= '9')
                        || v == '-' || v == '_' || v == '.' || v == '~';
                if (unreserved) {
                    sb.append((char) v);
                } else {
                    sb.append('%');
                    sb.append(Character.toUpperCase(
                            Character.forDigit(v >> 4, 16)));
                    sb.append(Character.toUpperCase(
                            Character.forDigit(v & 0xF, 16)));
                }
            }
            return sb.toString();
        } catch (UnsupportedEncodingException e) {
            return s; // UTF-8は常に存在する
        }
    }

    public static final class SearchItem {
        public String videoId = "";
        public String title = "";
        public String channelTitle = "";
        public String thumbnailUrl = "";
        /** 秒。不明なら -1。 */
        public long durationSec = -1;
    }

    public static final class SearchResult {
        public boolean ok;
        public boolean cached;
        public String nextPageToken;
        public final List<SearchItem> items = new ArrayList<>();
        /** search_not_configured / quota_exceeded / rate_limited /
         *  bad_query / upstream */
        public String error = "";
        public String message = "";
    }

    /**
     * リレーの検索応答JSONを解析する。壊れた応答・想定外の形は
     * upstream エラーとして返す（例外は投げない）。
     */
    public static SearchResult parseSearchResponse(String json) {
        SearchResult r = new SearchResult();
        Object root;
        try {
            root = new ProjectStore.JsonParser(
                    json == null ? "" : json).parse();
        } catch (Exception e) {
            r.error = "upstream";
            r.message = searchErrorMessage(r.error, "");
            return r;
        }
        Map<?, ?> m = root instanceof Map ? (Map<?, ?>) root : null;
        if (m == null) {
            r.error = "upstream";
            r.message = searchErrorMessage(r.error, "");
            return r;
        }
        r.ok = Boolean.TRUE.equals(m.get("ok"));
        if (!r.ok) {
            r.error = str(m.get("error"), "upstream");
            r.message = searchErrorMessage(r.error, str(m.get("message"), ""));
            return r;
        }
        r.cached = Boolean.TRUE.equals(m.get("cached"));
        Object token = m.get("nextPageToken");
        r.nextPageToken = token instanceof String
                && !((String) token).isEmpty() ? (String) token : null;
        Object items = m.get("items");
        if (items instanceof List) {
            for (Object o : (List<?>) items) {
                if (!(o instanceof Map)) continue;
                Map<?, ?> im = (Map<?, ?>) o;
                String id = str(im.get("videoId"), "");
                if (!isValidVideoId(id)) continue;
                SearchItem item = new SearchItem();
                item.videoId = id;
                item.title = str(im.get("title"), "");
                item.channelTitle = str(im.get("channelTitle"), "");
                item.thumbnailUrl = str(im.get("thumbnailUrl"), "");
                if (item.thumbnailUrl.isEmpty()) {
                    item.thumbnailUrl = thumbnailUrl(id);
                }
                Object dur = im.get("durationSec");
                item.durationSec = dur instanceof Number
                        ? Math.max(0, Math.round(
                                ((Number) dur).doubleValue()))
                        : -1;
                r.items.add(item);
            }
        }
        return r;
    }

    private static String str(Object v, String fallback) {
        return v instanceof String ? (String) v : fallback;
    }

    /**
     * 検索エラーの日本語文言。サーバーの message があればそれを使い、
     * 無ければコードごとの既定文を返す。URL貼り付けへの案内は
     * 画面側で常に出す。
     */
    public static String searchErrorMessage(String error,
                                            String serverMessage) {
        if (serverMessage != null && !serverMessage.trim().isEmpty()) {
            return serverMessage.trim();
        }
        switch (error == null ? "" : error) {
            case "search_not_configured":
                return "YouTube検索はまだ使えません";
            case "quota_exceeded":
                return "今日の検索枠を使い切りました。明日また試してください";
            case "rate_limited":
                return "検索が集中しています。少し待ってから試してください";
            case "bad_query":
                return "検索ワードを確認してください";
            default:
                return "検索に失敗しました。通信を確認して試してください";
        }
    }

    /** 長さ表示（3:45 / 1:02:03）。不明なら空文字。 */
    public static String formatDuration(long durationSec) {
        if (durationSec < 0) return "";
        long h = durationSec / 3600;
        long min = (durationSec % 3600) / 60;
        long sec = durationSec % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, min, sec);
        }
        return String.format(Locale.US, "%d:%02d", min, sec);
    }

    // -------------------------------------------------------- player error

    public static final class PlayerError {
        public final int code;
        public final String message;
        /** 次の行動（画面の導線文言）。 */
        public final String action;

        PlayerError(int code, String message, String action) {
            this.code = code;
            this.message = message;
            this.action = action;
        }
    }

    /** IFrame Player の onError コードを日本語＋次の行動へ。 */
    public static PlayerError playerError(int code) {
        switch (code) {
            case 2:
                return new PlayerError(code,
                        "動画の指定が正しくありません",
                        "別の動画を選ぶ");
            case 5:
                return new PlayerError(code,
                        "この端末で再生できませんでした",
                        "別の動画を選ぶ");
            case 100:
                return new PlayerError(code,
                        "動画が見つかりません。削除・非公開の可能性があります",
                        "別の動画を選ぶ");
            case 101:
            case 150:
                return new PlayerError(code,
                        "この動画は埋め込み再生が許可されていません",
                        "別の動画を選ぶ");
            case 153:
                return new PlayerError(code,
                        "プレーヤーの設定で再生できませんでした",
                        "別の動画を選ぶ");
            default:
                return new PlayerError(code,
                        "再生エラーが発生しました（コード" + code + "）",
                        "別の動画を選ぶ");
        }
    }

    // -------------------------------------------------------------- offset

    /** ずれ補正を範囲内に丸める（+で歌唱を前にずらす）。 */
    public static int clampOffsetMs(int offsetMs) {
        return Math.max(OFFSET_MIN_MS, Math.min(OFFSET_MAX_MS, offsetMs));
    }

    public static int stepOffsetMs(int currentMs, int deltaMs) {
        return clampOffsetMs(currentMs + deltaMs);
    }

    /**
     * 歌唱トラックへ反映する offsetMs。トラックの offsetMs は
     * 負で頭が早まる（前にずれる）ため、符号を反転する。
     */
    public static int vocalTrackOffsetMs(int ytOffsetMs) {
        return -clampOffsetMs(ytOffsetMs);
    }

    public static String offsetLabel(int ytOffsetMs) {
        int v = clampOffsetMs(ytOffsetMs);
        if (v > 0) return "+" + v + "ms（歌唱を前に）";
        if (v < 0) return v + "ms（歌唱を後ろに）";
        return "0ms";
    }

    // -------------------------------------------------------------- credit

    /**
     * 投稿文へ入れる元動画クレジット。動画が無ければ空文字。
     * 伴奏が書き出しに含まれない事実は画面側で別途伝える。
     */
    public static String creditText(String title, String channel,
                                    String videoId) {
        if (!isValidVideoId(videoId)) return "";
        String t = title == null ? "" : title.trim();
        String c = channel == null ? "" : channel.trim();
        StringBuilder sb = new StringBuilder("伴奏: ");
        if (!t.isEmpty()) {
            sb.append("『").append(t).append("』");
            if (!c.isEmpty()) sb.append("（").append(c).append("）");
        } else if (!c.isEmpty()) {
            sb.append(c);
        } else {
            sb.append("YouTube");
        }
        sb.append("\n").append(watchUrl(videoId));
        return sb.toString();
    }

    // --------------------------------------------------------- embed html

    /**
     * 公式IFrame Player埋め込みHTML。loadDataWithBaseURL の
     * baseUrl は {@link #PLAYER_ORIGIN} + "/" を渡すこと。
     * ネイティブ側は window.AndroidYt（onReady / onState / onError）
     * を受け、ytPlay / ytPause / ytRestart / ytSeekStart を呼ぶ。
     * 準備前に呼ばれた操作は ready 後に実行する。
     * 不正なIDなら空文字。
     */
    public static String embedHtml(String videoId) {
        if (!isValidVideoId(videoId)) return "";
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,"
                + "initial-scale=1,maximum-scale=1,user-scalable=no\">"
                + "<style>html,body{margin:0;padding:0;background:#000;"
                + "height:100%;overflow:hidden}"
                + "#player{position:absolute;inset:0;width:100%;"
                + "height:100%}</style></head><body>"
                + "<div id=\"player\"></div>"
                + "<script src=\"https://www.youtube.com/iframe_api\">"
                + "</script><script>"
                + "var player=null,ready=false,pending=null;"
                + "function bridge(name,arg){try{if(window.AndroidYt"
                + "&&window.AndroidYt[name])window.AndroidYt[name](arg);"
                + "}catch(e){}}"
                + "function onYouTubeIframeAPIReady(){"
                + "player=new YT.Player('player',{"
                + "videoId:'" + videoId + "',"
                + "playerVars:{playsinline:1,rel:0,enablejsapi:1,"
                + "origin:'" + PLAYER_ORIGIN + "'},"
                + "events:{"
                + "onReady:function(){ready=true;bridge('onReady',0);"
                + "if(pending){var p=pending;pending=null;p();}},"
                + "onStateChange:function(e){bridge('onState',e.data);},"
                + "onError:function(e){bridge('onError',e.data);}"
                + "}});}"
                + "function run(fn){if(ready&&player){fn();}"
                + "else{pending=fn;}}"
                + "function ytPlay(){run(function(){player.playVideo();});}"
                + "function ytPause(){run(function(){player.pauseVideo();});}"
                + "function ytSeekStart(){run(function(){"
                + "player.seekTo(0,true);player.pauseVideo();});}"
                + "function ytRestart(){run(function(){"
                + "player.seekTo(0,true);player.playVideo();});}"
                + "</script></body></html>";
    }
}
