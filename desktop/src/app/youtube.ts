/**
 * YouTubeカラオケ録音の純粋ロジック。
 *
 * 制約（絶対）: YouTube音源のダウンロード・抽出・保存はしない。
 * 再生は公式IFrame Player埋め込みのみで、録音されるのはマイクの歌声だけ。
 * 伴奏は書き出しに含まれない。ここにあるのはURL解析・検索API呼び出し・
 * ずれ補正の計算・投稿文クレジットだけで、音声には一切触れない。
 */

/** 選択中のYouTube動画（UtaiteState.youtube に保存される）。 */
export interface YoutubeSelection {
  videoId: string;
  title: string;
  channel: string;
  /** ずれ補正（ms）。+で歌唱を前にずらす。 */
  offsetMs: number;
}

export const YT_OFFSET_STEP_MS = 50;
export const YT_OFFSET_LIMIT_MS = 2000;

const VIDEO_ID_RE = /^[A-Za-z0-9_-]{11}$/;

export function isVideoId(s: string): boolean {
  return VIDEO_ID_RE.test(s);
}

const YT_HOSTS = new Set([
  "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com",
  "youtube-nocookie.com", "www.youtube-nocookie.com",
]);
const SHORT_HOSTS = new Set(["youtu.be", "www.youtu.be"]);

/**
 * 動画URL / 素の動画IDから videoId を取り出す。取れなければ null。
 * 対応: watch?v= / youtu.be/ / shorts/ / live/ / embed/ / v/ /
 * music.youtube.com / スキーム無しURL / 素の11文字ID。
 */
export function parseVideoId(input: string): string | null {
  const raw = input.trim();
  if (!raw) return null;
  if (isVideoId(raw)) return raw;
  // スキーム無し（youtube.com/watch?v=...）も受ける。
  const withScheme = /^[a-z][a-z0-9+.-]*:\/\//i.test(raw) ? raw : `https://${raw}`;
  let url: URL;
  try {
    url = new URL(withScheme);
  } catch {
    return null;
  }
  const host = url.hostname.toLowerCase();
  const segments = url.pathname.split("/").filter(Boolean);
  if (SHORT_HOSTS.has(host)) {
    return segments[0] && isVideoId(segments[0]) ? segments[0] : null;
  }
  if (!YT_HOSTS.has(host)) return null;
  if (segments[0] === "watch") {
    const v = url.searchParams.get("v");
    return v && isVideoId(v) ? v : null;
  }
  if (["shorts", "live", "embed", "v"].includes(segments[0] ?? "")) {
    return segments[1] && isVideoId(segments[1]) ? segments[1] : null;
  }
  return null;
}

export function watchUrl(videoId: string): string {
  return `https://www.youtube.com/watch?v=${videoId}`;
}

/** 検索クエリ組み立て。カラオケ優先ONなら「カラオケ」を足す（重複回避）。 */
export function buildSearchQuery(query: string, karaokePriority: boolean): string {
  const q = query.trim().replace(/\s+/g, " ");
  if (!q) return "";
  if (!karaokePriority) return q;
  if (q.includes("カラオケ") || /karaoke/i.test(q)) return q;
  return `${q} カラオケ`;
}

/**
 * YouTubeの検索ページURL（既定ブラウザで開く）。APIキーは取得しない
 * 方針のため、動画探しは検索ページ→URL貼り付けの導線にする。
 * 曲名が空なら検索トップを返す。
 */
export function searchPageUrl(query: string, karaokePriority: boolean): string {
  const q = buildSearchQuery(query, karaokePriority);
  if (!q) return "https://www.youtube.com/";
  return `https://www.youtube.com/results?search_query=${encodeURIComponent(q)}`;
}

/* ---------------- 検索API（リレー経由・将来用、現行UIからは呼ばない） ---------------- */

export interface YoutubeSearchItem {
  videoId: string;
  title: string;
  channelTitle: string;
  thumbnailUrl: string;
  durationSec: number | null;
}

export type YoutubeSearchErrorKind =
  | "search_not_configured" | "quota_exceeded" | "rate_limited"
  | "bad_query" | "upstream" | "network";

export type YoutubeSearchResult =
  | { ok: true; cached: boolean; nextPageToken: string | null; items: YoutubeSearchItem[] }
  | { ok: false; error: YoutubeSearchErrorKind; message: string; status: number | null };

export const YT_SEARCH_BASE = "https://utaite.mct-official.com";

const SEARCH_ERROR_MESSAGES: Record<YoutubeSearchErrorKind, string> = {
  search_not_configured: "検索はまだ使えません。下の欄にYouTubeのURLを貼ると、そのまま使えます。",
  quota_exceeded: "今日の検索枠を使い切りました。下の欄にYouTubeのURLを貼ると、そのまま使えます。",
  rate_limited: "検索が混み合っています。少し待つか、下の欄にURLを貼ってください。",
  bad_query: "検索ワードを確認してください。",
  upstream: "検索に失敗しました。下の欄にYouTubeのURLを貼ると、そのまま使えます。",
  network: "検索サーバーにつながりませんでした。下の欄にYouTubeのURLを貼ると、そのまま使えます。",
};

type FetchFn = (input: string, init?: RequestInit) => Promise<Response>;

/**
 * GET {base}/yt/search?q=<encoded>。
 * キー未設定の間は503（search_not_configured）が返る。その場合も
 * URL貼り付け経路は使えるので、呼び出し側は message と案内を出す。
 */
export async function searchYoutube(
  query: string,
  opts: { fetchFn?: FetchFn; baseUrl?: string; signal?: AbortSignal } = {},
): Promise<YoutubeSearchResult> {
  const q = query.trim();
  if (!q) {
    return { ok: false, error: "bad_query", message: SEARCH_ERROR_MESSAGES.bad_query, status: null };
  }
  const fetchFn = opts.fetchFn ?? ((input, init) => fetch(input, init));
  const base = (opts.baseUrl ?? YT_SEARCH_BASE).replace(/\/$/, "");
  let res: Response;
  try {
    res = await fetchFn(`${base}/yt/search?q=${encodeURIComponent(q)}`, { signal: opts.signal });
  } catch {
    return { ok: false, error: "network", message: SEARCH_ERROR_MESSAGES.network, status: null };
  }
  let body: unknown = null;
  try {
    body = await res.json();
  } catch {
    body = null;
  }
  const b = (body ?? {}) as Record<string, unknown>;
  if (res.ok && b.ok === true && Array.isArray(b.items)) {
    const items: YoutubeSearchItem[] = [];
    for (const raw of b.items as Record<string, unknown>[]) {
      if (typeof raw?.videoId !== "string" || !isVideoId(raw.videoId)) continue;
      items.push({
        videoId: raw.videoId,
        title: typeof raw.title === "string" ? raw.title : "",
        channelTitle: typeof raw.channelTitle === "string" ? raw.channelTitle : "",
        thumbnailUrl: typeof raw.thumbnailUrl === "string" ? raw.thumbnailUrl : "",
        durationSec: typeof raw.durationSec === "number" && raw.durationSec > 0
          ? raw.durationSec : null,
      });
    }
    return {
      ok: true,
      cached: b.cached === true,
      nextPageToken: typeof b.nextPageToken === "string" ? b.nextPageToken : null,
      items,
    };
  }
  const known = ["search_not_configured", "quota_exceeded", "rate_limited", "bad_query", "upstream"];
  const error = (typeof b.error === "string" && known.includes(b.error)
    ? b.error : "upstream") as YoutubeSearchErrorKind;
  const message = typeof b.message === "string" && b.message.trim()
    ? b.message : SEARCH_ERROR_MESSAGES[error];
  return { ok: false, error, message, status: res.status };
}

/* ---------------- プレーヤーエラー ---------------- */

/** IFrame Player の onError コード → 利用者向け文言（次の一手つき）。 */
export function playerErrorMessage(code: number): string {
  switch (code) {
    case 2:
      return "動画の指定が正しくありません。URLを貼り直すか、別の動画を選んでください。";
    case 5:
      return "この環境では動画を再生できませんでした。別の動画を試してください。";
    case 100:
      return "この動画は見つかりませんでした。削除・非公開になった可能性があります。別の動画を選んでください。";
    case 101:
    case 150:
      return "この動画は埋め込み再生が許可されていません。別のカラオケ動画を選んでください。";
    case 153:
      return "プレーヤーの設定エラーで再生できませんでした。別の動画を選ぶか、伴奏ファイルを取り込んでください。";
    default:
      return "動画を再生できませんでした。別の動画を選んでください。";
  }
}

/* ---------------- ずれ補正 ---------------- */

export function clampOffsetMs(ms: number): number {
  if (!Number.isFinite(ms)) return 0;
  return Math.max(-YT_OFFSET_LIMIT_MS, Math.min(YT_OFFSET_LIMIT_MS, Math.round(ms)));
}

export interface ClipTiming {
  /** タイムライン上の開始位置（秒） */
  startTime: number;
  /** 素材内の読み出し開始位置（秒） */
  offset: number;
  /** 鳴る長さ（秒） */
  duration: number;
  /** 素材全体の長さ（秒） */
  totalDuration: number;
}

/**
 * 歌唱クリップを deltaMs だけずらす（+で前へ＝早く鳴る、-で後ろへ）。
 * 前へずらして開始位置が0を割る分は素材の頭を削る（offsetを進める）。
 * 後ろへ戻すときは、削った頭（offset）を先に復元してから開始位置を遅らせる
 * ので、往復しても素材は失われない。appliedMs は実際にずれた量。
 */
export function shiftClipTiming(
  clip: ClipTiming, deltaMs: number,
): ClipTiming & { appliedMs: number } {
  const { startTime, offset, duration, totalDuration } = clip;
  const delta = deltaMs / 1000;
  if (!Number.isFinite(delta) || delta === 0 || duration <= 0) {
    return { startTime, offset, duration, totalDuration, appliedMs: 0 };
  }
  if (delta > 0) {
    // 前へ: まず startTime を詰め、余りは頭を削る。最低0.05秒は残す。
    const fromStart = Math.min(startTime, delta);
    const maxTrim = Math.max(0, duration - 0.05);
    const trim = Math.min(delta - fromStart, maxTrim);
    return {
      startTime: startTime - fromStart,
      offset: offset + trim,
      duration: duration - trim,
      totalDuration,
      appliedMs: Math.round((fromStart + trim) * 1000),
    };
  }
  // 後ろへ: まず削った頭を復元し、余りは開始位置を遅らせる。
  const delay = -delta;
  const restore = Math.min(offset, delay, Math.max(0, totalDuration - duration));
  return {
    startTime: startTime + (delay - restore),
    offset: offset - restore,
    duration: duration + restore,
    totalDuration,
    appliedMs: -Math.round(delay * 1000),
  };
}

/* ---------------- 保存データの正規化・投稿文 ---------------- */

/** 保存済み youtube 値を検証して補う。不正なら null（旧保存互換）。 */
export function normalizeYoutubeSelection(raw: unknown): YoutubeSelection | null {
  if (!raw || typeof raw !== "object") return null;
  const r = raw as Record<string, unknown>;
  if (typeof r.videoId !== "string" || !isVideoId(r.videoId)) return null;
  return {
    videoId: r.videoId,
    title: typeof r.title === "string" ? r.title : "",
    channel: typeof r.channel === "string" ? r.channel : "",
    offsetMs: clampOffsetMs(typeof r.offsetMs === "number" ? r.offsetMs : 0),
  };
}

/** 投稿文に入れる元動画リンク＋クレジット欄。 */
export function youtubeCreditLines(sel: YoutubeSelection): string[] {
  const title = sel.title.trim() || "YouTube動画";
  const channel = sel.channel.trim();
  return [
    `伴奏元動画：${title}${channel ? `（${channel}）` : ""}`,
    watchUrl(sel.videoId),
    "クレジット：",
  ];
}

/** 秒 → "3:45"。不明なら空文字。 */
export function formatDurationSec(sec: number | null): string {
  if (sec == null || !Number.isFinite(sec) || sec <= 0) return "";
  const s = Math.round(sec);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const ss = String(s % 60).padStart(2, "0");
  return h > 0 ? `${h}:${String(m).padStart(2, "0")}:${ss}` : `${m}:${ss}`;
}
