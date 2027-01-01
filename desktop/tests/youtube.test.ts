import { describe, expect, it } from "vitest";
import {
  buildSearchQuery, clampOffsetMs, formatDurationSec, normalizeYoutubeSelection,
  parseVideoId, playerErrorMessage, searchPageUrl, searchYoutube,
  shiftClipTiming, watchUrl,
  youtubeCreditLines,
} from "../src/app/youtube";
import { buildPostText, defaultUtaite, normalizeUtaite } from "../src/app/utaite";

const ID = "dQw4w9WgXcQ";

describe("動画URL/ID解析", () => {
  it("watch / youtu.be / shorts / live / embed / music / 素のID", () => {
    expect(parseVideoId(`https://www.youtube.com/watch?v=${ID}`)).toBe(ID);
    expect(parseVideoId(`https://www.youtube.com/watch?v=${ID}&t=42s&list=PLx`)).toBe(ID);
    expect(parseVideoId(`https://youtu.be/${ID}?si=abc`)).toBe(ID);
    expect(parseVideoId(`https://www.youtube.com/shorts/${ID}`)).toBe(ID);
    expect(parseVideoId(`https://www.youtube.com/live/${ID}?feature=share`)).toBe(ID);
    expect(parseVideoId(`https://www.youtube-nocookie.com/embed/${ID}`)).toBe(ID);
    expect(parseVideoId(`https://music.youtube.com/watch?v=${ID}`)).toBe(ID);
    expect(parseVideoId(`https://m.youtube.com/watch?v=${ID}`)).toBe(ID);
    expect(parseVideoId(ID)).toBe(ID);
    expect(parseVideoId(`  youtube.com/watch?v=${ID}  `)).toBe(ID);
  });
  it("不正な入力は null", () => {
    expect(parseVideoId("")).toBeNull();
    expect(parseVideoId("夜に駆ける カラオケ")).toBeNull();
    expect(parseVideoId("https://example.com/watch?v=" + ID)).toBeNull();
    expect(parseVideoId("https://www.youtube.com/watch?v=short")).toBeNull();
    expect(parseVideoId("https://www.youtube.com/@somechannel")).toBeNull();
    expect(parseVideoId("https://youtu.be/")).toBeNull();
    expect(parseVideoId(ID + "x")).toBeNull();
  });
});

describe("検索クエリ組み立て", () => {
  it("カラオケ優先ONで付加し、重複しない", () => {
    expect(buildSearchQuery("夜に駆ける", true)).toBe("夜に駆ける カラオケ");
    expect(buildSearchQuery("夜に駆ける カラオケ", true)).toBe("夜に駆ける カラオケ");
    expect(buildSearchQuery("song karaoke", true)).toBe("song karaoke");
    expect(buildSearchQuery("夜に駆ける", false)).toBe("夜に駆ける");
    expect(buildSearchQuery("  夜に  駆ける ", true)).toBe("夜に 駆ける カラオケ");
    expect(buildSearchQuery("   ", true)).toBe("");
  });
  it("検索ページURLは曲名＋カラオケでYouTube検索を開く", () => {
    const page = searchPageUrl("夜に駆ける", true);
    expect(page.startsWith("https://www.youtube.com/results?search_query=")).toBe(true);
    expect(page).toContain(encodeURIComponent("夜に駆ける カラオケ"));
    expect(searchPageUrl("   ", true)).toBe("https://www.youtube.com/");
  });
});

describe("検索fetch", () => {
  const okFetch = async (input: string) => {
    expect(input).toContain("/yt/search?q=");
    expect(input).toContain(encodeURIComponent("夜に駆ける カラオケ"));
    return new Response(JSON.stringify({
      ok: true, cached: true, nextPageToken: "tok",
      items: [
        { videoId: ID, title: "曲 カラオケ", channelTitle: "ch", thumbnailUrl: "https://i.ytimg.com/x.jpg", durationSec: 225 },
        { videoId: "bad", title: "壊れた項目", channelTitle: "", thumbnailUrl: "", durationSec: null },
        { videoId: "jfKfPfyJRdk", title: "長さ不明", channelTitle: "ch2", thumbnailUrl: "", durationSec: null },
      ],
    }), { status: 200, headers: { "content-type": "application/json" } });
  };
  it("200応答を型付きで返し、不正項目を落とす", async () => {
    const r = await searchYoutube("夜に駆ける カラオケ", { fetchFn: okFetch as never });
    expect(r.ok).toBe(true);
    if (r.ok) {
      expect(r.cached).toBe(true);
      expect(r.nextPageToken).toBe("tok");
      expect(r.items).toHaveLength(2);
      expect(r.items[0].durationSec).toBe(225);
      expect(r.items[1].durationSec).toBeNull();
    }
  });
  it("503 search_not_configured は理由とURL案内を返す", async () => {
    const r = await searchYoutube("曲", {
      fetchFn: (async () => new Response(JSON.stringify({
        ok: false, error: "search_not_configured", message: "検索は未設定です",
      }), { status: 503 })) as never,
    });
    expect(r).toEqual({ ok: false, error: "search_not_configured", message: "検索は未設定です", status: 503 });
  });
  it("message欠落時は既定文言、通信失敗は network、空クエリは bad_query", async () => {
    const quota = await searchYoutube("曲", {
      fetchFn: (async () => new Response(JSON.stringify({ ok: false, error: "quota_exceeded" }), { status: 429 })) as never,
    });
    expect(quota.ok).toBe(false);
    if (!quota.ok) expect(quota.message).toContain("URL");
    const net = await searchYoutube("曲", {
      fetchFn: (async () => { throw new Error("offline"); }) as never,
    });
    expect(net.ok).toBe(false);
    if (!net.ok) expect(net.error).toBe("network");
    const empty = await searchYoutube("  ");
    expect(empty.ok).toBe(false);
    if (!empty.ok) expect(empty.error).toBe("bad_query");
  });
});

describe("プレーヤーエラー文言", () => {
  it("2/5/100/101/150/153 と未知コード", () => {
    for (const code of [2, 5, 100, 101, 150, 153, 999]) {
      expect(playerErrorMessage(code).length).toBeGreaterThan(10);
    }
    expect(playerErrorMessage(101)).toContain("埋め込み");
    expect(playerErrorMessage(150)).toBe(playerErrorMessage(101));
    expect(playerErrorMessage(100)).toContain("見つかりません");
  });
});

describe("ずれ補正の適用計算", () => {
  const clip = { startTime: 0.2, offset: 0, duration: 10, totalDuration: 10 };
  it("+で前へ。開始位置を詰め、割る分は頭を削る", () => {
    expect(shiftClipTiming(clip, 100)).toMatchObject({ startTime: 0.1, offset: 0, duration: 10, appliedMs: 100 });
    const big = shiftClipTiming(clip, 500);
    expect(big.startTime).toBe(0);
    expect(big.offset).toBeCloseTo(0.3);
    expect(big.duration).toBeCloseTo(9.7);
    expect(big.appliedMs).toBe(500);
  });
  it("-で後ろへ。削った頭を先に復元し、往復で素材が失われない", () => {
    const moved = shiftClipTiming(clip, 500);
    const back = shiftClipTiming(moved, -500);
    expect(back.offset).toBeCloseTo(0);
    expect(back.duration).toBeCloseTo(10);
    expect(back.startTime).toBeCloseTo(0.2);
    const later = shiftClipTiming(clip, -300);
    expect(later.startTime).toBeCloseTo(0.5);
    expect(later.appliedMs).toBe(-300);
  });
  it("削りすぎは最低長で止まり、clampOffsetMs が範囲を守る", () => {
    const tiny = shiftClipTiming({ startTime: 0, offset: 0, duration: 0.1, totalDuration: 0.1 }, 5000);
    expect(tiny.duration).toBeCloseTo(0.05);
    expect(tiny.appliedMs).toBe(50);
    expect(clampOffsetMs(99999)).toBe(2000);
    expect(clampOffsetMs(-99999)).toBe(-2000);
    expect(clampOffsetMs(Number.NaN)).toBe(0);
  });
});

describe("保存互換と投稿文クレジット", () => {
  it("normalizeYoutubeSelection は不正値を null にし offset を丸める", () => {
    expect(normalizeYoutubeSelection(undefined)).toBeNull();
    expect(normalizeYoutubeSelection({ videoId: "bad" })).toBeNull();
    expect(normalizeYoutubeSelection({ videoId: ID, title: "曲", channel: "ch", offsetMs: 99999 }))
      .toEqual({ videoId: ID, title: "曲", channel: "ch", offsetMs: 2000 });
  });
  it("UtaiteState.youtube は既定 null、旧保存互換、保存値保持", () => {
    expect(defaultUtaite().youtube).toBeNull();
    expect(normalizeUtaite({ title: "曲" }).youtube).toBeNull();
    const sel = { videoId: ID, title: "曲 カラオケ", channel: "ch", offsetMs: 150 };
    expect(normalizeUtaite({ youtube: sel }).youtube).toEqual(sel);
    expect(normalizeUtaite({ youtube: { videoId: "bad" } as never }).youtube).toBeNull();
  });
  it("buildPostText はYouTube使用時のみ元動画リンクとクレジット欄を入れる", () => {
    const plain = buildPostText("夜に駆ける");
    expect(plain).not.toContain("youtube.com");
    const sel = { videoId: ID, title: "夜に駆ける カラオケ", channel: "カラオケch", offsetMs: 0 };
    const text = buildPostText("夜に駆ける", [], sel);
    expect(text).toContain(`伴奏元動画：夜に駆ける カラオケ（カラオケch）`);
    expect(text).toContain(watchUrl(ID));
    expect(text).toContain("クレジット：");
    expect(youtubeCreditLines({ ...sel, channel: "" })[0]).toBe("伴奏元動画：夜に駆ける カラオケ");
  });
  it("formatDurationSec", () => {
    expect(formatDurationSec(225)).toBe("3:45");
    expect(formatDurationSec(3725)).toBe("1:02:05");
    expect(formatDurationSec(null)).toBe("");
  });
});
