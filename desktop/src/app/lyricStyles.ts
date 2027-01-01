/**
 * 「全歌詞」「文字PV」スタイルの配置・アニメーション計画（純粋ロジック）。
 * 描画は video.ts が行い、プレビューと書き出しで同一経路を使う。
 * すべて時刻 t とフレーズ番号から決定的に決まる（乱数なし）ので、
 * プレビューで見た動きがそのまま書き出される。
 */
import type { LyricCue } from "./utaite";

/* ---------------- 全歌詞 ---------------- */

export interface FullLyricsPlan {
  /** 表示する行（空行キューを除いたもの） */
  lines: { text: string; cueIndex: number }[];
  /** lines 内での現在行。開始前は -1（次行が0） */
  current: number;
  /** 通常行の文字サイズ */
  fontSize: number;
  /** 現在行の文字サイズ */
  currentSize: number;
  lineHeight: number;
  /** 表示領域の上端・下端（px） */
  viewTop: number;
  viewBottom: number;
  /** スクロール位置（行単位・小数）。この行が表示領域中央に来る */
  scrollLine: number;
  /** 一度に見える行数の目安 */
  visibleCount: number;
}

const clamp01 = (v: number) => Math.max(0, Math.min(1, v));
export const easeOutCubic = (v: number) => 1 - Math.pow(1 - clamp01(v), 3);

/**
 * 全歌詞の計画。行数が多くても現在行を中心に置き、
 * 行が切り替わった直後0.45秒で滑らかに1行分スクロールする。
 * 文字サイズは画面比で決め、50行でも現在行が読める大きさを保つ
 * （縦720x1280で通常37px・現在行48px、横1280x720でも同じ）。
 */
export function fullLyricsPlan(
  cues: LyricCue[], t: number, w: number, h: number,
): FullLyricsPlan {
  const portrait = h > w;
  const lines = cues
    .map((c, cueIndex) => ({ text: c.text.trim(), cueIndex }))
    .filter((l) => l.text.length > 0);
  const fontSize = Math.round(portrait ? w * 0.052 : h * 0.052);
  const currentSize = Math.round(fontSize * 1.3);
  const lineHeight = fontSize * 1.58;
  // 縦は上部UIと下部UI（タイトル・ボタン列）を避ける。
  const viewTop = h * (portrait ? 0.235 : 0.16);
  const viewBottom = h * (portrait ? 0.78 : 0.92);
  const visibleCount = Math.max(3, Math.floor((viewBottom - viewTop) / lineHeight));

  // 現在行（lines内）。開始前は -1、間奏中は直前の行を現在扱い。
  let current = -1;
  for (let i = 0; i < lines.length; i++) {
    if (t >= cues[lines[i].cueIndex].start) current = i;
    else break;
  }

  // スクロール位置: 現在行を中央へ。切り替わり直後は補間する。
  let scrollLine: number;
  if (lines.length <= visibleCount) {
    scrollLine = (lines.length - 1) / 2; // 全行収まるなら中央に固定
  } else if (current <= 0) {
    scrollLine = Math.min(Math.max(current, 0), lines.length - 1);
    // 冒頭は先頭行群が見える位置から始める
    scrollLine = Math.max(scrollLine, visibleCount / 2 - 0.5);
    scrollLine = Math.min(scrollLine, lines.length - visibleCount / 2 - 0.5);
  } else {
    const cue = cues[lines[current].cueIndex];
    const since = t - cue.start;
    const frac = since < 0.45 ? easeOutCubic(since / 0.45) : 1;
    scrollLine = current - 1 + frac;
    const minScroll = visibleCount / 2 - 0.5;
    const maxScroll = lines.length - visibleCount / 2 - 0.5;
    scrollLine = Math.max(minScroll, Math.min(maxScroll, scrollLine));
  }

  return {
    lines, current, fontSize, currentSize, lineHeight,
    viewTop, viewBottom, scrollLine, visibleCount,
  };
}

/** 行の不透明度。現在行は1、離れるほど薄く、表示端でもフェードする。 */
export function fullLyricsLineAlpha(
  plan: FullLyricsPlan, lineIndex: number, centerY: number,
): number {
  const dist = Math.abs(lineIndex - Math.max(plan.current, 0));
  let alpha = dist === 0 && plan.current >= 0 ? 1 : Math.max(0.26, 0.70 - dist * 0.07);
  const edge = plan.lineHeight * 1.2;
  if (centerY < plan.viewTop + edge) {
    alpha *= clamp01((centerY - plan.viewTop) / edge);
  } else if (centerY > plan.viewBottom - edge) {
    alpha *= clamp01((plan.viewBottom - centerY) / edge);
  }
  return alpha;
}

/* ---------------- 文字PV ---------------- */

export type TextPvAnim = "fade" | "slide" | "zoom" | "typewriter";
export const TEXT_PV_ANIMS: TextPvAnim[] = ["fade", "slide", "zoom", "typewriter"];

export interface TextPvPlan {
  /** フレーズ番号（空行を除く通し番号） */
  phraseIndex: number;
  anim: TextPvAnim;
  /** 文字サイズの上限。短いフレーズほど特大になる */
  capSize: number;
  /** 中心位置（画面比）。フレーズごとに少しずらす */
  cxRatio: number;
  cyRatio: number;
  /** 傾き（ラジアン）。フレーズごとに -1/0/+1 段 */
  rotation: number;
  /** 出現の進み具合 0..1（イージング適用前） */
  enter: number;
  /** フレーズ全体の不透明度（出現・退場フェード込み） */
  alpha: number;
  /** スライド方向（+1=右から / -1=左から） */
  slideDir: 1 | -1;
  /** typewriter で表示済みの文字数（それ以外は全文字） */
  shownChars: number;
  totalChars: number;
}

const CX_PATTERN = [0, -0.055, 0.055, -0.03, 0.03];
const CY_PATTERN = [0, -0.045, 0.045, -0.02, 0.025];

/**
 * 文字PVの計画。フレーズごとに出現アニメーションを切り替え、
 * 短いフレーズは特大、配置は中央基本で少しだけ変える。
 * cue が null（間奏・開始前）のときは null を返す。
 */
export function textPvPlan(
  cues: LyricCue[], cueIndex: number, t: number, w: number, h: number,
): TextPvPlan | null {
  const cue = cues[cueIndex];
  if (!cue || !cue.text.trim() || t < cue.start - 0.05) return null;
  const portrait = h > w;
  // 空行を除いた通し番号でアニメーションと配置を回す。
  let phraseIndex = 0;
  for (let i = 0; i < cueIndex; i++) if (cues[i].text.trim()) phraseIndex++;

  const text = cue.text.trim();
  const totalChars = [...text].length;
  const unit = Math.min(w, h);
  // 短いほど特大。縦720幅で4文字以下は約144px、14文字超でも約52px。
  const capRatio = totalChars <= 4 ? 0.20
    : totalChars <= 7 ? 0.145
    : totalChars <= 11 ? 0.11
    : totalChars <= 16 ? 0.088
    : 0.072;
  const capSize = Math.round((portrait ? w : unit * 1.15) * capRatio);

  const dur = Math.max(0.2, cue.end - cue.start);
  const enterDur = Math.min(0.5, dur * 0.4);
  const enter = clamp01((t - cue.start) / enterDur);
  // 次フレーズが迫ったら退場フェード（最終フレーズは残す）。
  const hasNext = cues.slice(cueIndex + 1).some((c) => c.text.trim());
  const exit = hasNext ? clamp01((cue.end - t) / 0.18) : 1;
  const alpha = Math.min(easeOutCubic(enter), exit);

  const anim = TEXT_PV_ANIMS[phraseIndex % TEXT_PV_ANIMS.length];
  // 1文字ずつ: 出現区間のうちに全文字が出そろう。
  const shownChars = anim === "typewriter"
    ? Math.max(0, Math.min(totalChars, Math.ceil(enter * totalChars)))
    : totalChars;

  return {
    phraseIndex,
    anim,
    capSize,
    cxRatio: (portrait ? 0.46 : 0.5) + CX_PATTERN[phraseIndex % CX_PATTERN.length],
    cyRatio: (portrait ? 0.47 : 0.5) + CY_PATTERN[phraseIndex % CY_PATTERN.length],
    rotation: ((phraseIndex % 3) - 1) * 0.018,
    enter,
    alpha,
    slideDir: phraseIndex % 2 === 0 ? 1 : -1,
    shownChars,
    totalChars,
  };
}
