import { describe, expect, it } from "vitest";
import {
  candidateToLyrics, parseLrc, searchLrclib, LyricsSearchError,
} from "../src/app/lyrics";
import { lyricCues, normalizeUtaite } from "../src/app/utaite";
import {
  alignLinesToTimings, chunksToTimings, toMono16k,
} from "../src/app/transcribe";

// 架空の歌詞（実在曲の歌詞はテストにも入れない）
const SYNCED = "[00:01.00] あさのひかり\n[00:04.50] ゆれるかぜ\n[00:08.00] \n[00:10.25] うたごえひびく\n";
const PLAIN = "あさのひかり\nゆれるかぜ\nうたごえひびく\n";

function mockFetch(body: unknown, status = 200, headers: Record<string, string> = {}) {
  const calls: { url: string; init?: RequestInit }[] = [];
  const fn = async (url: string, init?: RequestInit) => {
    calls.push({ url, init });
    return new Response(JSON.stringify(body), { status, headers });
  };
  return { fn, calls };
}

describe("LRCLIB検索（モック応答）", () => {
  it("曲名・アーティストで検索し、同期歌詞ありを先に並べる", async () => {
    const { fn, calls } = mockFetch([
      { id: 1, trackName: "曲A", artistName: "歌手A", albumName: "盤A", duration: 200,
        instrumental: false, plainLyrics: PLAIN, syncedLyrics: null },
      { id: 2, trackName: "曲A", artistName: "歌手A", albumName: "盤B", duration: 201,
        instrumental: false, plainLyrics: PLAIN, syncedLyrics: SYNCED },
      { id: 3, trackName: "曲A (inst)", artistName: "歌手A", albumName: "",
        duration: 200, instrumental: true, plainLyrics: null, syncedLyrics: null },
    ]);
    const found = await searchLrclib("曲A", "歌手A", fn);
    expect(found.map((c) => c.id)).toEqual([2, 1]);
    const url = new URL(calls[0].url);
    expect(url.origin + url.pathname).toBe("https://lrclib.net/api/search");
    expect(url.searchParams.get("track_name")).toBe("曲A");
    expect(url.searchParams.get("artist_name")).toBe("歌手A");
    // クライアント識別（利用条件）
    const h = calls[0].init?.headers as Record<string, string>;
    expect(h["X-User-Agent"]).toContain("utAIte WR-25");
  });

  it("候補なしは空配列、曲名なしはエラー", async () => {
    const { fn } = mockFetch([]);
    expect(await searchLrclib("無い曲", "", fn)).toEqual([]);
    await expect(searchLrclib("  ", "", fn)).rejects.toBeInstanceOf(LyricsSearchError);
  });

  it("429はRetry-Afterを尊重して知らせる（自動リトライしない）", async () => {
    const { fn, calls } = mockFetch({}, 429, { "Retry-After": "30" });
    const err = await searchLrclib("曲A", "", fn).catch((e) => e);
    expect(err).toBeInstanceOf(LyricsSearchError);
    expect(err.retryAfterSec).toBe(30);
    expect(calls.length).toBe(1);
  });

  it("ネットワーク不可・API障害でも例外として扱える", async () => {
    const down = async () => { throw new TypeError("fetch failed"); };
    await expect(searchLrclib("曲A", "", down)).rejects.toThrow("ネットワーク");
    const { fn } = mockFetch({}, 500);
    await expect(searchLrclib("曲A", "", fn)).rejects.toThrow("HTTP 500");
    const bad = async () => new Response("not json", { status: 200 });
    await expect(searchLrclib("曲A", "", bad)).rejects.toBeInstanceOf(LyricsSearchError);
  });
});

describe("LRC取り込み", () => {
  it("同期歌詞は行タイミング付きで入る（間奏の空行は字幕消しマーカー）", () => {
    const { lyrics, timings } = candidateToLyrics({
      id: 2, trackName: "曲A", artistName: "歌手A", albumName: "", duration: 201,
      instrumental: false, plainLyrics: PLAIN, syncedLyrics: SYNCED,
    });
    expect(lyrics).toBe("あさのひかり\nゆれるかぜ\nうたごえひびく");
    expect(timings).toEqual([
      { text: "あさのひかり", start: 1 },
      { text: "ゆれるかぜ", start: 4.5 },
      { text: "", start: 8 },
      { text: "うたごえひびく", start: 10.25 },
    ]);
  });

  it("プレーンのみは行分割してタイミングなし", () => {
    const { lyrics, timings } = candidateToLyrics({
      id: 1, trackName: "曲A", artistName: "歌手A", albumName: "", duration: 200,
      instrumental: false, plainLyrics: PLAIN, syncedLyrics: null,
    });
    expect(lyrics.split("\n").length).toBe(3);
    expect(timings).toBeNull();
  });

  it("複数タイムスタンプ・offset・メタデータ行に対応", () => {
    const timings = parseLrc(
      "[ti:曲A]\n[offset:+500]\n[00:02.00][00:12.00] くりかえし\n[00:05.5] つぎの行\n");
    expect(timings).toEqual([
      { text: "くりかえし", start: 1.5 },
      { text: "つぎの行", start: 5 },
      { text: "くりかえし", start: 11.5 },
    ]);
  });
});

describe("字幕タイミング: 同期歌詞優先＋全体ずらし", () => {
  const state = {
    lyrics: "あさのひかり\nゆれるかぜ\nうたごえひびく",
    lyricTimings: [
      { text: "あさのひかり", start: 1 },
      { text: "ゆれるかぜ", start: 4.5 },
      { text: "", start: 8 },
      { text: "うたごえひびく", start: 10.25 },
    ],
    lyricOffsetSec: 0.5,
  };
  it("LRCタイミングが推定より優先され、ずらしが効く", () => {
    const cues = lyricCues(state, [{ start: 0, end: 14 }], 14);
    expect(cues.map((c) => [c.text, c.start, c.end])).toEqual([
      ["あさのひかり", 1.5, 5],
      ["ゆれるかぜ", 5, 8.5],
      ["", 8.5, 10.75],
      ["うたごえひびく", 10.75, 14.5],
    ]);
  });
  it("タイミングが無ければ推定に落ちる", () => {
    const cues = lyricCues({ ...state, lyricTimings: null }, [], 12);
    expect(cues.length).toBe(3);
    expect(cues[0].start).toBeGreaterThanOrEqual(0);
  });
  it("保存・復元でタイミングと出典が残る", () => {
    const saved = JSON.parse(JSON.stringify({
      ...state, lyricsSource: "lrclib", artist: "歌手A",
    }));
    const u = normalizeUtaite(saved);
    expect(u.lyricTimings).toEqual(state.lyricTimings);
    expect(u.lyricsSource).toBe("lrclib");
    expect(u.artist).toBe("歌手A");
    // 壊れたタイミングは落として推定に戻る
    expect(normalizeUtaite({ lyricTimings: [{ text: 1, start: "x" }] } as never)
      .lyricTimings).toBeNull();
  });
});

describe("文字起こしの純粋部品", () => {
  it("モノラル16kHzへ変換する", () => {
    const ch = new Float32Array(48000).fill(0.5);
    const out = toMono16k([ch, ch], 48000);
    expect(out.length).toBe(16000);
    expect(out[100]).toBeCloseTo(0.5);
    expect(toMono16k([], 48000).length).toBe(0);
  });

  it("チャンクを曲内時刻の行タイミングへ", () => {
    expect(chunksToTimings([
      { text: " あさのひかり ", timestamp: [1, 4] },
      { text: "", timestamp: [4, 5] },
      { text: "ゆれるかぜ", timestamp: [5, null] },
    ], 2)).toEqual([
      { text: "あさのひかり", start: 3 },
      { text: "ゆれるかぜ", start: 7 },
    ]);
  });

  it("正しい歌詞行へ文字起こしタイミングを割り当てる", () => {
    const aligned = alignLinesToTimings(
      ["あさのひかり", "ゆれるかぜ", "うたごえひびく"],
      [
        { text: "あさのひかりゆれる", start: 1 },
        { text: "かぜうたごえひびく", start: 7 },
      ],
    );
    expect(aligned.map((t) => t.text)).toEqual(
      ["あさのひかり", "ゆれるかぜ", "うたごえひびく"]);
    expect(aligned[0].start).toBe(1);
    expect(aligned[1].start).toBeGreaterThan(1);
    expect(aligned[2].start).toBeGreaterThan(aligned[1].start);
    expect(aligned[2].start).toBeLessThanOrEqual(10);
  });
});
