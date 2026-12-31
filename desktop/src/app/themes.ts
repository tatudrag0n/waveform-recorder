/**
 * Hardware colorways ported 1:1 from Android Themes.java (v2.6.1).
 * A theme recolors the whole unit: chassis resin, keycaps, silk print,
 * LCD bezel and accent together. REC red and the black LCD never change.
 */
export interface ThemeDef {
  name: string;
  chassis: string; key: string; keyText: string;
  bezel: string; bezelSilk: string;
  text: string; muted: string; ink: string; onInk: string;
  accent: string; accentDark: string; panelAccent: string;
  dark: boolean;
}

export const THEMES: ThemeDef[] = [
  { name: "白×紫", chassis: "#D8D8DC", key: "#F4F4F6", keyText: "#1B1B1F", bezel: "#26262C", bezelSilk: "#E8E8EC", text: "#1B1B1F", muted: "#5B4A72", ink: "#1B1B1F", onInk: "#FFFFFF", accent: "#6D28D9", accentDark: "#4C1D95", panelAccent: "#A78BFA", dark: false },
  { name: "黒×紫", chassis: "#1D1D21", key: "#34343B", keyText: "#F2F2F5", bezel: "#101013", bezelSilk: "#D8D8DE", text: "#F2F2F5", muted: "#B8AED6", ink: "#F4F4F6", onInk: "#1B1B1F", accent: "#A78BFA", accentDark: "#C4B5FD", panelAccent: "#A78BFA", dark: true },
  { name: "青×白", chassis: "#3F6FAE", key: "#F4F6F8", keyText: "#1D2A38", bezel: "#1F2A36", bezelSilk: "#E3ECF7", text: "#FFFFFF", muted: "#EAF2FB", ink: "#17222E", onInk: "#FFFFFF", accent: "#2B5EA7", accentDark: "#1E4A86", panelAccent: "#8FBBF2", dark: false },
  { name: "緑×白", chassis: "#3C7A57", key: "#F4F7F4", keyText: "#1E2E24", bezel: "#1E2B23", bezelSilk: "#E2EFE5", text: "#FFFFFF", muted: "#EAF5ED", ink: "#17251C", onInk: "#FFFFFF", accent: "#2E7D4F", accentDark: "#1F5C39", panelAccent: "#86D8A8", dark: false },
  { name: "橙×白", chassis: "#A9511F", key: "#F7F3EE", keyText: "#33241A", bezel: "#2B211A", bezelSilk: "#F3E6DA", text: "#FFFFFF", muted: "#FDF0E4", ink: "#2B1D14", onInk: "#FFFFFF", accent: "#C05A1E", accentDark: "#8F4212", panelAccent: "#FFB37A", dark: false },
  { name: "ピンク×白", chassis: "#AE4A72", key: "#FAF3F6", keyText: "#33202A", bezel: "#2B1F26", bezelSilk: "#F5E4EC", text: "#FFFFFF", muted: "#FCEBF2", ink: "#2B1B23", onInk: "#FFFFFF", accent: "#B84572", accentDark: "#8E3357", panelAccent: "#FFAAC6", dark: false },
  { name: "モノクロ", chassis: "#B4B4B9", key: "#EDEDEF", keyText: "#1B1B1F", bezel: "#26262A", bezelSilk: "#E8E8EC", text: "#1B1B1F", muted: "#43434A", ink: "#141416", onInk: "#FFFFFF", accent: "#141416", accentDark: "#000000", panelAccent: "#FFFFFF", dark: false },
];

export function applyTheme(t: ThemeDef): void {
  const r = document.documentElement.style;
  const set = (k: string, v: string) => r.setProperty(k, v);
  set("--chassis", t.chassis); set("--key", t.key); set("--key-text", t.keyText);
  set("--bezel", t.bezel); set("--bezel-silk", t.bezelSilk);
  set("--text", t.text); set("--muted", t.muted);
  set("--ink", t.ink); set("--on-ink", t.onInk);
  set("--accent", t.accent); set("--accent-dark", t.accentDark);
  set("--panel-accent", t.panelAccent);
  set("--panel", "#141417"); set("--panel-muted", "#A3A3AB");
  set("--rec", "#D92626");
  document.documentElement.dataset.dark = t.dark ? "1" : "0";
  localStorage.setItem("utaite-theme", t.name);
}

export function initialTheme(): ThemeDef {
  const saved = localStorage.getItem("utaite-theme");
  return THEMES.find((t) => t.name === saved) ?? THEMES[0];
}
