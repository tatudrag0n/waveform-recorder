/**
 * 歌詞の自動取得（LRCLIB）。歌詞サイトのスクレイピングはしない。
 *
 * LRCLIB (https://lrclib.net) は無料・APIキー不要・CORS許可の歌詞
 * データベースで、プレーン歌詞と行タイミング付き同期歌詞（LRC形式）の
 * 両方を返す。利用条件（https://lrclib.net/docs）:
 *  - クライアント識別が必須。ブラウザでは User-Agent を変えられないため
 *    代替の X-User-Agent ヘッダーでアプリ名とバージョンを送る
 *  - レート制限あり（識別済みで約90回/分/IP）。429/503 では Retry-After
 *    を尊重し、自動リトライで叩き続けない（ここでは1回だけ投げて
 *    待つべき秒数を画面に出す）
 *  - 出典表記の義務は明記されていないが、画面には「歌詞データ: LRCLIB」
 *    と出す。歌詞そのものの著作権は権利者に帰属する
 */
import type { LyricTiming } from "./utaite";

export const LRCLIB_SEARCH_URL = "https://lrclib.net/api/search";
const CLIENT_ID = "utAIte WR-25 v0.4.0 (https://github.com/tatudrag0n/waveform-recorder)";

export interface LyricsCandidate {
  id: number;
  trackName: string;
  artistName: string;
  albumName: string;
  /** 秒 */
  duration: number;
  instrumental: boolean;
  plainLyrics: string | null;
  syncedLyrics: string | null;
}

export class LyricsSearchError extends Error {
  /** 429/503 のとき、待つべき秒数（Retry-After）。それ以外は null */
  retryAfterSec: number | null;
  constructor(message: string, retryAfterSec: number | null = null) {
    super(message);
    this.retryAfterSec = retryAfterSec;
  }
}

type FetchFn = (url: string, init?: RequestInit) => Promise<Response>;

/**
 * 曲名（必須）とアーティスト名で LRCLIB を検索する。
 * 候補は同期歌詞ありを先に並べる。見つからなければ空配列。
 * ネットワーク不可・API障害は LyricsSearchError で投げる（画面側で
 * 貼り付け導線に落とす）。
 */
export async function searchLrclib(
  trackName: string,
  artistName: string,
  fetchFn: FetchFn = (url, init) => fetch(url, init),
): Promise<LyricsCandidate[]> {
  const track = trackName.trim();
  if (!track) throw new LyricsSearchError("曲名を入力してください");
  const params = new URLSearchParams({ track_name: track });
  if (artistName.trim()) params.set("artist_name", artistName.trim());
  let res: Response;
  try {
    res = await fetchFn(`${LRCLIB_SEARCH_URL}?${params}`, {
      headers: { "X-User-Agent": CLIENT_ID, Accept: "application/json" },
    });
  } catch {
    throw new LyricsSearchError("ネットワークに接続できませんでした");
  }
  if (res.status === 429 || res.status === 503) {
    const retry = Number(res.headers.get("Retry-After"));
    throw new LyricsSearchError(
      "歌詞データベースが混み合っています",
      Number.isFinite(retry) && retry > 0 ? retry : null,
    );
  }
  if (!res.ok) throw new LyricsSearchError(`歌詞検索に失敗しました（HTTP ${res.status}）`);
  let data: unknown;
  try {
    data = await res.json();
  } catch {
    throw new LyricsSearchError("歌詞検索の応答を読み取れませんでした");
  }
  if (!Array.isArray(data)) throw new LyricsSearchError("歌詞検索の応答を読み取れませんでした");
  const candidates = data
    .map(normalizeCandidate)
    .filter((c): c is LyricsCandidate => c !== null && !c.instrumental
      && !!(c.syncedLyrics?.trim() || c.plainLyrics?.trim()));
  // 同期歌詞ありを先に（字幕タイミングまで付くため）。
  return candidates.sort((a, b) =>
    Number(!!b.syncedLyrics?.trim()) - Number(!!a.syncedLyrics?.trim()));
}

function normalizeCandidate(raw: unknown): LyricsCandidate | null {
  if (!raw || typeof raw !== "object") return null;
  const r = raw as Record<string, unknown>;
  const str = (v: unknown) => (typeof v === "string" ? v : "");
  const strOrNull = (v: unknown) => (typeof v === "string" && v ? v : null);
  if (typeof r.id !== "number" || !str(r.trackName)) return null;
  return {
    id: r.id,
    trackName: str(r.trackName),
    artistName: str(r.artistName),
    albumName: str(r.albumName),
    duration: typeof r.duration === "number" ? r.duration : 0,
    instrumental: r.instrumental === true,
    plainLyrics: strOrNull(r.plainLyrics),
    syncedLyrics: strOrNull(r.syncedLyrics),
  };
}

/**
 * LRC形式（[mm:ss.xx] 行）をタイミング列に変換する。
 * 1行に複数タイムスタンプがある形式、[offset:±ms]、メタデータ行に対応。
 * 空行（間奏マーカー）は text:"" のまま残し、字幕を消す区間として使う。
 */
export function parseLrc(lrc: string): LyricTiming[] {
  let offsetMs = 0;
  const out: LyricTiming[] = [];
  for (const rawLine of lrc.split(/\r?\n/)) {
    const offset = rawLine.match(/^\[offset:\s*([+-]?\d+)\s*\]/i);
    if (offset) { offsetMs = Number(offset[1]); continue; }
    const stamps = [...rawLine.matchAll(/\[(\d+):(\d{1,2})(?:[.:](\d{1,3}))?\]/g)];
    if (!stamps.length) continue;
    const text = rawLine.replace(/\[(\d+):(\d{1,2})(?:[.:](\d{1,3}))?\]/g, "").trim();
    for (const m of stamps) {
      const frac = m[3] ? Number(m[3].padEnd(3, "0")) / 1000 : 0;
      const start = Number(m[1]) * 60 + Number(m[2]) + frac - offsetMs / 1000;
      out.push({ text, start: Math.max(0, start) });
    }
  }
  out.sort((a, b) => a.start - b.start);
  // 先頭の空行は字幕を消す意味がないので落とす。末尾も同様。
  while (out.length && !out[0].text) out.shift();
  while (out.length && !out[out.length - 1].text) out.pop();
  return out;
}

/** 候補を取り込み用に変換する。同期歌詞があればタイミング付き。 */
export function candidateToLyrics(c: LyricsCandidate): {
  lyrics: string; timings: LyricTiming[] | null;
} {
  if (c.syncedLyrics?.trim()) {
    const timings = parseLrc(c.syncedLyrics);
    if (timings.some((t) => t.text)) {
      return { lyrics: timings.filter((t) => t.text).map((t) => t.text).join("\n"), timings };
    }
  }
  const lines = (c.plainLyrics ?? "").split(/\r?\n/).map((s) => s.trim()).filter(Boolean);
  return { lyrics: lines.join("\n"), timings: null };
}
