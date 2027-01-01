import { describe, expect, it } from "vitest";
import {
  layoutLyric, layoutNextLine, subtitleMetrics, tokenizeLyric,
  type MeasureFn,
} from "../src/app/subtitleLayout";

/** 全角=1em、半角=0.55em の疑似実測（Canvas実測の代わり） */
const measure: MeasureFn = (text, size) =>
  [...text].reduce((sum, ch) => sum + (/[ -~]/.test(ch) ? 0.55 : 1) * size, 0);

const PORTRAIT: [number, number] = [720, 1280];
const SQUARE: [number, number] = [960, 960];
const WIDE: [number, number] = [1280, 720];

describe("字幕寸法（分析 UTAITE-VIDEO-ANALYSIS.md の定番値）", () => {
  it("縦は安全領域内: 下端70%・中心45%・最大幅74%", () => {
    const m = subtitleMetrics(...PORTRAIT, "subtitle");
    expect(m.bottomRatio).toBeLessThanOrEqual(0.72);
    expect(m.bottomRatio).toBeGreaterThanOrEqual(0.65);
    expect(m.cxRatio).toBeCloseTo(0.45);
    expect(m.maxWidth / PORTRAIT[0]).toBeGreaterThanOrEqual(0.72);
    expect(m.maxWidth / PORTRAIT[0]).toBeLessThanOrEqual(0.80);
    // 1080幅換算で56-84pxの範囲（720幅では37-56px）
    expect(m.capSize).toBeGreaterThanOrEqual(37);
    expect(m.capSize).toBeLessThanOrEqual(56);
  });

  it("横は下部型32-48px・最大幅84-90%、中央型は大きく", () => {
    const sub = subtitleMetrics(...WIDE, "subtitle");
    expect(sub.capSize).toBeGreaterThanOrEqual(32);
    expect(sub.capSize).toBeLessThanOrEqual(48);
    expect(sub.maxWidth / WIDE[0]).toBeGreaterThanOrEqual(0.84);
    expect(sub.maxWidth / WIDE[0]).toBeLessThanOrEqual(0.90);
    expect(sub.bottomRatio).toBeGreaterThanOrEqual(0.82);
    expect(sub.bottomRatio).toBeLessThanOrEqual(0.90);
    const karaoke = subtitleMetrics(...WIDE, "karaoke");
    expect(karaoke.capSize).toBeGreaterThan(sub.capSize);
    expect(karaoke.capSize).toBeLessThanOrEqual(73); // 中央型72-110pxの2/3換算
  });

  it("次行は現在行の60-75%", () => {
    for (const dims of [PORTRAIT, SQUARE, WIDE]) {
      for (const kind of ["subtitle", "karaoke", "lyrics", "jacket"] as const) {
        const m = subtitleMetrics(...dims, kind);
        expect(m.nextRatio).toBeGreaterThanOrEqual(0.6);
        expect(m.nextRatio).toBeLessThanOrEqual(0.75);
      }
    }
  });
});

describe("layoutLyric（最大2行・収まる最大サイズ）", () => {
  const opts = (dims: [number, number]) => {
    const m = subtitleMetrics(...dims, "subtitle");
    return { maxWidth: m.maxWidth, capSize: m.capSize, minSize: m.minSize, maxLines: 2 };
  };

  it("短い行は上限サイズで1行、画面幅の半分以上を占める", () => {
    const layout = layoutLyric("晴れたる青空", measure, opts(PORTRAIT));
    expect(layout.lines).toHaveLength(1);
    expect(layout.fontSize).toBe(Math.floor(subtitleMetrics(...PORTRAIT, "subtitle").capSize));
    expect(layout.blockWidth).toBeGreaterThan(PORTRAIT[0] * 0.4);
  });

  it("長い行は縮小一辺倒でなく2行に折り返して読める大きさを保つ", () => {
    const long = "あの日見た花の名前を僕達はまだ知らないまま歩いていく";
    const layout = layoutLyric(long, measure, opts(PORTRAIT));
    expect(layout.lines).toHaveLength(2);
    expect(layout.fontSize).toBeGreaterThanOrEqual(subtitleMetrics(...PORTRAIT, "subtitle").minSize);
    for (const line of layout.lines) {
      expect(line.width).toBeLessThanOrEqual(opts(PORTRAIT).maxWidth);
    }
    expect(layout.lines.map((l) => l.text).join("")).toBe(long);
  });

  it("極端に長い行は下限サイズで2行目を…切りにして崩れない", () => {
    const layout = layoutLyric("あ".repeat(80), measure, opts(PORTRAIT));
    expect(layout.lines).toHaveLength(2);
    expect(layout.lines[1].text.endsWith("…")).toBe(true);
    expect(layout.fontSize).toBe(Math.floor(subtitleMetrics(...PORTRAIT, "subtitle").minSize));
  });

  it("空行・空白だけは空レイアウト", () => {
    expect(layoutLyric("", measure, opts(PORTRAIT)).lines).toEqual([]);
    expect(layoutLyric("   ", measure, opts(PORTRAIT)).blockHeight).toBe(0);
  });

  it("英語は単語単位で折り返し、単語を割らない", () => {
    const text = "We are the champions of the world tonight";
    const layout = layoutLyric(text, measure, opts(WIDE));
    expect(layout.lines.length).toBeLessThanOrEqual(2);
    const joined = layout.lines.map((l) => l.text).join(" ");
    expect(joined.replace(/\s+/g, " ")).toBe(text);
    for (const line of layout.lines) {
      expect(line.width).toBeLessThanOrEqual(opts(WIDE).maxWidth);
    }
  });

  it("行の文字範囲が元テキストと対応する（カラオケ進捗用）", () => {
    const text = "晴れたる青空に漂う雲よ小鳥は歌えり";
    const layout = layoutLyric(text, measure, opts(PORTRAIT));
    for (const line of layout.lines) {
      expect(text.slice(line.startChar, line.endChar)).toBe(line.text);
    }
  });

  it("全画面比・全スタイルで現在行が最大幅に収まる", () => {
    const samples = ["短い", "晴れたる青空", "あの日見た花の名前を僕達はまだ知らない", "Hello world, this is a long English lyric line"];
    for (const dims of [PORTRAIT, SQUARE, WIDE]) {
      for (const kind of ["subtitle", "karaoke", "lyrics", "jacket"] as const) {
        const m = subtitleMetrics(...dims, kind);
        for (const sample of samples) {
          const layout = layoutLyric(sample, measure, {
            maxWidth: m.maxWidth, capSize: m.capSize, minSize: m.minSize, maxLines: 2,
          });
          expect(layout.lines.length).toBeLessThanOrEqual(2);
          for (const line of layout.lines) expect(line.width).toBeLessThanOrEqual(m.maxWidth + 0.01);
        }
      }
    }
  });
});

describe("layoutNextLine / tokenizeLyric", () => {
  it("次行は1行で現在行より小さく、長ければ…切り", () => {
    const m = subtitleMetrics(...PORTRAIT, "subtitle");
    const next = layoutNextLine("漂う雲よ", measure, ...PORTRAIT, "subtitle", m.capSize);
    expect(next.lines).toHaveLength(1);
    expect(next.fontSize).toBeLessThan(m.capSize);
    expect(next.fontSize).toBeGreaterThanOrEqual(m.capSize * 0.55);
    const longNext = layoutNextLine("あ".repeat(40), measure, ...PORTRAIT, "subtitle", m.capSize);
    expect(longNext.lines).toHaveLength(1);
    expect(longNext.lines[0].text.endsWith("…")).toBe(true);
  });

  it("英単語をまとめ、日本語は1文字ずつ、空白は直前に付く", () => {
    const tokens = tokenizeLyric("Hello 世界 again");
    expect(tokens.map((t) => t.text)).toEqual(["Hello ", "世", "界 ", "again"]);
  });
});
