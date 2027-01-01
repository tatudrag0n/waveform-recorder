import { describe, expect, it } from "vitest";
import {
  fullLyricsLineAlpha, fullLyricsPlan, textPvPlan, TEXT_PV_ANIMS,
} from "../src/app/lyricStyles";
import type { LyricCue } from "../src/app/utaite";
import { characterBoxFor, characterRect } from "../src/app/video";
import { defaultUtaite } from "../src/app/utaite";

/** 50行・1行3秒の長文歌詞キュー */
function longCues(n = 50): LyricCue[] {
  return Array.from({ length: n }, (_, i) => ({
    text: `${i + 1}行目の歌詞フレーズです`,
    start: i * 3,
    end: i * 3 + 3,
  }));
}

describe("全歌詞（full-lyrics）", () => {
  it("50行でも現在行が中央に来て、読める大きさを保つ", () => {
    const cues = longCues();
    for (const [w, h] of [[720, 1280], [1280, 720], [960, 960]] as const) {
      const plan = fullLyricsPlan(cues, 25 * 3 + 1.5, w, h);
      expect(plan.lines).toHaveLength(50);
      expect(plan.current).toBe(25);
      expect(plan.scrollLine).toBeCloseTo(25, 5);
      expect(plan.fontSize).toBeGreaterThanOrEqual(34);
      expect(plan.currentSize).toBeGreaterThan(plan.fontSize);
      expect(plan.visibleCount).toBeGreaterThanOrEqual(7);
      expect(plan.visibleCount).toBeLessThan(50);
    }
  });

  it("行が切り替わった直後は滑らかにスクロールする", () => {
    const cues = longCues();
    const just = fullLyricsPlan(cues, 25 * 3 + 0.05, 720, 1280);
    const mid = fullLyricsPlan(cues, 25 * 3 + 0.22, 720, 1280);
    const settled = fullLyricsPlan(cues, 25 * 3 + 1.0, 720, 1280);
    expect(just.scrollLine).toBeGreaterThan(24);
    expect(just.scrollLine).toBeLessThan(mid.scrollLine);
    expect(mid.scrollLine).toBeLessThan(settled.scrollLine);
    expect(settled.scrollLine).toBeCloseTo(25, 5);
  });

  it("冒頭と末尾ではスクロールが端で止まり、全行が収まれば固定される", () => {
    const cues = longCues();
    const head = fullLyricsPlan(cues, 0.5, 720, 1280);
    expect(head.current).toBe(0);
    expect(head.scrollLine).toBeLessThan(head.visibleCount / 2);
    const tail = fullLyricsPlan(cues, 49 * 3 + 1.5, 720, 1280);
    expect(tail.current).toBe(49);
    expect(tail.scrollLine).toBeGreaterThan(49 - tail.visibleCount / 2);
    expect(tail.scrollLine).toBeLessThanOrEqual(49);

    const few = fullLyricsPlan(longCues(5), 7, 720, 1280);
    expect(few.scrollLine).toBe(2); // 5行は中央固定
    const fewLater = fullLyricsPlan(longCues(5), 13, 720, 1280);
    expect(fewLater.scrollLine).toBe(2);
  });

  it("開始前は現在行なし、空行キューは表示行から除く", () => {
    const cues: LyricCue[] = [
      { text: "", start: 0, end: 2 },
      { text: "最初の行", start: 2, end: 5 },
      { text: "次の行", start: 5, end: 8 },
    ];
    const before = fullLyricsPlan(cues, 1, 720, 1280);
    expect(before.lines).toHaveLength(2);
    expect(before.current).toBe(-1);
    const during = fullLyricsPlan(cues, 3, 720, 1280);
    expect(during.current).toBe(0);
  });

  it("現在行が最も濃く、離れるほど薄くなる", () => {
    const plan = fullLyricsPlan(longCues(), 25 * 3 + 1.5, 720, 1280);
    const centerY = (plan.viewTop + plan.viewBottom) / 2;
    const cur = fullLyricsLineAlpha(plan, 25, centerY);
    const near = fullLyricsLineAlpha(plan, 27, centerY + 2 * plan.lineHeight);
    const far = fullLyricsLineAlpha(plan, 29, centerY + 4 * plan.lineHeight);
    expect(cur).toBe(1);
    expect(near).toBeLessThan(cur);
    expect(far).toBeLessThan(near);
    expect(far).toBeGreaterThan(0);
  });
});

describe("文字PV（text-pv）", () => {
  const cues: LyricCue[] = [
    { text: "行くよ", start: 0, end: 3 },
    { text: "夜空を駆け抜けて", start: 3, end: 6 },
    { text: "君の声が聞こえる場所まで走っていく", start: 6, end: 9 },
    { text: "あ", start: 9, end: 12 },
    { text: "五つ目のフレーズ", start: 12, end: 15 },
  ];

  it("フレーズごとに出現アニメーションが切り替わる", () => {
    const anims = cues.map((c, i) => textPvPlan(cues, i, c.start + 1, 720, 1280)?.anim);
    expect(anims).toEqual(["fade", "slide", "zoom", "typewriter", "fade"]);
    expect(new Set(TEXT_PV_ANIMS).size).toBe(4);
  });

  it("短いフレーズは特大、長いフレーズも読める大きさを保つ", () => {
    const short = textPvPlan(cues, 0, 1, 720, 1280)!;
    const mid = textPvPlan(cues, 1, 4, 720, 1280)!;
    const long = textPvPlan(cues, 2, 7, 720, 1280)!;
    expect(short.capSize).toBeGreaterThan(mid.capSize);
    expect(mid.capSize).toBeGreaterThan(long.capSize);
    expect(short.capSize).toBeGreaterThanOrEqual(120); // 縦720幅で特大
    expect(long.capSize).toBeGreaterThanOrEqual(48);
    // 横画面でも短いフレーズは大きく
    expect(textPvPlan(cues, 0, 1, 1280, 720)!.capSize).toBeGreaterThanOrEqual(120);
  });

  it("配置は中央基本でフレーズごとに少し変わる", () => {
    const plans = cues.map((c, i) => textPvPlan(cues, i, c.start + 1, 720, 1280)!);
    for (const p of plans) {
      expect(Math.abs(p.cxRatio - 0.46)).toBeLessThanOrEqual(0.06);
      expect(Math.abs(p.cyRatio - 0.47)).toBeLessThanOrEqual(0.05);
    }
    expect(new Set(plans.map((p) => p.cxRatio)).size).toBeGreaterThan(2);
  });

  it("出現と退場で不透明度が変わり、間奏では null", () => {
    const entering = textPvPlan(cues, 1, 3.05, 720, 1280)!;
    const settled = textPvPlan(cues, 1, 4.5, 720, 1280)!;
    const leaving = textPvPlan(cues, 1, 5.95, 720, 1280)!;
    expect(entering.alpha).toBeLessThan(settled.alpha);
    expect(settled.alpha).toBeCloseTo(1, 5);
    expect(leaving.alpha).toBeLessThan(0.5);
    const gap: LyricCue[] = [
      { text: "一行目", start: 0, end: 3 },
      { text: "", start: 3, end: 6 },
    ];
    expect(textPvPlan(gap, 1, 4, 720, 1280)).toBeNull();
    expect(textPvPlan(cues, 0, -1, 720, 1280)).toBeNull();
  });

  it("1文字ずつ表示は進捗に応じて文字数が増える", () => {
    const early = textPvPlan(cues, 3, 9.05, 720, 1280)!;
    const done = textPvPlan(cues, 3, 10.5, 720, 1280)!;
    expect(early.anim).toBe("typewriter");
    expect(done.shownChars).toBe(done.totalChars);
    const multi: LyricCue[] = [
      { text: "あいうえおかきくけこ", start: 0, end: 4 },
      { text: "さしすせそたちつてと", start: 4, end: 8 },
      { text: "なにぬねのはひふへほ", start: 8, end: 12 },
      { text: "まみむめもやゆよらり", start: 12, end: 16 },
    ];
    const typing = textPvPlan(multi, 3, 12.2, 720, 1280)!;
    expect(typing.shownChars).toBeGreaterThan(0);
    expect(typing.shownChars).toBeLessThan(typing.totalChars);
  });
});

describe("立ち絵の位置・大きさ（書き出し描画への反映）", () => {
  const img = { naturalWidth: 400, naturalHeight: 800 };

  it("オフセットとスケールが矩形に反映され、はみ出しも許す", () => {
    const base = defaultUtaite();
    const r0 = characterRect(base, img, 720, 1280)!;
    const moved = {
      ...base,
      character: { ...base.character, offsetX: 0.25, offsetY: 0.1, scale: 1.56 },
    };
    const r1 = characterRect(moved, img, 720, 1280)!;
    expect(r1.width).toBeCloseTo(r0.width * 2, 0);
    expect(r1.x + r1.width / 2).toBeCloseTo(r0.x + r0.width / 2 + 0.25 * 720, 0);
    expect(r1.y + r1.height).toBeCloseTo(r0.y + r0.height + 0.1 * 1280, 0);
    // 大きくすれば画面からはみ出す（潰されない）
    expect(r1.y).toBeLessThan(0);
  });

  it("既定値では従来の占有率のまま", () => {
    const box = characterBoxFor(defaultUtaite(), 720, 1280);
    expect(box.cx).toBe(360);
    expect(box.bottom).toBeCloseTo(1280 * 0.78, 5);
    expect(box.maxH).toBeCloseTo(1280 * 0.56, 5);
    const wide = characterBoxFor(defaultUtaite(), 1280, 720);
    expect(wide.maxH).toBeCloseTo(720 * 0.88, 5);
  });

  it("円形マスクでは正方形の矩形になる", () => {
    const s = defaultUtaite();
    s.character = { ...s.character, mask: "circle" };
    const r = characterRect(s, img, 720, 1280)!;
    expect(r.width).toBe(r.height);
    expect(characterRect(s, null, 720, 1280)).toBeNull();
  });
});
