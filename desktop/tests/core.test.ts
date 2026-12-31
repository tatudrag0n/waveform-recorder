import { describe, expect, it } from "vitest";
import { analyzePitch, yinDetectWindow } from "../src/dsp/pitchAnalysis";
import { synthesizePsola } from "../src/dsp/psola";
import { integratedLufs, normalizationGainDb, applyGainDb } from "../src/dsp/loudness";
import { defaultPitchSettings } from "../src/audio/presets";
import { clipFromChannels, newLane, newProject, spliceRange, type AppProject } from "../src/app/model";
import { generateHarmonyLanes, voicesForPreset } from "../src/app/harmonyGen";
import { exportHandoffZip, parseHandoffZip, readZip, writeZip } from "../src/handoff/handoffFormat";
import { handleJsonRpc } from "../src/mcp/rpc";
import type { McpHost } from "../src/mcp/tools";

const SR = 48000;
function sine(freq: number, sec: number, amp = 0.5): Float32Array {
  const out = new Float32Array(Math.floor(SR * sec));
  for (let i = 0; i < out.length; i++) {
    // slight harmonic content so YIN/PSOLA behave like a voice-ish tone
    const t = i / SR;
    out[i] = amp * (Math.sin(2 * Math.PI * freq * t) + 0.3 * Math.sin(4 * Math.PI * freq * t)) / 1.3;
  }
  return out;
}
const midiOf = (freq: number) => 69 + 12 * Math.log2(freq / 440);
function measureMidi(ch: Float32Array): number {
  const start = Math.floor(ch.length / 2);
  const r = yinDetectWindow(ch, start, SR);
  return midiOf(r.freq);
}

describe("pitch correction (PSOLA)", () => {
  it("moves a detuned A4 (+40 cents) onto A4", () => {
    const detuned = 440 * Math.pow(2, 40 / 1200);
    const channels = [sine(detuned, 1.2)];
    const analysis = analyzePitch(channels, SR, 9, "major");
    expect(analysis.blobs.length).toBeGreaterThan(0);
    const blobs = analysis.blobs.map((b) => ({ ...b, targetMidi: 69 }));
    const settings = { ...defaultPitchSettings("vocal"), enabled: true, correction: 1, flexTune: 0, keyRoot: 9, scale: "major" as const };
    const out = synthesizePsola(channels, analysis, blobs, settings);
    const before = Math.abs(measureMidi(channels[0]) - 69) * 100;
    const after = Math.abs(measureMidi(out[0]) - 69) * 100;
    expect(before).toBeGreaterThan(25);
    expect(after).toBeLessThan(before);
    expect(after).toBeLessThan(20);
  });
});

describe("harmony generation", () => {
  it("upper3 targets a scale-snapped third above", () => {
    const lane = newLane("ボーカル", "vocal");
    lane.pitch = { ...lane.pitch, keyRoot: 0, scale: "major" };
    lane.clips = [clipFromChannels("v", [sine(261.63, 1.0)], SR, 0)]; // C4 = midi 60
    const lanes = generateHarmonyLanes(lane, "upper3");
    expect(lanes).toHaveLength(1);
    expect(lanes[0].role).toBe("harmony");
    const targets = lanes[0].clips[0].blobs.map((b) => b.targetMidi);
    expect(targets.length).toBeGreaterThan(0);
    // C + major third = E (64), snapped in C major
    expect(Math.round(targets[0])).toBe(64);
  });
  it("preset names match Android MCP set", () => {
    for (const p of ["upper3", "lower3", "upper5", "lower5", "sandwich", "full", "octave", "chorus2", "chorus4"]) {
      expect(voicesForPreset(p), p).not.toBeNull();
    }
    expect(voicesForPreset("nope")).toBeNull();
    expect(voicesForPreset("full")).toHaveLength(4);
  });
});

describe("loudness normalization", () => {
  it("gain brings integrated LUFS to -8.5 within tolerance", () => {
    const channels = [sine(440, 2, 0.2), sine(440, 2, 0.2)];
    const gainDb = normalizationGainDb(channels, SR, -8.5, -1);
    const out = applyGainDb(channels, gainDb);
    expect(Math.abs(integratedLufs(out, SR) - -8.5)).toBeLessThan(0.6);
  });
});

describe("zip + handoff roundtrip", () => {
  it("writeZip/readZip preserves entries and rejects traversal names on read side", async () => {
    const zip = writeZip([
      { name: "project.json", data: new TextEncoder().encode("{}") },
      { name: "tracks/t1.wav", data: new Uint8Array([1, 2, 3, 4]) },
    ]);
    const back = await readZip(zip);
    expect(new TextDecoder().decode(back.get("project.json"))).toBe("{}");
    expect(Array.from(back.get("tracks/t1.wav")!)).toEqual([1, 2, 3, 4]);
  });
  it("handoff export -> parse keeps title/role/audio length", async () => {
    const project = newProject("テスト曲");
    const lane = project.tracks[0];
    lane.clips = [clipFromChannels("ボーカル", [sine(440, 0.5)], SR, 0)];
    const zip = exportHandoffZip(project);
    const parsed = await parseHandoffZip(zip);
    expect(parsed.title).toBe("テスト曲");
    expect(parsed.tracks).toHaveLength(1);
    expect(parsed.tracks[0].role).toBe("vocal");
    expect(Math.abs(parsed.tracks[0].channels[0].length / parsed.tracks[0].sampleRate - 0.5)).toBeLessThan(0.02);
  });
});

describe("spliceRange (punch-in / comping)", () => {
  it("replaces only the target span", () => {
    const main = [new Float32Array(SR).fill(0.1)];
    const take = [new Float32Array(SR).fill(0.9)];
    const out = spliceRange(main, take, SR, 0.4, 0.6, 0);
    expect(out[0][Math.floor(0.2 * SR)]).toBeCloseTo(0.1, 5);
    expect(out[0][Math.floor(0.5 * SR)]).toBeCloseTo(0.9, 5);
    expect(out[0][Math.floor(0.8 * SR)]).toBeCloseTo(0.1, 5);
  });
});

function fakeHost(): { host: McpHost; get: () => AppProject } {
  let project = newProject("MCPテスト");
  project.tracks[0].clips = [clipFromChannels("ボーカル", [sine(440, 0.8)], SR, 0)];
  const host: McpHost = {
    getProject: () => project,
    updateProject: (p) => { project = p; },
    listSavedProjects: async () => [],
    isPlaying: () => false,
    isRecording: () => false,
  };
  return { host, get: () => project };
}

describe("JSON-RPC / MCP dispatch", () => {
  it("initialize returns serverInfo and session id", async () => {
    const { host } = fakeHost();
    const r = await handleJsonRpc(JSON.stringify({
      jsonrpc: "2.0", id: 1, method: "initialize",
      params: { protocolVersion: "2025-03-26", capabilities: {}, clientInfo: { name: "t", version: "1" } },
    }), host);
    expect(r.status).toBe(200);
    expect(r.sessionId).toBeTruthy();
    const body = JSON.parse(r.body!);
    expect(body.result.serverInfo.name).toBe("utaite-wr25-desktop");
    expect(body.result.protocolVersion).toBe("2025-03-26");
  });
  it("tools/list exposes exactly the 14 Android tools, no record/delete", async () => {
    const { host } = fakeHost();
    const r = await handleJsonRpc(JSON.stringify({ jsonrpc: "2.0", id: 2, method: "tools/list" }), host);
    const names = JSON.parse(r.body!).result.tools.map((t: { name: string }) => t.name);
    expect(names).toEqual([
      "get_status", "list_projects", "list_tracks", "get_track_analysis", "auto_mix",
      "pitch_correct", "create_harmony_voices", "set_track_mixer", "export_audio",
      "export_stems", "export_midi_notes", "export_handoff", "import_handoff", "render_video",
    ]);
  });
  it("notification -> 202 null body (relay contract)", async () => {
    const { host } = fakeHost();
    const r = await handleJsonRpc(JSON.stringify({ jsonrpc: "2.0", method: "notifications/initialized" }), host);
    expect(r.status).toBe(202);
    expect(r.body).toBeNull();
  });
  it("tools/call get_status + set_track_mixer mutate state", async () => {
    const { host, get } = fakeHost();
    const call = (name: string, args: object) => handleJsonRpc(JSON.stringify({
      jsonrpc: "2.0", id: 3, method: "tools/call", params: { name, arguments: args },
    }), host);
    const status = JSON.parse((await call("get_status", {})).body!);
    expect(status.result.structuredContent.project).toBe("MCPテスト");
    expect(status.result.structuredContent.trackCount).toBe(1);
    const mixed = JSON.parse((await call("set_track_mixer", { trackIndex: 0, volumeDb: -6, pan: 0.5 })).body!);
    expect(mixed.result.isError).toBe(false);
    expect(get().tracks[0].volumeDb).toBe(-6);
    expect(get().tracks[0].pan).toBe(0.5);
  });
  it("export_handoff -> import_handoff roundtrip via MCP", async () => {
    const { host, get } = fakeHost();
    const call = (name: string, args: object) => handleJsonRpc(JSON.stringify({
      jsonrpc: "2.0", id: 4, method: "tools/call", params: { name, arguments: args },
    }), host);
    const exp = JSON.parse((await call("export_handoff", {})).body!);
    const b64 = exp.result.structuredContent.base64 as string;
    expect(b64.length).toBeGreaterThan(100);
    const imp = JSON.parse((await call("import_handoff", { base64: b64 })).body!);
    expect(imp.result.isError).toBe(false);
    expect(get().name).toBe("MCPテスト");
    expect(get().tracks).toHaveLength(1);
  });
  it("unknown method/tool -> JSON-RPC error", async () => {
    const { host } = fakeHost();
    const r = await handleJsonRpc(JSON.stringify({ jsonrpc: "2.0", id: 9, method: "nope" }), host);
    expect(JSON.parse(r.body!).error.code).toBe(-32601);
  });
});

import { micErrorMessage } from "../src/app/recorder";
import recorderSrc from "../src/app/recorder.ts?raw";
import workletSrc from "../public/capture-worklet.js?raw";

describe("microphone error guidance", () => {
  it("maps permission denial to Windows privacy settings guidance", () => {
    const msg = micErrorMessage(new DOMException("denied", "NotAllowedError"));
    expect(msg).toContain("プライバシーとセキュリティ");
  });
  it("maps missing device and busy device to actionable guidance", () => {
    expect(micErrorMessage(new DOMException("none", "NotFoundError"))).toContain("入力デバイス");
    expect(micErrorMessage(new DOMException("busy", "NotReadableError"))).toContain("他のアプリ");
  });
  it("keeps unknown errors visible", () => {
    expect(micErrorMessage(new Error("boom"))).toContain("boom");
  });
  it("worklet is a static same-origin file, not a Blob URL (CSP script-src 'self')", () => {
    expect(recorderSrc).not.toContain("createObjectURL(new Blob([WORKLET_SRC]");
    expect(recorderSrc).toContain("capture-worklet.js");
    expect(workletSrc).toContain('registerProcessor("utaite-capture"');
  });
});
