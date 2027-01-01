package com.mct.waverec;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * LRCLIB (lrclib.net) lyrics search client (v2.15.0).
 *
 * LRCLIB is a free, key-free lyrics database API. Its docs require
 * clients to identify themselves with a User-Agent (app name,
 * version, project link), to send requests sequentially with a
 * short delay, and to honour 429 Retry-After. This client does all
 * three: one request at a time (the UI disables search while one is
 * in flight), a minimum gap between requests, and a rate-limit
 * error that carries the wait instead of retrying.
 *
 * Only /api/search is used. Lyrics themselves remain the copyright
 * of their rights holders; the app shows that notice where lyrics
 * are imported and where the video is posted.
 *
 * Parsing and URL building are pure Java and unit-tested with mock
 * responses; the network call itself is a thin HttpURLConnection.
 */
public final class Lrclib {

    private Lrclib() {}

    public static final String API_BASE = "https://lrclib.net/api";
    public static final String USER_AGENT =
            "utAIte WR-25 v2.15.0 "
                    + "(https://github.com/tatudrag0n/waveform-recorder)";
    /** Minimum gap between requests, per the API docs (200-500ms). */
    static final long MIN_GAP_MS = 350;
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static long lastRequestMs = 0;

    /** One search result record. */
    public static final class Record {
        public long id;
        public String trackName = "";
        public String artistName = "";
        public String albumName = "";
        public double durationSec;
        public boolean instrumental;
        public String plainLyrics = "";
        public String syncedLyrics = "";

        public boolean hasSynced() {
            return syncedLyrics != null && !syncedLyrics.trim().isEmpty();
        }

        public boolean hasPlain() {
            return plainLyrics != null && !plainLyrics.trim().isEmpty();
        }

        /** Usable as lyrics (not an instrumental marker). */
        public boolean usable() {
            return !instrumental && (hasSynced() || hasPlain());
        }
    }

    public enum ErrorKind {
        NETWORK, HTTP, RATE_LIMITED, PARSE
    }

    public static final class LrclibException extends Exception {
        public final ErrorKind kind;
        public final int httpStatus;
        public final int retryAfterSec;

        LrclibException(ErrorKind kind, int httpStatus,
                        int retryAfterSec, String message) {
            super(message);
            this.kind = kind;
            this.httpStatus = httpStatus;
            this.retryAfterSec = retryAfterSec;
        }
    }

    /** Search URL for track (+ optional artist). */
    public static String searchUrl(String trackName, String artistName) {
        StringBuilder sb = new StringBuilder(API_BASE)
                .append("/search?track_name=")
                .append(encode(trackName == null ? "" : trackName.trim()));
        if (artistName != null && !artistName.trim().isEmpty()) {
            sb.append("&artist_name=").append(encode(artistName.trim()));
        }
        return sb.toString();
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return value;
        }
    }

    /**
     * Parse a /api/search response body. Tolerant: malformed JSON
     * yields an empty list rather than throwing, unknown fields are
     * ignored, results are capped at the API's 20.
     */
    public static List<Record> parseSearchResponse(String json) {
        List<Record> out = new ArrayList<>();
        Object root;
        try {
            root = new ProjectStore.JsonParser(
                    json == null ? "" : json).parse();
        } catch (Exception e) {
            return out;
        }
        if (!(root instanceof List)) return out;
        for (Object item : (List<?>) root) {
            if (!(item instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) item;
            Record r = new Record();
            r.id = lng(m.get("id"));
            r.trackName = str(m.get("trackName"));
            r.artistName = str(m.get("artistName"));
            r.albumName = str(m.get("albumName"));
            r.durationSec = dbl(m.get("duration"));
            Object instrumental = m.get("instrumental");
            r.instrumental = instrumental instanceof Boolean
                    && (Boolean) instrumental;
            r.plainLyrics = str(m.get("plainLyrics"));
            r.syncedLyrics = str(m.get("syncedLyrics"));
            out.add(r);
            if (out.size() >= 20) break;
        }
        return out;
    }

    private static String str(Object v) {
        return v instanceof String ? (String) v : "";
    }

    private static long lng(Object v) {
        return v instanceof Number ? ((Number) v).longValue() : 0;
    }

    private static double dbl(Object v) {
        return v instanceof Number ? ((Number) v).doubleValue() : 0;
    }

    /**
     * Classify an HTTP status into an error, or null for 200.
     * Kept separate from the socket code so it is unit-tested.
     */
    public static LrclibException errorForStatus(int status, String retryAfter) {
        if (status == 200) return null;
        if (status == 429) {
            int wait = 0;
            if (retryAfter != null) {
                try {
                    wait = Math.max(0,
                            Integer.parseInt(retryAfter.trim()));
                } catch (NumberFormatException ignored) {
                    wait = 0;
                }
            }
            return new LrclibException(ErrorKind.RATE_LIMITED, status,
                    wait, "rate limited");
        }
        return new LrclibException(ErrorKind.HTTP, status, 0,
                "HTTP " + status);
    }

    /** Japanese user-facing message for a search failure. */
    public static String errorMessage(LrclibException e) {
        if (e == null) return "歌詞検索に失敗しました";
        switch (e.kind) {
            case RATE_LIMITED:
                return e.retryAfterSec > 0
                        ? "検索が混み合っています。"
                                + e.retryAfterSec + "秒ほど待ってください"
                        : "検索が混み合っています。少し待ってください";
            case NETWORK:
                return "ネットワークに接続できませんでした";
            case PARSE:
                return "検索結果を読み取れませんでした";
            default:
                return "歌詞検索に失敗しました（HTTP "
                        + e.httpStatus + "）";
        }
    }

    /**
     * Search LRCLIB. Blocking; call off the UI thread. Requests are
     * spaced by MIN_GAP_MS and never retried automatically.
     */
    public static List<Record> search(String trackName, String artistName)
            throws LrclibException {
        synchronized (Lrclib.class) {
            long now = System.currentTimeMillis();
            long wait = lastRequestMs + MIN_GAP_MS - now;
            if (wait > 0) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            lastRequestMs = System.currentTimeMillis();
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(
                    searchUrl(trackName, artistName)).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(15_000);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "application/json");
            int status = conn.getResponseCode();
            LrclibException error = errorForStatus(status,
                    conn.getHeaderField("Retry-After"));
            if (error != null) throw error;
            String body;
            try (InputStream in = conn.getInputStream()) {
                body = readCapped(in);
            }
            List<Record> records = parseSearchResponse(body);
            if (records.isEmpty() && !body.trim().startsWith("[")) {
                throw new LrclibException(ErrorKind.PARSE, status, 0,
                        "unexpected response");
            }
            return records;
        } catch (LrclibException e) {
            throw e;
        } catch (IOException e) {
            throw new LrclibException(ErrorKind.NETWORK, 0, 0,
                    String.valueOf(e.getMessage()));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readCapped(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > MAX_RESPONSE_BYTES) break;
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
