/**
 * Video export: Canvas + MediaRecorder (realtime capture of an offline-
 * rendered mix played through a MediaStreamDestination).
 * Output is WebM (VP9/VP8+Opus) in Chromium/WebView2. MP4 depends on the
 * platform encoder (Safari / some WebViews expose video/mp4); we probe
 * MediaRecorder.isTypeSupported and prefer mp4 when available.
 * Realtime means a 3-minute song takes 3 minutes; documented in notes.
 *
 * v0.2.0: 6 styles (character / waveform / tracks / karaoke / lyrics /
 * jacket), lyric subtitles with estimated timing, standing-picture
 * (character) rendering with volume-driven lip-sync and beat sway, and
 * style-matched thumbnails. drawVideoFrame is shared by preview,
 * thumbnail and export so what you preview is what you export.
 * Motion is audio-driven only (vocal level + beat); no idle animation.
 *
 * v0.2.1: lyric subtitles are sized from screen width (not the short
 * edge), auto-fit to at most 2 wrapped lines at the largest readable
 * size, drawn bold with a dark outline over a bottom gradient, with
 * the next line small and faint below. Portrait keeps the subtitle
 * block in the lower quarter, clear of Shorts title/button UI.
 * Each style has a distinct silhouette so thumbnails are tellable
 * apart. Layout math lives in subtitleLayout.ts (unit-tested).
 *
 * 追加: 全歌詞（full-lyrics、全行表示＋現在行追従スクロール）と
 * 文字PV（text-pv、フレーズごとに出現アニメーション切替）の2スタイル。
 * 計画計算は lyricStyles.ts。立ち絵は位置オフセット＋スケールを
 * 状態から読み、はみ出し配置もそのまま描く（プレビュー側で枠表示）。
 */
import { renderMix, ensureAnalysis } from "./engine";
import { computeMinMaxPeaks } from "../dsp/pitchAnalysis";
import { laneClip, projectDuration, type AppProject } from "./model";
import {
  ASPECT_DIMS, cueAt, findVocalLane, lyricCues, mouthStateForLevel,
  normalizeUtaite, videoThemeOf, voicedSpans,
  type UtaiteState, type VideoAspect, type VideoStyleId, type LyricCue,
} from "./utaite";
import {
  layoutLyric, layoutNextLine, subtitleMetrics,
  type LyricLayout, type MeasureFn, type SubtitleKind,
} from "./subtitleLayout";
import {
  easeOutCubic, fullLyricsLineAlpha, fullLyricsPlan, textPvPlan,
} from "./lyricStyles";

export type VideoStyle = VideoStyleId;

export function pickVideoMime(): string {
  const candidates = [
    "video/mp4;codecs=avc1,mp4a.40.2", "video/mp4",
    "video/webm;codecs=vp9,opus", "video/webm;codecs=vp8,opus", "video/webm",
  ];
  for (const c of candidates) {
    if (typeof MediaRecorder !== "undefined" && MediaRecorder.isTypeSupported(c)) return c;
  }
  return "";
}

/* ---------------- scene preparation ---------------- */

export interface VideoScene {
  title: string;
  duration: number;
  bpm: number;
  peaks: number[];
  trackPeaks: { name: string; color: string; peaks: number[] }[];
  cues: LyricCue[];
  /** 歌唱音量エンベロープ 0..1（口パク・揺れ用） */
  levelAt: (t: number) => number;
}

export function prepareVideoScene(project: AppProject, stateIn?: UtaiteState): VideoScene {
  const state = normalizeUtaite(stateIn ?? project.utaite, project.name);
  const duration = Math.max(0.1, projectDuration(project));
  const vocal = findVocalLane(project);
  const vocalClip = vocal ? laneClip(vocal) : null;
  let spans: { start: number; end: number }[] = [];
  if (vocal && vocalClip) {
    try {
      ensureAnalysis(vocalClip, vocal);
      spans = voicedSpans(vocalClip.blobs, vocalClip.startTime);
    } catch { spans = []; }
  }
  // 同期歌詞のタイミングがあれば優先、無ければ歌唱区間から推定。
  const cues = lyricCues(state, spans, duration);

  // Level envelope from the vocal clip (fallback: loudest lane).
  const levelSource = vocalClip ?? project.tracks.map((t) => laneClip(t)).find(Boolean) ?? null;
  const bins = 720;
  const rawPeaks = levelSource ? computeMinMaxPeaks(levelSource.rawChannels, bins) : [];
  const clipStart = levelSource?.startTime ?? 0;
  const clipDur = levelSource?.duration ?? duration;
  let peakMax = 0.0001;
  for (let i = 0; i < rawPeaks.length; i += 2) peakMax = Math.max(peakMax, Math.abs(rawPeaks[i + 1]));
  const levelAt = (t: number): number => {
    if (!rawPeaks.length || clipDur <= 0) return 0;
    const rel = (t - clipStart) / clipDur;
    if (rel < 0 || rel > 1) return 0;
    // Smooth over a few bins so mouth motion does not jitter per-frame.
    const center = Math.floor(rel * bins);
    let sum = 0, n = 0;
    for (let i = Math.max(0, center - 2); i <= Math.min(bins - 1, center + 2); i++) {
      sum += Math.abs(rawPeaks[i * 2 + 1]); n++;
    }
    return Math.max(0, Math.min(1, (sum / Math.max(1, n)) / peakMax));
  };

  // Mix peaks approximated from lane peaks sum (preview); export re-renders.
  const mixPeaks = new Array<number>(bins * 2).fill(0);
  const trackPeaks = project.tracks.map((t) => {
    const clip = laneClip(t);
    const peaks = clip ? computeMinMaxPeaks(clip.rawChannels, bins) : [];
    for (let i = 0; i < peaks.length; i++) {
      mixPeaks[i] = Math.max(-1, Math.min(1, mixPeaks[i] + peaks[i] * 0.6));
    }
    return { name: t.name, color: t.color, peaks };
  });

  return {
    title: state.title.trim() || project.name,
    duration, bpm: project.bpm,
    peaks: mixPeaks, trackPeaks, cues, levelAt,
  };
}

/* ---------------- image loading (data URLs, CSP img-src data:) ---------------- */

export interface VideoImages {
  bg: HTMLImageElement | null;
  character: HTMLImageElement | null;
  mouthHalf: HTMLImageElement | null;
  mouthOpen: HTMLImageElement | null;
}

const imageCache = new Map<string, Promise<HTMLImageElement | null>>();
export function loadDataImage(dataUrl: string | null): Promise<HTMLImageElement | null> {
  if (!dataUrl) return Promise.resolve(null);
  let hit = imageCache.get(dataUrl);
  if (!hit) {
    hit = new Promise((resolve) => {
      const img = new Image();
      img.onload = () => resolve(img);
      img.onerror = () => resolve(null);
      img.src = dataUrl;
    });
    imageCache.set(dataUrl, hit);
  }
  return hit;
}

export async function loadVideoImages(state: UtaiteState): Promise<VideoImages> {
  const [bg, character, mouthHalf, mouthOpen] = await Promise.all([
    loadDataImage(state.bgImageDataUrl),
    loadDataImage(state.character.imageDataUrl),
    loadDataImage(state.character.mouthHalfDataUrl),
    loadDataImage(state.character.mouthOpenDataUrl),
  ]);
  return { bg, character, mouthHalf, mouthOpen };
}

/* ---------------- frame drawing ---------------- */

type G = CanvasRenderingContext2D;
const FONT = '"Hiragino Kaku Gothic ProN","Yu Gothic UI","Noto Sans JP",sans-serif';

function fitFontSize(g: G, text: string, maxW: number, base: number, weight = 700): number {
  let size = base;
  while (size > 12) {
    g.font = `${weight} ${size}px ${FONT}`;
    if (g.measureText(text).width <= maxW) break;
    size -= 2;
  }
  return size;
}

function wrapText(g: G, text: string, maxW: number): string[] {
  const lines: string[] = [];
  let cur = "";
  for (const ch of text) {
    if (g.measureText(cur + ch).width > maxW && cur) { lines.push(cur); cur = ch; }
    else cur += ch;
  }
  if (cur) lines.push(cur);
  return lines.slice(0, 3);
}

/** 字幕レイアウト用の実測関数（太字で測る）。 */
function lyricMeasure(g: G): MeasureFn {
  return (text, size) => {
    g.font = `800 ${size}px ${FONT}`;
    return g.measureText(text).width;
  };
}

/** 太い縁取り＋影付きで1行描く。背景に埋もれない字幕の基本形。 */
function drawOutlinedLine(
  g: G, text: string, cx: number, baselineY: number, size: number,
  fill: string, alpha = 1, align: "center" | "left" = "center",
) {
  g.save();
  g.globalAlpha = alpha;
  g.font = `800 ${size}px ${FONT}`;
  g.textAlign = align;
  g.textBaseline = "alphabetic";
  g.lineJoin = "round";
  g.miterLimit = 2;
  g.shadowColor = "rgba(0,0,0,0.55)";
  g.shadowBlur = size * 0.14;
  g.shadowOffsetY = size * 0.045;
  g.strokeStyle = "rgba(8,8,12,0.92)";
  g.lineWidth = Math.max(2, size * 0.12); // 縁取りは文字サイズの8-14%
  g.strokeText(text, cx, baselineY);
  g.shadowColor = "transparent";
  g.shadowBlur = 0;
  g.shadowOffsetY = 0;
  g.fillStyle = fill;
  g.fillText(text, cx, baselineY);
  g.restore();
  g.textAlign = "left";
}

/** 字幕ブロック背後の帯グラデーション（ブロック周辺だけ暗く落とす）。 */
function drawBottomGradient(f: FrameCtx, topY: number, bottomY: number) {
  const { g, w } = f;
  const grad = g.createLinearGradient(0, topY, 0, bottomY);
  grad.addColorStop(0, "rgba(8,8,12,0)");
  grad.addColorStop(0.30, "rgba(8,8,12,0.46)");
  grad.addColorStop(0.62, "rgba(8,8,12,0.55)");
  grad.addColorStop(1, "rgba(8,8,12,0)");
  g.fillStyle = grad;
  g.fillRect(0, topY, w, bottomY - topY);
}

function drawCover(g: G, img: HTMLImageElement, x: number, y: number, w: number, h: number) {
  const scale = Math.max(w / img.naturalWidth, h / img.naturalHeight);
  const dw = img.naturalWidth * scale, dh = img.naturalHeight * scale;
  g.drawImage(img, x + (w - dw) / 2, y + (h - dh) / 2, dw, dh);
}

function roundRect(g: G, x: number, y: number, w: number, h: number, r: number) {
  g.beginPath();
  g.moveTo(x + r, y);
  g.arcTo(x + w, y, x + w, y + h, r);
  g.arcTo(x + w, y + h, x, y + h, r);
  g.arcTo(x, y + h, x, y, r);
  g.arcTo(x, y, x + w, y, r);
  g.closePath();
}

interface FrameCtx {
  g: G; w: number; h: number; t: number;
  scene: VideoScene; state: UtaiteState; images: VideoImages;
  theme: ReturnType<typeof videoThemeOf>;
  level: number;
}

function drawBackground(f: FrameCtx) {
  const { g, w, h, theme, images } = f;
  g.fillStyle = theme.bg;
  g.fillRect(0, 0, w, h);
  if (images.bg) {
    drawCover(g, images.bg, 0, 0, w, h);
    g.fillStyle = "rgba(10,10,14,0.38)";
    g.fillRect(0, 0, w, h);
  }
}

function textColors(f: FrameCtx): { main: string; muted: string } {
  // Background image present: white text for readability.
  return f.images.bg ? { main: "#FFFFFF", muted: "rgba(255,255,255,0.75)" }
    : { main: f.theme.text, muted: f.theme.muted };
}

function drawTitle(f: FrameCtx, align: "left" | "center" = "left") {
  const { g, w, h, scene, theme } = f;
  const colors = textColors(f);
  const unit = Math.min(w, h);
  const portrait = h > w;
  // 縦は上部UI（12-15%）を避けて15%より下、曲名は画面高3.5-6%
  const size = fitFontSize(g, scene.title, w * (portrait ? 0.74 : 0.84),
    portrait ? h * 0.042 : h * 0.045, 800);
  const x = align === "center" ? w * (portrait ? 0.45 : 0.5) : w * (portrait ? 0.07 : 0.055);
  const topY = h * (portrait ? 0.155 : 0.05);
  g.save();
  if (f.images.bg) {
    g.shadowColor = "rgba(0,0,0,0.6)";
    g.shadowBlur = size * 0.18;
    g.shadowOffsetY = 2;
  }
  g.font = `800 ${size}px ${FONT}`;
  g.fillStyle = colors.main;
  g.textAlign = align;
  g.textBaseline = "alphabetic";
  g.fillText(scene.title, x, topY + size);
  g.font = `700 ${Math.round(size * 0.58)}px ${FONT}`;
  g.fillStyle = theme.accent;
  g.fillText("歌ってみた · utAIte WR-25", x, topY + size + size * 0.85);
  g.restore();
  g.textAlign = "left";
}

function drawProgress(f: FrameCtx) {
  const { g, w, h, t, scene, theme } = f;
  if (h > w) return; // 縦はプラットフォーム側の進行表示と重なるため出さない
  const ratio = Math.max(0, Math.min(1, t / scene.duration));
  const barH = Math.max(4, Math.min(w, h) * 0.008);
  g.fillStyle = "rgba(127,127,140,0.35)";
  g.fillRect(0, h - barH, w, barH);
  g.fillStyle = theme.accent;
  g.fillRect(0, h - barH, w * ratio, barH);
}

interface SubtitleOpts {
  kind?: SubtitleKind;
  /** 中心X（既定は画面中央） */
  cx?: number;
  maxWidth?: number;
  /** ブロック下端Y（既定は画面比ごとの安全位置） */
  bottomY?: number;
  gradient?: boolean;
}

/**
 * 現在行を大きく（最大2行折り返し・縁取り）、次行を小さく薄く下に。
 * プレビューと書き出しで同一描画のため大きさ・配置は一致する。
 * 戻り値はブロック上端Y（立ち絵の占有計算に使える）。
 */
function drawSubtitle(f: FrameCtx, opts: SubtitleOpts = {}): number {
  const { g, w, h, t, scene } = f;
  const kind = opts.kind ?? "subtitle";
  const m = subtitleMetrics(w, h, kind);
  const maxWidth = opts.maxWidth ?? m.maxWidth;
  const cx = opts.cx ?? w * m.cxRatio;
  const bottomY = opts.bottomY ?? h * m.bottomRatio;
  const { index } = cueAt(scene.cues, t);
  const cue = scene.cues[index];
  const next = scene.cues[index + 1];
  if (!cue || t < cue.start - 0.05 || !cue.text.trim()) return bottomY;
  const measure = lyricMeasure(g);
  const cur = layoutLyric(cue.text, measure, {
    maxWidth, capSize: m.capSize, minSize: m.minSize, maxLines: 2,
  });
  const nextLayout = next && next.text.trim()
    ? layoutNextLine(next.text, measure, w, h, kind, cur.fontSize)
    : null;
  const gap = nextLayout ? cur.fontSize * 0.34 : 0;
  const blockH = cur.blockHeight + gap + (nextLayout?.blockHeight ?? 0);
  const topY = bottomY - blockH;
  if (opts.gradient !== false) drawBottomGradient(f, topY - cur.fontSize * 1.2, bottomY + cur.fontSize * 1.7);
  cur.lines.forEach((line, i) => {
    const baseline = topY + cur.lineHeight * i + cur.fontSize * 0.92;
    drawOutlinedLine(g, line.text, cx, baseline, cur.fontSize, "#FFFFFF");
  });
  if (nextLayout) {
    const baseline = topY + cur.blockHeight + gap + nextLayout.fontSize * 0.92;
    drawOutlinedLine(g, nextLayout.lines[0].text, cx, baseline, nextLayout.fontSize,
      "rgba(255,255,255,0.85)", 0.55);
  }
  return topY;
}

function drawWaveBars(
  f: FrameCtx, peaks: number[], x: number, yMid: number, width: number, amp: number,
  playedColor: string, restColor: string,
) {
  const { g, t, scene } = f;
  const bins = peaks.length / 2;
  if (!bins) return;
  const ratio = Math.max(0, Math.min(1, t / scene.duration));
  const bw = width / bins;
  for (let i = 0; i < bins; i++) {
    g.fillStyle = i / bins <= ratio ? playedColor : restColor;
    const v = Math.max(0.03, Math.abs(peaks[i * 2 + 1]));
    g.fillRect(x + i * bw, yMid - v * amp, Math.max(1, bw - 1), v * amp * 2);
  }
}

/** 立ち絵描画。音量連動リップシンク＋ビート揺れ（音連動のみ）。 */
function drawCharacter(
  f: FrameCtx,
  box: { cx: number; bottom: number; maxW: number; maxH: number },
  opts: { alpha?: number } = {},
) {
  const { g, h, t, scene, state, images, theme, level } = f;
  const ch = state.character;
  const mouth = mouthStateForLevel(level);
  const img = (ch.lipSync && mouth === "open" && images.mouthOpen)
    || (ch.lipSync && mouth === "half" && (images.mouthHalf ?? images.mouthOpen))
    || images.character;
  if (!img) return;

  const beatPhase = (t * scene.bpm) / 60;
  const swayAmp = ch.sway ? 0.35 + level * 0.65 : 0;
  const rot = ch.sway ? Math.sin(beatPhase * Math.PI * 2) * 0.011 * swayAmp : 0;
  const bobY = ch.sway ? Math.abs(Math.sin(beatPhase * Math.PI * 2)) * -h * 0.006 * swayAmp : 0;
  // 差分が無い場合のリップシンク: 音量で微振動・拡縮。
  const hasMouthDiff = !!(images.mouthHalf || images.mouthOpen);
  const lipScaleY = ch.lipSync && !hasMouthDiff ? 1 + level * 0.02 : 1;
  const lipY = ch.lipSync && !hasMouthDiff ? -level * h * 0.005 : 0;

  g.save();
  if (opts.alpha !== undefined) g.globalAlpha = opts.alpha;
  g.translate(box.cx, box.bottom + bobY + lipY);
  g.rotate(rot);
  g.scale(1, lipScaleY);
  if (ch.shadow) {
    g.shadowColor = "rgba(0,0,0,0.45)";
    g.shadowBlur = Math.min(f.w, f.h) * 0.035;
    g.shadowOffsetY = Math.min(f.w, f.h) * 0.014;
  }
  if (ch.mask === "none") {
    const scale = Math.min(box.maxW / img.naturalWidth, box.maxH / img.naturalHeight);
    const dw = img.naturalWidth * scale, dh = img.naturalHeight * scale;
    if (ch.outline) {
      // 縁取り: アクセント色のドロップシャドウを重ねる（透過PNGの輪郭に沿う）。
      g.shadowColor = theme.accent;
      g.shadowBlur = 0;
      const o = Math.max(2, Math.min(f.w, f.h) * 0.006);
      for (const [dx, dy] of [[o, 0], [-o, 0], [0, o], [0, -o]] as const) {
        g.shadowOffsetX = dx; g.shadowOffsetY = dy;
        g.drawImage(img, -dw / 2, -dh, dw, dh);
      }
      g.shadowOffsetX = 0; g.shadowOffsetY = 0;
    }
    g.drawImage(img, -dw / 2, -dh, dw, dh);
  } else {
    const d = Math.min(box.maxW, box.maxH);
    const x = -d / 2, y = -d;
    g.save();
    if (ch.mask === "circle") {
      g.beginPath();
      g.arc(0, -d / 2, d / 2, 0, Math.PI * 2);
      g.clip();
    } else {
      roundRect(g, x, y, d, d, d * 0.06);
      g.clip();
    }
    drawCover(g, img, x, y, d, d);
    g.restore();
    if (ch.outline) {
      g.shadowColor = "transparent";
      g.strokeStyle = theme.accent;
      g.lineWidth = Math.max(3, d * 0.012);
      if (ch.mask === "circle") {
        g.beginPath(); g.arc(0, -d / 2, d / 2 - g.lineWidth / 2, 0, Math.PI * 2); g.stroke();
      } else {
        roundRect(g, x + g.lineWidth / 2, y + g.lineWidth / 2, d - g.lineWidth, d - g.lineWidth, d * 0.06);
        g.stroke();
      }
    }
  }
  g.restore();
}

export interface CharacterBox { cx: number; bottom: number; maxW: number; maxH: number }
export interface CharacterRect { x: number; y: number; width: number; height: number }

/**
 * 立ち絵の占有。縦は画面高さの約2/3を占めて字幕帯の上で止まる。
 * 横は高さ基準で大きく、正方形は字幕帯を避ける。
 * スケールと位置オフセット（ドラッグ調整）は上限で潰さず、
 * 画面からはみ出す配置もそのまま反映する。
 */
export function characterBoxFor(state: UtaiteState, w: number, h: number): CharacterBox {
  const ch = state.character;
  const s = ch.scale / 0.78;
  const portrait = h > w;
  // 立ち絵高さ: 縦45-70%・横70-95%（分析の定番占有率）
  const baseMaxH = portrait ? h * 0.56 : h === w ? h * 0.66 : h * 0.88;
  const baseMaxW = portrait ? w * 0.90 : h === w ? w * 0.80 : w * 0.58;
  const baseCx = ch.position === "left" ? w * 0.30 : ch.position === "right" ? w * 0.70 : w / 2;
  const defaultBottom = portrait ? h * 0.78 : h === w ? h * 0.86 : h * 0.97;
  const baseBottom = ch.position === "bottom" ? h * 1.0 : defaultBottom;
  return {
    cx: baseCx + ch.offsetX * w,
    bottom: baseBottom + ch.offsetY * h,
    maxW: baseMaxW * s,
    maxH: baseMaxH * s,
  };
}

function characterBox(f: FrameCtx): CharacterBox {
  return characterBoxFor(f.state, f.w, f.h);
}

/**
 * 実際に描かれる立ち絵の矩形（揺れ・口パクの微動は除く）。
 * プレビューのドラッグ判定・はみ出し枠表示に使う。
 */
export function characterRect(
  state: UtaiteState,
  img: { naturalWidth: number; naturalHeight: number } | null,
  w: number, h: number,
): CharacterRect | null {
  if (!img || !img.naturalWidth || !img.naturalHeight) return null;
  const box = characterBoxFor(state, w, h);
  if (state.character.mask !== "none") {
    const d = Math.min(box.maxW, box.maxH);
    return { x: box.cx - d / 2, y: box.bottom - d, width: d, height: d };
  }
  const scale = Math.min(box.maxW / img.naturalWidth, box.maxH / img.naturalHeight);
  const dw = img.naturalWidth * scale, dh = img.naturalHeight * scale;
  return { x: box.cx - dw / 2, y: box.bottom - dh, width: dw, height: dh };
}

function drawNoCharacterHint(f: FrameCtx) {
  const { g, w, h } = f;
  const colors = textColors(f);
  const unit = Math.min(w, h);
  g.strokeStyle = colors.muted;
  g.setLineDash([10, 8]);
  g.lineWidth = 2.5;
  const bw = Math.min(w * 0.62, h * 0.5), bh = h * 0.40;
  const hintY = h * (h > w ? 0.24 : 0.20);
  roundRect(g, (w - bw) / 2, hintY, bw, bh, 14);
  g.stroke();
  g.setLineDash([]);
  g.fillStyle = colors.muted;
  g.font = `700 ${Math.round(Math.min(w * 0.042, h * 0.036))}px ${FONT}`;
  g.textAlign = "center";
  g.fillText("立ち絵を設定すると", w / 2, hintY + bh / 2 - unit * 0.02);
  g.fillText("ここに大きく出ます", w / 2, hintY + bh / 2 + unit * 0.035);
  g.textAlign = "left";
}

/** 波形スタイルの隅アバター（円形・右上）。主役は波形であることが分かる配置。 */
function drawCornerAvatar(f: FrameCtx) {
  const { w, h, theme } = f;
  if (!f.images.character) return;
  const d = Math.min(w, h) * 0.20;
  const cx = w - d / 2 - w * (h > w ? 0.10 : 0.045);
  const bottom = h * (h > w ? 0.17 : 0.07) + d;
  const avatarCtx: FrameCtx = {
    ...f,
    state: {
      ...f.state,
      character: { ...f.state.character, mask: "circle", outline: false, shadow: false, sway: false },
    },
  };
  drawCharacter(avatarCtx, { cx, bottom, maxW: d, maxH: d });
  g_ring(f, cx, bottom - d / 2, d / 2, theme.accent);
}
function g_ring(f: FrameCtx, cx: number, cy: number, r: number, color: string) {
  const { g } = f;
  g.save();
  g.strokeStyle = color;
  g.lineWidth = Math.max(3, r * 0.05);
  g.beginPath();
  g.arc(cx, cy, r, 0, Math.PI * 2);
  g.stroke();
  g.restore();
}

/** 全歌詞: 全行を表示し、現在行を強調して中央へ追従スクロールする。 */
function drawFullLyrics(f: FrameCtx) {
  const { g, w, h, t, scene, theme, images } = f;
  const colors = textColors(f);
  const portrait = h > w;
  drawTitle(f);
  const plan = fullLyricsPlan(scene.cues, t, w, h);
  if (!plan.lines.length) {
    const size = Math.round(Math.min(w * 0.055, h * 0.045));
    g.fillStyle = colors.muted;
    g.font = `700 ${size}px ${FONT}`;
    g.textAlign = "center";
    g.fillText("歌詞を入れると全行ここに出ます", w / 2, h * 0.5);
    g.textAlign = "left";
    return;
  }
  const cx = w * (portrait ? 0.46 : 0.5);
  const maxWidth = w * (portrait ? 0.80 : 0.86);
  const centerY = (plan.viewTop + plan.viewBottom) / 2;
  const measure = lyricMeasure(g);

  // 表示領域でクリップし、端の行はアルファでもフェードさせる。
  g.save();
  g.beginPath();
  g.rect(0, plan.viewTop, w, plan.viewBottom - plan.viewTop);
  g.clip();
  plan.lines.forEach((line, i) => {
    const y = centerY + (i - plan.scrollLine) * plan.lineHeight;
    if (y < plan.viewTop - plan.lineHeight || y > plan.viewBottom + plan.lineHeight) return;
    const isCurrent = i === plan.current;
    const alpha = fullLyricsLineAlpha(plan, i, y);
    if (alpha <= 0.01) return;
    const cap = isCurrent ? plan.currentSize : plan.fontSize;
    // 長い行だけその行のサイズを落として1行に収める（折り返さない）。
    const layout = layoutLyric(line.text, measure, {
      maxWidth, capSize: cap, minSize: Math.round(cap * 0.62), maxLines: 1,
    });
    const size = layout.fontSize;
    const text = layout.lines[0]?.text ?? line.text;
    if (isCurrent) {
      // 現在行の帯＋左のアクセントバーで一目で分かるようにする。
      const bandW = Math.min(maxWidth + size, (layout.lines[0]?.width ?? 0) + size * 1.7);
      g.save();
      g.globalAlpha = alpha;
      g.fillStyle = images.bg ? "rgba(8,8,12,0.55)" : theme.panel;
      roundRect(g, cx - bandW / 2, y - plan.lineHeight * 0.52, bandW, plan.lineHeight * 1.04, size * 0.22);
      g.fill();
      g.fillStyle = theme.accent;
      g.fillRect(cx - bandW / 2, y - plan.lineHeight * 0.52, Math.max(5, size * 0.14), plan.lineHeight * 1.04);
      g.restore();
      drawOutlinedLine(g, text, cx, y + size * 0.36, size, "#FFFFFF", alpha);
    } else if (images.bg) {
      drawOutlinedLine(g, text, cx, y + size * 0.36, size,
        "rgba(255,255,255,0.92)", alpha);
    } else {
      g.save();
      g.globalAlpha = alpha;
      g.font = `700 ${size}px ${FONT}`;
      g.textAlign = "center";
      g.fillStyle = colors.main;
      g.fillText(text, cx, y + size * 0.36);
      g.restore();
      g.textAlign = "left";
    }
  });
  g.restore();
}

/** 文字PV: フレーズごとに大きく出現。背景はアクセント連動、立ち絵は薄く敷く。 */
function drawTextPv(f: FrameCtx) {
  const { g, w, h, t, scene, theme, images } = f;
  const portrait = h > w;
  const unit = Math.min(w, h);
  const { index } = cueAt(scene.cues, t);
  const plan = textPvPlan(scene.cues, index, t, w, h);
  const phraseIndex = plan?.phraseIndex ?? 0;

  // アクセント連動の背景: 暗いパネル地に、フレーズごとに位置の変わる
  // アクセントの光と斜め帯を重ねる。背景画像があれば薄く残す。
  g.fillStyle = theme.panel;
  g.fillRect(0, 0, w, h);
  if (images.bg) {
    g.save();
    g.globalAlpha = 0.30;
    drawCover(g, images.bg, 0, 0, w, h);
    g.restore();
    g.fillStyle = "rgba(8,8,12,0.42)";
    g.fillRect(0, 0, w, h);
  }
  const glowX = w * (0.22 + (phraseIndex % 4) * 0.19);
  const glowY = h * (phraseIndex % 2 === 0 ? 0.30 : 0.62);
  const glow = g.createRadialGradient(glowX, glowY, unit * 0.04, glowX, glowY, unit * 0.95);
  glow.addColorStop(0, theme.panelAccent + "59");
  glow.addColorStop(1, theme.panelAccent + "00");
  g.fillStyle = glow;
  g.fillRect(0, 0, w, h);
  g.save();
  g.translate(w / 2, h / 2);
  g.rotate(-0.32 + (phraseIndex % 3) * 0.10);
  g.fillStyle = theme.panelAccent + "1F";
  const bandH = unit * 0.16;
  g.fillRect(-w, -bandH / 2 + ((phraseIndex % 5) - 2) * unit * 0.09, w * 2, bandH);
  g.restore();

  // 立ち絵があれば薄く敷く（位置・大きさの調整も反映される）。
  if (images.character) {
    drawCharacter(f, characterBox(f), { alpha: 0.20 });
    g.fillStyle = "rgba(8,8,12,0.18)";
    g.fillRect(0, 0, w, h);
  }

  // 曲名は小さく隅に（文字が主役）。
  const titleSize = Math.round(Math.min(w * 0.036, h * 0.030));
  g.save();
  g.font = `700 ${titleSize}px ${FONT}`;
  g.fillStyle = "rgba(255,255,255,0.72)";
  g.textAlign = "left";
  g.fillText(scene.title, w * (portrait ? 0.07 : 0.045), h * (portrait ? 0.175 : 0.075));
  g.restore();

  if (!plan) {
    // 間奏・開始前は曲名を大きく出す。
    const size = fitFontSize(g, scene.title, w * 0.84,
      Math.min(w * 0.11, h * 0.09), 800);
    drawOutlinedLine(g, scene.title, w * (portrait ? 0.46 : 0.5),
      h * (portrait ? 0.48 : 0.52), size, "#FFFFFF", 0.95);
    const sub = Math.round(size * 0.42);
    drawOutlinedLine(g, scene.cues.length ? "♪" : "歌詞を入れると文字PVになります",
      w * (portrait ? 0.46 : 0.5), h * (portrait ? 0.48 : 0.52) + size * 0.95,
      sub, theme.panelAccent, 0.9);
    return;
  }

  const cue = scene.cues[index];
  const measure = lyricMeasure(g);
  const maxWidth = w * (portrait ? 0.86 : 0.88);
  const layout = layoutLyric(cue.text.trim(), measure, {
    maxWidth,
    capSize: plan.capSize,
    minSize: Math.round(plan.capSize * 0.55),
    maxLines: plan.totalChars <= 7 ? 2 : 3,
  });
  const size = layout.fontSize;
  const cx = w * plan.cxRatio;
  const cy = h * plan.cyRatio;
  const enter = easeOutCubic(plan.enter);

  g.save();
  g.translate(cx, cy);
  g.rotate(plan.rotation);
  // 出現アニメーション（フレーズごとに切替）。
  let dx = 0, dy = 0, scale = 1;
  if (plan.anim === "fade") {
    dy = (1 - enter) * size * 0.35;
  } else if (plan.anim === "slide") {
    dx = (1 - enter) * w * 0.16 * plan.slideDir;
  } else if (plan.anim === "zoom") {
    // 行き過ぎて戻るポップ（easeOutBack相当）。
    const c1 = 1.70158, c3 = c1 + 1;
    const back = 1 + c3 * Math.pow(plan.enter - 1, 3) + c1 * Math.pow(plan.enter - 1, 2);
    scale = 0.62 + 0.38 * Math.max(0, back);
  }
  g.translate(dx, dy);
  g.scale(scale, scale);

  const topY = -layout.blockHeight / 2;
  if (plan.anim === "typewriter") {
    // 1文字ずつ順次表示。行内は左詰めで実測幅を積む。
    let shown = plan.shownChars;
    layout.lines.forEach((line, li) => {
      const chars = [...line.text];
      const take = Math.max(0, Math.min(chars.length, shown));
      shown -= chars.length;
      if (take <= 0) return;
      const baseline = topY + layout.lineHeight * li + size * 0.92;
      let x = -line.width / 2;
      g.font = `800 ${size}px ${FONT}`;
      chars.forEach((ch, ci) => {
        const cw = g.measureText(ch).width;
        if (ci < take) {
          // 直近の1文字だけ少し大きく跳ねさせる。
          const isLast = ci === take - 1 && plan.enter < 1;
          if (isLast) {
            g.save();
            g.translate(x + cw / 2, baseline - size * 0.36);
            g.scale(1.18, 1.18);
            drawOutlinedLine(g, ch, -cw / 2, size * 0.36, size,
              theme.panelAccent, plan.alpha, "left");
            g.restore();
          } else {
            drawOutlinedLine(g, ch, x, baseline, size, "#FFFFFF", plan.alpha, "left");
          }
        }
        x += cw;
      });
    });
  } else {
    layout.lines.forEach((line, li) => {
      const baseline = topY + layout.lineHeight * li + size * 0.92;
      drawOutlinedLine(g, line.text, 0, baseline, size, "#FFFFFF", plan.alpha);
    });
  }

  // アクセントの下線バー（出現に合わせて伸びる）。
  const barW = layout.blockWidth * Math.min(1, enter * 1.15);
  g.save();
  g.globalAlpha = plan.alpha;
  g.fillStyle = theme.panelAccent;
  g.fillRect(-barW / 2, layout.blockHeight / 2 + size * 0.28,
    barW, Math.max(5, size * 0.09));
  g.restore();
  g.restore();
}

export function drawVideoFrame(
  g: G, w: number, h: number, t: number,
  scene: VideoScene, stateIn: UtaiteState, images: VideoImages,
) {
  const state = normalizeUtaite(stateIn);
  const f: FrameCtx = {
    g, w, h, t, scene, state, images,
    theme: videoThemeOf(state),
    level: scene.levelAt(t),
  };
  const { theme } = f;
  const colors = textColors(f);
  const unit = Math.min(w, h);
  const portrait = h > w;
  drawBackground(f);

  switch (state.videoStyle) {
    case "character": {
      // 立ち絵が主役。タイトルは小さく左上、字幕は下部1/4に大きく。
      if (images.character) drawCharacter(f, characterBox(f));
      else drawNoCharacterHint(f);
      drawTitle(f);
      drawSubtitle(f);
      break;
    }
    case "waveform": {
      // 波形が主役。中央に大きく張り、立ち絵は右上の円アバターだけ。
      drawTitle(f);
      drawCornerAvatar(f);
      const midY = portrait ? h * 0.44 : h * 0.50;
      // 波形の動く高さは合計で画面高10-18%に抑える
      const amp = portrait ? h * 0.07 : h * 0.08;
      g.strokeStyle = "rgba(127,127,140,0.4)";
      g.lineWidth = 2;
      g.beginPath();
      g.moveTo(portrait ? w * 0.08 : w * 0.04, midY);
      g.lineTo(portrait ? w * 0.82 : w * 0.96, midY);
      g.stroke();
      drawWaveBars(f, scene.peaks, portrait ? w * 0.08 : w * 0.04, midY,
        portrait ? w * 0.74 : w * 0.92, amp,
        theme.accent, "rgba(127,127,140,0.42)");
      drawSubtitle(f);
      break;
    }
    case "tracks": {
      // レーンパネルが画面を占める。色付きパネル＋名前チップで判別できる。
      drawTitle(f);
      const lanes = Math.max(1, scene.trackPeaks.length);
      const top = h * (portrait ? 0.24 : 0.17);
      const bottom = h * (portrait ? 0.57 : 0.72);
      const gap = unit * 0.016;
      const laneH = (bottom - top - gap * (lanes - 1)) / lanes;
      scene.trackPeaks.forEach((tp, li) => {
        const y = top + li * (laneH + gap);
        g.save();
        roundRect(g, w * 0.045, y, w * 0.91, laneH, unit * 0.018);
        g.fillStyle = tp.color + "2E";
        g.fill();
        g.strokeStyle = tp.color + "88";
        g.lineWidth = 2;
        g.stroke();
        g.clip();
        if (tp.peaks.length) {
          drawWaveBars(f, tp.peaks, w * 0.06, y + laneH * 0.58, w * 0.88, laneH * 0.34,
            tp.color, "rgba(127,127,140,0.45)");
        }
        g.restore();
        const chipSize = Math.round(Math.max(20, Math.min(w * 0.042, laneH * 0.30)));
        g.font = `800 ${chipSize}px ${FONT}`;
        const chipW = g.measureText(tp.name).width + chipSize * 1.1;
        g.fillStyle = tp.color;
        roundRect(g, w * 0.06, y + laneH * 0.10, chipW, chipSize * 1.55, chipSize * 0.4);
        g.fill();
        g.fillStyle = "#FFFFFF";
        g.textAlign = "center";
        g.fillText(tp.name, w * 0.06 + chipW / 2, y + laneH * 0.10 + chipSize * 1.14);
        g.textAlign = "left";
      });
      drawSubtitle(f);
      break;
    }
    case "karaoke": {
      // 暗いステージ＋アクセント枠＋色変わり字幕が主役。
      g.fillStyle = theme.panel;
      g.fillRect(0, 0, w, h);
      if (images.bg) {
        g.save();
        g.globalAlpha = 0.35;
        drawCover(g, images.bg, 0, 0, w, h);
        g.restore();
        g.fillStyle = "rgba(8,8,12,0.45)";
        g.fillRect(0, 0, w, h);
      }
      const spot = g.createRadialGradient(w / 2, h * 0.30, unit * 0.05, w / 2, h * 0.30, unit * 0.85);
      spot.addColorStop(0, theme.panelAccent + "3D");
      spot.addColorStop(1, theme.panelAccent + "00");
      g.fillStyle = spot;
      g.fillRect(0, 0, w, h);
      const inset = unit * 0.028;
      g.strokeStyle = theme.panelAccent;
      g.lineWidth = Math.max(4, unit * 0.011);
      roundRect(g, inset, inset, w - inset * 2, h - inset * 2, unit * 0.02);
      g.stroke();

      const hasChar = !!images.character;
      if (hasChar) {
        drawCharacter(f, {
          cx: w / 2,
          bottom: portrait ? h * 0.44 : h * 0.52,
          maxW: portrait ? w * 0.60 : w * 0.42,
          maxH: portrait ? h * 0.25 : h * 0.40,
        });
      }
      // タイトルは枠内の上部中央に白で
      const titleSize = fitFontSize(g, scene.title, w * 0.8, Math.min(w * 0.058, h * 0.045), 800);
      drawOutlinedLine(g, scene.title, w * (portrait ? 0.45 : 0.5),
        h * (portrait ? 0.165 : 0.10) + titleSize * 0.4,
        titleSize, "#FFFFFF");

      const { index, progress } = cueAt(scene.cues, t);
      const cue = scene.cues[index];
      const next = scene.cues[index + 1];
      const m = subtitleMetrics(w, h, "karaoke");
      const measure = lyricMeasure(g);
      const blockBottom = portrait ? h * 0.70 : h * 0.84;
      if (cue && t >= cue.start - 0.05 && cue.text.trim()) {
        const cur: LyricLayout = layoutLyric(cue.text, measure, {
          maxWidth: m.maxWidth, capSize: m.capSize, minSize: m.minSize, maxLines: 2,
        });
        const nextLayout = next && next.text.trim()
          ? layoutNextLine(next.text, measure, w, h, "karaoke", cur.fontSize)
          : null;
        const gap = nextLayout ? cur.fontSize * 0.36 : 0;
        const blockH = cur.blockHeight + gap + (nextLayout?.blockHeight ?? 0);
        const topY = blockBottom - blockH;
        // 歌った文字数（行内進捗の割り当て用）
        const totalChars = Math.max(1, [...cue.text.trim()].length);
        const sungChars = progress * totalChars;
        cur.lines.forEach((line, i) => {
          const baseline = topY + cur.lineHeight * i + cur.fontSize * 0.92;
          // 未唱部分は白、歌った部分は琥珀色にワイプする
          drawOutlinedLine(g, line.text, w * m.cxRatio, baseline, cur.fontSize, "#FFFFFF");
          const lineChars = Math.max(1, line.endChar - line.startChar);
          const lineProgress = Math.max(0, Math.min(1, (sungChars - line.startChar) / lineChars));
          if (lineProgress > 0) {
            const x0 = w * m.cxRatio - line.width / 2;
            g.save();
            g.beginPath();
            g.rect(x0 - cur.fontSize * 0.12, baseline - cur.fontSize * 1.15,
              line.width * lineProgress + cur.fontSize * 0.12, cur.fontSize * 1.5);
            g.clip();
            drawOutlinedLine(g, line.text, w * m.cxRatio, baseline, cur.fontSize, "#FFC400");
            g.restore();
          }
        });
        if (nextLayout) {
          const baseline = topY + cur.blockHeight + gap + nextLayout.fontSize * 0.92;
          drawOutlinedLine(g, nextLayout.lines[0].text, w * m.cxRatio, baseline,
            nextLayout.fontSize, "rgba(255,255,255,0.85)", 0.55);
        }
      } else {
        const size = Math.round(Math.min(w * 0.055, h * 0.045));
        drawOutlinedLine(g,
          scene.cues.length ? "♪" : "歌詞を入れるとカラオケ字幕になります",
          w * m.cxRatio, blockBottom - size, size, "rgba(255,255,255,0.85)", 0.85);
      }
      if (!portrait) drawWaveBars(f, scene.peaks, w * 0.07, h * 0.925, w * 0.86, h * 0.032,
        theme.accent, "rgba(255,255,255,0.30)");
      break;
    }
    case "lyrics": {
      // 歌詞だけが主役。現在行を画面中央に最大級で、前後行は薄く。
      drawTitle(f, "center");
      const { index } = cueAt(scene.cues, t);
      const prev = scene.cues[index - 1];
      const cue = scene.cues[index];
      const next = scene.cues[index + 1];
      const m = subtitleMetrics(w, h, "lyrics");
      const measure = lyricMeasure(g);
      const centerY = portrait ? h * 0.50 : h * 0.52;
      if (cue && t >= cue.start - 0.05 && cue.text.trim()) {
        const cur = layoutLyric(cue.text, measure, {
          maxWidth: m.maxWidth, capSize: m.capSize, minSize: m.minSize, maxLines: 2,
        });
        const topY = centerY - cur.blockHeight / 2;
        if (prev && prev.text.trim()) {
          const p = layoutNextLine(prev.text, measure, w, h, "lyrics", cur.fontSize);
          drawOutlinedLine(g, p.lines[0].text, w * m.cxRatio,
            topY - cur.fontSize * 0.55, p.fontSize, colors.muted, 0.5);
        }
        cur.lines.forEach((line, i) => {
          const baseline = topY + cur.lineHeight * i + cur.fontSize * 0.92;
          if (images.bg) {
            drawOutlinedLine(g, line.text, w * m.cxRatio, baseline, cur.fontSize, "#FFFFFF");
          } else {
            g.save();
            g.font = `800 ${cur.fontSize}px ${FONT}`;
            g.textAlign = "center";
            g.fillStyle = colors.main;
            g.fillText(line.text, w * m.cxRatio, baseline);
            g.restore();
            g.textAlign = "left";
          }
        });
        g.fillStyle = theme.accent;
        const ruleW = unit * 0.14;
        g.fillRect(w * m.cxRatio - ruleW / 2, topY + cur.blockHeight + cur.fontSize * 0.22, ruleW, Math.max(4, unit * 0.008));
        if (next && next.text.trim()) {
          const n = layoutNextLine(next.text, measure, w, h, "lyrics", cur.fontSize);
          drawOutlinedLine(g, n.lines[0].text, w * m.cxRatio,
            topY + cur.blockHeight + cur.fontSize * 0.22 + n.fontSize * 1.7,
            n.fontSize, colors.muted, 0.55);
        }
      } else {
        const size = Math.round(Math.min(w * 0.055, h * 0.045));
        g.fillStyle = colors.muted;
        g.font = `700 ${size}px ${FONT}`;
        g.textAlign = "center";
        g.fillText(scene.cues.length ? "♪" : "歌詞を入れるとここに大きく出ます", w * m.cxRatio, centerY);
        g.textAlign = "left";
      }
      break;
    }
    case "jacket": {
      // 正方形アートが主役。横画面ではアート左・情報右に分ける。
      if (!portrait && w > h) {
        const art = h * 0.74;
        const ax = w * 0.055, ay = (h - art) / 2;
        drawJacketArt(f, ax, ay, art);
        const colX = ax + art + w * 0.05;
        const colW = w - colX - w * 0.05;
        const cx = colX + colW / 2;
        const titleSize = fitFontSize(g, scene.title, colW, Math.min(w * 0.055, h * 0.085), 800);
        g.font = `800 ${titleSize}px ${FONT}`;
        g.fillStyle = colors.main;
        g.textAlign = "center";
        wrapText(g, scene.title, colW).forEach((line, i) => {
          g.fillText(line, cx, h * 0.30 + i * titleSize * 1.25);
        });
        g.font = `700 ${Math.round(unit * 0.034)}px ${FONT}`;
        g.fillStyle = theme.accent;
        g.fillText("歌ってみた · utAIte WR-25", cx, h * 0.30 + titleSize * 1.25 + unit * 0.05);
        g.textAlign = "left";
        drawWaveBars(f, scene.peaks, colX, h * 0.58, colW, h * 0.055,
          theme.accent, "rgba(127,127,140,0.4)");
        drawSubtitle(f, { kind: "jacket", cx, maxWidth: colW, bottomY: h * 0.92, gradient: false });
      } else {
        // 縦はアート上端を15%より下へ。字幕まで安全領域に収めるため幅は66%
        const art = portrait ? w * 0.66 : Math.min(w * 0.80, h * 0.52);
        const ax = (w - art) / 2, ay = h * (portrait ? 0.155 : 0.055);
        drawJacketArt(f, ax, ay, art);
        const titleSize = fitFontSize(g, scene.title, w * 0.88, portrait ? h * 0.04 : Math.min(w * 0.075, h * 0.055), 800);
        g.font = `800 ${titleSize}px ${FONT}`;
        g.fillStyle = colors.main;
        g.textAlign = "center";
        g.fillText(scene.title, w / 2, ay + art + titleSize * 1.45);
        g.font = `700 ${Math.round(Math.min(w * 0.034, h * 0.028))}px ${FONT}`;
        g.fillStyle = theme.accent;
        if (!portrait) g.fillText("歌ってみた · utAIte WR-25", w / 2, ay + art + titleSize * 1.45 + unit * 0.045);
        g.textAlign = "left";
        if (!portrait) drawWaveBars(f, scene.peaks, w * 0.07, ay + art + titleSize * 1.45 + unit * 0.10, w * 0.86, h * 0.028,
          theme.accent, "rgba(127,127,140,0.4)");
        drawSubtitle(f, { kind: "jacket" });
      }
      break;
    }
    case "full-lyrics": {
      drawFullLyrics(f);
      break;
    }
    case "text-pv": {
      drawTextPv(f);
      break;
    }
  }
  drawProgress(f);
}

/** ジャケット風の正方形アート（背景画像 or 立ち絵 or 曲名タイポ）。 */
function drawJacketArt(f: FrameCtx, ax: number, ay: number, art: number) {
  const { g, scene, theme, images } = f;
  g.save();
  g.shadowColor = "rgba(0,0,0,0.45)";
  g.shadowBlur = art * 0.045;
  g.shadowOffsetY = art * 0.018;
  roundRect(g, ax, ay, art, art, art * 0.035);
  g.fillStyle = theme.panel;
  g.fill();
  g.restore();
  g.save();
  roundRect(g, ax, ay, art, art, art * 0.035);
  g.clip();
  g.fillStyle = theme.panel;
  g.fillRect(ax, ay, art, art);
  if (images.bg) drawCover(g, images.bg, ax, ay, art, art);
  if (images.character) {
    drawCharacter(f, { cx: ax + art / 2, bottom: ay + art, maxW: art * 0.94, maxH: art * 0.96 });
  } else if (!images.bg) {
    const size = fitFontSize(g, scene.title, art * 0.84, art * 0.16, 800);
    g.font = `800 ${size}px ${FONT}`;
    g.fillStyle = "#FFFFFF";
    g.textAlign = "center";
    wrapText(g, scene.title, art * 0.84).forEach((line, i) => {
      g.fillText(line, ax + art / 2, ay + art * 0.44 + i * size * 1.25);
    });
    g.fillStyle = theme.panelAccent;
    g.font = `700 ${Math.round(art * 0.055)}px ${FONT}`;
    g.fillText("歌ってみた", ax + art / 2, ay + art * 0.74);
    g.textAlign = "left";
  }
  g.restore();
  g.strokeStyle = theme.panelAccent;
  g.lineWidth = Math.max(4, art * 0.01);
  roundRect(g, ax, ay, art, art, art * 0.035);
  g.stroke();
}

/* ---------------- thumbnail ---------------- */

/** スタイルに合わせたサムネイル（立ち絵＋曲名を大きく）。 */
export async function renderThumbnail(
  project: AppProject, stateIn?: UtaiteState,
): Promise<{ bytes: Uint8Array; dataUrl: string; width: number; height: number }> {
  const state = normalizeUtaite(stateIn ?? project.utaite, project.name);
  const [w, h] = ASPECT_DIMS[state.aspect];
  const scene = prepareVideoScene(project, state);
  const images = await loadVideoImages(state);
  const canvas = document.createElement("canvas");
  canvas.width = w; canvas.height = h;
  const g = canvas.getContext("2d")!;
  const t = scene.cues[0] ? scene.cues[0].start + 0.4 : scene.duration * 0.3;
  // サムネイルでは字幕を出さない（曲名バンドと重なるため）。
  drawVideoFrame(g, w, h, Math.min(t, scene.duration), { ...scene, cues: [] }, state, images);
  // 曲名を大きく重ねる。1行の高さは画面高15-25%目安、帯は下端へ置かない
  // （縦は中央帯、右下・左下の動画長表示と重ねない）。根拠: 分析7.7
  const portrait = h > w;
  const bandX = portrait ? w * 0.07 : w * 0.05;
  const bandW = portrait ? w * 0.76 : w * 0.90;
  const size = fitFontSize(g, scene.title, bandW * 0.92, Math.min(h * 0.20, w * 0.24), 800);
  g.font = `800 ${size}px ${FONT}`;
  const lines = wrapText(g, scene.title, bandW * 0.92).slice(0, 2);
  const creditSize = Math.round(size * 0.42);
  const bandH = lines.length * size * 1.22 + creditSize * 1.9;
  const bandBottom = portrait ? h * 0.72 : h * 0.90;
  const bandY = bandBottom - bandH;
  const bandCx = bandX + bandW / 2;
  g.fillStyle = "rgba(12,12,16,0.80)";
  roundRect(g, bandX, bandY, bandW, bandH, 14);
  g.fill();
  g.fillStyle = videoThemeOf(state).panelAccent;
  g.fillRect(bandX, bandY, 8, bandH);
  lines.forEach((line, i) => {
    drawOutlinedLine(g, line, bandCx, bandY + size * 0.30 + (i + 0.85) * size * 1.22, size, "#FFFFFF");
  });
  g.font = `800 ${creditSize}px ${FONT}`;
  g.fillStyle = videoThemeOf(state).panelAccent;
  g.textAlign = "center";
  g.fillText("歌ってみた", bandCx, bandY + bandH - creditSize * 0.55);
  g.textAlign = "left";
  const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, "image/png"));
  if (!blob) throw new Error("サムネイルを生成できませんでした");
  return {
    bytes: new Uint8Array(await blob.arrayBuffer()),
    dataUrl: canvas.toDataURL("image/png"),
    width: w, height: h,
  };
}

/* ---------------- realtime export ---------------- */

export async function renderVideo(
  project: AppProject,
  opts: {
    style?: VideoStyle; aspect?: VideoAspect;
    state?: UtaiteState;
    onProgress?: (ratio: number) => void;
  } = {},
): Promise<{ bytes: Uint8Array; mime: string; ext: string }> {
  const base = normalizeUtaite(opts.state ?? project.utaite, project.name);
  const state: UtaiteState = {
    ...base,
    videoStyle: opts.style ?? base.videoStyle,
    aspect: opts.aspect ?? base.aspect,
  };
  const [w, h] = ASPECT_DIMS[state.aspect];
  const scene = prepareVideoScene(project, state);
  const images = await loadVideoImages(state);
  // Export loudness: master target (-8.5 LUFS after 仕上げ) with TP -1 ceiling.
  const mix = await renderMix(project, { tailSec: 0.3 });
  const dur = mix.channels[0].length / mix.sampleRate;
  scene.duration = dur;
  scene.peaks = computeMinMaxPeaks(mix.channels, 720);

  const canvas = document.createElement("canvas");
  canvas.width = w; canvas.height = h;
  const g = canvas.getContext("2d")!;
  const ctx = new AudioContext({ sampleRate: mix.sampleRate });
  const buf = ctx.createBuffer(2, mix.channels[0].length, mix.sampleRate);
  buf.copyToChannel(mix.channels[0] as Float32Array<ArrayBuffer>, 0);
  buf.copyToChannel(mix.channels[1] as Float32Array<ArrayBuffer>, 1);
  const src = ctx.createBufferSource(); src.buffer = buf;
  const dest = ctx.createMediaStreamDestination();
  src.connect(dest);
  const stream = new MediaStream([
    ...canvas.captureStream(30).getVideoTracks(),
    ...dest.stream.getAudioTracks(),
  ]);
  const mime = pickVideoMime();
  const rec = new MediaRecorder(stream, mime ? { mimeType: mime, videoBitsPerSecond: 6_000_000 } : undefined);
  const chunks: Blob[] = [];
  rec.ondataavailable = (e) => { if (e.data.size) chunks.push(e.data); };
  const done = new Promise<void>((resolve) => { rec.onstop = () => resolve(); });

  const draw = (t: number) => drawVideoFrame(g, w, h, t, scene, state, images);
  draw(0);
  rec.start(250);
  const startAt = ctx.currentTime + 0.05;
  src.start(startAt);
  await new Promise<void>((resolve) => {
    const tick = () => {
      const t = ctx.currentTime - startAt;
      if (t >= dur) { draw(dur); resolve(); return; }
      draw(Math.max(0, t));
      opts.onProgress?.(Math.max(0, t / dur));
      requestAnimationFrame(tick);
    };
    tick();
  });
  rec.stop();
  await done;
  await ctx.close().catch(() => {});
  const blob = new Blob(chunks, { type: rec.mimeType || mime || "video/webm" });
  const bytes = new Uint8Array(await blob.arrayBuffer());
  const ext = (rec.mimeType || mime).includes("mp4") ? "mp4" : "webm";
  return { bytes, mime: blob.type, ext };
}
