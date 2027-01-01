/**
 * Hardware colorways, two independent axes (v0.4.0):
 *   base   = chassis resin/metal, keycaps, silk print, LCD bezel (4 kinds)
 *   accent = the one meaningful highlight color (8 kinds)
 * The palette below is the shared source of truth with the Android app;
 * composeTheme() merges one base + one accent into a ThemeDef.
 * REC red and the black LCD panel never change. Silk print (muted) is
 * always a base-side neutral and is never tinted by the accent.
 *
 * Readability is guaranteed by construction, not by eyeballing 32 combos:
 * composeTheme nudges the accent (in 5% mixes toward black/white) until
 *   accent     vs chassis >= 3.0  (outlines, focus, selected state)
 *   accentDark vs chassis >= 4.5  (accent-colored text on the chassis)
 * and picks onAccent (text on an accent fill) as whichever of near-black /
 * white contrasts more, which is always >= 4.5. On the dark base the bright
 * panelAccent variant becomes the accent. tests/themes.test.ts verifies
 * every combination numerically.
 */
export type BaseId = "white" | "black" | "silver" | "gold";
export type AccentId =
  | "purple" | "red" | "blue" | "green" | "orange" | "pink" | "amber" | "mono";

export interface BaseDef {
  id: BaseId; name: string;
  chassis: string; key: string; keyText: string;
  bezel: string; bezelSilk: string;
  text: string; muted: string; ink: string; onInk: string;
  /** warning text on the chassis (darkened on mid-tone metal bases) */
  warn: string;
  dark: boolean;
  /** silver/gold get a brushed-metal sheen in styles.css */
  metal: boolean;
}

export interface AccentDef {
  id: AccentId; name: string;
  accent: string; accentDark: string;
  /** bright variant for the black LCD panel (and the dark base) */
  panelAccent: string;
}

/** A composed base+accent pair: what applyTheme and the UI consume. */
export interface ThemeDef {
  name: string;
  baseId: BaseId; accentId: AccentId;
  chassis: string; key: string; keyText: string;
  bezel: string; bezelSilk: string;
  text: string; muted: string; ink: string; onInk: string;
  accent: string; accentDark: string; panelAccent: string;
  /** text drawn on top of an accent fill */
  onAccent: string;
  warn: string;
  dark: boolean; metal: boolean;
}

export const BASES: BaseDef[] = [
  { id: "white", name: "白", chassis: "#ECECEE", key: "#F7F7F8", keyText: "#1B1B1F", bezel: "#26262C", bezelSilk: "#E8E8EC", text: "#1B1B1F", muted: "#55555E", ink: "#1B1B1F", onInk: "#FFFFFF", warn: "#B3261E", dark: false, metal: false },
  { id: "black", name: "黒", chassis: "#1D1D21", key: "#34343B", keyText: "#F2F2F5", bezel: "#101013", bezelSilk: "#D8D8DE", text: "#F2F2F5", muted: "#A8A8B2", ink: "#F4F4F6", onInk: "#1B1B1F", warn: "#FF8A80", dark: true, metal: false },
  { id: "silver", name: "シルバー", chassis: "#C9CCD1", key: "#E3E5E8", keyText: "#23262B", bezel: "#2A2D33", bezelSilk: "#EDEEF0", text: "#23262B", muted: "#4E535B", ink: "#23262B", onInk: "#FFFFFF", warn: "#9E1B14", dark: false, metal: true },
  // Champagne gold, not a cheap yellow. muted is darkened from #5C4A1F so
  // silk print keeps 4.5:1 on the mid-tone gold chassis.
  { id: "gold", name: "ゴールド", chassis: "#C9A45C", key: "#E7D3A1", keyText: "#33270F", bezel: "#2E2413", bezelSilk: "#F3E5C3", text: "#2E2410", muted: "#443512", ink: "#2E2410", onInk: "#F7ECD2", warn: "#6E120C", dark: false, metal: true },
];

export const ACCENTS: AccentDef[] = [
  { id: "purple", name: "紫", accent: "#6D28D9", accentDark: "#4C1D95", panelAccent: "#A78BFA" },
  { id: "red", name: "赤", accent: "#C62828", accentDark: "#8E1616", panelAccent: "#FF8A80" },
  { id: "blue", name: "青", accent: "#2B5EA7", accentDark: "#1E4A86", panelAccent: "#8FBBF2" },
  { id: "green", name: "緑", accent: "#2E7D4F", accentDark: "#1F5C39", panelAccent: "#86D8A8" },
  { id: "orange", name: "橙", accent: "#C05A1E", accentDark: "#8F4212", panelAccent: "#FFB37A" },
  { id: "pink", name: "ピンク", accent: "#B84572", accentDark: "#8E3357", panelAccent: "#FFAAC6" },
  { id: "amber", name: "琥珀", accent: "#B45309", accentDark: "#92400E", panelAccent: "#FBBF24" },
  // Monochrome flips on the dark base (handled in composeTheme).
  { id: "mono", name: "モノクロ", accent: "#141416", accentDark: "#000000", panelAccent: "#FFFFFF" },
];

export const baseOf = (id: string | null | undefined): BaseDef =>
  BASES.find((b) => b.id === id) ?? BASES[0];
export const accentOf = (id: string | null | undefined): AccentDef =>
  ACCENTS.find((a) => a.id === id) ?? ACCENTS[0];

/* ---- color math (WCAG relative luminance / contrast) ---- */

function rgb(hex: string): [number, number, number] {
  const h = hex.replace("#", "");
  return [0, 2, 4].map((i) => parseInt(h.slice(i, i + 2), 16)) as [number, number, number];
}
const toHex = (c: [number, number, number]): string =>
  "#" + c.map((v) => Math.round(Math.max(0, Math.min(255, v))).toString(16).padStart(2, "0")).join("").toUpperCase();

export function luminance(hex: string): number {
  const f = (v: number) => {
    const s = v / 255;
    return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
  };
  const [r, g, b] = rgb(hex);
  return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b);
}

export function contrastRatio(a: string, b: string): number {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
}

/** Mix `hex` toward `target` by t (0..1) in sRGB space. */
export function mix(hex: string, target: string, t: number): string {
  const a = rgb(hex), b = rgb(target);
  return toHex([0, 1, 2].map((i) => a[i] + (b[i] - a[i]) * t) as [number, number, number]);
}

/**
 * Nudge a color toward black (light/mid chassis) or white (dark chassis)
 * in 5% steps until it reaches `min` contrast against the chassis.
 * Deterministic so the Android side can mirror it exactly.
 */
function ensureContrast(color: string, chassis: string, min: number, dark: boolean): string {
  let c = color;
  for (let i = 0; i < 20 && contrastRatio(c, chassis) < min; i++) {
    c = mix(c, dark ? "#FFFFFF" : "#000000", 0.05);
  }
  return c;
}

export function composeTheme(baseId: BaseId, accentId: AccentId): ThemeDef {
  const base = baseOf(baseId);
  const acc = accentOf(accentId);
  let accent: string, accentDark: string;
  if (base.dark) {
    // Bright variant on the black chassis; accentDark is one step brighter
    // (it is the gradient foot / text variant, as in the old 黒×紫).
    accent = acc.id === "mono" ? "#F4F4F6" : acc.panelAccent;
    accentDark = acc.id === "mono" ? "#FFFFFF" : mix(acc.panelAccent, "#FFFFFF", 0.35);
  } else {
    accent = ensureContrast(acc.accent, base.chassis, 3.0, false);
    accentDark = ensureContrast(acc.accentDark, base.chassis, 4.5, false);
  }
  const onAccent =
    contrastRatio("#FFFFFF", accent) >= contrastRatio("#000000", accent) ? "#FFFFFF" : "#000000";
  return {
    name: `${base.name}×${acc.name}`,
    baseId: base.id, accentId: acc.id,
    chassis: base.chassis, key: base.key, keyText: base.keyText,
    bezel: base.bezel, bezelSilk: base.bezelSilk,
    text: base.text, muted: base.muted, ink: base.ink, onInk: base.onInk,
    accent, accentDark, panelAccent: acc.panelAccent, onAccent,
    warn: base.warn, dark: base.dark, metal: base.metal,
  };
}

/* ---- persistence + legacy migration ---- */

export const THEME_BASE_KEY = "utaite-theme-base";
export const THEME_ACCENT_KEY = "utaite-theme-accent";
export const LEGACY_THEME_KEY = "utaite-theme";

/** Pre-v0.4.0 single-axis theme names -> base + accent. */
export const LEGACY_THEME_MAP: Record<string, { base: BaseId; accent: AccentId }> = {
  "白×紫": { base: "white", accent: "purple" },
  "黒×紫": { base: "black", accent: "purple" },
  "青×白": { base: "white", accent: "blue" },
  "緑×白": { base: "white", accent: "green" },
  "橙×白": { base: "white", accent: "orange" },
  "ピンク×白": { base: "white", accent: "pink" },
  "モノクロ": { base: "white", accent: "mono" },
};

export function migrateLegacyThemeName(
  name: string | null | undefined,
): { base: BaseId; accent: AccentId } | null {
  return (name && LEGACY_THEME_MAP[name]) || null;
}

/**
 * Resolve the saved selection: new keys win, then the legacy single name,
 * then the default 白×紫. Pure so migration is unit-testable.
 */
export function resolveThemeSelection(saved: {
  base?: string | null; accent?: string | null; legacy?: string | null;
}): { base: BaseId; accent: AccentId } {
  const legacy = migrateLegacyThemeName(saved.legacy);
  const base = BASES.some((b) => b.id === saved.base)
    ? (saved.base as BaseId) : legacy?.base ?? "white";
  const accent = ACCENTS.some((a) => a.id === saved.accent)
    ? (saved.accent as AccentId) : legacy?.accent ?? "purple";
  return { base, accent };
}

export function applyTheme(t: ThemeDef): void {
  const r = document.documentElement.style;
  const set = (k: string, v: string) => r.setProperty(k, v);
  set("--chassis", t.chassis); set("--key", t.key); set("--key-text", t.keyText);
  set("--bezel", t.bezel); set("--bezel-silk", t.bezelSilk);
  set("--text", t.text); set("--muted", t.muted);
  set("--ink", t.ink); set("--on-ink", t.onInk);
  set("--accent", t.accent); set("--accent-dark", t.accentDark);
  set("--on-accent", t.onAccent);
  set("--panel-accent", t.panelAccent);
  set("--warn", t.warn);
  set("--panel", "#141417"); set("--panel-muted", "#A3A3AB");
  set("--rec", "#D92626");
  document.documentElement.dataset.dark = t.dark ? "1" : "0";
  if (t.metal) document.documentElement.dataset.metal = t.baseId;
  else delete document.documentElement.dataset.metal;
  localStorage.setItem(THEME_BASE_KEY, t.baseId);
  localStorage.setItem(THEME_ACCENT_KEY, t.accentId);
  localStorage.removeItem(LEGACY_THEME_KEY);
}

export function initialTheme(): ThemeDef {
  const { base, accent } = resolveThemeSelection({
    base: localStorage.getItem(THEME_BASE_KEY),
    accent: localStorage.getItem(THEME_ACCENT_KEY),
    legacy: localStorage.getItem(LEGACY_THEME_KEY),
  });
  return composeTheme(base, accent);
}
