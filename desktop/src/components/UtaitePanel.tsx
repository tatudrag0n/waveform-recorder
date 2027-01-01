/**
 * 歌ってみたフロー画面。圧縮済み構成:
 * - 簡易モード（既定）3画面: 歌う（伴奏＋録音）→ 見た目（仕上げ自動）→ 投稿
 * - 詳細モード 4画面: 歌う → 仕上げ → 動画 → 投稿（全調整あり）
 * 主要操作は1画面に1つを原則とし、選択はプレビュー・色見本で選ぶ。
 * 状態は AppProject.utaite に保存され、モード切替でも作業は失われない。
 */
import { useEffect, useMemo, useRef, useState } from "react";
import { openExternalUrl, pickFile } from "../app/files";
import { fmtTime, laneClip, type AppProject } from "../app/model";
import {
  ASPECT_DIMS, buildPostText, findVocalLane, parseLyrics, UTAITE_SCREENS, VIDEO_STYLES,
  type CharacterMask, type CharacterPosition, type UtaiteState, type UtaiteStep,
  type VideoAspect, type VideoStyleId,
} from "../app/utaite";
import {
  drawVideoFrame, loadVideoImages, prepareVideoScene, type VideoImages,
} from "../app/video";
import {
  candidateToLyrics, searchLrclib, LyricsSearchError, type LyricsCandidate,
} from "../app/lyrics";
import {
  alignLinesToTimings, transcribeVocal, TRANSCRIBE_MODELS,
} from "../app/transcribe";
import { Key, Slider, Toggle } from "./ui";
import { ThemeSwatches } from "./ThemeSwatches";
import { YouTubePanel, type YoutubePlayerController } from "./YouTubePanel";

/** 画像ファイルを縮小して data URL 化（立ち絵は透過保持のためPNG、背景はJPEG）。 */
async function fileToDataUrl(file: File, maxSize: number, keepAlpha: boolean): Promise<string> {
  const url = URL.createObjectURL(file);
  try {
    const img = await new Promise<HTMLImageElement>((resolve, reject) => {
      const i = new Image();
      i.onload = () => resolve(i);
      i.onerror = reject;
      i.src = url;
    });
    const scale = Math.min(1, maxSize / Math.max(img.naturalWidth, img.naturalHeight));
    const canvas = document.createElement("canvas");
    canvas.width = Math.max(1, Math.round(img.naturalWidth * scale));
    canvas.height = Math.max(1, Math.round(img.naturalHeight * scale));
    canvas.getContext("2d")!.drawImage(img, 0, 0, canvas.width, canvas.height);
    return keepAlpha ? canvas.toDataURL("image/png") : canvas.toDataURL("image/jpeg", 0.85);
  } finally {
    URL.revokeObjectURL(url);
  }
}

export interface UtaitePanelProps {
  project: AppProject;
  state: UtaiteState;
  onState: (patch: Partial<UtaiteState>) => void;
  onClose: () => void;
  playing: boolean;
  recording: boolean;
  countBeat: number;
  playhead: number;
  duration: number;
  busy: string | null;
  status: string;
  thumbnailUrl: string | null;
  onImportAccompaniment: (file: File) => void;
  onLoadDemo: () => void;
  onTogglePlay: () => void;
  onToggleRecord: () => void;
  onFinish: () => void;
  onUndo: () => void;
  onAdoptTake: (laneId: string, takeId: string) => void;
  onVocalVolume: (db: number) => void;
  onExportVideo: () => void;
  onMakeThumbnail: () => void;
  onSaveThumbnail: () => void;
  onSavePostSet: (postText: string) => void;
  notify: (msg: string) => void;
  /** YouTubeプレーヤーの録音同期コントローラ登録（App側が録音と連動させる）。 */
  onRegisterYoutubePlayer: (ctl: YoutubePlayerController | null) => void;
  /** ずれ補正ステッパー。状態と歌唱クリップへの反映はApp側。 */
  onYoutubeOffset: (deltaMs: number) => void;
  /** YouTube動画が最後まで再生された（録音中ならAppが録音を止める）。 */
  onYoutubeEnded: () => void;
}

const AUDIO_ACCEPT = "audio/*,.wav,.mp3,.m4a,.flac,.ogg";
const CORRECTION_CHOICES: { label: string; value: number }[] = [
  { label: "なし", value: 0 },
  { label: "弱め", value: 0.5 },
  { label: "標準", value: 0.7 },
  { label: "強め", value: 0.9 },
];

export function UtaitePanel(props: UtaitePanelProps) {
  const { project, state } = props;
  const screens = UTAITE_SCREENS;
  const step: UtaiteStep = screens.some((s) => s.step === state.step) ? state.step : "sing";
  const stepIndex = screens.findIndex((s) => s.step === step);
  const setStep = (s: UtaiteStep) => props.onState({ step: s });

  const vocal = findVocalLane(project);
  const accompaniment = project.tracks.filter((t) => t.role !== "vocal" && laneClip(t));
  const done: Record<UtaiteStep, boolean> = {
    sing: !!vocal,
    finish: state.finished,
    video: false,
    post: false,
  };

  const [images, setImages] = useState<VideoImages>({ bg: null, character: null, mouthHalf: null, mouthOpen: null });
  useEffect(() => {
    let alive = true;
    void loadVideoImages(state).then((imgs) => { if (alive) setImages(imgs); });
    return () => { alive = false; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state.bgImageDataUrl, state.character.imageDataUrl,
      state.character.mouthHalfDataUrl, state.character.mouthOpenDataUrl]);

  const scene = useMemo(
    () => prepareVideoScene(project, state),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [project, state.lyrics, state.lyricTimings, state.lyricOffsetSec, state.title],
  );
  const [previewT, setPreviewT] = useState(0);
  const previewInitRef = useRef(false);
  useEffect(() => {
    if (!previewInitRef.current && scene.cues.length) {
      previewInitRef.current = true;
      setPreviewT(scene.cues[0].start + 0.6);
    }
  }, [scene.cues]);
  useEffect(() => { if (props.playing) setPreviewT(props.playhead); }, [props.playing, props.playhead]);
  const previewRef = useRef<HTMLCanvasElement>(null);
  const [pw, ph] = ASPECT_DIMS[state.aspect];
  useEffect(() => {
    const canvas = previewRef.current;
    if (!canvas || step !== "video") return;
    const g = canvas.getContext("2d")!;
    drawVideoFrame(g, pw, ph, Math.min(previewT, scene.duration), scene, state, images);
  }, [previewRef, pw, ph, previewT, scene, state, images, step]);

  // スタイル見比べ用ミニプレビュー（カード自体を押して選ぶ）
  const miniRefs = useRef(new Map<VideoStyleId, HTMLCanvasElement>());
  useEffect(() => {
    if (step !== "video") return;
    const t = scene.cues[0] ? scene.cues[0].start + 0.6 : scene.duration * 0.35;
    for (const s of VIDEO_STYLES) {
      const canvas = miniRefs.current.get(s.id);
      if (!canvas) continue;
      const g = canvas.getContext("2d")!;
      drawVideoFrame(g, canvas.width, canvas.height, Math.min(t, scene.duration),
        scene, { ...state, videoStyle: s.id }, images);
    }
  }, [step, scene, state, images]);

  // サムネイルは投稿画面で自動生成（見た目が変わったら作り直す）
  useEffect(() => {
    if (step === "post") props.onMakeThumbnail();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [step, state.videoStyle, state.aspect, state.title, state.bgBase, state.bgAccent,
      state.bgImageDataUrl, state.character.imageDataUrl]);

  const [postText, setPostText] = useState(() => buildPostText(state.title, [], state.youtube));
  const postEditedRef = useRef(false);
  useEffect(() => {
    if (!postEditedRef.current) setPostText(buildPostText(state.title, [], state.youtube));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [state.title, state.youtube?.videoId, state.youtube?.title, state.youtube?.channel]);

  const [lyricsOpen, setLyricsOpen] = useState(false);
  const [lyricsPanel, setLyricsPanel] = useState<"none" | "search" | "transcribe">("none");
  const [lyricsBusy, setLyricsBusy] = useState<string | null>(null);
  const [lyricsError, setLyricsError] = useState("");
  const [candidates, setCandidates] = useState<LyricsCandidate[] | null>(null);
  const [transcribeModel, setTranscribeModel] = useState(TRANSCRIBE_MODELS[0].id);

  const runLyricsSearch = async () => {
    setLyricsBusy("歌詞を探しています…");
    setLyricsError("");
    setCandidates(null);
    try {
      const found = await searchLrclib(state.title, state.artist);
      setCandidates(found);
      if (!found.length) {
        setLyricsError("見つかりませんでした。曲名やアーティスト名を変えてみるか、下の貼り付けを使ってください。");
      }
    } catch (e) {
      const wait = e instanceof LyricsSearchError && e.retryAfterSec
        ? `（${e.retryAfterSec}秒ほど待ってからもう一度）` : "";
      setLyricsError(`${e instanceof Error ? e.message : "歌詞検索に失敗しました"}${wait}。貼り付けでも入れられます。`);
    } finally {
      setLyricsBusy(null);
    }
  };
  const adoptCandidate = (c: LyricsCandidate) => {
    const { lyrics, timings } = candidateToLyrics(c);
    props.onState({
      lyrics, lyricTimings: timings, lyricsSource: "lrclib",
      title: state.title.trim() || c.trackName,
      artist: state.artist.trim() || c.artistName,
    });
    setLyricsPanel("none");
    setLyricsOpen(true);
    props.notify(timings
      ? "同期歌詞を取り込みました（字幕タイミング付き）"
      : "歌詞を取り込みました（タイミングは歌唱から自動で合わせます）");
  };
  const pasteLyrics = async () => {
    try {
      const text = await navigator.clipboard.readText();
      if (!text.trim()) { props.notify("クリップボードに文字がありませんでした"); return; }
      props.onState({ lyrics: text, lyricTimings: null, lyricsSource: null });
      setLyricsOpen(true);
      props.notify("クリップボードから歌詞を貼りました");
    } catch {
      props.notify("クリップボードを読めませんでした。歌詞欄に直接貼ってください");
      setLyricsOpen(true);
    }
  };
  const runTranscribe = async (mode: "replace" | "timingOnly") => {
    const clip = vocal ? laneClip(vocal) : null;
    if (!clip) { props.notify("先に歌を録音してください"); return; }
    setLyricsError("");
    try {
      const timings = await transcribeVocal(
        clip.rawChannels, clip.sampleRate, clip.startTime, transcribeModel,
        (msg) => setLyricsBusy(msg),
      );
      if (mode === "timingOnly" && parseLyrics(state.lyrics).length) {
        props.onState({
          lyricTimings: alignLinesToTimings(parseLyrics(state.lyrics), timings),
        });
        props.notify("今の歌詞に、歌声から測ったタイミングを付けました");
      } else {
        props.onState({
          lyrics: timings.map((t) => t.text).join("\n"),
          lyricTimings: timings, lyricsSource: "transcribe",
        });
        props.notify("文字起こしを歌詞欄に入れました。間違いは直してください");
      }
      setLyricsPanel("none");
      setLyricsOpen(true);
    } catch (e) {
      setLyricsError(e instanceof Error ? e.message : "文字起こしに失敗しました");
    } finally {
      setLyricsBusy(null);
    }
  };
  const [videoTab, setVideoTab] = useState<"style" | "bg" | "character">("style");
  const [dismissedAlert, setDismissedAlert] = useState("");
  const alert = !props.busy && props.status && props.status !== dismissedAlert &&
    /マイク|できません|失敗|読み込め|ありません|上限|許可/.test(props.status)
    ? props.status : null;

  const ch = state.character;
  const patchCharacter = (patch: Partial<UtaiteState["character"]>) =>
    props.onState({ character: { ...ch, ...patch } });
  const pickImage = async (kind: "character" | "mouthHalf" | "mouthOpen" | "bg") => {
    const file = await pickFile("image/*");
    if (!file) return;
    try {
      const dataUrl = await fileToDataUrl(file, kind === "bg" ? 1280 : 1024, kind !== "bg");
      if (kind === "bg") props.onState({ bgImageDataUrl: dataUrl });
      else if (kind === "character") patchCharacter({ imageDataUrl: dataUrl });
      else if (kind === "mouthHalf") patchCharacter({ mouthHalfDataUrl: dataUrl });
      else patchCharacter({ mouthOpenDataUrl: dataUrl });
      props.notify("画像を設定しました");
    } catch {
      props.notify("画像を読み込めませんでした。別の画像を選んでください");
    }
  };
  const pickAccompaniment = () =>
    void pickFile(AUDIO_ACCEPT).then((f) => f && props.onImportAccompaniment(f));

  const dis = !!props.busy;
  const miniDims: [number, number] = [Math.round(pw / 2.5), Math.round(ph / 2.5)];
  const lyricLines = state.lyrics.split(/\r?\n/).filter((l) => l.trim()).length;
  const isPreviewStep = step === "video" || step === "post";

  const goNext = () => {
    const next = screens[stepIndex + 1];
    if (!next) { props.onClose(); return; }
    setStep(next.step);
  };
  const nextLabel = (() => {
    if (step === "post") return "完了（スタジオへ戻る）";
    const next = screens[stepIndex + 1];
    if (step === "sing" && !vocal) return `録音せず次へ：${next.label} →`;
    if (step === "finish" && !state.finished) return `仕上げず次へ：${next.label} →`;
    return `次へ：${next.label} →`;
  })();
  const nextReady = (step === "sing" && !!vocal) || (step === "finish" && state.finished) || step === "video";

  /* ---- 歌う画面の部品（YouTube選択時はプレーヤーと横並びにする） ---- */
  const youtubePanel = (
    <YouTubePanel
      selection={state.youtube}
      onSelect={(sel) => props.onState({ youtube: sel })}
      onOffsetChange={props.onYoutubeOffset}
      recording={props.recording}
      registerController={props.onRegisterYoutubePlayer}
      onPlaybackEnded={props.onYoutubeEnded}
      notify={props.notify}
    />
  );
  const accompanimentBlock = accompaniment.length === 0 ? (
    state.youtube ? (
      <button className="ghost-row" onClick={pickAccompaniment}>
        伴奏入りの投稿にするなら、許諾済みの伴奏ファイルを取り込む
      </button>
    ) : (
      <>
        <button className="drop-zone" onClick={pickAccompaniment}
          onDragOver={(e) => e.preventDefault()}
          onDrop={(e) => {
            e.preventDefault();
            const file = e.dataTransfer.files[0];
            if (file) props.onImportAccompaniment(file);
          }}>
          <span className="drop-main">♪ 伴奏ファイルを選ぶ</span>
          <span className="drop-sub">ここにドロップしてもOK（MP3・WAV・M4A）／伴奏なしでも録音できます</span>
        </button>
        <div className="btn-row">
          <Key onClick={props.onLoadDemo}>デモ曲で試してみる（歓喜の歌）</Key>
        </div>
      </>
    )
  ) : (
    <div className="ok-row">
      <span className="ok-text">✓ 伴奏：{accompaniment.map((t) => t.name).join(" / ")}（{fmtTime(props.duration)}）</span>
      <Key small onClick={pickAccompaniment}>入れ替える</Key>
    </div>
  );
  const recordBlock = (
    <>
      <div className="record-card">
        <button
          className={`record-btn ${props.recording ? "on" : ""}`}
          onClick={props.onToggleRecord} disabled={dis && !props.recording}>
          {props.countBeat > 0
            ? `カウント中… ${props.countBeat}`
            : props.recording ? "■ 止める" : "● 録音する"}
        </button>
        {(vocal || accompaniment.length > 0) && !props.recording && (
          <Key onClick={props.onTogglePlay}>{props.playing ? "⏸ 止める" : "▶ 聴く"}</Key>
        )}
      </div>
      <p className="hint">
        {props.recording
          ? "録音中です。歌い終わったら「止める」を押してください"
          : vocal
            ? "✓ 録音できました。もう一度押すと録り直せます"
            : state.youtube
              ? "押すとカウントのあと、動画が頭から流れます。ヘッドホン推奨。録音されるのは歌声だけです"
              : "押すとカウントのあと伴奏が流れます。ヘッドホン推奨。マイクの許可を求められたら「許可」を押してください"}
      </p>
    </>
  );
  const titleLyricsBlock = (
    <>
      <label className="field-row">
        <span>曲名</span>
        <input className="full" value={state.title} placeholder="例：夜に駆ける（あとでもOK）"
          aria-label="曲名"
          onChange={(e) => props.onState({ title: e.target.value })} />
      </label>
      <div className="btn-row">
        <Key onClick={() => { setLyricsPanel(lyricsPanel === "search" ? "none" : "search"); setLyricsError(""); }}>
          🔎 歌詞を探す
        </Key>
        <Key onClick={() => void pasteLyrics()}>📋 貼り付ける</Key>
        <Key disabled={!vocal}
          onClick={() => { setLyricsPanel(lyricsPanel === "transcribe" ? "none" : "transcribe"); setLyricsError(""); }}>
          🎤 歌声から文字起こし
        </Key>
      </div>
      {lyricsPanel === "search" && (
        <div className="lyrics-panel">
          <label className="field-row">
            <span>アーティスト</span>
            <input className="full" value={state.artist} placeholder="例：YOASOBI（空でもOK）"
              aria-label="アーティスト名"
              onChange={(e) => props.onState({ artist: e.target.value })} />
          </label>
          <div className="btn-row">
            <Key variant="primary" disabled={!!lyricsBusy || !state.title.trim()}
              onClick={() => void runLyricsSearch()}>
              {lyricsBusy ?? "この曲名で探す"}
            </Key>
            <Key onClick={() => void openExternalUrl(
              `https://www.google.com/search?q=${encodeURIComponent(`${state.title} ${state.artist} 歌詞`)}`)}>
              歌詞検索ページを開く
            </Key>
          </div>
          {candidates && candidates.length > 0 && (
            <div className="candidate-list" role="listbox" aria-label="歌詞の候補">
              {candidates.map((c) => (
                <button key={c.id} className="candidate-row" onClick={() => adoptCandidate(c)}>
                  <span className="candidate-main">{c.trackName} / {c.artistName}</span>
                  <span className="candidate-sub">
                    {c.albumName}{c.duration ? ` ・ ${fmtTime(c.duration)}` : ""}
                    {c.syncedLyrics ? " ・ 同期歌詞あり（タイミング付き）" : " ・ 歌詞のみ"}
                  </span>
                </button>
              ))}
            </div>
          )}
          <p className="hint">歌詞データ: LRCLIB（lrclib.net）。歌詞の著作権は権利者に帰属します。</p>
        </div>
      )}
      {lyricsPanel === "transcribe" && (
        <div className="lyrics-panel">
          <p className="hint">
            録音した歌声をこの端末の中で文字起こしします。音声は外に送られません。
            初回だけモデルを取得します（無料）。日本語の歌唱は間違いが多いので、下書きとして直してください。
          </p>
          <div className="segmented" role="radiogroup" aria-label="文字起こしモデル">
            {TRANSCRIBE_MODELS.map((m) => (
              <button key={m.id} role="radio" aria-checked={transcribeModel === m.id}
                className={transcribeModel === m.id ? "sel" : ""}
                onClick={() => setTranscribeModel(m.id)}>
                {m.label}（約{m.sizeMb}MB）
              </button>
            ))}
          </div>
          <div className="btn-row">
            {parseLyrics(state.lyrics).length > 0 ? (
              <>
                <Key variant="primary" disabled={!!lyricsBusy}
                  onClick={() => void runTranscribe("timingOnly")}>
                  {lyricsBusy ?? "今の歌詞にタイミングだけ付ける"}
                </Key>
                <Key disabled={!!lyricsBusy} onClick={() => void runTranscribe("replace")}>
                  文字起こしで置き換える
                </Key>
              </>
            ) : (
              <Key variant="primary" disabled={!!lyricsBusy}
                onClick={() => void runTranscribe("replace")}>
                {lyricsBusy ?? "文字起こしを始める"}
              </Key>
            )}
          </div>
        </div>
      )}
      {lyricsError && <p className="yt-error" role="alert">{lyricsError}</p>}
      {lyricsOpen || state.youtube ? (
        <label className="field-col">
          <span>
            歌詞（字幕になります・任意）
            {state.lyricTimings ? "　タイミング付き" : ""}
            {state.lyricsSource === "lrclib" ? "　出典: LRCLIB" : ""}
            {state.lyricsSource === "transcribe" ? "　文字起こし（要確認）" : ""}
          </span>
          <textarea className="lyrics-box" value={state.lyrics}
            placeholder={"1行に1フレーズで歌詞を貼ってください\n字幕のタイミングは歌唱から自動で合わせます"}
            aria-label="歌詞"
            onChange={(e) => props.onState({
              lyrics: e.target.value, lyricTimings: null, lyricsSource: null,
            })} />
        </label>
      ) : (
        <button className="ghost-row" onClick={() => setLyricsOpen(true)}>
          {lyricLines > 0
            ? `歌詞：${lyricLines}行（字幕になります）　開く`
            : "＋ 歌詞を入れる（字幕になります・任意）"}
        </button>
      )}
    </>
  );

  const styleGrid = (
    <div className="style-grid" role="radiogroup" aria-label="動画スタイル">
      {VIDEO_STYLES.map((s) => (
        <button key={s.id} role="radio" aria-checked={state.videoStyle === s.id}
          className={`style-card ${state.videoStyle === s.id ? "sel" : ""}`}
          onClick={() => props.onState({ videoStyle: s.id })}
          title={s.note}>
          <canvas width={miniDims[0]} height={miniDims[1]}
            ref={(el) => { if (el) miniRefs.current.set(s.id, el); }} />
          <span>{state.videoStyle === s.id ? "✓ " : ""}{s.label}</span>
        </button>
      ))}
    </div>
  );

  return (
    <div className="utaite-screen">
      <header className="utaite-head">
        <div className="utaite-title">歌ってみたを作る</div>
        <nav className="utaite-steps" aria-label="進捗ステップ">
          {screens.map(({ step: s, label }, i) => (
            <span key={s} className="utaite-step-wrap">
              {i > 0 && <span className="utaite-step-arrow">→</span>}
              <button
                className={`utaite-step ${step === s ? "current" : ""} ${done[s] ? "done" : ""}`}
                disabled={props.recording}
                onClick={() => setStep(s)}
                aria-current={step === s ? "step" : undefined}
              >
                {done[s] && step !== s ? "✓ " : `${i + 1}. `}{label}
              </button>
            </span>
          ))}
        </nav>
        <span style={{ flex: 1 }} />
        <Key onClick={props.onClose}>スタジオへ戻る</Key>
      </header>

      {alert && (
        <div className="utaite-alert" role="alert">
          <span>{alert}</span>
          <button aria-label="閉じる" onClick={() => setDismissedAlert(alert)}>×</button>
        </div>
      )}

      <div className={`utaite-body ${isPreviewStep ? "step-video" : ""}`}>
        <div className="utaite-main">
          {step === "sing" && (state.youtube ? (
            <div className="sing-yt">
              <div className="sing-yt-left">
                <h2 className="utaite-heading">YouTubeに合わせて歌おう</h2>
                {youtubePanel}
              </div>
              <div className="sing-yt-right">
                {titleLyricsBlock}
                {recordBlock}
                {accompanimentBlock}
              </div>
            </div>
          ) : (
            <div className="utaite-column">
              <h2 className="utaite-heading">伴奏を入れて、歌おう</h2>
              {accompanimentBlock}
              {youtubePanel}
              {titleLyricsBlock}
              {recordBlock}
            </div>
          ))}

          {step === "finish" && (
            <div className="utaite-column">
              <h2 className="utaite-heading">仕上げよう</h2>
              {!vocal ? (
                <div className="warn-card">
                  <p>まだ歌が録れていません。先に歌を録りましょう。</p>
                  <Key variant="primary" onClick={() => setStep("sing")}>歌う画面へ戻る</Key>
                </div>
              ) : (
                <>
                  <button className="big-primary" disabled={dis} onClick={props.onFinish}>
                    ✨ 仕上げる
                  </button>
                  <p className="hint">音程を整えて、ハモリを付けて、聴きやすくします。設定を変えたらもう一度押してください。</p>
                  {state.finished && state.finishSummary && (
                    <p className="ok-text">✓ {state.finishSummary}</p>
                  )}
                  <div className="btn-row">
                    <Key onClick={props.onTogglePlay}>{props.playing ? "⏸ 止める" : "▶ 聴く"}</Key>
                    <Key onClick={props.onUndo}>仕上げ前に戻す</Key>
                  </div>

                  <details className="fine-adjust">
                    <summary>細かく調整（音程・ハモリ・音量）</summary>
                  <span className="field-label">音程の整え方</span>
                  <div className="segmented" role="radiogroup" aria-label="音程の整え方">
                    {CORRECTION_CHOICES.map((c) => {
                      const sel = CORRECTION_CHOICES.reduce((best, x) =>
                        Math.abs(x.value - state.pitchCorrection) < Math.abs(best.value - state.pitchCorrection) ? x : best,
                      ).value === c.value;
                      return (
                        <button key={c.label} role="radio" aria-checked={sel}
                          className={sel ? "sel" : ""}
                          onClick={() => props.onState({ pitchCorrection: c.value })}>
                          {c.label}
                        </button>
                      );
                    })}
                  </div>
                  <Toggle label="上のハモリを付ける" on={state.harmonyUpper}
                    onChange={(on) => props.onState({ harmonyUpper: on })} />
                  <Toggle label="下のハモリを付ける" on={state.harmonyLower}
                    onChange={(on) => props.onState({ harmonyLower: on })} />
                  <Slider label="歌の音量" value={vocal.volumeDb} min={-12} max={12} step={0.5}
                    format={(v) => `${v >= 0 ? "+" : ""}${v.toFixed(1)}`}
                    onChange={(v) => props.onVocalVolume(v)} />
                  </details>
                </>
              )}
            </div>
          )}

          {step === "video" && (
            <>
              <div className="video-tabs" role="tablist" aria-label="動画設定">
                {([["style", "スタイル"], ["bg", "背景"], ["character", "立ち絵"]] as const).map(([id, label]) => (
                  <button key={id} role="tab" aria-selected={videoTab === id}
                    className={`video-tab ${videoTab === id ? "sel" : ""}`}
                    onClick={() => setVideoTab(id)}>{label}</button>
                ))}
              </div>
              {videoTab === "style" && (
                <>
                  {styleGrid}
                  <span className="field-label">画面の形</span>
                  <div className="aspect-row" role="radiogroup" aria-label="画面の形">
                    {([["9:16", "縦", "スマホ投稿"], ["1:1", "正方形", "汎用"], ["16:9", "横", "YouTube"]] as [VideoAspect, string, string][])
                      .map(([a, label, use]) => (
                        <button key={a} role="radio" aria-checked={state.aspect === a}
                          className={`aspect-btn ${state.aspect === a ? "sel" : ""}`}
                          onClick={() => props.onState({ aspect: a })}>
                          <span className={`aspect-shape a-${a.replace(":", "-")}`} />
                          <span>{label} {a}</span>
                          <span className="aspect-use">{use}</span>
                        </button>
                      ))}
                  </div>
                  <details className="fine-adjust">
                    <summary>細かい調整（字幕のずれ）</summary>
                    <Slider label="字幕ずらし" value={state.lyricOffsetSec} min={-2} max={2} step={0.05}
                      format={(v) => `${v >= 0 ? "+" : ""}${v.toFixed(2)}秒`}
                      onChange={(v) => props.onState({ lyricOffsetSec: v })} />
                    <p className="hint">
                      {scene.cues.length
                        ? `字幕${scene.cues.length}行。歌とずれたらスライダーで合わせてください。`
                        : "歌詞が無いので字幕は出ません。「歌う」画面で歌詞を貼ると出ます。"}
                    </p>
                  </details>
                </>
              )}
              {videoTab === "bg" && (
                <>
                  <span className="field-label">背景の色（ベース）</span>
                  <ThemeSwatches large base={state.bgBase} accent={state.bgAccent}
                    onChange={(bgBase, bgAccent) => props.onState({ bgBase, bgAccent })} />
                  <p className="hint">上段が背景のベース、下段が差し色のアクセントです。</p>
                  {state.bgImageDataUrl ? (
                    <div className="ok-row">
                      <span className="ok-text">✓ 背景画像あり</span>
                      <Key small onClick={() => void pickImage("bg")}>替える</Key>
                      <Key small onClick={() => props.onState({ bgImageDataUrl: null })}>外す</Key>
                    </div>
                  ) : (
                    <button className="ghost-row" onClick={() => void pickImage("bg")}>
                      ＋ 背景画像を使う（任意）
                    </button>
                  )}
                </>
              )}
              {videoTab === "character" && (
                <>
                  {ch.imageDataUrl ? (
                    <div className="ok-row">
                      <span className="ok-text">✓ 立ち絵あり</span>
                      <Key small onClick={() => void pickImage("character")}>替える</Key>
                      <Key small onClick={() => patchCharacter({
                        imageDataUrl: null, mouthHalfDataUrl: null, mouthOpenDataUrl: null,
                      })}>外す</Key>
                    </div>
                  ) : (
                    <>
                      <button className="big-primary" onClick={() => void pickImage("character")}>
                        立ち絵を選ぶ（透過PNG推奨）
                      </button>
                      <p className="hint">立ち絵なしでも動画は作れます。</p>
                    </>
                  )}
                  {ch.imageDataUrl && (
                    <>
                      <span className="field-label">位置</span>
                      <div className="segmented" role="radiogroup" aria-label="立ち絵の位置">
                        {([["left", "左"], ["center", "中央"], ["right", "右"], ["bottom", "下寄せ"]] as [CharacterPosition, string][])
                          .map(([p, label]) => (
                            <button key={p} role="radio" aria-checked={ch.position === p}
                              className={ch.position === p ? "sel" : ""}
                              onClick={() => patchCharacter({ position: p })}>{label}</button>
                          ))}
                      </div>
                      <Slider label="大きさ" value={ch.scale} min={0.3} max={1.1} step={0.01}
                        format={(v) => `${Math.round(v * 100)}%`}
                        onChange={(v) => patchCharacter({ scale: v })} />
                      <div className="toggle-grid">
                        <Toggle label="影" on={ch.shadow} onChange={(on) => patchCharacter({ shadow: on })} />
                        <Toggle label="縁取り" on={ch.outline} onChange={(on) => patchCharacter({ outline: on })} />
                        <Toggle label="口パク" on={ch.lipSync} onChange={(on) => patchCharacter({ lipSync: on })} />
                        <Toggle label="揺れ" on={ch.sway} onChange={(on) => patchCharacter({ sway: on })} />
                      </div>
                      <details className="fine-adjust">
                        <summary>細かい調整（形・口の差分）</summary>
                        <span className="field-label">切り抜きの形</span>
                        <div className="segmented" role="radiogroup" aria-label="切り抜きの形">
                          {([["none", "なし（透過）"], ["circle", "円形"], ["rect", "四角"]] as [CharacterMask, string][])
                            .map(([m, label]) => (
                              <button key={m} role="radio" aria-checked={ch.mask === m}
                                className={ch.mask === m ? "sel" : ""}
                                onClick={() => patchCharacter({ mask: m })}>{label}</button>
                            ))}
                        </div>
                        <div className="btn-row">
                          <Key small onClick={() => void pickImage("mouthHalf")}>
                            口の差分・半開き{ch.mouthHalfDataUrl ? "（設定済み）" : ""}
                          </Key>
                          <Key small onClick={() => void pickImage("mouthOpen")}>
                            口の差分・全開{ch.mouthOpenDataUrl ? "（設定済み）" : ""}
                          </Key>
                        </div>
                        <p className="hint">差分が無くても、歌の大きさに合わせて動きます。</p>
                      </details>
                    </>
                  )}
                </>
              )}
            </>
          )}

          {step === "post" && (
            <>
              <h2 className="utaite-heading">投稿しよう</h2>
              {!vocal && (
                <div className="warn-card">
                  <p>まだ歌が録れていません。このまま保存すると伴奏だけの動画になります。</p>
                  <Key onClick={() => setStep("sing")}>歌う画面へ戻る</Key>
                </div>
              )}
              {state.youtube && accompaniment.length === 0 && (
                <div className="warn-card">
                  <p>
                    YouTubeの伴奏は含まれていません。保存されるのは歌声だけの動画です。
                    伴奏入りの投稿には、許諾済みの伴奏ファイルを取り込んでください。
                  </p>
                  <Key onClick={() => setStep("sing")}>歌う画面で伴奏ファイルを取り込む</Key>
                </div>
              )}
              <button className="big-primary" disabled={dis}
                onClick={() => props.onSavePostSet(postText)}>
                投稿セットを保存
              </button>
              <p className="hint">
                歌詞の著作権は権利者に帰属します。字幕に歌詞を使う投稿は、
                投稿先の権利処理（YouTubeのContent ID等）の対象になる場合があります。
                {state.lyricsSource === "lrclib" ? "歌詞データの出典: LRCLIB（lrclib.net）。" : ""}
              </p>
              <p className="hint">
                動画＋サムネイル＋投稿文がまとめて保存されます。
                書き出しは曲の長さ（約{fmtTime(scene.duration)}）ほどかかります。
                保存できたら、投稿先に動画と投稿文を貼ってください。
              </p>
              <label className="field-col grow">
                <span>投稿文</span>
                <textarea className="lyrics-box post-box" value={postText} aria-label="投稿文"
                  onChange={(e) => { postEditedRef.current = true; setPostText(e.target.value); }} />
              </label>
              <div className="btn-row">
                <Key onClick={() => {
                  void navigator.clipboard.writeText(postText)
                    .then(() => props.notify("投稿文をコピーしました"))
                    .catch(() => props.notify("コピーできませんでした。投稿文を選択して手動でコピーしてください"));
                }}>投稿文をコピー</Key>
              </div>
              <details className="fine-adjust">
                <summary>個別に保存・投稿文を雛形に戻す</summary>
                <div className="btn-row">
                  <Key disabled={dis} onClick={props.onSaveThumbnail}>サムネイルだけ保存</Key>
                  <Key disabled={dis} onClick={props.onExportVideo}>動画だけ保存</Key>
                  <Key onClick={() => { postEditedRef.current = false; setPostText(buildPostText(state.title, [], state.youtube)); }}>
                    雛形に戻す
                  </Key>
                </div>
              </details>
            </>
          )}
        </div>

        {isPreviewStep && (
          <aside className="utaite-side">
            <div className="utaite-preview-wrap">
              <div className="preview-stage">
                {step === "video" ? (
                  <canvas ref={previewRef} width={pw} height={ph} className="utaite-preview" />
                ) : props.thumbnailUrl ? (
                  <img src={props.thumbnailUrl} alt="サムネイル" className="utaite-preview" />
                ) : (
                  <p className="hint">サムネイルを作っています…</p>
                )}
              </div>
              <div className="preview-bar">
                {step === "video" ? (
                  <>
                    <Key onClick={props.onTogglePlay}>{props.playing ? "⏸ 止める" : "▶ 再生"}</Key>
                    {(
                      <div className="preview-time">
                        <Slider label="時刻" value={Math.min(previewT, scene.duration)}
                          min={0} max={Math.max(0.1, scene.duration)} step={0.05}
                          format={(v) => fmtTime(v)}
                          onChange={(v) => setPreviewT(v)} />
                      </div>
                    )}
                  </>
                ) : (
                  <span className="field-label">サムネイル</span>
                )}
                <Key small disabled={props.recording} onClick={() => setStep("sing")}>
                  歌い直す
                </Key>
              </div>
            </div>
          </aside>
        )}
      </div>

      <footer className="utaite-foot">
        <Key disabled={stepIndex === 0 || props.recording} onClick={() => setStep(screens[stepIndex - 1].step)}>← 戻る</Key>
        <span className="status-line" role="status">{props.busy ?? (alert ? "" : props.status)}</span>
        <Key variant="primary" className={nextReady ? "ready" : ""} disabled={(dis && step !== "post") || props.recording}
          onClick={goNext}>
          {nextLabel}
        </Key>
      </footer>
    </div>
  );
}
