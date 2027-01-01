import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { buildAutoMixProject } from "./audio/autoMix";
import { planProfileMastering, planReferenceMastering } from "./audio/mastering";
import { buildGraph, ensureAnalysis, renderMix } from "./app/engine";
import { isTauri, pickFile, saveBytes } from "./app/files";
import { generateHarmonyLanes } from "./app/harmonyGen";
import {
  clipFromChannels, fmtTime, laneClip, MAX_TRACKS, newLane, newProject,
  projectDuration, ROLE_COLORS, snapshotProject, spliceRange, uid,
  type AppProject, type Lane,
} from "./app/model";
import { countIn, levelDb, micErrorMessage, startCapture, tunerReading, type RecSession } from "./app/recorder";
import { applyTheme, initialTheme, type ThemeDef } from "./app/themes";
import { renderThumbnail, renderVideo } from "./app/video";
import {
  findVocalLane, normalizeUtaite, runFinish, safeFileBase, type UtaiteState, type UtaiteStep,
} from "./app/utaite";
import { clampOffsetMs, parseVideoId, shiftClipTiming } from "./app/youtube";
import { UtaitePanel } from "./components/UtaitePanel";
import type { YoutubePlayerController } from "./components/YouTubePanel";
import { LcdWave } from "./components/LcdWave";
import { LaneRow } from "./components/LaneRow";
import { ExportPanel, ProjectPanel, SettingsPanel, TrackPanel } from "./components/panels";
import { PitchEditor } from "./components/PitchEditor";
import { Key } from "./components/ui";
import { blobsToMidiNotes, encodeMidiFile } from "./dsp/midiExport";
import { encodeMp3 } from "./dsp/mp3Export";
import { NOTE_NAMES } from "./dsp/musicTheory";
import { guessTrackRole } from "./dsp/trackRole";
import { encodeWav } from "./dsp/wavExport";
import { createDemoStems } from "./dsp/demoAudio";
import { exportHandoffZip, parseHandoffZip, studioProjectFromHandoff, writeZip } from "./handoff/handoffFormat";
import {
  loadCredentials, regenerateCredentials, relayEnabled, RelayClient, setRelayEnabled,
  type RelayCredentials, type RelayStatus,
} from "./mcp/relay";
import type { McpHost } from "./mcp/tools";
import {
  AUTOSAVE_ID, deleteProject, listProjects, loadProject, saveProject,
} from "./storage/projects";

type PanelTab = "track" | "export" | "project" | "settings";

export default function App() {
  const [project, setProject] = useState<AppProject>(() => newProject());
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [panel, setPanel] = useState<PanelTab>("track");
  const [panelOpen, setPanelOpen] = useState(false);
  const [pitchLaneId, setPitchLaneId] = useState<string | null>(null);
  const [playhead, setPlayhead] = useState(0);
  const [playing, setPlaying] = useState(false);
  const [recording, setRecording] = useState(false);
  const [countBeat, setCountBeat] = useState(0);
  const [countInBeats, setCountInBeats] = useState(4);
  const [loopRec, setLoopRec] = useState(false);
  const [selection, setSelection] = useState<{ start: number; end: number } | null>(null);
  const [status, setStatus] = useState("準備完了");
  const [busy, setBusy] = useState<string | null>(null);
  const [help, setHelp] = useState(false);
  const [dragOver, setDragOver] = useState(false);
  const [theme, setTheme] = useState<ThemeDef>(() => initialTheme());
  const [creds, setCreds] = useState<RelayCredentials>(() => loadCredentials());
  const [relayOn, setRelayOn] = useState(() => relayEnabled());
  const [relayStatus, setRelayStatus] = useState<RelayStatus>({ state: "off" });
  const [saved, setSaved] = useState<{ id: string; name: string; updatedAt: number }[]>([]);
  const [meter, setMeter] = useState<{ db: number; note: string }>({ db: -60, note: "" });
  const [utaiteOpen, setUtaiteOpen] = useState(false);
  const [thumbnailUrl, setThumbnailUrl] = useState<string | null>(null);
  const lastVideoRef = useRef<{ bytes: Uint8Array; ext: string; mime: string; key: string } | null>(null);
  const thumbnailRef = useRef<Uint8Array | null>(null);

  const projectRef = useRef(project); projectRef.current = project;
  const undoRef = useRef<AppProject[]>([]);
  const redoRef = useRef<AppProject[]>([]);
  const audioCtxRef = useRef<AudioContext | null>(null);
  const playerRef = useRef<{ stop: () => void; startCtx: number; fromSec: number } | null>(null);
  const recRef = useRef<{ session: RecSession; laneId: string; startSec: number; punch: { start: number; end: number } | null } | null>(null);
  const plateClicks = useRef(0);
  const relayRef = useRef<RelayClient | null>(null);
  const playingRef = useRef(false); playingRef.current = playing;
  const recordingRef = useRef(false); recordingRef.current = recording;
  /** YouTubeプレーヤー（歌う画面表示中だけ登録される）。録音と同期させる。 */
  const youtubeCtlRef = useRef<YoutubePlayerController | null>(null);

  const duration = projectDuration(project);
  const selectedLane = project.tracks.find((t) => t.id === selectedId) ?? project.tracks[0] ?? null;
  const armedLane = project.tracks.find((t) => t.armed) ?? null;

  const notify = useCallback((msg: string) => setStatus(msg), []);

  /** Apply a project change; label!=null pushes an undo snapshot. */
  const update = useCallback((next: AppProject, label?: string) => {
    if (label) {
      undoRef.current.push(snapshotProject(projectRef.current));
      if (undoRef.current.length > 60) undoRef.current.shift();
      redoRef.current = [];
    }
    setProject(next);
  }, []);

  const patchLane = useCallback((lane: Lane, label?: string) => {
    const p = projectRef.current;
    update({ ...p, tracks: p.tracks.map((t) => (t.id === lane.id ? lane : t)) }, label);
  }, [update]);

  const undo = useCallback(() => {
    const prev = undoRef.current.pop();
    if (!prev) { notify("これ以上戻れません"); return; }
    redoRef.current.push(snapshotProject(projectRef.current));
    setProject(prev); notify("元に戻しました");
  }, [notify]);
  const redo = useCallback(() => {
    const next = redoRef.current.pop();
    if (!next) return;
    undoRef.current.push(snapshotProject(projectRef.current));
    setProject(next); notify("やり直しました");
  }, [notify]);

  /* ---- theme / restore / autosave ---- */
  useEffect(() => { applyTheme(theme); }, [theme]);
  useEffect(() => {
    (async () => {
      const hash = new URLSearchParams(location.hash.replace(/^#/, ""));
      if (hash.get("theme")) {
        // 撮影用: #theme=silver-red / 旧名 #theme=黒×紫 の両方を受ける
        const { composeTheme, migrateLegacyThemeName, BASES, ACCENTS } =
          await import("./app/themes");
        const raw = hash.get("theme")!;
        const legacy = migrateLegacyThemeName(raw);
        const [b, a] = raw.split("-");
        if (legacy) setTheme(composeTheme(legacy.base, legacy.accent));
        else if (BASES.some((x) => x.id === b) && ACCENTS.some((x) => x.id === a)) {
          setTheme(composeTheme(b as never, a as never));
        }
      }
      if (hash.has("demo")) { loadDemo(); }
      else {
        // 自動保存の読み込みが遅くても初回案内を待たせない
        const auto = await Promise.race([
          loadProject(AUTOSAVE_ID).catch(() => null),
          new Promise<null>((r) => setTimeout(() => r(null), 1500)),
        ]);
        if (auto && auto.project.tracks.some((t) => t.clips.length)) {
          setProject(auto.project);
          setSelectedId(auto.project.tracks[0]?.id ?? null);
          notify("自動保存から復元しました");
        } else if (!localStorage.getItem("utaite-welcomed")) {
          // 初回起動: 説明なしで到達できるよう歌ってみたフロー（簡易）を開く
          localStorage.setItem("utaite-welcomed", "1");
          setUtaiteOpen(true);
        }
      }
      if (hash.has("utaite")) {
        const legacy = { 1: "sing", 2: "sing", 3: "finish", 4: "video", 5: "post" } as const;
        const raw = hash.get("utaite") ?? "";
        const step = (["sing", "finish", "video", "post"].includes(raw)
          ? raw : legacy[Math.max(1, Math.min(5, Number(raw) || 1)) as 1 | 2 | 3 | 4 | 5]) as UtaiteStep;
        setTimeout(() => {
          const cur = projectRef.current;
          const base = normalizeUtaite(cur.utaite);
          const next: AppProject = {
            ...cur,
            utaite: {
              ...base, step,
              mode: hash.get("mode") === "detail" ? "detail" : hash.get("mode") === "simple" ? "simple" : base.mode,
              title: hash.has("demo") && (!base.title || base.title === cur.name) ? "歓喜の歌" : base.title,
              lyrics: base.lyrics || (hash.has("demo") ? "晴れたる青空\n漂う雲よ\n小鳥は歌えり\n林に森に\n心はほがらか\n喜び満ちて\n見交わす我らの\n明るき笑顔" : ""),
              finished: step === "video" || step === "post" ? true : base.finished,
              videoStyle: (hash.get("style") as UtaiteState["videoStyle"]) || base.videoStyle,
              aspect: (hash.get("aspect") as UtaiteState["aspect"]) || base.aspect,
              character: { ...base.character, imageDataUrl: base.character.imageDataUrl ?? (hash.has("demo") ? demoCharacterDataUrl() : null) },
              // スクリーンショット確認用: #yt=<動画ID>&yttitle=...&ytchannel=...
              youtube: parseVideoId(hash.get("yt") ?? "")
                ? {
                    videoId: parseVideoId(hash.get("yt") ?? "")!,
                    title: hash.get("yttitle") ?? "",
                    channel: hash.get("ytchannel") ?? "",
                    offsetMs: 0,
                  }
                : base.youtube,
            },
          };
          projectRef.current = next;
          setProject(next);
          setUtaiteOpen(true);
        }, 90);
      }
      const tab = hash.get("panel") as PanelTab | null;
      if (tab) { setPanel(tab); setPanelOpen(true); }
      if (hash.has("pitch")) setTimeout(() => {
        const first = projectRef.current.tracks.find((t) => t.clips.length);
        if (first) setPitchLaneId(first.id);
      }, 60);
      setSaved(await listProjects().catch(() => []));
    })();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  useEffect(() => {
    const id = setTimeout(() => { void saveProject(AUTOSAVE_ID, project).catch(() => {}); }, 1200);
    return () => clearTimeout(id);
  }, [project]);

  /* ---- playback ---- */
  const stopPlayback = useCallback((keepHead = true) => {
    playerRef.current?.stop();
    playerRef.current = null;
    setPlaying(false);
    if (!keepHead) setPlayhead(0);
  }, []);

  const startPlayback = useCallback((fromSec: number) => {
    stopPlayback();
    const ctx = audioCtxRef.current ?? new AudioContext({ sampleRate: 48000 });
    audioCtxRef.current = ctx;
    void ctx.resume();
    const graph = buildGraph(ctx, projectRef.current, ctx.destination, { fromSec });
    playerRef.current = { stop: graph.stop, startCtx: ctx.currentTime + 0.06, fromSec };
    setPlaying(true);
  }, [stopPlayback]);

  useEffect(() => {
    if (!playing) return;
    let raf = 0;
    const tick = () => {
      const player = playerRef.current;
      const ctx = audioCtxRef.current;
      if (!player || !ctx) return;
      const t = player.fromSec + (ctx.currentTime - player.startCtx);
      const p = projectRef.current;
      const loop = p.loop;
      if (loop.enabled && loop.endTime > loop.startTime && t >= loop.endTime) {
        startPlayback(loop.startTime);
        return;
      }
      if (t >= projectDuration(p) + 0.2 && !recordingRef.current) {
        stopPlayback(); setPlayhead(0); return;
      }
      setPlayhead(Math.max(0, t));
      raf = requestAnimationFrame(tick);
    };
    raf = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(raf);
  }, [playing, startPlayback, stopPlayback]);

  const togglePlay = useCallback(() => {
    if (playingRef.current) stopPlayback();
    else startPlayback(playhead >= duration ? 0 : playhead);
  }, [duration, playhead, startPlayback, stopPlayback]);

  /* ---- recording ---- */
  const finishRecording = useCallback(async () => {
    const rec = recRef.current;
    if (!rec) return;
    recRef.current = null;
    setRecording(false);
    stopPlayback();
    youtubeCtlRef.current?.pause();
    const { channels, sampleRate } = await rec.session.stop();
    const p = projectRef.current;
    const lane = p.tracks.find((t) => t.id === rec.laneId);
    if (!lane || channels[0].length < sampleRate * 0.1) { notify("録音が短すぎました"); return; }
    const takeNo = lane.takes.length + 1;
    const loop = p.loop;
    let takes = [...lane.takes];
    let nextLane: Lane;
    if (rec.punch && laneClip(lane)) {
      // Punch-in: splice captured audio into the selection range.
      const clip = laneClip(lane)!;
      const offsetSec = rec.punch.start - rec.startSec;
      const startSample = Math.max(0, Math.floor(offsetSec * sampleRate));
      const punched = channels.map((ch) => ch.subarray(startSample));
      const spliced = spliceRange(clip.rawChannels, punched, clip.sampleRate,
        rec.punch.start - clip.startTime, rec.punch.end - clip.startTime);
      takes.push({ id: uid("take"), name: `テイク${takeNo}（パンチ）`, channels, sampleRate, createdAt: Date.now() });
      const newClip = clipFromChannels(clip.name, spliced, clip.sampleRate, clip.startTime);
      nextLane = { ...lane, clips: [newClip], takes };
      notify(`パンチイン完了（${fmtTime(rec.punch.start)}〜${fmtTime(rec.punch.end)}）`);
    } else if (loopRec && loop.enabled && loop.endTime > loop.startTime) {
      // Loop recording: split the capture into loop-length takes.
      const loopLen = Math.floor((loop.endTime - loop.startTime) * sampleRate);
      const passes = Math.max(1, Math.floor(channels[0].length / loopLen));
      for (let i = 0; i < passes; i++) {
        takes.push({
          id: uid("take"), name: `テイク${takeNo + i}（ループ${i + 1}周目）`,
          channels: channels.map((ch) => ch.slice(i * loopLen, (i + 1) * loopLen)),
          sampleRate, createdAt: Date.now(),
        });
      }
      const last = takes[takes.length - 1];
      const clip = clipFromChannels(lane.name, last.channels, sampleRate, loop.startTime);
      nextLane = { ...lane, clips: [clip], takes };
      notify(`ループ録音 ${passes}周分をテイクに保存しました`);
    } else {
      takes.push({ id: uid("take"), name: `テイク${takeNo}`, channels, sampleRate, createdAt: Date.now() });
      let clip = clipFromChannels(lane.name, channels, sampleRate, rec.startSec);
      // YouTube録音: 設定済みのずれ補正を新しい歌唱クリップへ反映する。
      const yt = normalizeUtaite(p.utaite).youtube;
      if (yt && yt.offsetMs !== 0) {
        const t = shiftClipTiming(clip, yt.offsetMs);
        clip = { ...clip, startTime: t.startTime, offset: t.offset, duration: t.duration };
      }
      nextLane = { ...lane, clips: [clip], takes };
      notify(`録音完了（${fmtTime(channels[0].length / sampleRate)}）`);
    }
    update({
      ...p,
      tracks: p.tracks.map((t) => (t.id === lane.id ? nextLane : t)),
      utaite: p.utaite ? { ...normalizeUtaite(p.utaite), finished: false } : p.utaite,
    }, "録音");
  }, [loopRec, notify, stopPlayback, update]);

  const toggleRecord = useCallback(async () => {
    if (recordingRef.current) { await finishRecording(); return; }
    const lane = projectRef.current.tracks.find((t) => t.armed);
    if (!lane) { notify("RECアームされたレーンがありません"); return; }
    try {
      // YouTube選択中（歌う画面表示中）は動画が伴奏。頭出しして同時開始する。
      const ytCtl = normalizeUtaite(projectRef.current.utaite).youtube
        ? youtubeCtlRef.current : null;
      const punch = !ytCtl && selection && laneClip(lane) ? selection : null;
      const startSec = ytCtl ? 0 : punch ? Math.max(0, punch.start - 2) : playhead;
      ytCtl?.seekToStart();
      if (countInBeats > 0) {
        notify("カウントイン…");
        await countIn(projectRef.current.bpm, countInBeats, setCountBeat);
        setCountBeat(0);
      }
      const session = await startCapture();
      recRef.current = { session, laneId: lane.id, startSec, punch };
      setRecording(true);
      if (ytCtl) {
        // プロジェクト再生はしない（旧ボーカルや伴奏ファイルと二重に鳴らさない）。
        stopPlayback();
        ytCtl.play();
        notify(ytCtl.isReady()
          ? "録音中（録音されるのは歌声だけです）"
          : "録音中（プレーヤー準備中です。動画が始まらない場合は再生ボタンを押してください）");
      } else {
        startPlayback(startSec);
        notify(punch ? "パンチイン録音中" : "録音中");
      }
      const meterTick = () => {
        if (!recRef.current) return;
        const buf = session.recent();
        const t = tunerReading(buf, session.ctx.sampleRate);
        setMeter({
          db: levelDb(buf),
          note: t ? `${NOTE_NAMES[((Math.round(t.midi) % 12) + 12) % 12]}${Math.floor(Math.round(t.midi) / 12) - 1} ${t.cents >= 0 ? "+" : ""}${t.cents}¢` : "",
        });
        requestAnimationFrame(meterTick);
      };
      meterTick();
    } catch (e) {
      notify(micErrorMessage(e));
    }
  }, [countInBeats, finishRecording, notify, playhead, selection, startPlayback, stopPlayback]);

  /* ---- lanes / import / demo ---- */
  const addLane = () => {
    if (project.tracks.length >= MAX_TRACKS) { notify(`トラックは最大${MAX_TRACKS}本です`); return; }
    const lane = newLane(`トラック${project.tracks.length + 1}`);
    update({ ...project, tracks: [...project.tracks, lane] }, "レーン追加");
    setSelectedId(lane.id);
  };
  const deleteLane = (lane: Lane) => {
    if (project.tracks.length <= 1) { notify("最後の1本は消せません"); return; }
    update({ ...project, tracks: project.tracks.filter((t) => t.id !== lane.id) }, "レーン削除");
    notify(`「${lane.name}」を削除しました（Ctrl+Zで戻せます）`);
  };

  const importAudioFile = useCallback(async (file: File, asAccompaniment = false) => {
    try {
      const ctx = audioCtxRef.current ?? new AudioContext({ sampleRate: 48000 });
      audioCtxRef.current = ctx;
      const buf = await ctx.decodeAudioData(await file.arrayBuffer());
      const channels = Array.from({ length: buf.numberOfChannels }, (_, c) =>
        new Float32Array(buf.getChannelData(c)));
      const guessed = guessTrackRole(file.name);
      const role = asAccompaniment && guessed === "vocal" ? "instrument" as const : guessed;
      const p = projectRef.current;
      // 伴奏取り込みでは歌唱レーン（空のボーカル）を潰さない。
      const empty = asAccompaniment
        ? p.tracks.find((t) => !laneClip(t) && t.role !== "vocal")
        : p.tracks.find((t) => !laneClip(t));
      const name = file.name.replace(/\.[^.]+$/, "");
      if (empty) {
        const lane: Lane = {
          ...empty, name, role, color: ROLE_COLORS[role],
          clips: [clipFromChannels(name, channels, buf.sampleRate, 0)],
        };
        update({ ...p, tracks: p.tracks.map((t) => (t.id === empty.id ? lane : t)) }, "伴奏取り込み");
        setSelectedId(empty.id);
      } else if (p.tracks.length < MAX_TRACKS) {
        const lane = newLane(name, role);
        lane.clips = [clipFromChannels(name, channels, buf.sampleRate, 0)];
        let tracks = [...p.tracks, lane];
        // 歌唱レーンが無ければ録音用に用意する（上限内）。
        if (asAccompaniment && !tracks.some((t) => t.role === "vocal") && tracks.length < MAX_TRACKS) {
          const vocalLane = newLane("ボーカル", "vocal");
          vocalLane.armed = true;
          tracks = [...tracks, vocalLane];
        }
        update({ ...p, tracks }, "伴奏取り込み");
        setSelectedId(lane.id);
      } else { notify("これ以上ファイルを取り込めません。スタジオで不要なトラックを消してください"); return; }
      notify(`「${file.name}」を取り込みました`);
    } catch {
      notify("このファイルは読み込めませんでした。MP3・WAV・M4A形式の伴奏ファイルを選んでください（動画ファイルは使えません）");
    }
  }, [notify, update]);

  const loadDemo = useCallback(() => {
    const demo = createDemoStems(48000);
    const keep = demo.stems.filter((s) => s.role !== "harmony").slice(0, MAX_TRACKS);
    const tracks: Lane[] = keep.map((s, i) => {
      const lane = newLane(s.name, s.role);
      lane.color = ROLE_COLORS[s.role];
      lane.armed = i === 0;
      lane.clips = [clipFromChannels(s.name, s.channels, s.sampleRate, 0)];
      return lane;
    });
    const mode = normalizeUtaite(projectRef.current.utaite).mode;
    update({
      ...newProject("デモ（歓喜の歌）"), bpm: demo.bpm, tracks,
      utaite: {
        ...normalizeUtaite(undefined, "歓喜の歌"), mode, step: "sing",
        title: "歓喜の歌",
        lyrics: "晴れたる青空\n漂う雲よ\n小鳥は歌えり\n林に森に\n心はほがらか\n喜び満ちて\n見交わす我らの\n明るき笑顔",
      },
    }, "デモ生成");
    setSelectedId(tracks[0]?.id ?? null);
    setPlayhead(0);
    notify("デモ曲を用意しました。「次へ」で見た目と投稿まで試せます");
  }, [notify, update]);

  const onPlateClick = () => {
    plateClicks.current += 1;
    if (plateClicks.current >= 5) { plateClicks.current = 0; loadDemo(); }
  };

  /* ---- mix / harmony / export ---- */
  const autoMix = () => {
    const result = buildAutoMixProject(projectRef.current);
    if (!result) { notify("音声のあるトラックがありません"); return; }
    const next = result.project as AppProject;
    next.tracks = next.tracks.map((t, i) => ({ ...t, takes: projectRef.current.tracks[i]?.takes ?? [] }));
    update(next, "おまかせミックス");
    notify(result.summary);
  };

  const addHarmony = useCallback((source: Lane, preset: string, chord?: string) => {
    const p = projectRef.current;
    const lanes = generateHarmonyLanes(source, preset, chord);
    if (!lanes.length) { notify("ハモリを作れませんでした"); return; }
    const room = MAX_TRACKS - p.tracks.length;
    if (room <= 0) { notify(`トラック上限（${MAX_TRACKS}本）のため追加できません`); return; }
    const added = lanes.slice(0, room);
    update({ ...p, tracks: [...p.tracks, ...added] }, "ハモリ生成");
    notify(`ハモリを${added.length}本追加しました${added.length < lanes.length ? `（上限で${lanes.length - added.length}本省略）` : ""}`);
  }, [notify, update]);

  const doExport = async (
    kind: "wav" | "mp3" | "stems" | "midi" | "handoff" | "video",
    opts: { normalize: boolean; videoStyle: "waveform" | "tracks"; aspect: "9:16" | "16:9" | "1:1" },
  ) => {
    const p = projectRef.current;
    setBusy("書き出し中…");
    try {
      if (kind === "wav" || kind === "mp3") {
        const mix = await renderMix(p, { normalizeLufs: opts.normalize ? p.master.targetLufs : null });
        const bytes = kind === "wav"
          ? new Uint8Array(encodeWav(mix.channels, mix.sampleRate, 16))
          : await encodeMp3(mix.channels, mix.sampleRate, 192);
        notify(`保存しました: ${await saveBytes(bytes, `${p.name}.${kind}`, kind === "wav" ? "audio/wav" : "audio/mpeg")}`);
      } else if (kind === "stems") {
        const entries = [];
        for (const lane of p.tracks) {
          if (!laneClip(lane)) continue;
          const mix = await renderMix(p, { soloOnlyId: lane.id, normalizeLufs: opts.normalize ? p.master.targetLufs : null });
          entries.push({ name: `${lane.name.replace(/[\\/:*?"<>|]/g, "_")}.wav`, data: new Uint8Array(encodeWav(mix.channels, mix.sampleRate, 16)) });
        }
        if (!entries.length) throw new Error("音声のあるトラックがありません");
        notify(`保存しました: ${await saveBytes(writeZip(entries), `${p.name}-stems.zip`, "application/zip")}`);
      } else if (kind === "midi") {
        const lane = selectedLane;
        const clip = lane && laneClip(lane);
        if (!lane || !clip) throw new Error("MIDI化するトラックを選んでください");
        ensureAnalysis(clip, lane);
        const bytes = encodeMidiFile(blobsToMidiNotes(clip.blobs, clip.startTime), p.bpm, lane.name);
        notify(`保存しました: ${await saveBytes(bytes, `${lane.name}.mid`, "audio/midi")}`);
      } else if (kind === "handoff") {
        notify(`保存しました: ${await saveBytes(exportHandoffZip(p), `${p.name}-handoff.zip`, "application/zip")}`);
      } else {
        const video = await renderVideo(p, {
          style: opts.videoStyle, aspect: opts.aspect,
          state: normalizeUtaite(p.utaite),
          onProgress: (r) => setBusy(`動画を作っています ${Math.round(r * 100)}%（曲の長さほどかかります）`),
        });
        notify(`保存しました: ${await saveBytes(video.bytes, `${p.name}.${video.ext}`, video.mime)}`);
      }
    } catch (e) {
      notify(`書き出し失敗: ${e instanceof Error ? e.message : e}`);
    } finally { setBusy(null); }
  };

  const referenceMatch = async () => {
    const file = await pickFile("audio/*");
    if (!file) return;
    setBusy("リファレンス解析中…");
    try {
      const ctx = audioCtxRef.current ?? new AudioContext({ sampleRate: 48000 });
      audioCtxRef.current = ctx;
      const buf = await ctx.decodeAudioData(await file.arrayBuffer());
      const ref = Array.from({ length: buf.numberOfChannels }, (_, c) => new Float32Array(buf.getChannelData(c)));
      const mix = await renderMix(projectRef.current, { normalizeLufs: null });
      const plan = planReferenceMastering(mix.channels, ref, mix.sampleRate, projectRef.current.master);
      update({ ...projectRef.current, master: plan.master }, "リファレンスマッチング");
      notify(plan.summary);
    } catch (e) { notify(`失敗: ${e instanceof Error ? e.message : e}`); }
    finally { setBusy(null); }
  };
  const profileMaster = async (profileId: string) => {
    setBusy("マスタリング解析中…");
    try {
      const mix = await renderMix(projectRef.current, { normalizeLufs: null });
      const plan = planProfileMastering(mix.channels, mix.sampleRate, projectRef.current.master, profileId);
      update({ ...projectRef.current, master: plan.master }, "マスタリング");
      notify(plan.summary);
    } catch (e) { notify(`失敗: ${e instanceof Error ? e.message : e}`); }
    finally { setBusy(null); }
  };

  const importHandoff = async () => {
    const file = await pickFile(".zip,application/zip");
    if (!file) return;
    try {
      const parsed = await parseHandoffZip(new Uint8Array(await file.arrayBuffer()));
      const proj = studioProjectFromHandoff(parsed, ({ track, startTime }) =>
        clipFromChannels(track.name, track.channels, track.sampleRate, startTime));
      const tracks: Lane[] = proj.tracks.slice(0, MAX_TRACKS).map((t) => ({ ...t, takes: [] }));
      if (tracks.length) tracks[0].armed = true;
      update({ ...proj, tracks }, "受け渡し読み込み");
      setSelectedId(tracks[0]?.id ?? null);
      notify(`「${parsed.title}」を開きました${proj.tracks.length > MAX_TRACKS ? `（${proj.tracks.length - MAX_TRACKS}本は上限で省略）` : ""}${parsed.warnings.length ? ` / ${parsed.warnings[0]}` : ""}`);
    } catch (e) { notify(`開けませんでした: ${e instanceof Error ? e.message : e}`); }
  };

  /* ---- 歌ってみたフロー ---- */
  const utaiteState = normalizeUtaite(project.utaite);
  const patchUtaite = useCallback((patch: Partial<UtaiteState>) => {
    const p = projectRef.current;
    const next: AppProject = {
      ...p,
      name: patch.title?.trim() ? patch.title.trim() : p.name,
      utaite: { ...normalizeUtaite(p.utaite), ...patch },
    };
    projectRef.current = next;
    setProject(next);
  }, []);

  const utaiteRecord = useCallback(async () => {
    if (!recordingRef.current) {
      // 歌唱レーンを確保してアームする。
      const p = projectRef.current;
      let tracks = p.tracks;
      let vocalLane = tracks.find((t) => t.role === "vocal");
      if (!vocalLane && tracks.length < MAX_TRACKS) {
        vocalLane = newLane("ボーカル", "vocal");
        tracks = [...tracks, vocalLane];
      }
      if (vocalLane) {
        const next: AppProject = {
          ...p,
          tracks: tracks.map((t) => ({ ...t, armed: t.id === vocalLane!.id })),
        };
        projectRef.current = next;
        setProject(next);
        setSelectedId(vocalLane.id);
      }
    }
    await toggleRecord();
  }, [toggleRecord]);

  /** ずれ補正ステッパー: 状態を更新し、録音済み歌唱クリップがあれば同時にずらす。 */
  const utaiteYoutubeOffset = useCallback((deltaMs: number) => {
    const p = projectRef.current;
    const state = normalizeUtaite(p.utaite);
    if (!state.youtube) return;
    const nextOffset = clampOffsetMs(state.youtube.offsetMs + deltaMs);
    const actual = nextOffset - state.youtube.offsetMs;
    if (actual === 0) return;
    const vocal = findVocalLane(p);
    const clip = vocal ? laneClip(vocal) : null;
    const tracks = vocal && clip
      ? p.tracks.map((t) => {
          if (t.id !== vocal.id) return t;
          const timing = shiftClipTiming(clip, actual);
          return {
            ...t,
            clips: [{
              ...clip,
              startTime: timing.startTime, offset: timing.offset, duration: timing.duration,
            }],
          };
        })
      : p.tracks;
    const next: AppProject = {
      ...p, tracks,
      utaite: { ...state, youtube: { ...state.youtube, offsetMs: nextOffset } },
    };
    projectRef.current = next;
    setProject(next);
  }, []);

  const utaiteFinish = useCallback(() => {
    const p = projectRef.current;
    const state = normalizeUtaite(p.utaite);
    setBusy("仕上げています…少し待ってください");
    // 解析・ハモリ生成で一瞬固まるため、表示を出してから実行する。
    setTimeout(() => {
      try {
        const result = runFinish(p, {
          harmonyUpper: state.harmonyUpper, harmonyLower: state.harmonyLower,
          correction: state.pitchCorrection,
        });
        const next: AppProject = {
          ...result.project,
          utaite: { ...state, finished: true, finishSummary: result.summary },
        };
        update(next, "仕上げ");
        projectRef.current = next;
        notify(result.summary);
        startPlayback(0);
      } catch (e) {
        notify(e instanceof Error ? e.message : "仕上げできませんでした。もう一度試してください");
      } finally { setBusy(null); }
    }, 30);
  }, [notify, startPlayback, update]);

  const videoKeyOf = (state: UtaiteState) =>
    `${state.videoStyle}|${state.aspect}|${state.title}|${state.lyrics.length}|${state.lyricOffsetSec}`;

  const utaiteExportVideo = useCallback(async () => {
    const p = projectRef.current;
    const state = normalizeUtaite(p.utaite);
    setBusy("動画を作っています 0%（曲の長さほどかかります）");
    try {
      const video = await renderVideo(p, {
        state,
        onProgress: (r) => setBusy(`動画を作っています ${Math.round(r * 100)}%（曲の長さほどかかります）`),
      });
      lastVideoRef.current = { ...video, key: videoKeyOf(state) };
      notify(`保存しました: ${await saveBytes(video.bytes, `${safeFileBase(state.title || p.name)}.${video.ext}`, video.mime)}`);
    } catch (e) {
      notify(`動画を保存できませんでした。もう一度試してください（${e instanceof Error ? e.message : e}）`);
    } finally { setBusy(null); }
  }, [notify]);

  const utaiteMakeThumbnail = useCallback(async () => {
    const p = projectRef.current;
    const state = normalizeUtaite(p.utaite);
    try {
      const thumb = await renderThumbnail(p, state);
      thumbnailRef.current = thumb.bytes;
      setThumbnailUrl(thumb.dataUrl);
    } catch (e) {
      notify(`サムネイルを作れませんでした（${e instanceof Error ? e.message : e}）`);
    }
  }, [notify]);

  const utaiteSaveThumbnail = useCallback(async () => {
    const p = projectRef.current;
    const state = normalizeUtaite(p.utaite);
    try {
      if (!thumbnailRef.current) await utaiteMakeThumbnail();
      if (!thumbnailRef.current) return;
      notify(`保存しました: ${await saveBytes(thumbnailRef.current, `${safeFileBase(state.title || p.name)}-thumbnail.png`, "image/png")}`);
    } catch (e) {
      notify(`保存できませんでした。もう一度試してください（${e instanceof Error ? e.message : e}）`);
    }
  }, [notify, utaiteMakeThumbnail]);

  const utaiteSavePostSet = useCallback(async (postText: string) => {
    const p = projectRef.current;
    const state = normalizeUtaite(p.utaite);
    const base = safeFileBase(state.title || p.name);
    setBusy("投稿セットを作っています…");
    try {
      let video = lastVideoRef.current;
      if (!video || video.key !== videoKeyOf(state)) {
        const rendered = await renderVideo(p, {
          state,
          onProgress: (r) => setBusy(`動画を作っています ${Math.round(r * 100)}%（曲の長さほどかかります）`),
        });
        video = { ...rendered, key: videoKeyOf(state) };
        lastVideoRef.current = video;
      }
      const thumb = await renderThumbnail(p, state);
      thumbnailRef.current = thumb.bytes;
      setThumbnailUrl(thumb.dataUrl);
      const zip = writeZip([
        { name: `${base}.${video.ext}`, data: video.bytes },
        { name: `${base}-thumbnail.png`, data: thumb.bytes },
        { name: "投稿文.txt", data: new TextEncoder().encode(postText) },
      ]);
      notify(`保存しました: ${await saveBytes(zip, `${base}-投稿セット.zip`, "application/zip")}`);
    } catch (e) {
      notify(`投稿セットを保存できませんでした。もう一度試してください（${e instanceof Error ? e.message : e}）`);
    } finally { setBusy(null); }
  }, [notify]);

  /* ---- MCP relay ---- */
  const mcpHost = useMemo<McpHost>(() => ({
    getProject: () => projectRef.current,
    updateProject: (p, label) => { update(p, label); notify(`MCP: ${label}`); },
    listSavedProjects: () => listProjects(),
    isPlaying: () => playingRef.current,
    isRecording: () => recordingRef.current,
  }), [notify, update]);

  useEffect(() => {
    if (!relayRef.current) relayRef.current = new RelayClient(mcpHost, setRelayStatus);
    if (relayOn) void relayRef.current.start(creds);
    else relayRef.current.stop();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [relayOn, creds]);

  /* ---- keyboard shortcuts ---- */
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement;
      if (target.tagName === "INPUT" || target.tagName === "TEXTAREA" || target.tagName === "SELECT") return;
      if (e.code === "Space") { e.preventDefault(); togglePlay(); }
      else if (e.key === "r" || e.key === "R") { void toggleRecord(); }
      else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "s") {
        e.preventDefault();
        void saveProject(uid("proj"), projectRef.current).then(async () => {
          setSaved(await listProjects()); notify("保存しました");
        });
      }
      else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "z") { e.preventDefault(); undo(); }
      else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "y") { e.preventDefault(); redo(); }
      else if (e.key === "Delete" && selectedLane) deleteLane(selectedLane);
      else if (e.key === "Home") { stopPlayback(); setPlayhead(0); }
      else if (e.key === "?") setHelp((h) => !h);
      else if (e.key === "Escape") { setHelp(false); setPitchLaneId(null); setUtaiteOpen(false); }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  });

  /* ---- takes ---- */
  const adoptTake = (lane: Lane, takeId: string) => {
    const take = lane.takes.find((t) => t.id === takeId); if (!take) return;
    const clip = clipFromChannels(lane.name, take.channels, take.sampleRate, laneClip(lane)?.startTime ?? 0);
    patchLane({ ...lane, clips: [clip] }, "テイク採用");
    notify(`「${take.name}」を採用しました`);
  };
  const compTake = (lane: Lane, takeId: string) => {
    const take = lane.takes.find((t) => t.id === takeId);
    const clip = laneClip(lane);
    if (!take || !clip || !selection) return;
    const spliced = spliceRange(clip.rawChannels, take.channels, clip.sampleRate,
      selection.start - clip.startTime, selection.end - clip.startTime);
    patchLane({ ...lane, clips: [clipFromChannels(clip.name, spliced, clip.sampleRate, clip.startTime)] }, "コンピング");
    notify(`${fmtTime(selection.start)}〜${fmtTime(selection.end)}を「${take.name}」へ差し替えました`);
  };

  const pitchLane = project.tracks.find((t) => t.id === pitchLaneId) ?? null;
  const meterPct = Math.max(0, Math.min(100, ((meter.db + 60) / 60) * 100));

  return (
    <div className="chassis"
      onDragOver={(e) => { e.preventDefault(); setDragOver(true); }}
      onDragLeave={() => setDragOver(false)}
      onDrop={(e) => {
        e.preventDefault(); setDragOver(false);
        const file = e.dataTransfer.files[0];
        if (file) {
          if (file.name.toLowerCase().endsWith(".zip")) {
            void (async () => {
              try {
                const parsed = await parseHandoffZip(new Uint8Array(await file.arrayBuffer()));
                const proj = studioProjectFromHandoff(parsed, ({ track, startTime }) =>
                  clipFromChannels(track.name, track.channels, track.sampleRate, startTime));
                const tracks: Lane[] = proj.tracks.slice(0, MAX_TRACKS).map((t) => ({ ...t, takes: [] }));
                if (tracks.length) tracks[0].armed = true;
                update({ ...proj, tracks }, "受け渡し読み込み");
                notify(`「${parsed.title}」を開きました`);
              } catch (err) { notify(`開けませんでした: ${err instanceof Error ? err.message : err}`); }
            })();
          } else void importAudioFile(file);
        }
      }}>
      {dragOver && <div className="drop-hint">伴奏ファイル / 受け渡しzipをドロップ</div>}

      <header className="topbar">
        <button className="plate" onClick={onPlateClick} title="モデルプレート">
          <div className="model">ut<b>AI</b>te WR-25</div>
          <div className="sub">VOCAL RECORDER{isTauri() ? " · WINDOWS" : " · WEB"}</div>
        </button>
        <input className="proj-name" value={project.name} aria-label="プロジェクト名"
          onChange={(e) => update({ ...project, name: e.target.value })} />
        <div className="bpm-box">
          <span className="silk">BPM</span>
          <input type="number" min={40} max={240} value={project.bpm} aria-label="BPM"
            onChange={(e) => update({ ...project, bpm: Math.max(40, Math.min(240, Number(e.target.value) || 120)) })} />
        </div>
        <span className="spacer" />
        <Key variant="accent-on" className="utaite-entry" onClick={() => setUtaiteOpen(true)}
          title="伴奏を入れて歌って投稿まで">
          歌ってみたを作る
        </Key>
        {([["track", "音の調整"], ["export", "書き出し"], ["project", "プロジェクト"], ["settings", "設定"]] as [PanelTab, string][])
          .map(([tab, label]) => (
            <Key key={tab} variant={panelOpen && panel === tab ? "accent-on" : ""}
              onClick={() => { if (panel === tab) setPanelOpen(!panelOpen); else { setPanel(tab); setPanelOpen(true); } }}>
              {label}
            </Key>
          ))}
        <Key onClick={() => setHelp(true)} title="ヘルプ (?)">?</Key>
      </header>

      <section className="lcd-bezel">
        <span className="screw tl" /><span className="screw tr" />
        <span className="screw bl" /><span className="screw br" />
        <div className="lcd">
          <div className="lcd-top">
            <span className={`rec-led ${recording ? "on" : ""}`} />
            <span className="lcd-time">{fmtTime(playhead)}</span>
            <span className={`lcd-state ${recording ? "rec" : ""}`}>
              {recording ? "● REC" : playing ? "▶ PLAY" : "■ STOP"}
            </span>
            <div className="lcd-meta">
              <span>録音先 <b>{armedLane?.name ?? "なし"}</b></span>
              {recording && <span>音量 <b>{Number.isFinite(meter.db) ? `${meter.db.toFixed(0)}dB` : "-∞"}</b></span>}
              {recording && meter.note && <span>音程 <b>{meter.note}</b></span>}
              <span>長さ <b>{fmtTime(duration)}</b></span>
              {selection && <span>選択 <b>{fmtTime(selection.start)}-{fmtTime(selection.end)}</b></span>}
            </div>
          </div>
          <div className="meter"><div style={{ width: `${recording ? meterPct : 0}%` }} /></div>
          <LcdWave project={project} playhead={playhead} selection={selection}
            selectedLaneId={selectedLane?.id ?? null} accent={theme.panelAccent}
            onSeek={(sec) => { setPlayhead(sec); if (playing) startPlayback(sec); }}
            onSelect={setSelection}
            onTrim={(laneId, startSec, endSec) => {
              const lane = project.tracks.find((t) => t.id === laneId);
              const clip = lane && laneClip(lane);
              if (!lane || !clip) return;
              const offset = Math.max(0, Math.min(startSec, clip.totalDuration - 0.1));
              const dur = Math.max(0.1, Math.min(endSec - offset, clip.totalDuration - offset));
              patchLane({ ...lane, clips: [{ ...clip, offset, duration: dur }] });
            }} />
        </div>
        <div className="lcd-silk"><span>utAIte WR-25</span><span>STEREO VOCAL STUDIO</span></div>
      </section>

      <main className="main">
        <div className="lanes">
          {!project.tracks.some((t) => t.clips.length) && (
            <div className="ok-row">
              <span className="ok-text">はじめての方は、右上の「歌ってみたを作る」からどうぞ。伴奏・歌詞・録音・投稿まで順番に進めます。</span>
              <Key variant="accent-on" onClick={() => setUtaiteOpen(true)}>歌ってみたを作る</Key>
            </div>
          )}
          {project.tracks.map((lane, i) => (
            <LaneRow key={lane.id} lane={lane} index={i}
              selected={selectedLane?.id === lane.id}
              playhead={playhead} duration={duration}
              onSelect={() => setSelectedId(lane.id)}
              onChange={(patch, label) => {
                if (patch.armed) {
                  update({
                    ...project,
                    tracks: project.tracks.map((t) =>
                      t.id === lane.id ? { ...t, ...patch } : { ...t, armed: false }),
                  }, label);
                  setSelectedId(lane.id);
                } else patchLane({ ...lane, ...patch }, label);
              }}
              onDelete={() => deleteLane(lane)}
              onOpenPitch={() => { setSelectedId(lane.id); setPitchLaneId(lane.id); }}
            />
          ))}
          {project.tracks.length < MAX_TRACKS && (
            <Key onClick={addLane}>＋ レーン追加（最大{MAX_TRACKS}本）</Key>
          )}
        </div>

        {panelOpen && (
          <aside className="panel">
            <div className="panel-head">
              <span className="title">
                {{ track: `音の調整 — ${selectedLane?.name ?? ""}`, export: "書き出し", project: "プロジェクト", settings: "設定" }[panel]}
              </span>
              <span style={{ flex: 1 }} />
              <Key small onClick={() => setPanelOpen(false)}>閉じる</Key>
            </div>
            {panel === "track" && (
              <TrackPanel lane={selectedLane} duration={duration} selection={selection}
                onChange={patchLane}
                onAdoptTake={(id) => selectedLane && adoptTake(selectedLane, id)}
                onCompTake={(id) => selectedLane && compTake(selectedLane, id)}
                onDeleteTake={(id) => selectedLane && patchLane(
                  { ...selectedLane, takes: selectedLane.takes.filter((t) => t.id !== id) }, "テイク削除")} />
            )}
            {panel === "export" && (
              <ExportPanel project={project} busy={busy}
                onMasterChange={(patch, label) => update({ ...project, master: { ...project.master, ...patch } }, label)}
                onExport={(kind, opts) => void doExport(kind, opts)}
                onReferenceMatch={() => void referenceMatch()}
                onProfileMaster={(id) => void profileMaster(id)} />
            )}
            {panel === "project" && (
              <ProjectPanel project={project} saved={saved}
                onSave={() => void saveProject(uid("proj"), project).then(async () => {
                  setSaved(await listProjects()); notify("保存しました");
                })}
                onNew={() => { stopPlayback(); update(newProject(), "新規プロジェクト"); setPlayhead(0); setSelection(null); }}
                onOpen={(id) => void loadProject(id).then((rec) => {
                  if (rec) { update(rec.project, "プロジェクトを開く"); setPlayhead(0); notify(`「${rec.name}」を開きました`); }
                })}
                onDeleteSaved={(id) => void deleteProject(id).then(async () => setSaved(await listProjects()))}
                onImportHandoff={() => void importHandoff()}
              />
            )}
            {panel === "settings" && (
              <SettingsPanel theme={theme} onTheme={setTheme} creds={creds}
                relayOn={relayOn} relayStatus={relayStatus}
                onRelayToggle={(on) => { setRelayOn(on); setRelayEnabled(on); }}
                onRegenerate={() => { setCreds(regenerateCredentials()); notify("接続URLを再生成しました（旧URLは無効）"); }}
                notify={notify} />
            )}
          </aside>
        )}
      </main>

      <footer className="transport">
        <Key title="頭出し (Home)" onClick={() => { stopPlayback(); setPlayhead(0); }}>⏮</Key>
        <Key variant="primary" title="再生/一時停止 (Space)" onClick={togglePlay}>
          {playing ? "⏸ 一時停止" : "▶ 再生"}
        </Key>
        <Key title="停止" onClick={() => { stopPlayback(); setPlayhead(0); }}>■ 停止</Key>
        <Key variant={recording ? "rec-on" : "rec"} title="録音 (R)" onClick={() => void toggleRecord()}>
          {recording ? "● 録音停止" : "● 録音"}
        </Key>
        {countBeat > 0 && <span className="countin-num">{countBeat}</span>}
        <Key small variant={countInBeats > 0 ? "accent-on" : ""}
          title="カウントイン拍数" onClick={() => setCountInBeats(countInBeats === 4 ? 2 : countInBeats === 2 ? 0 : 4)}>
          カウント{countInBeats > 0 ? countInBeats : "OFF"}
        </Key>
        <Key small variant={project.loop.enabled ? "accent-on" : ""}
          title="選択範囲をループ（未選択なら全体）"
          onClick={() => update({
            ...project,
            loop: {
              enabled: !project.loop.enabled,
              startTime: selection?.start ?? 0,
              endTime: selection?.end ?? Math.max(duration, 4),
            },
          })}>ループ</Key>
        <Key small variant={loopRec ? "accent-on" : ""} title="ループ録音（周回ごとにテイク保存）"
          onClick={() => setLoopRec(!loopRec)}>ループ録音</Key>
        <Key onClick={autoMix} title="役割別にバランス・EQ・空間系を自動調整">おまかせミックス</Key>
        <Key onClick={() => void pickFile("audio/*,.wav,.mp3,.m4a,.flac,.ogg").then((f) => f && importAudioFile(f))}>
          伴奏取り込み
        </Key>
        <Key onClick={undo} title="元に戻す (Ctrl+Z)">↩ Undo</Key>
        <span className="status-line" role="status">{busy ?? status}</span>
      </footer>

      {utaiteOpen && (
        <UtaitePanel
          project={project}
          state={utaiteState}
          onState={patchUtaite}
          onClose={() => setUtaiteOpen(false)}
          playing={playing}
          recording={recording}
          countBeat={countBeat}
          playhead={playhead}
          duration={duration}
          busy={busy}
          status={status}
          thumbnailUrl={thumbnailUrl}
          onImportAccompaniment={(f) => void importAudioFile(f, true)}
          onLoadDemo={loadDemo}
          onTogglePlay={togglePlay}
          onToggleRecord={() => void utaiteRecord()}
          onFinish={utaiteFinish}
          onUndo={undo}
          onVocalVolume={(db) => {
            const lane = findVocalLane(projectRef.current);
            if (lane) patchLane({ ...lane, volumeDb: db });
          }}
          onAdoptTake={(laneId, takeId) => {
            const lane = projectRef.current.tracks.find((t) => t.id === laneId);
            if (lane) adoptTake(lane, takeId);
          }}
          onExportVideo={() => void utaiteExportVideo()}
          onMakeThumbnail={() => void utaiteMakeThumbnail()}
          onSaveThumbnail={() => void utaiteSaveThumbnail()}
          onSavePostSet={(text) => void utaiteSavePostSet(text)}
          notify={notify}
          onRegisterYoutubePlayer={(ctl) => { youtubeCtlRef.current = ctl; }}
          onYoutubeOffset={utaiteYoutubeOffset}
          onYoutubeEnded={() => { if (recordingRef.current) void finishRecording(); }}
        />
      )}

      {pitchLane && (
        <PitchEditor lane={pitchLane}
          guideLane={project.tracks.find((t) => t.id !== pitchLane.id && laneClip(t)) ?? null}
          playhead={playhead}
          onChange={patchLane}
          onHarmony={(preset, chord) => addHarmony(pitchLane, preset, chord)}
          onClose={() => setPitchLaneId(null)}
          notify={notify} />
      )}

      {help && (
        <div className="overlay" onClick={() => setHelp(false)}>
          <div className="help-card" onClick={(e) => e.stopPropagation()}>
            <h2>utAIte WR-25 操作ガイド</h2>
            <table><tbody>
              <tr><td>Space</td><td>再生 / 一時停止</td></tr>
              <tr><td>R</td><td>録音開始 / 停止（RECアーム中のレーンへ）</td></tr>
              <tr><td>Ctrl+S</td><td>プロジェクト保存</td></tr>
              <tr><td>Ctrl+Z / Ctrl+Y</td><td>Undo / Redo</td></tr>
              <tr><td>Delete</td><td>選択レーン削除（Undo可）</td></tr>
              <tr><td>Home</td><td>頭出し</td></tr>
              <tr><td>Esc</td><td>編集画面・ヘルプを閉じる</td></tr>
              <tr><td>LCDドラッグ</td><td>範囲選択（パンチイン / ループ / コンピング用）</td></tr>
              <tr><td>LCD黄ハンドル</td><td>選択トラックのトリム</td></tr>
              <tr><td>ファイルドロップ</td><td>伴奏取り込み / 受け渡しzip読み込み</td></tr>
              <tr><td>歌ってみたを作る</td><td>簡易3画面（歌う→見た目→投稿）。詳細モードで全調整</td></tr>
            </tbody></table>
            <p className="note" style={{ marginTop: 10 }}>
              録音はカウントイン後に始まります。範囲を選んでから録音するとパンチイン、
              ループ＋ループ録音で周回ごとにテイクが溜まります。テイクの採用・範囲差替は
              トラック調整パネルから。AI連携（MCP）は設定パネルから有効化できます。
            </p>
            <div className="btn-row" style={{ marginTop: 12 }}>
              <Key variant="primary" onClick={() => setHelp(false)}>閉じる</Key>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

/**
 * デモ表示用の抽象モチーフ（#demo&utaite のスクショ確認用。通常利用では使わない）。
 * 特定の人物を描かない: コンデンサーマイク＋ポップガード＋ヘッドホン＋波形リング。
 * 顔・髪・体・肌色は一切なし。基調は黒・グレー・白で、アクセントは録音ランプの赤一点。
 */
function demoCharacterDataUrl(): string {
  const canvas = document.createElement("canvas");
  canvas.width = 480; canvas.height = 720;
  const g = canvas.getContext("2d")!;
  g.clearRect(0, 0, 480, 720);
  const cx = 240, cy = 290;
  // 波形リング（放射状のバー）
  g.lineCap = "round";
  for (let i = 0; i < 48; i++) {
    const a = (i / 48) * Math.PI * 2;
    const len = 16 + 26 * Math.abs(Math.sin(i * 2.7)) * Math.abs(Math.cos(i * 0.9));
    const r0 = 162, r1 = r0 + len;
    g.strokeStyle = i % 4 === 0 ? "#B9B9C2" : "#7C7C86";
    g.lineWidth = 7;
    g.beginPath();
    g.moveTo(cx + Math.cos(a) * r0, cy + Math.sin(a) * r0);
    g.lineTo(cx + Math.cos(a) * r1, cy + Math.sin(a) * r1);
    g.stroke();
  }
  // ヘッドホン（バンド＋イヤーカップ。頭は描かない）
  g.strokeStyle = "#3A3A42"; g.lineWidth = 17;
  g.beginPath(); g.arc(cx, cy, 128, Math.PI * 1.08, Math.PI * 1.92); g.stroke();
  for (const sx of [-1, 1]) {
    const ex = cx + sx * 128;
    g.fillStyle = "#26262C";
    g.beginPath(); g.roundRect(ex - 19, cy - 48, 38, 96, 17); g.fill();
    g.fillStyle = "#55555E";
    g.beginPath(); g.roundRect(ex - 19 + (sx < 0 ? 22 : 4), cy - 34, 12, 68, 6); g.fill();
  }
  // ポップガード（左手前の円形フィルター＋グースネック）
  g.strokeStyle = "#3A3A42"; g.lineWidth = 8;
  g.beginPath(); g.moveTo(150, 560); g.quadraticCurveTo(96, 430, 118, 318); g.stroke();
  g.fillStyle = "rgba(170,170,182,0.20)";
  g.beginPath(); g.arc(126, 252, 64, 0, Math.PI * 2); g.fill();
  g.strokeStyle = "#2E2E35"; g.lineWidth = 10;
  g.beginPath(); g.arc(126, 252, 64, 0, Math.PI * 2); g.stroke();
  g.strokeStyle = "rgba(190,190,200,0.55)"; g.lineWidth = 2;
  for (let d = -48; d <= 48; d += 16) {
    const half = Math.sqrt(64 * 64 - d * d) - 4;
    g.beginPath(); g.moveTo(126 + d, 252 - half); g.lineTo(126 + d, 252 + half); g.stroke();
    g.beginPath(); g.moveTo(126 - half, 252 + d); g.lineTo(126 + half, 252 + d); g.stroke();
  }
  // スタンド（ポール＋丸ベース＋ケーブル）
  g.strokeStyle = "#3A3A42"; g.lineWidth = 13;
  g.beginPath(); g.moveTo(cx, 428); g.lineTo(cx, 646); g.stroke();
  g.fillStyle = "#26262C";
  g.beginPath(); g.ellipse(cx, 656, 96, 15, 0, 0, Math.PI * 2); g.fill();
  g.strokeStyle = "#55555E"; g.lineWidth = 6;
  g.beginPath(); g.moveTo(cx + 18, 430);
  g.quadraticCurveTo(cx + 92, 520, cx + 60, 648); g.stroke();
  // ショックマウント
  g.strokeStyle = "#55555E"; g.lineWidth = 9;
  g.beginPath(); g.ellipse(cx, 372, 62, 22, 0, 0, Math.PI * 2); g.stroke();
  g.lineWidth = 7;
  g.beginPath(); g.moveTo(cx - 58, 362); g.lineTo(cx - 36, 322); g.stroke();
  g.beginPath(); g.moveTo(cx + 58, 362); g.lineTo(cx + 36, 322); g.stroke();
  // コンデンサーマイク本体
  g.fillStyle = "#1F1F24";
  g.beginPath(); g.roundRect(cx - 37, 178, 74, 240, 37); g.fill();
  g.save();
  g.beginPath(); g.roundRect(cx - 37, 178, 74, 240, 37); g.clip();
  g.strokeStyle = "#6E6E78"; g.lineWidth = 3;
  for (let y = 196; y <= 292; y += 12) {
    g.beginPath(); g.moveTo(cx - 37, y); g.lineTo(cx + 37, y); g.stroke();
  }
  for (let x = -24; x <= 24; x += 12) {
    g.beginPath(); g.moveTo(cx + x, 178); g.lineTo(cx + x, 300); g.stroke();
  }
  g.fillStyle = "#33333B"; g.fillRect(cx - 37, 300, 74, 10);
  g.restore();
  g.strokeStyle = "#0E0E11"; g.lineWidth = 4;
  g.beginPath(); g.roundRect(cx - 37, 178, 74, 240, 37); g.stroke();
  // 録音ランプ（アクセント一点）
  g.fillStyle = "#E5484D";
  g.beginPath(); g.arc(cx, 348, 8, 0, Math.PI * 2); g.fill();
  // 音符
  const note = (x: number, y: number, s: number) => {
    g.fillStyle = "#9A9AA3";
    g.beginPath(); g.ellipse(x, y, 15 * s, 11 * s, -0.35, 0, Math.PI * 2); g.fill();
    g.fillRect(x + 12 * s, y - 58 * s, 5 * s, 58 * s);
    g.beginPath();
    g.moveTo(x + 12 * s, y - 58 * s);
    g.quadraticCurveTo(x + 38 * s, y - 48 * s, x + 34 * s, y - 22 * s);
    g.quadraticCurveTo(x + 26 * s, y - 38 * s, x + 12 * s, y - 40 * s);
    g.closePath(); g.fill();
  };
  note(372, 128, 1);
  note(88, 512, 0.8);
  return canvas.toDataURL("image/png");
}
