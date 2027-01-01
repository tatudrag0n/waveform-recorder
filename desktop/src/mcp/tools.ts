/**
 * MCP tools (same names/semantics as Android v2.12, 14 tools).
 * No record-start and no delete tools, by design.
 *
 * Export tools on desktop: there is no Music/utAIte folder to write into
 * from the WebView, so exports return base64 in the tool result
 * (filename/mime/sizeBytes/base64). Payloads above ~10MB omit base64 and
 * say so — use the app's export panel (Tauri save dialog) for big files.
 * The relay itself caps request bodies at 16MiB.
 */
import { analyzeChannels, buildAutoMixProject } from "../audio/autoMix";
import { ensureAnalysis, renderMix } from "../app/engine";
import { base64ToBytes, bytesToBase64 } from "../app/files";
import { generateHarmonyLanes, voicesForPreset } from "../app/harmonyGen";
import { laneClip, MAX_TRACKS, projectDuration, type AppProject, type Lane } from "../app/model";
import { renderVideo } from "../app/video";
import { integratedLufs, truePeak } from "../dsp/loudness";
import { blobsToMidiNotes, encodeMidiFile } from "../dsp/midiExport";
import { encodeMp3 } from "../dsp/mp3Export";
import { detectKeyAndScale, NOTE_NAMES, snapMidiToScale } from "../dsp/musicTheory";
import { encodeWav } from "../dsp/wavExport";
import { exportHandoffZip, parseHandoffZip, studioProjectFromHandoff, writeZip } from "../handoff/handoffFormat";
import { clipFromChannels } from "../app/model";
import type { TrackRole } from "../types/studio";

export interface McpHost {
  getProject(): AppProject;
  updateProject(p: AppProject, label: string): void;
  listSavedProjects(): Promise<{ id: string; name: string; updatedAt: number }[]>;
  isPlaying(): boolean;
  isRecording(): boolean;
}

export interface ToolDef {
  name: string;
  description: string;
  inputSchema: Record<string, unknown>;
  run: (host: McpHost, args: Record<string, unknown>) => Promise<unknown>;
}

const obj = (properties: Record<string, unknown> = {}, required: string[] = []) => ({
  type: "object", properties, required, additionalProperties: false,
});
const MAX_BASE64_BYTES = 10 * 1024 * 1024;

function exportResult(fileName: string, mime: string, bytes: Uint8Array, extra: object = {}) {
  const base: Record<string, unknown> = { fileName, mime, sizeBytes: bytes.length, ...extra };
  if (bytes.length <= MAX_BASE64_BYTES) base.base64 = bytesToBase64(bytes);
  else base.note = "10MBを超えるためbase64を省略しました。アプリの書き出しパネルから保存してください。";
  return base;
}

function findLane(p: AppProject, args: Record<string, unknown>): Lane {
  const id = args.trackId as string | undefined;
  const index = args.trackIndex as number | undefined;
  const lane = id ? p.tracks.find((t) => t.id === id)
    : index != null ? p.tracks[index]
    : p.tracks.find((t) => t.armed) ?? p.tracks[0];
  if (!lane) throw new Error("トラックが見つかりません");
  return lane;
}

const laneSummary = (t: Lane, i: number) => ({
  index: i, id: t.id, name: t.name, role: t.role,
  durationSec: t.clips[0] ? +(t.clips[0].startTime + t.clips[0].duration).toFixed(2) : 0,
  hasAudio: !!t.clips[0], volumeDb: t.volumeDb, pan: t.pan, mute: t.mute, solo: t.solo,
  sendReverb: t.sendReverb, sendDelay: t.sendDelay,
  pitchEnabled: t.pitch.enabled, takes: t.takes.length,
});

export const TOOLS: ToolDef[] = [
  {
    name: "get_status",
    description: "アプリ名・版、現在プロジェクト、トラック数、再生/録音状態、マスター概要",
    inputSchema: obj(),
    run: async (host) => {
      const p = host.getProject();
      return {
        app: "utAIte WR-25 (Windows/Tauri)", version: "0.3.0",
        project: p.name, bpm: p.bpm, trackCount: p.tracks.length,
        durationSec: +projectDuration(p).toFixed(2),
        playing: host.isPlaying(), recording: host.isRecording(),
        master: { targetLufs: p.master.targetLufs, limiter: p.master.limiterEnabled, volumeDb: p.master.volumeDb },
      };
    },
  },
  {
    name: "list_projects",
    description: "保存済みプロジェクト一覧（読み取り専用）",
    inputSchema: obj(),
    run: async (host) => ({ projects: await host.listSavedProjects() }),
  },
  {
    name: "list_tracks",
    description: "現在プロジェクトのトラック一覧（役割・長さ・音量/パン・FX量）",
    inputSchema: obj(),
    run: async (host) => ({ tracks: host.getProject().tracks.map(laneSummary) }),
  },
  {
    name: "get_track_analysis",
    description: "トラック解析（RMS/ピーク、LUFS、音符数、平均ずれセント、キー判定）",
    inputSchema: obj({ trackId: { type: "string" }, trackIndex: { type: "number" } }),
    run: async (host, args) => {
      const p = host.getProject();
      const lane = findLane(p, args);
      const clip = laneClip(lane);
      if (!clip) throw new Error("このトラックには音声がありません");
      const stats = analyzeChannels(clip.rawChannels);
      const analysis = ensureAnalysis(clip, lane);
      const key = detectKeyAndScale(analysis.frames, clip.blobs);
      const cents = clip.blobs.length
        ? clip.blobs.reduce((a, b) => a + (b.rawMidi - Math.round(b.rawMidi)) * 100, 0) / clip.blobs.length
        : 0;
      return {
        track: lane.name, role: lane.role,
        durationSec: +clip.duration.toFixed(2), sampleRate: clip.sampleRate,
        rmsDb: +stats.rmsDb.toFixed(1), peakDb: +stats.peakDb.toFixed(1),
        lufs: +integratedLufs(clip.rawChannels, clip.sampleRate).toFixed(1),
        truePeakDb: +(20 * Math.log10(Math.max(1e-9, truePeak(clip.rawChannels)))).toFixed(1),
        noteCount: clip.blobs.length, meanCentsOffset: +cents.toFixed(1),
        detectedKey: `${NOTE_NAMES[key.keyRoot]} ${key.scale}`, keyConfidence: +key.confidence.toFixed(2),
      };
    },
  },
  {
    name: "auto_mix",
    description: "おまかせミックス（役割別ゲイン/パン/EQ/コンプ/空間系＋マスター）",
    inputSchema: obj(),
    run: async (host) => {
      const result = buildAutoMixProject(host.getProject());
      if (!result) throw new Error("音声のあるトラックがありません");
      const next = result.project as AppProject;
      next.tracks = next.tracks.map((t, i) => ({ ...t, takes: host.getProject().tracks[i]?.takes ?? [] }));
      host.updateProject(next, "おまかせミックス");
      return { applied: true, summary: result.summary ?? "おまかせミックスを適用しました" };
    },
  },
  {
    name: "pitch_correct",
    description: "スケール吸着ピッチ補正（強さ・Flex-Tune指定、原音保持）",
    inputSchema: obj({
      trackId: { type: "string" }, trackIndex: { type: "number" },
      correction: { type: "number", minimum: 0, maximum: 1 },
      flexTune: { type: "number", minimum: 0, maximum: 1 },
      keyRoot: { type: "number", minimum: 0, maximum: 11 },
      scale: { type: "string", enum: ["major", "minor", "harmonicMinor", "majorPentatonic", "minorPentatonic", "hirajoshi", "chromatic"] },
      detectKey: { type: "boolean" },
    }),
    run: async (host, args) => {
      const p = host.getProject();
      const lane = findLane(p, args);
      const clip = laneClip(lane);
      if (!clip) throw new Error("このトラックには音声がありません");
      const analysis = ensureAnalysis(clip, lane);
      if (args.detectKey) {
        const key = detectKeyAndScale(analysis.frames, clip.blobs);
        lane.pitch.keyRoot = key.keyRoot; lane.pitch.scale = key.scale;
      }
      if (typeof args.keyRoot === "number") lane.pitch.keyRoot = Math.round(args.keyRoot) % 12;
      if (typeof args.scale === "string") lane.pitch.scale = args.scale as Lane["pitch"]["scale"];
      lane.pitch.correction = typeof args.correction === "number" ? args.correction : 0.85;
      if (typeof args.flexTune === "number") lane.pitch.flexTune = args.flexTune;
      lane.pitch.enabled = true; lane.pitch.bypass = false;
      for (const b of clip.blobs) {
        b.targetMidi = snapMidiToScale(b.rawMidi, lane.pitch.keyRoot, lane.pitch.scale, lane.pitch.customNotes);
      }
      host.updateProject({ ...p }, "ピッチ補正");
      return {
        track: lane.name, correction: lane.pitch.correction, flexTune: lane.pitch.flexTune ?? 0,
        key: `${NOTE_NAMES[lane.pitch.keyRoot]} ${lane.pitch.scale}`, notes: clip.blobs.length,
      };
    },
  },
  {
    name: "create_harmony_voices",
    description: "ハモリ生成（upper3/lower3/upper5/lower5/sandwich/full/octave/chorus2/chorus4、コード指定可）",
    inputSchema: obj({
      trackId: { type: "string" }, trackIndex: { type: "number" },
      preset: { type: "string", enum: ["upper3", "lower3", "upper5", "lower5", "sandwich", "full", "octave", "chorus2", "chorus4"] },
      chord: { type: "string", description: "例: C, Am, G7" },
    }, ["preset"]),
    run: async (host, args) => {
      const p = host.getProject();
      const lane = findLane(p, args);
      if (!voicesForPreset(String(args.preset))) throw new Error(`未知のプリセット: ${args.preset}`);
      const lanes = generateHarmonyLanes(lane, String(args.preset), args.chord as string | undefined);
      if (lanes.length === 0) throw new Error("音声のあるトラックを選んでください");
      const room = MAX_TRACKS - p.tracks.length;
      if (room <= 0) throw new Error(`トラック上限（${MAX_TRACKS}本）に達しています`);
      const added = lanes.slice(0, room);
      host.updateProject({ ...p, tracks: [...p.tracks, ...added] }, "ハモリ生成");
      return {
        added: added.map((l) => l.name),
        ...(added.length < lanes.length ? { note: `上限のため${lanes.length - added.length}声を省略しました` } : {}),
      };
    },
  },
  {
    name: "set_track_mixer",
    description: "音量/パン/ミュート/ソロ/EQ/FX量/役割の設定",
    inputSchema: obj({
      trackId: { type: "string" }, trackIndex: { type: "number" },
      volumeDb: { type: "number" }, pan: { type: "number", minimum: -1, maximum: 1 },
      mute: { type: "boolean" }, solo: { type: "boolean" },
      sendReverb: { type: "number", minimum: 0, maximum: 1 },
      sendDelay: { type: "number", minimum: 0, maximum: 1 },
      eqLowDb: { type: "number" }, eqMidDb: { type: "number" }, eqHighDb: { type: "number" },
      comp: { type: "number", minimum: 0, maximum: 1 },
      deess: { type: "number", minimum: 0, maximum: 1 },
      saturation: { type: "number", minimum: 0, maximum: 1 },
      doubler: { type: "number", minimum: 0, maximum: 1 },
      role: { type: "string", enum: ["vocal", "harmony", "instrument", "bass", "drums"] },
      name: { type: "string" },
    }),
    run: async (host, args) => {
      const p = host.getProject();
      const lane = findLane(p, args);
      const num = (k: string) => (typeof args[k] === "number" ? (args[k] as number) : undefined);
      if (num("volumeDb") != null) lane.volumeDb = Math.max(-60, Math.min(6, num("volumeDb")!));
      if (num("pan") != null) lane.pan = Math.max(-1, Math.min(1, num("pan")!));
      if (typeof args.mute === "boolean") lane.mute = args.mute;
      if (typeof args.solo === "boolean") lane.solo = args.solo;
      if (num("sendReverb") != null) lane.sendReverb = num("sendReverb")!;
      if (num("sendDelay") != null) lane.sendDelay = num("sendDelay")!;
      if (num("eqLowDb") != null) { lane.fx.eq.enabled = true; lane.fx.eq.lowGain = num("eqLowDb")!; }
      if (num("eqMidDb") != null) { lane.fx.eq.enabled = true; lane.fx.eq.midGain = num("eqMidDb")!; }
      if (num("eqHighDb") != null) { lane.fx.eq.enabled = true; lane.fx.eq.highGain = num("eqHighDb")!; }
      if (num("comp") != null) { lane.fx.comp.enabled = true; lane.fx.comp.ratio = 1 + num("comp")! * 7; lane.fx.comp.threshold = -12 - num("comp")! * 14; }
      if (num("deess") != null) { lane.fx.comp.enabled = true; lane.fx.comp.deEsserAmount = num("deess")!; }
      if (num("saturation") != null) { lane.fx.sat.enabled = true; lane.fx.sat.drive = num("saturation")!; lane.fx.sat.mix = Math.min(1, num("saturation")! + 0.2); }
      if (num("doubler") != null) { lane.fx.mod.enabled = true; lane.fx.mod.mode = "doubler"; lane.fx.mod.mix = num("doubler")!; }
      if (typeof args.role === "string") lane.role = args.role as TrackRole;
      if (typeof args.name === "string" && args.name) lane.name = args.name;
      host.updateProject({ ...p }, "ミキサー設定");
      return laneSummary(lane, p.tracks.indexOf(lane));
    },
  },
  {
    name: "export_audio",
    description: "ミックス書き出し（wav/mp3、正規化LUFS指定可）。base64で返却",
    inputSchema: obj({
      format: { type: "string", enum: ["wav", "mp3"] },
      targetLufs: { type: "number", description: "省略時はプロジェクト設定（既定-8.5）" },
      normalize: { type: "boolean" },
    }),
    run: async (host, args) => {
      const p = host.getProject();
      const normalize = args.normalize !== false;
      const target = normalize ? (typeof args.targetLufs === "number" ? args.targetLufs : p.master.targetLufs) : null;
      const mix = await renderMix(p, { normalizeLufs: target });
      const format = args.format === "mp3" ? "mp3" : "wav";
      const bytes = format === "mp3"
        ? await encodeMp3(mix.channels, mix.sampleRate, 192)
        : new Uint8Array(encodeWav(mix.channels, mix.sampleRate, 16));
      return exportResult(`${p.name}.${format}`, format === "mp3" ? "audio/mpeg" : "audio/wav", bytes, {
        durationSec: +(mix.channels[0].length / mix.sampleRate).toFixed(2),
        lufs: +integratedLufs(mix.channels, mix.sampleRate).toFixed(1),
      });
    },
  },
  {
    name: "export_stems",
    description: "ステム一括書き出し（zip）。base64で返却",
    inputSchema: obj({ normalize: { type: "boolean" } }),
    run: async (host, args) => {
      const p = host.getProject();
      const entries = [];
      for (const lane of p.tracks) {
        if (!laneClip(lane)) continue;
        const mix = await renderMix(p, {
          soloOnlyId: lane.id,
          normalizeLufs: args.normalize ? p.master.targetLufs : null,
        });
        entries.push({
          name: `${lane.name.replace(/[\\/:*?"<>|]/g, "_")}.wav`,
          data: new Uint8Array(encodeWav(mix.channels, mix.sampleRate, 16)),
        });
      }
      if (entries.length === 0) throw new Error("音声のあるトラックがありません");
      return exportResult(`${p.name}-stems.zip`, "application/zip", writeZip(entries), { files: entries.map((e) => e.name) });
    },
  },
  {
    name: "export_midi_notes",
    description: "Audio-to-MIDI。base64で返却",
    inputSchema: obj({ trackId: { type: "string" }, trackIndex: { type: "number" } }),
    run: async (host, args) => {
      const p = host.getProject();
      const lane = findLane(p, args);
      const clip = laneClip(lane);
      if (!clip) throw new Error("このトラックには音声がありません");
      ensureAnalysis(clip, lane);
      const notes = blobsToMidiNotes(clip.blobs, clip.startTime);
      const bytes = encodeMidiFile(notes, p.bpm, lane.name);
      return exportResult(`${lane.name}.mid`, "audio/midi", bytes, { noteCount: notes.length });
    },
  },
  {
    name: "export_handoff",
    description: "HanautAI受け渡しzip書き出し（base64返却）",
    inputSchema: obj(),
    run: async (host) => {
      const p = host.getProject();
      const bytes = exportHandoffZip(p);
      return exportResult(`${p.name}-handoff.zip`, "application/zip", bytes);
    },
  },
  {
    name: "import_handoff",
    description: "受け渡しzip（base64）を現在のプロジェクトとして開く",
    inputSchema: obj({ base64: { type: "string" } }, ["base64"]),
    run: async (host, args) => {
      const parsed = await parseHandoffZip(base64ToBytes(String(args.base64)));
      const project = studioProjectFromHandoff(parsed, ({ track, startTime }) =>
        clipFromChannels(track.name, track.channels, track.sampleRate, startTime));
      const tracks: Lane[] = project.tracks.slice(0, MAX_TRACKS).map((t) => ({ ...t, takes: [] }));
      host.updateProject({ ...project, tracks }, "受け渡し読み込み");
      return {
        title: parsed.title, tracks: tracks.length,
        warnings: parsed.warnings,
        ...(project.tracks.length > MAX_TRACKS ? { note: `${project.tracks.length - MAX_TRACKS}本は上限のため読み込んでいません` } : {}),
      };
    },
  },
  {
    name: "render_video",
    description: "動画書き出し（立ち絵/波形/トラック/カラオケ/歌詞/ジャケット、字幕付き、webm/mp4、実時間）。base64で返却",
    inputSchema: obj({
      style: { type: "string", enum: ["character", "waveform", "tracks", "karaoke", "lyrics", "jacket"] },
      aspect: { type: "string", enum: ["9:16", "16:9", "1:1"] },
    }),
    run: async (host, args) => {
      const p = host.getProject();
      if (projectDuration(p) > 180) throw new Error("MCP経由の動画は3分までです。アプリの書き出しパネルを使ってください");
      const video = await renderVideo(p, {
        style: (args.style as "character" | "waveform" | "tracks" | "karaoke" | "lyrics" | "jacket") ?? "waveform",
        aspect: (args.aspect as "9:16" | "16:9" | "1:1") ?? "9:16",
      });
      return exportResult(`${p.name}.${video.ext}`, video.mime, video.bytes);
    },
  },
];
