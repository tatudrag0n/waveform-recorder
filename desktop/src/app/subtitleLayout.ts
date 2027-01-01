/**
 * 歌詞字幕レイアウト（純粋ロジック）。
 *
 * 旧実装は短辺の5.2%を基準に「1行に収まるまで縮小」していたため、
 * 縦動画では字幕が小さく、長い行ほど極小になっていた。
 * ここでは画面幅基準の上限サイズから始め、最大2行への折り返しを
 * 許して「収まる最大サイズ」を選ぶ。短い行は大きく、長い行は
 * 2行に割れて読める大きさを保つ。英語は単語単位、日本語は
 * 1文字単位で折り返す。空行は空レイアウトを返す。
 *
 * 描画側（video.ts）はプレビュー・サムネイル・書き出しで同じ
 * drawVideoFrame を使うため、ここで決めた大きさが実出力と一致する。
 */

export type MeasureFn = (text: string, fontSize: number) => number;

export interface LyricLineLayout {
  text: string;
  width: number;
  /** 元テキスト内での文字範囲（カラオケ色変わりの行内進捗計算用） */
  startChar: number;
  endChar: number;
}

export interface LyricLayout {
  fontSize: number;
  lines: LyricLineLayout[];
  lineHeight: number;
  blockWidth: number;
  blockHeight: number;
}

export interface LyricLayoutOptions {
  maxWidth: number;
  /** これ以上は大きくしない上限サイズ */
  capSize: number;
  /** これ以下には縮めない下限サイズ（超えたら2行目を…で切る） */
  minSize: number;
  maxLines?: number;
}

const LATIN_WORD = /^[A-Za-z0-9À-ÖØ-öø-ÿ'’\-]+/;

/** 折り返し単位に割る。英単語はまとめ、日本語は1文字ずつ。空白は直前に付ける。 */
export function tokenizeLyric(text: string): { text: string; start: number; end: number }[] {
  const tokens: { text: string; start: number; end: number }[] = [];
  let i = 0;
  const chars = [...text];
  // コードポイント単位の位置を文字インデックスへ対応付ける
  const offsets: number[] = [];
  let acc = 0;
  for (const ch of chars) { offsets.push(acc); acc += ch.length; }
  offsets.push(acc);
  while (i < chars.length) {
    const rest = chars.slice(i).join("");
    const word = rest.match(LATIN_WORD)?.[0];
    if (word && word.length > 1) {
      const n = [...word].length;
      tokens.push({ text: word, start: offsets[i], end: offsets[i + n] });
      i += n;
    } else {
      tokens.push({ text: chars[i], start: offsets[i], end: offsets[i + 1] });
      i += 1;
    }
    // 続く空白は直前のトークンに付ける（行頭に空白が来ない）
    while (i < chars.length && (chars[i] === " " || chars[i] === "　")) {
      const last = tokens[tokens.length - 1];
      last.text += chars[i];
      last.end = offsets[i + 1];
      i += 1;
    }
  }
  return tokens;
}

function wrapAtSize(
  text: string, measure: MeasureFn, fontSize: number, maxWidth: number,
): LyricLineLayout[] {
  const tokens = tokenizeLyric(text);
  const lines: LyricLineLayout[] = [];
  let cur = "";
  let curStart = 0;
  let curEnd = 0;
  const flush = () => {
    const trimmed = cur.replace(/[\s　]+$/, "");
    if (trimmed) {
      lines.push({
        text: trimmed,
        width: measure(trimmed, fontSize),
        startChar: curStart,
        endChar: curStart + trimmed.length,
      });
    }
    cur = "";
  };
  for (const tok of tokens) {
    let piece = tok.text;
    let pieceStart = tok.start;
    // トークン自体が1行より広い場合は文字単位で割る
    while (measure(piece.replace(/[\s　]+$/, ""), fontSize) > maxWidth && [...piece].length > 1) {
      const room = cur ? maxWidth - measure(cur, fontSize) : maxWidth;
      let take = "";
      for (const ch of piece) {
        if (measure(cur + take + ch, fontSize) > maxWidth && (cur || take)) break;
        take += ch;
        if (measure(take, fontSize) >= room) break;
      }
      if (!take) take = [...piece][0];
      if (!cur) curStart = pieceStart;
      cur += take;
      curEnd = pieceStart + take.length;
      piece = piece.slice(take.length);
      pieceStart += take.length;
      flush();
    }
    if (cur && measure(cur + piece, fontSize) > maxWidth) flush();
    if (!cur) curStart = pieceStart;
    cur += piece;
    curEnd = tok.end;
  }
  flush();
  void curEnd;
  return lines;
}

function truncateLine(
  line: LyricLineLayout, measure: MeasureFn, fontSize: number, maxWidth: number,
): LyricLineLayout {
  let text = line.text;
  while (text.length > 1 && measure(text + "…", fontSize) > maxWidth) {
    text = [...text].slice(0, -1).join("");
  }
  const out = text + "…";
  return { text: out, width: measure(out, fontSize), startChar: line.startChar, endChar: line.startChar + text.length };
}

/**
 * 最大 maxLines 行に収まる最大サイズでレイアウトする。
 * 下限サイズでも収まらない極端に長い行は、最終行を…で切って崩れを防ぐ。
 */
export function layoutLyric(
  textIn: string, measure: MeasureFn, opts: LyricLayoutOptions,
): LyricLayout {
  const text = textIn.trim();
  const maxLines = opts.maxLines ?? 2;
  const cap = Math.max(8, Math.floor(opts.capSize));
  const min = Math.max(8, Math.min(cap, Math.floor(opts.minSize)));
  if (!text) {
    return { fontSize: cap, lines: [], lineHeight: cap * 1.28, blockWidth: 0, blockHeight: 0 };
  }
  const fits = (size: number) => wrapAtSize(text, measure, size, opts.maxWidth).length <= maxLines;
  let size = min;
  if (fits(cap)) {
    size = cap;
  } else if (fits(min)) {
    // 二分探索で収まる最大サイズを探す
    let lo = min, hi = cap;
    while (lo < hi) {
      const mid = Math.ceil((lo + hi) / 2);
      if (fits(mid)) lo = mid; else hi = mid - 1;
    }
    size = lo;
  }
  let lines = wrapAtSize(text, measure, size, opts.maxWidth);
  if (lines.length > maxLines) {
    lines = lines.slice(0, maxLines);
    lines[maxLines - 1] = truncateLine(lines[maxLines - 1], measure, size, opts.maxWidth);
  }
  const lineHeight = size * 1.28;
  return {
    fontSize: size,
    lines,
    lineHeight,
    blockWidth: Math.max(0, ...lines.map((l) => l.width)),
    blockHeight: lines.length * lineHeight,
  };
}

/* ---------------- 画面比ごとの字幕寸法 ---------------- */

export type SubtitleKind = "subtitle" | "karaoke" | "lyrics" | "jacket";

export interface SubtitleMetrics {
  /** 現在行の上限サイズ */
  capSize: number;
  minSize: number;
  maxWidth: number;
  /** 字幕ブロック中心X（画面幅比）。縦は右ボタン列を避けて45% */
  cxRatio: number;
  /** 次行サイズ（現在行サイズに対する比で決める） */
  nextRatio: number;
  /** 字幕ブロック下端の位置（画面高さ比）。Shorts等のUI被りを避ける */
  bottomRatio: number;
}

/**
 * 字幕寸法。根拠は UTAITE-VIDEO-ANALYSIS.md（定番フォーマット分析）。
 * 書き出し寸法は縦720x1280・正方形960x960・横1280x720 で、
 * 分析の1080x1920 / 1920x1080 基準値を2/3換算している。
 * 縦: 現在行37-56px（強調48-64px）、最大幅72-80%、中心45%、
 *     ボックス下端65-72%以内（下24-28%・右12-16%のUI帯を避ける）。
 * 横: 下部型32-48px、中央型48-73px、最大幅84-90%、下端82-90%。
 * 次行は現在行の60-75%。最小サイズは48px相当（換算32px）を下回らせない。
 */
export function subtitleMetrics(w: number, h: number, kind: SubtitleKind): SubtitleMetrics {
  const portrait = h > w;
  const square = h === w;
  const cap = portrait
    ? { subtitle: w * 0.077, karaoke: w * 0.089, lyrics: w * 0.089, jacket: w * 0.072 }[kind]
    : square
      ? { subtitle: w * 0.068, karaoke: w * 0.082, lyrics: w * 0.082, jacket: w * 0.062 }[kind]
      : { subtitle: h * 0.066, karaoke: h * 0.10, lyrics: h * 0.10, jacket: h * 0.062 }[kind];
  return {
    capSize: cap,
    minSize: Math.max(24, Math.min(w, h) * 0.044),
    maxWidth: w * (portrait ? 0.74 : square ? 0.84 : 0.86),
    cxRatio: portrait ? 0.45 : 0.5,
    nextRatio: kind === "lyrics" ? 0.6 : 0.65,
    bottomRatio: portrait ? 0.70 : square ? 0.90 : 0.88,
  };
}

/** 次行レイアウト（1行・小さく薄く出す前提で…切り） */
export function layoutNextLine(
  text: string, measure: MeasureFn, w: number, h: number,
  kind: SubtitleKind, currentSize: number,
): LyricLayout {
  const m = subtitleMetrics(w, h, kind);
  const cap = Math.max(m.minSize * 0.85, currentSize * m.nextRatio);
  return layoutLyric(text, measure, {
    maxWidth: m.maxWidth, capSize: cap, minSize: Math.min(cap, m.minSize * 0.85), maxLines: 1,
  });
}
