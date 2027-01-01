import { describe, expect, it } from "vitest";
import {
  ACCENTS, BASES, composeTheme, contrastRatio, migrateLegacyThemeName,
  resolveThemeSelection,
} from "../src/app/themes";
import { normalizeUtaite, videoThemeFrom } from "../src/app/utaite";

const PANEL = "#141417"; // black LCD, fixed

describe("テーマ2軸: 全32組み合わせのコントラスト", () => {
  for (const base of BASES) {
    for (const accent of ACCENTS) {
      const t = composeTheme(base.id, accent.id);
      it(`${t.name}: 本文系4.5:1以上`, () => {
        expect(contrastRatio(t.text, t.chassis)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.muted, t.chassis)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.keyText, t.key)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.bezelSilk, t.bezel)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.onInk, t.ink)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.onAccent, t.accent)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.accentDark, t.chassis)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.panelAccent, PANEL)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.warn, t.chassis)).toBeGreaterThanOrEqual(4.5);
      });
      it(`${t.name}: アクセント枠・フォーカス3:1以上`, () => {
        expect(contrastRatio(t.accent, t.chassis)).toBeGreaterThanOrEqual(3.0);
      });
      it(`${t.name}: 動画背景でも読める`, () => {
        const v = videoThemeFrom(base.id, accent.id);
        expect(contrastRatio(v.text, v.bg)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(v.muted, v.bg)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(v.accent, v.bg)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(v.panelAccent, v.panel)).toBeGreaterThanOrEqual(4.5);
      });
    }
  }

  it("ベース4種・アクセント8種", () => {
    expect(BASES.map((b) => b.name)).toEqual(["白", "黒", "シルバー", "ゴールド"]);
    expect(ACCENTS.map((a) => a.name)).toEqual(
      ["紫", "赤", "青", "緑", "橙", "ピンク", "琥珀", "モノクロ"]);
  });

  it("シルク印刷（muted）はアクセントで染まらない", () => {
    for (const base of BASES) {
      const muted = new Set(ACCENTS.map((a) => composeTheme(base.id, a.id).muted));
      expect(muted.size).toBe(1);
    }
  });

  it("モノクロは黒ベースで反転する", () => {
    expect(composeTheme("white", "mono").accent).toBe("#141416");
    expect(composeTheme("black", "mono").accent).toBe("#F4F4F6");
  });
});

describe("旧テーマ名からの移行", () => {
  it("7色すべての移行先", () => {
    expect(migrateLegacyThemeName("白×紫")).toEqual({ base: "white", accent: "purple" });
    expect(migrateLegacyThemeName("黒×紫")).toEqual({ base: "black", accent: "purple" });
    expect(migrateLegacyThemeName("青×白")).toEqual({ base: "white", accent: "blue" });
    expect(migrateLegacyThemeName("緑×白")).toEqual({ base: "white", accent: "green" });
    expect(migrateLegacyThemeName("橙×白")).toEqual({ base: "white", accent: "orange" });
    expect(migrateLegacyThemeName("ピンク×白")).toEqual({ base: "white", accent: "pink" });
    expect(migrateLegacyThemeName("モノクロ")).toEqual({ base: "white", accent: "mono" });
    expect(migrateLegacyThemeName("存在しない")).toBeNull();
    expect(migrateLegacyThemeName(null)).toBeNull();
  });

  it("新キーがあれば優先、無ければ旧キー、どちらも無ければ白×紫", () => {
    expect(resolveThemeSelection({ base: "gold", accent: "red", legacy: "黒×紫" }))
      .toEqual({ base: "gold", accent: "red" });
    expect(resolveThemeSelection({ legacy: "緑×白" }))
      .toEqual({ base: "white", accent: "green" });
    expect(resolveThemeSelection({})).toEqual({ base: "white", accent: "purple" });
    expect(resolveThemeSelection({ base: "bogus", accent: "bogus", legacy: "黒×紫" }))
      .toEqual({ base: "black", accent: "purple" });
  });

  it("プロジェクト保存の旧bgThemeNameも移行する", () => {
    const u = normalizeUtaite({ bgThemeName: "橙×白" } as never);
    expect(u.bgBase).toBe("white");
    expect(u.bgAccent).toBe("orange");
    expect("bgThemeName" in u).toBe(false);
    const v = normalizeUtaite({ bgBase: "gold", bgAccent: "amber" });
    expect(v.bgBase).toBe("gold");
    expect(v.bgAccent).toBe("amber");
  });
});
