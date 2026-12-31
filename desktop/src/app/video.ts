/**
 * Video export: Canvas + MediaRecorder (realtime capture of an offline-
 * rendered mix played through a MediaStreamDestination).
 * Output is WebM (VP9/VP8+Opus) in Chromium/WebView2. MP4 depends on the
 * platform encoder (Safari / some WebViews expose video/mp4); we probe
 * MediaRecorder.isTypeSupported and prefer mp4 when available.
 * Realtime means a 3-minute song takes 3 minutes; documented in notes.
 */
import { renderMix } from "./engine";
import { computeMinMaxPeaks } from "../dsp/pitchAnalysis";
import type { AppProject } from "./model";

export type VideoStyle = "waveform" | "tracks";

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

export async function renderVideo(
  project: AppProject,
  opts: { style?: VideoStyle; aspect?: "9:16" | "16:9" | "1:1"; onProgress?: (ratio: number) => void } = {},
): Promise<{ bytes: Uint8Array; mime: string; ext: string }> {
  const style = opts.style ?? "waveform";
  const aspect = opts.aspect ?? "9:16";
  const [w, h] = aspect === "9:16" ? [720, 1280] : aspect === "16:9" ? [1280, 720] : [960, 960];
  const mix = await renderMix(project, { tailSec: 0.3 });
  const dur = mix.channels[0].length / mix.sampleRate;
  const peaks = computeMinMaxPeaks(mix.channels, 720);
  const trackPeaks = project.tracks.map((t) =>
    t.clips[0] ? computeMinMaxPeaks(t.clips[0].rawChannels, 720) : []);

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

  const draw = (t: number) => {
    g.fillStyle = "#141417"; g.fillRect(0, 0, w, h);
    g.fillStyle = "#F2F2F5";
    g.font = `600 ${Math.round(w * 0.045)}px sans-serif`;
    g.fillText(project.name, w * 0.06, h * 0.09);
    g.fillStyle = "#A78BFA";
    g.font = `${Math.round(w * 0.028)}px sans-serif`;
    g.fillText("utAIte WR-25", w * 0.06, h * 0.09 + w * 0.05);
    const ratio = Math.min(1, t / dur);
    if (style === "waveform") {
      const midY = h * 0.55, amp = h * 0.22, bw = w / (peaks.length / 2);
      for (let i = 0; i < peaks.length / 2; i++) {
        const played = i / (peaks.length / 2) <= ratio;
        g.fillStyle = played ? "#A78BFA" : "#4A4A52";
        const v = Math.max(0.02, Math.abs(peaks[i * 2 + 1]));
        g.fillRect(i * bw, midY - v * amp, Math.max(1, bw - 1), v * amp * 2);
      }
    } else {
      const lanes = Math.max(1, trackPeaks.length);
      trackPeaks.forEach((pk, li) => {
        const laneH = (h * 0.6) / lanes;
        const midY = h * 0.25 + laneH * (li + 0.5);
        g.fillStyle = "#A3A3AB"; g.font = `${Math.round(w * 0.026)}px sans-serif`;
        g.fillText(project.tracks[li]?.name ?? "", w * 0.06, midY - laneH * 0.32);
        if (!pk.length) return;
        const bw = (w * 0.88) / (pk.length / 2);
        for (let i = 0; i < pk.length / 2; i++) {
          g.fillStyle = i / (pk.length / 2) <= ratio ? "#A78BFA" : "#4A4A52";
          const v = Math.max(0.02, Math.abs(pk[i * 2 + 1]));
          g.fillRect(w * 0.06 + i * bw, midY - v * laneH * 0.4, Math.max(1, bw - 1), v * laneH * 0.8);
        }
      });
    }
    g.fillStyle = "#F2F2F5";
    g.font = `${Math.round(w * 0.03)}px monospace`;
    const mm = Math.floor(t / 60), ss = Math.floor(t % 60);
    g.fillText(`${mm}:${String(ss).padStart(2, "0")}`, w * 0.06, h * 0.93);
  };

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
