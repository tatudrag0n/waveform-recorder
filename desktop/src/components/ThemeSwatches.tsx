/**
 * ベース4種×アクセント8種の色見本ピッカー（設定画面と動画背景で共用）。
 * 選択状態は色だけでなく枠＋✓でも分かるようにする。
 */
import {
  ACCENTS, BASES, composeTheme, type AccentId, type BaseId,
} from "../app/themes";

/** 金属ベースの見本は斜め光沢入りのグラデーションで質感を見せる。 */
function baseSwatchBg(id: BaseId, chassis: string, key: string): string {
  if (id === "silver") {
    return `linear-gradient(115deg, #E8EAED 0%, ${chassis} 38%, #AEB3BA 62%, #DDE0E4 100%)`;
  }
  if (id === "gold") {
    return `linear-gradient(115deg, #EBD9A8 0%, ${chassis} 38%, #A9853F 62%, #E3CB92 100%)`;
  }
  return `linear-gradient(180deg, ${chassis} 72%, ${key} 72%)`;
}

export function ThemeSwatches(props: {
  base: BaseId;
  accent: AccentId;
  onChange: (base: BaseId, accent: AccentId) => void;
  /** 歌ってみた画面用の大きい見本 */
  large?: boolean;
}) {
  const cls = props.large ? "theme-swatch" : "theme-chip";
  return (
    <>
      <div className="theme-grid theme-grid-base" role="radiogroup" aria-label="ベースカラー">
        {BASES.map((b) => {
          const sel = props.base === b.id;
          return (
            <button key={b.id} role="radio" aria-checked={sel}
              className={`${cls} ${sel ? "sel" : ""}`}
              style={{ background: baseSwatchBg(b.id, b.chassis, b.key), color: b.text }}
              onClick={() => props.onChange(b.id, props.accent)}>
              {sel ? "✓ " : ""}{b.name}
            </button>
          );
        })}
      </div>
      <div className="theme-grid theme-grid-accent" role="radiogroup" aria-label="アクセントカラー">
        {ACCENTS.map((a) => {
          const sel = props.accent === a.id;
          // 見本の色は現在のベースで実際に使われる色（暗ベースでは明るい変種）
          const composed = composeTheme(props.base, a.id);
          return (
            <button key={a.id} role="radio" aria-checked={sel}
              className={`${cls} ${sel ? "sel" : ""}`}
              style={{ background: composed.accent, color: composed.onAccent }}
              onClick={() => props.onChange(props.base, a.id)}>
              {sel ? "✓ " : ""}{a.name}
            </button>
          );
        })}
      </div>
    </>
  );
}
