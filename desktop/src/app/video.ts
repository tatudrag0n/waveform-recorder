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
 */
import { renderMix, ensureAnalysis } from "./engine";
import { computeMinMaxPeaks } from "../dsp/pitchAnalysis";
import { laneClip, projectDuration, type AppProject } from "./model";
import {
  ASPECT_DIMS, cueAt, estimateLyricCues, findVocalLane, mouthStateForLevel,
  normalizeUtaite, parseLyrics, videoThemeOf, voicedSpans,
  type UtaiteState, type VideoAspect, type VideoStyleId, type LyricCue,
} from "./utaite";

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
  const cues = estimateLyricCues(parseLyrics(state.lyrics), spans, duration, state.lyricOffsetSec);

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
  const size = fitFontSize(g, scene.title, w * 0.86, unit * 0.062, 800);
  g.font = `800 ${size}px ${FONT}`;
  g.fillStyle = colors.main;
  g.textAlign = align;
  g.textBaseline = "alphabetic";
  const x = align === "center" ? w / 2 : w * 0.06;
  g.fillText(scene.title, x, h * 0.085 + size * 0.4);
  g.font = `700 ${Math.round(unit * 0.026)}px ${FONT}`;
  g.fillStyle = theme.accent;
  g.fillText("歌ってみた · utAIte WR-25", x, h * 0.085 + size * 0.4 + unit * 0.045);
  g.textAlign = "left";
}

function drawProgress(f: FrameCtx) {
  const { g, w, h, t, scene, theme } = f;
  const ratio = Math.max(0, Math.min(1, t / scene.duration));
  g.fillStyle = "rgba(127,127,140,0.35)";
  g.fillRect(0, h - 6, w, 6);
  g.fillStyle = theme.accent;
  g.fillRect(0, h - 6, w * ratio, 6);
}

function drawSubtitle(f: FrameCtx, bottomRatio = 0.94) {
  const { g, w, h, t, scene, theme } = f;
  const { index } = cueAt(scene.cues, t);
  const cue = scene.cues[index];
  if (!cue || t < cue.start - 0.05) return;
  const unit = Math.min(w, h);
  const base = unit * 0.052;
  const size = fitFontSize(g, cue.text, w * 0.88, base, 800);
  g.font = `800 ${size}px ${FONT}`;
  const lines = wrapText(g, cue.text, w * 0.88);
  const lineH = size * 1.25;
  const boxH = lines.length * lineH + size * 0.55;
  const boxY = h * bottomRatio - boxH;
  const boxW = Math.min(w * 0.94, Math.max(...lines.map((l) => g.measureText(l).width)) + size * 1.1);
  g.fillStyle = "rgba(12,12,16,0.72)";
  roundRect(g, (w - boxW) / 2, boxY, boxW, boxH, 10);
  g.fill();
  g.fillStyle = theme.accent;
  g.fillRect((w - boxW) / 2, boxY, 5, boxH);
  g.fillStyle = "#FFFFFF";
  g.textAlign = "center";
  lines.forEach((line, i) => {
    g.fillText(line, w / 2, boxY + size * 0.32 + lineH * (i + 0.78));
  });
  g.textAlign = "left";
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

function characterBox(f: FrameCtx, areaBottom = 0.88): { cx: number; bottom: number; maxW: number; maxH: number } {
  const { w, h, state } = f;
  const ch = state.character;
  const s = ch.scale / 0.78;
  const maxH = Math.min(h * 0.92, h * 0.64 * s);
  const maxW = Math.min(w * 0.96, w * 0.82 * s);
  const cx = ch.position === "left" ? w * 0.30 : ch.position === "right" ? w * 0.70 : w / 2;
  const bottom = ch.position === "bottom" ? h * 1.0 : h * areaBottom;
  return { cx, bottom, maxW, maxH };
}

function drawNoCharacterHint(f: FrameCtx) {
  const { g, w, h } = f;
  const colors = textColors(f);
  const unit = Math.min(w, h);
  g.strokeStyle = colors.muted;
  g.setLineDash([8, 8]);
  g.lineWidth = 2;
  const bw = w * 0.52, bh = h * 0.42;
  roundRect(g, (w - bw) / 2, h * 0.26, bw, bh, 12);
  g.stroke();
  g.setLineDash([]);
  g.fillStyle = colors.muted;
  g.font = `700 ${Math.round(unit * 0.034)}px ${FONT}`;
  g.textAlign = "center";
  g.fillText("立ち絵を設定するとここに出ます", w / 2, h * 0.26 + bh / 2);
  g.textAlign = "left";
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
  drawBackground(f);

  switch (state.videoStyle) {
    case "character": {
      drawTitle(f);
      if (images.character) drawCharacter(f, characterBox(f));
      else drawNoCharacterHint(f);
      drawSubtitle(f);
      break;
    }
    case "waveform": {
      drawTitle(f);
      if (images.character) {
        drawCharacter(f, { ...characterBox(f, 0.62), maxH: h * 0.34, maxW: w * 0.6 });
      }
      drawWaveBars(f, scene.peaks, w * 0.05, h * 0.60, w * 0.9, h * 0.16,
        theme.accent, "rgba(127,127,140,0.45)");
      drawSubtitle(f);
      break;
    }
    case "tracks": {
      drawTitle(f);
      const lanes = Math.max(1, scene.trackPeaks.length);
      const top = h * 0.20, laneH = (h * 0.58) / lanes;
      scene.trackPeaks.forEach((tp, li) => {
        const midY = top + laneH * (li + 0.5);
        g.fillStyle = colors.muted;
        g.font = `700 ${Math.round(unit * 0.028)}px ${FONT}`;
        g.fillText(tp.name, w * 0.06, midY - laneH * 0.30);
        if (tp.peaks.length) {
          drawWaveBars(f, tp.peaks, w * 0.06, midY + laneH * 0.08, w * 0.88, laneH * 0.30,
            tp.color, "rgba(127,127,140,0.4)");
        }
      });
      drawSubtitle(f);
      break;
    }
    case "karaoke": {
      drawTitle(f, "center");
      if (images.character) {
        drawCharacter(f, { cx: w / 2, bottom: h * 0.52, maxW: w * 0.62, maxH: h * 0.34 });
      }
      const { index, progress } = cueAt(scene.cues, t);
      const cue = scene.cues[index];
      const next = scene.cues[index + 1];
      const cy = images.character ? h * 0.66 : h * 0.48;
      if (cue && t >= cue.start - 0.05) {
        const size = fitFontSize(g, cue.text, w * 0.9, unit * 0.07, 800);
        g.font = `800 ${size}px ${FONT}`;
        const textW = g.measureText(cue.text).width;
        const x0 = (w - textW) / 2;
        g.fillStyle = colors.muted;
        g.textAlign = "left";
        g.fillText(cue.text, x0, cy);
        // 歌った部分だけアクセント色に変える。
        g.save();
        g.beginPath();
        g.rect(x0 - 2, cy - size * 1.2, textW * progress + 2, size * 1.6);
        g.clip();
        g.fillStyle = theme.accent;
        g.fillText(cue.text, x0, cy);
        g.restore();
      } else {
        g.fillStyle = colors.muted;
        g.font = `700 ${Math.round(unit * 0.04)}px ${FONT}`;
        g.textAlign = "center";
        g.fillText(scene.cues.length ? "♪" : "歌詞を入れるとカラオケ字幕になります", w / 2, cy);
        g.textAlign = "left";
      }
      if (next) {
        const size = fitFontSize(g, next.text, w * 0.86, unit * 0.042, 700);
        g.font = `700 ${size}px ${FONT}`;
        g.fillStyle = colors.muted;
        g.textAlign = "center";
        g.fillText(next.text, w / 2, cy + unit * 0.085);
        g.textAlign = "left";
      }
      drawWaveBars(f, scene.peaks, w * 0.05, h * 0.90, w * 0.9, h * 0.035,
        theme.accent, "rgba(127,127,140,0.4)");
      break;
    }
    case "lyrics": {
      drawTitle(f, "center");
      const { index } = cueAt(scene.cues, t);
      const prev = scene.cues[index - 1];
      const cue = scene.cues[index];
      const next = scene.cues[index + 1];
      g.textAlign = "center";
      if (prev) {
        g.fillStyle = colors.muted;
        g.font = `600 ${Math.round(unit * 0.038)}px ${FONT}`;
        g.fillText(prev.text, w / 2, h * 0.40);
      }
      if (cue && t >= cue.start - 0.05) {
        const size = fitFontSize(g, cue.text, w * 0.9, unit * 0.075, 800);
        g.font = `800 ${size}px ${FONT}`;
        g.fillStyle = colors.main;
        const lines = wrapText(g, cue.text, w * 0.9);
        lines.forEach((line, i) => g.fillText(line, w / 2, h * 0.52 + i * size * 1.3));
        g.fillStyle = theme.accent;
        g.fillRect(w / 2 - unit * 0.06, h * 0.52 + lines.length * size * 1.3 - size * 0.55, unit * 0.12, 5);
      } else {
        g.fillStyle = colors.muted;
        g.font = `700 ${Math.round(unit * 0.04)}px ${FONT}`;
        g.fillText(scene.cues.length ? "♪" : "歌詞を入れるとここに出ます", w / 2, h * 0.52);
      }
      if (next) {
        g.fillStyle = colors.muted;
        g.font = `600 ${Math.round(unit * 0.038)}px ${FONT}`;
        g.fillText(next.text, w / 2, h * 0.70);
      }
      g.textAlign = "left";
      break;
    }
    case "jacket": {
      const art = Math.min(w * 0.78, h * 0.52);
      const ax = (w - art) / 2, ay = h * 0.10;
      g.save();
      roundRect(g, ax, ay, art, art, art * 0.04);
      g.clip();
      g.fillStyle = theme.panel;
      g.fillRect(ax, ay, art, art);
      if (images.bg) drawCover(g, images.bg, ax, ay, art, art);
      if (images.character) {
        drawCharacter(f, { cx: w / 2, bottom: ay + art, maxW: art * 0.92, maxH: art * 0.94 });
      } else if (!images.bg) {
        const size = fitFontSize(g, scene.title, art * 0.86, art * 0.13, 800);
        g.font = `800 ${size}px ${FONT}`;
        g.fillStyle = "#FFFFFF";
        g.textAlign = "center";
        wrapText(g, scene.title, art * 0.86).forEach((line, i) => {
          g.fillText(line, w / 2, ay + art * 0.46 + i * size * 1.25);
        });
        g.fillStyle = theme.accent;
        g.font = `700 ${Math.round(art * 0.05)}px ${FONT}`;
        g.fillText("歌ってみた", w / 2, ay + art * 0.72);
        g.textAlign = "left";
      }
      g.restore();
      g.strokeStyle = theme.accent;
      g.lineWidth = 4;
      roundRect(g, ax, ay, art, art, art * 0.04);
      g.stroke();
      const titleSize = fitFontSize(g, scene.title, w * 0.88, unit * 0.058, 800);
      g.font = `800 ${titleSize}px ${FONT}`;
      g.fillStyle = colors.main;
      g.textAlign = "center";
      g.fillText(scene.title, w / 2, ay + art + titleSize * 1.5);
      g.font = `700 ${Math.round(unit * 0.028)}px ${FONT}`;
      g.fillStyle = theme.accent;
      g.fillText("歌ってみた · utAIte WR-25", w / 2, ay + art + titleSize * 1.5 + unit * 0.05);
      g.textAlign = "left";
      drawWaveBars(f, scene.peaks, w * 0.06, h * 0.935, w * 0.88, h * 0.04,
        theme.accent, "rgba(127,127,140,0.4)");
      drawSubtitle(f, 0.875);
      break;
    }
  }
  drawProgress(f);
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
  // 曲名を大きく重ねる（サムネイルで読める大きさ）。
  const unit = Math.min(w, h);
  const size = fitFontSize(g, scene.title, w * 0.9, unit * 0.105, 800);
  g.font = `800 ${size}px ${FONT}`;
  const lines = wrapText(g, scene.title, w * 0.9);
  const bandH = lines.length * size * 1.25 + size * 1.45;
  const bandY = h - bandH - h * 0.035;
  g.fillStyle = "rgba(12,12,16,0.78)";
  roundRect(g, w * 0.04, bandY, w * 0.92, bandH, 14);
  g.fill();
  g.fillStyle = videoThemeOf(state).accent;
  g.fillRect(w * 0.04, bandY, 8, bandH);
  g.fillStyle = "#FFFFFF";
  g.textAlign = "center";
  lines.forEach((line, i) => {
    g.fillText(line, w / 2, bandY + size * 0.55 + (i + 0.82) * size * 1.25);
  });
  g.font = `800 ${Math.round(unit * 0.045)}px ${FONT}`;
  g.fillStyle = videoThemeOf(state).accent;
  g.fillText("歌ってみた", w / 2, bandY + bandH - size * 0.32);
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
