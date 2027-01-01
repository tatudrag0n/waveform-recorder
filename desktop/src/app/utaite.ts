/**
 * 歌ってみた一気通貫フロー（伴奏→録音→仕上げ→動画→投稿）の純粋ロジック。
 *
 * 状態は AppProject.utaite に保存され、IndexedDB自動保存で再開できる。
 * 立ち絵・背景画像は data URL 文字列で保持する（CSP img-src data: 許可済み）。
 * 仕上げパイプラインは既存資産（ピッチ補正設定 / ハモリ生成 / おまかせ
 * ミックス / マスター目標）を1回のプロジェクト更新に束ねる。呼び出し側が
 * Undoスナップショット付きで適用するので、仕上げ全体がUndo可能。
 */
import { buildAutoMixProject } from "../audio/autoMix";
import { ensureAnalysis } from "./engine";
import { generateHarmonyLanes } from "./harmonyGen";
import { laneClip, MAX_TRACKS, type AppProject, type Lane } from "./model";
import {
  normalizeYoutubeSelection, youtubeCreditLines, type YoutubeSelection,
} from "./youtube";
import {
  composeTheme, migrateLegacyThemeName,
  type AccentId, type BaseId,
} from "./themes";
export type { YoutubeSelection } from "./youtube";

/**
 * 画面は1方向の4ステップ（歌う→仕上げ→見た目→投稿）。
 * 伴奏・歌詞・録音は「歌う」1画面に統合し、細かい調整は各ステップ内の
 * 展開に寄せる。旧形式（数値ステップ1..5・簡易/詳細モード）の保存
 * データは normalizeUtaite で移行する（mode値は互換のため残すが未使用）。
 */
export type UtaiteStep = "sing" | "finish" | "video" | "post";
export type UtaiteMode = "simple" | "detail";
/** 1方向の4ステップ。簡易/詳細のモード切替はv0.4.0で廃止した。 */
export const UTAITE_SCREENS: { step: UtaiteStep; label: string }[] = [
  { step: "sing", label: "歌う" },
  { step: "finish", label: "仕上げ" },
  { step: "video", label: "見た目" },
  { step: "post", label: "投稿" },
];

export type VideoStyleId =
  | "character" | "waveform" | "tracks" | "karaoke" | "lyrics" | "jacket"
  | "full-lyrics" | "text-pv";
export const VIDEO_STYLES: { id: VideoStyleId; label: string; note: string }[] = [
  { id: "character", label: "立ち絵＋字幕", note: "立ち絵と歌詞字幕" },
  { id: "waveform", label: "波形＋字幕", note: "波形と歌詞字幕" },
  { id: "tracks", label: "トラック映像", note: "レーンごとの波形" },
  { id: "karaoke", label: "カラオケ字幕", note: "歌う部分の色が変わる" },
  { id: "lyrics", label: "シンプル歌詞", note: "背景と歌詞だけ" },
  { id: "jacket", label: "ジャケット風", note: "正方形アート＋波形バー" },
  { id: "full-lyrics", label: "全歌詞", note: "全行表示・現在行を追う" },
  { id: "text-pv", label: "文字PV", note: "フレーズが大きく出現する" },
];
export type VideoAspect = "9:16" | "1:1" | "16:9";
export const ASPECT_DIMS: Record<VideoAspect, [number, number]> = {
  "9:16": [720, 1280],
  "1:1": [960, 960],
  "16:9": [1280, 720],
};

/**
 * 動画背景テーマ。本体テーマと同じベース×アクセントの2軸で、
 * composeTheme の合成結果から作る（色は本体と一致する）。
 * accent は背景上の文字用（accentDark、4.5:1以上）、panelAccent は
 * 暗いパネル上の文字・枠用。
 */
export interface VideoTheme {
  name: string; bg: string; panel: string; text: string; muted: string;
  accent: string; panelAccent: string;
}
export function videoThemeFrom(base: BaseId, accent: AccentId): VideoTheme {
  const t = composeTheme(base, accent);
  return {
    name: t.name, bg: t.chassis, panel: t.bezel, text: t.text, muted: t.muted,
    accent: t.accentDark, panelAccent: t.panelAccent,
  };
}

export type CharacterMask = "none" | "circle" | "rect";
export type CharacterPosition = "center" | "left" | "right" | "bottom";

export interface CharacterState {
  /** 立ち絵本体（口閉じ）。null = 立ち絵なし。 */
  imageDataUrl: string | null;
  /** 口パク差分（任意）。登録があれば音量で切り替える。 */
  mouthHalfDataUrl: string | null;
  mouthOpenDataUrl: string | null;
  /**
   * 背景透過の適用前画像。透過を確定したときだけ入り、
   * 「透過前に戻す」で復元して null に戻る。
   */
  originalImageDataUrl: string | null;
  originalMouthHalfDataUrl: string | null;
  originalMouthOpenDataUrl: string | null;
  mask: CharacterMask;
  position: CharacterPosition;
  /** 画面短辺に対する大きさ 0.15..1.8（プレビューでドラッグ/ホイール変更可） */
  scale: number;
  /** 位置プリセットからのずれ（画面幅比 / 画面高さ比）。ドラッグで変わる。 */
  offsetX: number;
  offsetY: number;
  shadow: boolean;
  outline: boolean;
  /** 音量連動リップシンク（差分切替 or 微振動・拡縮） */
  lipSync: boolean;
  /** ビート/音量連動の軽い揺れ */
  sway: boolean;
}

export interface UtaiteState {
  title: string;
  lyrics: string;
  /** 字幕タイミングの手動ずらし（秒、+で遅らせる） */
  lyricOffsetSec: number;
  step: UtaiteStep;
  /** 簡易（既定）/ 詳細。切替えても作業内容はそのまま引き継ぐ。 */
  mode: UtaiteMode;
  /** 詳細モードの音程補正の強さ 0..1（簡易では既定値のまま自動仕上げ）。 */
  pitchCorrection: number;
  harmonyUpper: boolean;
  harmonyLower: boolean;
  /** 仕上げ実行済みか（ステップ表示の完了判定） */
  finished: boolean;
  finishSummary: string;
  videoStyle: VideoStyleId;
  aspect: VideoAspect;
  /** 動画背景のベース（本体テーマと同じ2軸） */
  bgBase: BaseId;
  /** 動画背景のアクセント */
  bgAccent: AccentId;
  /** 歌詞検索用のアーティスト名 */
  artist: string;
  /**
   * 同期歌詞（LRCLIB）の行タイミング。あれば字幕タイミング推定より優先。
   * text:"" は間奏で字幕を消すマーカー。歌詞を手で編集すると null に戻る。
   */
  lyricTimings: LyricTiming[] | null;
  /** 歌詞の入手元（表示用）。手入力・貼り付けは null */
  lyricsSource: "lrclib" | "transcribe" | null;
  bgImageDataUrl: string | null;
  character: CharacterState;
  /**
   * YouTubeカラオケ動画（公式埋め込み再生のみ。音源は保存しない）。
   * 録音されるのは歌声だけで、伴奏は書き出しに含まれない。null = 未使用。
   */
  youtube: YoutubeSelection | null;
}

/** 立ち絵スケールの許容範囲（はみ出し配置も許す）。 */
export const CHARACTER_SCALE_MIN = 0.15;
export const CHARACTER_SCALE_MAX = 1.8;
export const clampCharacterScale = (v: number) =>
  Math.max(CHARACTER_SCALE_MIN, Math.min(CHARACTER_SCALE_MAX, v));
/** 位置オフセットの許容範囲（画面比）。完全に見切れる手前まで。 */
export const clampCharacterOffset = (v: number) =>
  Math.max(-0.75, Math.min(0.75, Number.isFinite(v) ? v : 0));

export function defaultCharacter(): CharacterState {
  return {
    imageDataUrl: null, mouthHalfDataUrl: null, mouthOpenDataUrl: null,
    originalImageDataUrl: null, originalMouthHalfDataUrl: null,
    originalMouthOpenDataUrl: null,
    mask: "none", position: "center", scale: 0.78,
    offsetX: 0, offsetY: 0,
    shadow: true, outline: false, lipSync: true, sway: true,
  };
}

export function defaultUtaite(title = ""): UtaiteState {
  return {
    title, lyrics: "", lyricOffsetSec: 0, step: "sing",
    mode: "simple", pitchCorrection: FINISH_CORRECTION,
    harmonyUpper: true, harmonyLower: false,
    finished: false, finishSummary: "",
    videoStyle: "character", aspect: "9:16",
    bgBase: "black", bgAccent: "purple", artist: "",
    lyricTimings: null, lyricsSource: null, bgImageDataUrl: null,
    character: defaultCharacter(),
    youtube: null,
  };
}

function normalizeCharacter(
  c: Partial<CharacterState> | undefined | null,
): CharacterState {
  const d = defaultCharacter();
  if (!c) return d;
  const str = (v: unknown) => (typeof v === "string" && v ? v : null);
  return {
    ...d, ...c,
    imageDataUrl: str(c.imageDataUrl),
    mouthHalfDataUrl: str(c.mouthHalfDataUrl),
    mouthOpenDataUrl: str(c.mouthOpenDataUrl),
    originalImageDataUrl: str(c.originalImageDataUrl),
    originalMouthHalfDataUrl: str(c.originalMouthHalfDataUrl),
    originalMouthOpenDataUrl: str(c.originalMouthOpenDataUrl),
    mask: c.mask === "circle" || c.mask === "rect" ? c.mask : "none",
    position: c.position === "left" || c.position === "right" || c.position === "bottom"
      ? c.position : "center",
    scale: clampCharacterScale(
      typeof c.scale === "number" && Number.isFinite(c.scale) ? c.scale : d.scale),
    offsetX: clampCharacterOffset(c.offsetX ?? 0),
    offsetY: clampCharacterOffset(c.offsetY ?? 0),
  };
}

/** 旧プロジェクト（utaite無し）や欠けた項目を既定値で補う。旧数値ステップも移行する。 */
export function normalizeUtaite(
  u: (Partial<UtaiteState> & { step?: UtaiteStep | number; bgThemeName?: string })
    | undefined | null,
  fallbackTitle = "",
): UtaiteState {
  const d = defaultUtaite(fallbackTitle);
  if (!u) return d;
  const legacy: Record<number, UtaiteStep> = { 1: "sing", 2: "sing", 3: "finish", 4: "video", 5: "post" };
  const step: UtaiteStep = typeof u.step === "number"
    ? (legacy[u.step] ?? "sing")
    : (u.step ?? d.step);
  const mode: UtaiteMode = u.mode === "detail" ? "detail" : "simple";
  const legacyBg = migrateLegacyThemeName(u.bgThemeName);
  const { bgThemeName: _legacyBgThemeName, ...rest } = u;
  return {
    ...d, ...rest, step, mode,
    bgBase: isBaseId(u.bgBase) ? u.bgBase : legacyBg?.base ?? d.bgBase,
    bgAccent: isAccentId(u.bgAccent) ? u.bgAccent : legacyBg?.accent ?? d.bgAccent,
    artist: typeof u.artist === "string" ? u.artist : "",
    lyricTimings: normalizeLyricTimings(u.lyricTimings),
    lyricsSource: u.lyricsSource === "lrclib" || u.lyricsSource === "transcribe"
      ? u.lyricsSource : null,
    pitchCorrection: Math.max(0, Math.min(1, u.pitchCorrection ?? d.pitchCorrection)),
    videoStyle: VIDEO_STYLES.some((s) => s.id === u.videoStyle)
      ? (u.videoStyle as VideoStyleId) : d.videoStyle,
    character: normalizeCharacter(u.character),
    youtube: normalizeYoutubeSelection(u.youtube),
  };
}

export function videoThemeOf(state: UtaiteState): VideoTheme {
  return videoThemeFrom(state.bgBase, state.bgAccent);
}

const BASE_IDS: BaseId[] = ["white", "black", "silver", "gold"];
const ACCENT_IDS: AccentId[] = [
  "purple", "red", "blue", "green", "orange", "pink", "amber", "mono",
];
const isBaseId = (v: unknown): v is BaseId => BASE_IDS.includes(v as BaseId);
const isAccentId = (v: unknown): v is AccentId => ACCENT_IDS.includes(v as AccentId);

/** 同期歌詞の1行分。start は曲頭からの秒。 */
export interface LyricTiming { text: string; start: number }

function normalizeLyricTimings(v: unknown): LyricTiming[] | null {
  if (!Array.isArray(v)) return null;
  const out = v
    .filter((t): t is LyricTiming => !!t && typeof t === "object"
      && typeof (t as LyricTiming).text === "string"
      && typeof (t as LyricTiming).start === "number"
      && Number.isFinite((t as LyricTiming).start))
    .map((t) => ({ text: t.text, start: Math.max(0, t.start) }))
    .sort((a, b) => a.start - b.start);
  return out.some((t) => t.text.trim()) ? out : null;
}

/* ---------------- 仕上げパイプライン ---------------- */

/** 仕上げのピッチ補正量（弱め既定）。 */
export const FINISH_CORRECTION = 0.5;
export const FINISH_TARGET_LUFS = -8.5;
export const FINISH_CEILING_DBTP = -1;

export interface FinishResult {
  project: AppProject;
  summary: string;
  /** 実行した工程の表示用リスト */
  steps: string[];
  vocalLaneId: string;
}

/** 歌唱レーン = role vocal でクリップのあるもの。無ければ armed / 先頭のクリップ付き。 */
export function findVocalLane(project: AppProject): Lane | null {
  return (
    project.tracks.find((t) => t.role === "vocal" && laneClip(t)) ??
    project.tracks.find((t) => t.armed && laneClip(t)) ??
    project.tracks.find((t) => laneClip(t)) ??
    null
  );
}

/**
 * ワンタップ仕上げ: ピッチ補正（弱め）→ ハモリ生成（上下任意）→
 * おまかせミックス → マスター（-8.5 LUFS / TP -1.0）。
 * 既存のハモリレーンは作り直す（再実行で増殖しない）。テイクは保持する。
 * 失敗時は例外を投げる（呼び出し側が理由を表示する）。
 */
export function runFinish(
  project: AppProject,
  opts: { harmonyUpper: boolean; harmonyLower: boolean; correction?: number },
): FinishResult {
  const correction = Math.max(0, Math.min(1, opts.correction ?? FINISH_CORRECTION));
  const vocal = findVocalLane(project);
  if (!vocal || !laneClip(vocal)) {
    throw new Error("まだ歌が録れていません。先に録音してください");
  }
  const steps: string[] = [];

  // 1) ピッチ補正（弱め既定）。解析を済ませてハモリ生成にも使う。
  ensureAnalysis(laneClip(vocal)!, vocal);
  let tracks: Lane[] = project.tracks.map((t) =>
    t.id === vocal.id
      ? { ...t, pitch: { ...t.pitch, enabled: true, bypass: false, correction, retuneSpeedMs: Math.max(t.pitch.retuneSpeedMs, 55) } }
      : t,
  );
  steps.push(correction <= 0.05 ? "音程補正なし" : `音程を整えました（${correction < 0.45 ? "弱め" : correction < 0.75 ? "標準" : "強め"}）`);

  // 2) ハモリ生成。既存ハモリは作り直し対象として外す。
  const hadHarmony = tracks.some((t) => t.role === "harmony");
  tracks = tracks.filter((t) => t.role !== "harmony");
  const vocalNow = tracks.find((t) => t.id === vocal.id)!;
  const preset = opts.harmonyUpper && opts.harmonyLower ? "sandwich"
    : opts.harmonyUpper ? "upper" : opts.harmonyLower ? "lower" : null;
  let harmonyNote = "ハモリなし";
  if (preset) {
    const lanes = generateHarmonyLanes(vocalNow, preset);
    const room = MAX_TRACKS - tracks.length;
    const added = lanes.slice(0, Math.max(0, room));
    if (added.length) {
      tracks = [...tracks, ...added];
      harmonyNote = `ハモリを付けました（${opts.harmonyUpper ? "上" : ""}${opts.harmonyUpper && opts.harmonyLower ? "＋" : ""}${opts.harmonyLower ? "下" : ""}）`;
      if (added.length < lanes.length) harmonyNote += `（上限のため${lanes.length - added.length}本省略）`;
    } else {
      harmonyNote = "ハモリは上限のため省略しました";
    }
  } else if (hadHarmony) {
    harmonyNote = "ハモリを外しました";
  }
  steps.push(harmonyNote);

  // 3) おまかせミックス（テイクは id で引き継ぐ）。
  const staged: AppProject = { ...project, tracks };
  const mixed = buildAutoMixProject(staged);
  if (!mixed) throw new Error("音がありません。伴奏か歌を入れてください");
  const takesById = new Map(tracks.map((t) => [t.id, t.takes]));
  let nextTracks = (mixed.project.tracks as Lane[]).map((t) => ({
    ...t, takes: takesById.get(t.id) ?? t.takes ?? [],
  }));
  // autoMix はボーカル補正を強めるので、仕上げの弱め既定へ戻す。
  nextTracks = nextTracks.map((t) =>
    t.id === vocal.id
      ? { ...t, pitch: { ...t.pitch, enabled: true, bypass: false, correction } }
      : t,
  );
  steps.push("音量のバランスを整えました");

  // 4) マスター: -8.5 LUFS / TP -1.0（書き出し正規化の目標として保持）。
  const master = {
    ...mixed.project.master,
    targetLufs: FINISH_TARGET_LUFS,
    limiterEnabled: true,
    limiterCeilingDb: FINISH_CEILING_DBTP,
    glueEnabled: true,
  };
  steps.push("投稿向けの音量にしました");

  const next: AppProject = { ...staged, tracks: nextTracks, master, spaceBus: mixed.project.spaceBus };
  return {
    project: next,
    steps,
    vocalLaneId: vocal.id,
    summary: `仕上げできました。${steps.join("、")}。`,
  };
}

/* ---------------- 歌詞字幕タイミング ---------------- */

export interface LyricCue { text: string; start: number; end: number }

export function parseLyrics(text: string): string[] {
  return text.split(/\r?\n/).map((s) => s.trim()).filter((s) => s.length > 0);
}

/** 音符ブロブから歌唱区間（フレーズ）を作る。gapSec 未満の無音はつなぐ。 */
export function voicedSpans(
  blobs: { startTime: number; endTime: number }[],
  clipStartSec: number,
  gapSec = 0.55,
): { start: number; end: number }[] {
  const sorted = blobs
    .map((b) => ({ start: clipStartSec + b.startTime, end: clipStartSec + b.endTime }))
    .filter((s) => s.end > s.start)
    .sort((a, b) => a.start - b.start);
  const spans: { start: number; end: number }[] = [];
  for (const s of sorted) {
    const last = spans[spans.length - 1];
    if (last && s.start - last.end <= gapSec) last.end = Math.max(last.end, s.end);
    else spans.push({ ...s });
  }
  return spans;
}

/**
 * 行単位字幕のタイミング推定。
 * 歌唱区間（ブロブ由来）があれば、その累積時間を行の文字数比で割り当てて
 * 無音区間を飛ばす。無ければ曲全体を均等割りする。offsetSec で手動ずらし。
 */
export function estimateLyricCues(
  lines: string[],
  spans: { start: number; end: number }[],
  durationSec: number,
  offsetSec = 0,
): LyricCue[] {
  if (!lines.length || durationSec <= 0) return [];
  const weights = lines.map((l) => Math.max(2, [...l].length));
  const totalWeight = weights.reduce((a, b) => a + b, 0);

  // 割り当て先の時間軸: 歌唱区間の累積 or 全体。
  const usable = spans.filter((s) => s.end > s.start && s.start < durationSec);
  const voicedTotal = usable.reduce((a, s) => a + (Math.min(s.end, durationSec) - s.start), 0);
  const useVoiced = usable.length > 0 && voicedTotal > durationSec * 0.08;
  const axisTotal = useVoiced ? voicedTotal : durationSec;
  const axisToReal = (x: number): number => {
    if (!useVoiced) return x;
    let rest = x;
    for (const s of usable) {
      const len = Math.min(s.end, durationSec) - s.start;
      if (rest <= len) return s.start + rest;
      rest -= len;
    }
    const last = usable[usable.length - 1];
    return Math.min(durationSec, last.end);
  };

  const cues: LyricCue[] = [];
  let acc = 0;
  lines.forEach((text, i) => {
    const startAxis = (acc / totalWeight) * axisTotal;
    acc += weights[i];
    const endAxis = (acc / totalWeight) * axisTotal;
    const start = Math.max(0, Math.min(durationSec, axisToReal(startAxis) + offsetSec));
    let end = Math.max(0, Math.min(durationSec + 0.5, axisToReal(endAxis) + offsetSec));
    if (end <= start) end = Math.min(durationSec + 0.5, start + 0.4);
    cues.push({ text, start, end });
  });
  // 単調性と最低表示時間を保証する。
  for (let i = 1; i < cues.length; i++) {
    if (cues[i].start < cues[i - 1].start) cues[i].start = cues[i - 1].start;
    if (cues[i - 1].end > cues[i].start && cues[i].start - cues[i - 1].start > 0.3) {
      cues[i - 1].end = cues[i].start;
    }
  }
  return cues;
}

/**
 * 字幕キューを作る。同期歌詞のタイミングがあればそれを優先し、
 * 無ければ歌唱区間からの推定に落とす。どちらも全体ずらし
 * （lyricOffsetSec）が効く。
 */
export function lyricCues(
  state: Pick<UtaiteState, "lyrics" | "lyricTimings" | "lyricOffsetSec">,
  spans: { start: number; end: number }[],
  durationSec: number,
): LyricCue[] {
  const timings = state.lyricTimings;
  if (!timings?.length || durationSec <= 0) {
    return estimateLyricCues(parseLyrics(state.lyrics), spans, durationSec, state.lyricOffsetSec);
  }
  const offset = state.lyricOffsetSec;
  return timings.map((t, i) => {
    const start = Math.max(0, t.start + offset);
    const next = timings[i + 1];
    // 次の行まで表示。最終行は4秒（曲末で打ち切り）。
    const end = next ? Math.max(start + 0.1, next.start + offset) : start + 4;
    return { text: t.text, start, end: Math.min(end, durationSec + 0.5) };
  }).filter((c) => c.start < durationSec + 0.5);
}

/** 時刻 t の字幕（現在行と行内進捗 0..1）。カラオケ色変わり用。 */
export function cueAt(cues: LyricCue[], t: number): { index: number; progress: number } {
  for (let i = 0; i < cues.length; i++) {
    if (t >= cues[i].start && t < cues[i].end) {
      const len = Math.max(0.01, cues[i].end - cues[i].start);
      return { index: i, progress: Math.max(0, Math.min(1, (t - cues[i].start) / len)) };
    }
    if (t < cues[i].start) return { index: i - 1, progress: i === 0 ? 0 : 1 };
  }
  return { index: cues.length - 1, progress: 1 };
}

/* ---------------- 投稿文 ---------------- */

export const POST_HASHTAGS = ["#歌ってみた", "#歌ってみた動画", "#utAIte"];

export function buildPostText(
  title: string, extraTags: string[] = [], youtube: YoutubeSelection | null = null,
): string {
  const name = title.trim() || "無題";
  const tags = [...POST_HASHTAGS, ...extraTags.map((t) => (t.startsWith("#") ? t : `#${t}`))];
  return [
    `「${name}」歌ってみた`,
    "",
    youtube
      ? "YouTubeのカラオケ動画に合わせて歌って、utAIte WR-25で仕上げました。"
      : "伴奏に合わせて歌って、utAIte WR-25で仕上げました。",
    "聴いてもらえたらうれしいです。",
    ...(youtube ? ["", ...youtubeCreditLines(youtube)] : []),
    "",
    tags.join(" "),
  ].join("\n");
}

/** ファイル名に使えない文字を落とす。 */
export function safeFileBase(title: string, fallback = "utaite"): string {
  const cleaned = title.trim().replace(/[\\/:*?"<>|\s]+/g, "_").replace(/^_+|_+$/g, "");
  return cleaned || fallback;
}

/* ---------------- 口パク判定 ---------------- */

/** 音量 0..1 から口差分の選択。差分が無い場合は動き量として使う。 */
export function mouthStateForLevel(level: number): "closed" | "half" | "open" {
  if (level >= 0.55) return "open";
  if (level >= 0.22) return "half";
  return "closed";
}
