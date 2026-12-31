/**
 * 歌ってみた一気通貫フロー画面（伴奏→録音→仕上げ→動画→投稿）。
 * スタジオの上に全画面で重なる。1画面・ページスクロールなし
 * （左カラム内部のみスクロール可）。状態は AppProject.utaite に保存され、
 * 自動保存で途中から再開できる。
 */
import { useEffect, useMemo, useRef, useState } from "react";
import { pickFile } from "../app/files";
import { fmtTime, laneClip, type AppProject } from "../app/model";
import {
  buildPostText, findVocalLane, UTAITE_STEPS, VIDEO_STYLES, VIDEO_THEMES,
  type CharacterMask, type CharacterPosition, type UtaiteState, type UtaiteStep,
  type VideoAspect, type VideoStyleId,
} from "../app/utaite";
import {
  drawVideoFrame, loadVideoImages, prepareVideoScene, type VideoImages,
} from "../app/video";
import { Group, Key, Slider, Toggle } from "./ui";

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
  onTogglePlay: () => void;
  onToggleRecord: () => void;
  onFinish: () => void;
  onUndo: () => void;
  onAdoptTake: (laneId: string, takeId: string) => void;
  onExportVideo: () => void;
  onMakeThumbnail: () => void;
  onSaveThumbnail: () => void;
  onSavePostSet: (postText: string) => void;
  notify: (msg: string) => void;
}

export function UtaitePanel(props: UtaitePanelProps) {
  const { project, state } = props;
  const step = state.step;
  const setStep = (s: UtaiteStep) => props.onState({ step: s });
  const vocal = findVocalLane(project);
  const accompaniment = project.tracks.filter((t) => t.role !== "vocal" && laneClip(t));
  const done: Record<UtaiteStep, boolean> = {
    1: accompaniment.length > 0,
    2: !!vocal,
    3: state.finished,
    4: false,
    5: false,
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
    [project, state.lyrics, state.lyricOffsetSec, state.title],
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
  const [pw, ph] = state.aspect === "9:16" ? [360, 640] : state.aspect === "1:1" ? [520, 520] : [640, 360];
  useEffect(() => {
    const canvas = previewRef.current;
    if (!canvas || step < 4) return;
    const g = canvas.getContext("2d")!;
    drawVideoFrame(g, pw, ph, Math.min(previewT, scene.duration), scene, state, images);
  }, [previewRef, pw, ph, previewT, scene, state, images, step]);

  // スタイル見比べ用ミニプレビュー
  const miniRefs = useRef(new Map<VideoStyleId, HTMLCanvasElement>());
  useEffect(() => {
    if (step !== 4) return;
    const t = scene.cues[0] ? scene.cues[0].start + 0.6 : scene.duration * 0.35;
    for (const s of VIDEO_STYLES) {
      const canvas = miniRefs.current.get(s.id);
      if (!canvas) continue;
      const g = canvas.getContext("2d")!;
      drawVideoFrame(g, canvas.width, canvas.height, Math.min(t, scene.duration),
        scene, { ...state, videoStyle: s.id }, images);
    }
  }, [step, scene, state, images]);

  useEffect(() => {
    if (step === 5 && !props.thumbnailUrl) props.onMakeThumbnail();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [step]);

  const [postText, setPostText] = useState(() => buildPostText(state.title));
  useEffect(() => { setPostText(buildPostText(state.title)); }, [state.title]);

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
      props.notify("画像を設定しました（プロジェクトに保存されます）");
    } catch {
      props.notify("画像を読み込めませんでした");
    }
  };

  const dis = !!props.busy;
  const miniDims: [number, number] = state.aspect === "9:16" ? [144, 256]
    : state.aspect === "1:1" ? [192, 192] : [256, 144];

  return (
    <div className="utaite-screen">
      <header className="utaite-head">
        <div className="utaite-title">歌ってみたを作る</div>
        <nav className="utaite-steps" aria-label="進捗ステップ">
          {UTAITE_STEPS.map(({ step: s, label }, i) => (
            <span key={s} className="utaite-step-wrap">
              {i > 0 && <span className="utaite-step-arrow">→</span>}
              <button
                className={`utaite-step ${step === s ? "current" : ""} ${done[s] ? "done" : ""}`}
                onClick={() => setStep(s)}
                aria-current={step === s ? "step" : undefined}
              >
                {done[s] && step !== s ? "✓ " : `${s}. `}{label}
              </button>
            </span>
          ))}
        </nav>
        <span style={{ flex: 1 }} />
        <Key onClick={props.onClose}>スタジオへ戻る</Key>
      </header>

      <div className="utaite-body">
        <div className="utaite-main">
          {step === 1 && (
            <>
              <Group title="曲名（任意）">
                <input className="full" value={state.title} placeholder="例: 夜に駆ける"
                  aria-label="曲名"
                  onChange={(e) => props.onState({ title: e.target.value })} />
                <p className="note">動画のタイトル・サムネイル・投稿文に使われます。空欄でも進めます。</p>
              </Group>
              <Group title="伴奏を取り込む">
                <div className="drop-zone"
                  onDragOver={(e) => e.preventDefault()}
                  onDrop={(e) => {
                    e.preventDefault();
                    const file = e.dataTransfer.files[0];
                    if (file) props.onImportAccompaniment(file);
                  }}>
                  伴奏ファイルをここにドロップ
                </div>
                <div className="btn-row" style={{ marginTop: 8 }}>
                  <Key variant="primary" onClick={() =>
                    void pickFile("audio/*,.wav,.mp3,.m4a,.flac,.ogg").then((f) => f && props.onImportAccompaniment(f))}>
                    ファイルを選ぶ
                  </Key>
                </div>
                {accompaniment.length > 0 ? (
                  <p className="note" style={{ marginTop: 8 }}>
                    取り込み済み: {accompaniment.map((t) => t.name).join(" / ")}（{fmtTime(props.duration)}）
                  </p>
                ) : (
                  <p className="note" style={{ marginTop: 8 }}>
                    カラオケ音源や伴奏WAV/MP3を入れてください。伴奏なしでアカペラ録音もできます。
                  </p>
                )}
              </Group>
            </>
          )}

          {step === 2 && (
            <>
              <Group title="歌詞（貼り付けると字幕になります）">
                <textarea className="lyrics-box" value={state.lyrics}
                  placeholder={"1行に1フレーズで歌詞を貼ってください\n字幕のタイミングは歌唱から自動推定します"}
                  aria-label="歌詞"
                  onChange={(e) => props.onState({ lyrics: e.target.value })} />
              </Group>
              <Group title="録音">
                <div className="btn-row">
                  <Key variant={props.recording ? "rec-on" : "rec"} onClick={props.onToggleRecord}>
                    {props.recording ? "● 録音停止" : "● 録音開始（カウントイン付き）"}
                  </Key>
                  <Key variant="primary" onClick={props.onTogglePlay}>
                    {props.playing ? "⏸ 一時停止" : "▶ 試聴"}
                  </Key>
                  {props.countBeat > 0 && <span className="countin-num">{props.countBeat}</span>}
                </div>
                <p className="note" style={{ marginTop: 6 }}>
                  {vocal
                    ? `歌唱トラック「${vocal.name}」に録音済みです。録り直すと新しいテイクが溜まります。`
                    : "伴奏を聴きながら歌ってください。ヘッドホン推奨です。"}
                </p>
                {vocal && vocal.takes.length > 0 && (
                  <div style={{ marginTop: 6 }}>
                    <span className="silk">テイク（{vocal.takes.length}）</span>
                    {vocal.takes.map((t) => (
                      <div className="take-row" key={t.id}>
                        <span className="nm">{t.name}（{fmtTime(t.channels[0].length / t.sampleRate)}）</span>
                        <Key small onClick={() => props.onAdoptTake(vocal.id, t.id)}>このテイクを使う</Key>
                      </div>
                    ))}
                  </div>
                )}
              </Group>
            </>
          )}

          {step === 3 && (
            <>
              <Group title="ワンタップ仕上げ">
                <p className="note">
                  ピッチ補正（弱め）→ ハモリ生成 → おまかせミックス → マスター
                  （-8.5 LUFS / TP -1.0）まで自動で実行します。仕上げ後は試聴できます。
                  個別調整はスタジオ画面で、仕上げ全体はUndoで戻せます。
                </p>
                <div style={{ marginTop: 8 }}>
                  <Toggle label="上ハモリを付ける" on={state.harmonyUpper}
                    onChange={(on) => props.onState({ harmonyUpper: on })} />
                  <Toggle label="下ハモリを付ける" on={state.harmonyLower}
                    onChange={(on) => props.onState({ harmonyLower: on })} />
                </div>
                <div className="btn-row" style={{ marginTop: 10 }}>
                  <Key variant="primary" disabled={dis || !vocal} onClick={props.onFinish}>
                    ✨ 仕上げ
                  </Key>
                  <Key onClick={props.onTogglePlay}>{props.playing ? "⏸ 一時停止" : "▶ 試聴"}</Key>
                  <Key onClick={props.onUndo} title="仕上げ前に戻す">↩ Undo</Key>
                </div>
                {!vocal && <p className="warn" style={{ marginTop: 8 }}>先に録音ステップで歌を録ってください。</p>}
                {state.finishSummary && (
                  <p className="note" style={{ marginTop: 8 }}>{state.finishSummary}</p>
                )}
              </Group>
            </>
          )}

          {step === 4 && (
            <>
              <Group title="動画スタイル（見比べて選ぶ）">
                <div className="style-grid">
                  {VIDEO_STYLES.map((s) => (
                    <button key={s.id}
                      className={`style-card ${state.videoStyle === s.id ? "sel" : ""}`}
                      onClick={() => props.onState({ videoStyle: s.id })}
                      title={s.note}>
                      <canvas width={miniDims[0]} height={miniDims[1]}
                        ref={(el) => { if (el) miniRefs.current.set(s.id, el); }} />
                      <span>{s.label}</span>
                    </button>
                  ))}
                </div>
                <div className="btn-row" style={{ marginTop: 8 }}>
                  {(["9:16", "1:1", "16:9"] as VideoAspect[]).map((a) => (
                    <Key key={a} small variant={state.aspect === a ? "accent-on" : ""}
                      onClick={() => props.onState({ aspect: a })}>
                      {a === "9:16" ? "縦 9:16" : a === "1:1" ? "正方形 1:1" : "横 16:9"}
                    </Key>
                  ))}
                </div>
              </Group>

              <Group title="背景">
                <div className="btn-row">
                  {VIDEO_THEMES.map((t) => (
                    <button key={t.name}
                      className={`theme-chip ${state.bgThemeName === t.name ? "sel" : ""}`}
                      style={{ background: t.bg, color: t.text, padding: "5px 8px" }}
                      onClick={() => props.onState({ bgThemeName: t.name })}>
                      {t.name}
                    </button>
                  ))}
                </div>
                <div className="btn-row" style={{ marginTop: 8 }}>
                  <Key small onClick={() => void pickImage("bg")}>背景画像を選ぶ</Key>
                  {state.bgImageDataUrl && (
                    <Key small onClick={() => props.onState({ bgImageDataUrl: null })}>背景画像を外す</Key>
                  )}
                </div>
              </Group>

              <Group title="立ち絵">
                <div className="btn-row">
                  <Key small variant="primary" onClick={() => void pickImage("character")}>
                    {ch.imageDataUrl ? "立ち絵を替える" : "立ち絵を選ぶ（透過PNG推奨）"}
                  </Key>
                  {ch.imageDataUrl && (
                    <Key small onClick={() => patchCharacter({
                      imageDataUrl: null, mouthHalfDataUrl: null, mouthOpenDataUrl: null,
                    })}>立ち絵なしにする</Key>
                  )}
                </div>
                {ch.imageDataUrl && (
                  <>
                    <div className="btn-row" style={{ marginTop: 8 }}>
                      <Key small onClick={() => void pickImage("mouthHalf")}>
                        口パク差分・半開き{ch.mouthHalfDataUrl ? "（設定済み）" : ""}
                      </Key>
                      <Key small onClick={() => void pickImage("mouthOpen")}>
                        口パク差分・全開{ch.mouthOpenDataUrl ? "（設定済み）" : ""}
                      </Key>
                    </div>
                    <p className="note">差分が無くても、歌唱音量に連動した微振動・拡縮で口パク風に動きます。</p>
                    <div className="btn-row" style={{ marginTop: 6 }}>
                      <span className="silk">マスク</span>
                      {([["none", "なし（透過）"], ["circle", "円形"], ["rect", "矩形"]] as [CharacterMask, string][])
                        .map(([m, label]) => (
                          <Key key={m} small variant={ch.mask === m ? "accent-on" : ""}
                            onClick={() => patchCharacter({ mask: m })}>{label}</Key>
                        ))}
                    </div>
                    <div className="btn-row" style={{ marginTop: 6 }}>
                      <span className="silk">位置</span>
                      {([["center", "中央"], ["left", "左"], ["right", "右"], ["bottom", "下寄せ"]] as [CharacterPosition, string][])
                        .map(([p, label]) => (
                          <Key key={p} small variant={ch.position === p ? "accent-on" : ""}
                            onClick={() => patchCharacter({ position: p })}>{label}</Key>
                        ))}
                    </div>
                    <Slider label="大きさ" value={ch.scale} min={0.3} max={1.1} step={0.01}
                      format={(v) => `${Math.round(v * 100)}%`}
                      onChange={(v) => patchCharacter({ scale: v })} />
                    <div className="toggle-grid">
                      <Toggle label="影" on={ch.shadow} onChange={(on) => patchCharacter({ shadow: on })} />
                      <Toggle label="縁取り" on={ch.outline} onChange={(on) => patchCharacter({ outline: on })} />
                      <Toggle label="口パク（音量連動）" on={ch.lipSync} onChange={(on) => patchCharacter({ lipSync: on })} />
                      <Toggle label="揺れ（ビート連動）" on={ch.sway} onChange={(on) => patchCharacter({ sway: on })} />
                    </div>
                  </>
                )}
              </Group>

            </>
          )}

          {step === 5 && (
            <>
              <Group title="投稿文（コピーして使う）">
                <textarea className="lyrics-box post-box" value={postText} aria-label="投稿文"
                  onChange={(e) => setPostText(e.target.value)} />
                <div className="btn-row" style={{ marginTop: 8 }}>
                  <Key variant="primary" onClick={() => {
                    void navigator.clipboard.writeText(postText)
                      .then(() => props.notify("投稿文をコピーしました"))
                      .catch(() => props.notify("コピーできませんでした。手動で選択してください"));
                  }}>投稿文をコピー</Key>
                  <Key onClick={() => setPostText(buildPostText(state.title))}>雛形に戻す</Key>
                </div>
              </Group>
              <Group title="セットで保存">
                <div className="btn-row">
                  <Key variant="primary" disabled={dis} onClick={() => props.onSavePostSet(postText)}>
                    動画＋サムネ＋投稿文をzip保存
                  </Key>
                  <Key disabled={dis} onClick={props.onSaveThumbnail}>サムネイルだけ保存</Key>
                  <Key disabled={dis} onClick={props.onExportVideo}>動画だけ書き出す</Key>
                </div>
                <p className="note" style={{ marginTop: 6 }}>
                  直接投稿はしません。保存した動画とサムネイル、コピーした投稿文を
                  投稿先に貼ってください。動画書き出しは実時間レンダリングです。
                </p>
              </Group>
            </>
          )}
        </div>

        <aside className="utaite-side">
          {step < 4 && (
            <div className="utaite-summary">
              <span className="silk">現在のプロジェクト</span>
              <p className="note" style={{ marginTop: 6 }}>
                曲名: {state.title.trim() || "（未入力）"}<br />
                伴奏: {accompaniment.length ? accompaniment.map((t) => t.name).join(" / ") : "なし"}<br />
                歌唱: {vocal ? `${vocal.name}（テイク${vocal.takes.length}）` : "未録音"}<br />
                長さ: {fmtTime(props.duration)} / BPM {project.bpm}<br />
                仕上げ: {state.finished ? "完了" : "未実行"}
              </p>
              <p className="note" style={{ marginTop: 8 }}>
                途中でも自動保存されます。スタジオへ戻って個別調整しても、
                「歌ってみたを作る」から続きを再開できます。
              </p>
              <div className="btn-row" style={{ marginTop: 10 }}>
                <Key onClick={props.onTogglePlay}>{props.playing ? "⏸ 一時停止" : "▶ 試聴"}</Key>
              </div>
            </div>
          )}
          {step >= 4 && (
            <div className="utaite-preview-wrap">
              <span className="silk">{step === 4 ? "プレビュー" : "サムネイル（スタイル連動）"}</span>
              {step === 4 ? (
                <>
                  <canvas ref={previewRef} width={pw} height={ph} className="utaite-preview" />
                  <Slider label="時刻" value={Math.min(previewT, scene.duration)}
                    min={0} max={Math.max(0.1, scene.duration)} step={0.05}
                    format={(v) => fmtTime(v)}
                    onChange={(v) => setPreviewT(v)} />
                  <div className="btn-row">
                    <Key onClick={props.onTogglePlay}>{props.playing ? "⏸ 一時停止" : "▶ 再生して確認"}</Key>
                    <Key variant="primary" disabled={dis} onClick={props.onExportVideo}>
                      動画を書き出す
                    </Key>
                  </div>
                  <Slider label="字幕ずらし" value={state.lyricOffsetSec} min={-2} max={2} step={0.05}
                    format={(v) => `${v >= 0 ? "+" : ""}${v.toFixed(2)}秒`}
                    onChange={(v) => props.onState({ lyricOffsetSec: v })} />
                  <p className="note">
                    {scene.cues.length
                      ? `字幕${scene.cues.length}行を歌唱区間から自動推定。ずれたらスライダーで調整。`
                      : "歌詞未入力のため字幕なし。録音ステップで歌詞を貼ると出ます。"}
                  </p>
                  <p className="note">
                    書き出しは実時間です（{fmtTime(scene.duration)}かかります）。形式は環境依存で
                    mp4が使える環境ではmp4、通常はwebmになります。
                  </p>
                </>
              ) : (
                <>
                  {props.thumbnailUrl
                    ? <img src={props.thumbnailUrl} alt="サムネイルプレビュー" className="utaite-preview" />
                    : <p className="note">サムネイルを生成中…</p>}
                  <div className="btn-row">
                    <Key onClick={props.onMakeThumbnail}>サムネイルを作り直す</Key>
                    <Key onClick={() => setStep(4)}>動画ステップで見直す</Key>
                  </div>
                </>
              )}
            </div>
          )}
        </aside>
      </div>

      <footer className="utaite-foot">
        <Key disabled={step === 1} onClick={() => setStep((step - 1) as UtaiteStep)}>← 戻る</Key>
        <span className="status-line" role="status">{props.busy ?? props.status}</span>
        {step < 5 ? (
          <Key variant="primary" onClick={() => setStep((step + 1) as UtaiteStep)}>
            次へ: {UTAITE_STEPS[step].label} →
          </Key>
        ) : (
          <Key variant="primary" onClick={props.onClose}>完了（スタジオへ戻る）</Key>
        )}
      </footer>
    </div>
  );
}
