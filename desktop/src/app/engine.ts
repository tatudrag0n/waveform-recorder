/**
 * Playback / offline-render engine.
 *
 * One graph builder serves live playback (AudioContext) and export
 * (OfflineAudioContext), so what you hear is what you export, including
 * automation curves. Pitch correction (PSOLA), timing warp and cleanup are
 * baked into clip channels before the graph (prepareClipChannels, cached).
 *
 * De-esser note: Web Audio has no sidechain compressor, so the de-esser is
 * approximated with a peaking cut at the sibilance frequency scaled by the
 * amount. It tames harshness but is not a true dynamic de-esser.
 */
import type { AudioClip, AutomationParam, Track } from "../types/studio";
import { analyzePitch } from "../dsp/pitchAnalysis";
import { synthesizePsola } from "../dsp/psola";
import { applyCleanup } from "../dsp/cleanup";
import { hasTimingEdits, warpNoteTiming } from "../dsp/timing";
import { generateReverbIr } from "../dsp/reverbIR";
import { buildWaveshaperCurve } from "../dsp/biquadResponse";
import { applyGainDb, normalizationGainDb } from "../dsp/loudness";
import { automationValueAt, sortPoints } from "../dsp/automation";
import { dbToGain, projectDuration, resampleChannels, SAMPLE_RATE, type AppProject, type Lane } from "./model";

const prepCache = new WeakMap<AudioClip, { key: string; channels: Float32Array[] }>();

export function ensureAnalysis(clip: AudioClip, track: Track) {
  if (!clip.analysis) {
    clip.analysis = analyzePitch(clip.rawChannels, clip.sampleRate, track.pitch.keyRoot, track.pitch.scale, track.pitch.customNotes);
    if (clip.blobs.length === 0) clip.blobs = clip.analysis.blobs.map((b) => ({ ...b }));
  }
  return clip.analysis;
}

/** Cleanup -> PSOLA pitch -> timing warp. Cached per clip+settings hash. */
export function prepareClipChannels(clip: AudioClip, track: Track): Float32Array[] {
  const key = JSON.stringify([
    track.pitch, track.cleanup ?? null,
    clip.blobs.map((b) => [b.startTime, b.endTime, b.targetMidi, b.gainDb, b.timingShiftSec ?? 0, b.timingStretch ?? 1]),
  ]);
  const hit = prepCache.get(clip);
  if (hit && hit.key === key) return hit.channels;
  let channels = clip.rawChannels;
  const needsPitch = track.pitch.enabled && !track.pitch.bypass;
  const needsCleanup = !!track.cleanup?.enabled;
  if (needsCleanup || needsPitch || hasTimingEdits(clip.blobs)) {
    const analysis = ensureAnalysis(clip, track);
    if (needsCleanup && track.cleanup) {
      channels = applyCleanup(channels, clip.sampleRate, track.cleanup, analysis).channels;
    }
    if (needsPitch) {
      channels = synthesizePsola(channels, analysis, clip.blobs, track.pitch, clip.drawnPitch);
    }
    if (hasTimingEdits(clip.blobs)) {
      channels = warpNoteTiming(channels, clip.sampleRate, clip.blobs).channels;
    }
  }
  prepCache.set(clip, { key, channels });
  clip.processedChannels = channels === clip.rawChannels ? null : channels;
  return channels;
}

interface GraphOpts {
  fromSec: number;
  soloOnlyId?: string | null;
  /** Extra tail so reverb/delay ring out in exports. */
  tailSec?: number;
}

function scheduleAutomation(
  param: AudioParam, track: Track, kind: AutomationParam,
  ctxStart: number, fromSec: number, convert: (v: number) => number, fallback: number,
) {
  const pts = track.automation?.[kind];
  if (!pts || pts.length === 0) { param.value = convert(fallback); return; }
  const sorted = sortPoints(pts);
  param.setValueAtTime(convert(automationValueAt(sorted, fromSec, fallback)), ctxStart);
  for (const p of sorted) {
    if (p.time <= fromSec) continue;
    param.linearRampToValueAtTime(convert(p.value), ctxStart + (p.time - fromSec));
  }
}

/** Build the full mix graph. Returns stop() for live contexts. */
export function buildGraph(
  ctx: BaseAudioContext, project: AppProject, destination: AudioNode, opts: GraphOpts,
): { stop: () => void; endTime: number } {
  const fromSec = opts.fromSec;
  const t0 = ctx.currentTime + 0.06;
  const sources: AudioScheduledSourceNode[] = [];
  const dur = projectDuration(project);

  // Master chain: EQ -> glue comp -> volume -> destination.
  const masterIn = ctx.createGain();
  const m = project.master;
  const mLow = ctx.createBiquadFilter(); mLow.type = "lowshelf"; mLow.frequency.value = 120; mLow.gain.value = m.eqLowDb;
  const mMid = ctx.createBiquadFilter(); mMid.type = "peaking"; mMid.frequency.value = 1000; mMid.Q.value = 0.7; mMid.gain.value = m.eqMidDb;
  const mHigh = ctx.createBiquadFilter(); mHigh.type = "highshelf"; mHigh.frequency.value = 8000; mHigh.gain.value = m.eqHighDb;
  const glue = ctx.createDynamicsCompressor();
  glue.threshold.value = m.glueEnabled ? m.glueThreshold : 0;
  glue.ratio.value = m.glueEnabled ? m.glueRatio : 1;
  glue.attack.value = 0.01; glue.release.value = 0.18; glue.knee.value = 12;
  const limiter = ctx.createDynamicsCompressor();
  limiter.threshold.value = m.limiterEnabled ? m.limiterCeilingDb : 0;
  limiter.ratio.value = m.limiterEnabled ? 20 : 1;
  limiter.attack.value = 0.001; limiter.release.value = 0.08; limiter.knee.value = 0;
  const masterVol = ctx.createGain(); masterVol.gain.value = dbToGain(m.volumeDb);
  masterIn.connect(mLow).connect(mMid).connect(mHigh).connect(glue).connect(limiter).connect(masterVol).connect(destination);

  // Space buses.
  const sb = project.spaceBus;
  const reverb = ctx.createConvolver();
  const ir = generateReverbIr(sb.reverbType, sb.reverbDecay, sb.reverbPreDelayMs, sb.reverbDamping, sb.reverbWidth, ctx.sampleRate);
  const irBuf = ctx.createBuffer(2, ir.left.length, ctx.sampleRate);
  irBuf.copyToChannel(ir.left as Float32Array<ArrayBuffer>, 0);
  irBuf.copyToChannel(ir.right as Float32Array<ArrayBuffer>, 1);
  reverb.buffer = irBuf;
  const reverbReturn = ctx.createGain(); reverbReturn.gain.value = dbToGain(sb.reverbReturnDb);
  reverb.connect(reverbReturn).connect(masterIn);

  const delay = ctx.createDelay(2);
  delay.delayTime.value = sb.delayTimeMs / 1000;
  const delayFb = ctx.createGain(); delayFb.gain.value = sb.delayFeedback;
  const delayLp = ctx.createBiquadFilter(); delayLp.type = "lowpass"; delayLp.frequency.value = sb.delayHighCut;
  const delayReturn = ctx.createGain(); delayReturn.gain.value = dbToGain(sb.delayReturnDb);
  delay.connect(delayLp).connect(delayFb).connect(delay);
  delay.connect(delayReturn).connect(masterIn);

  const anySolo = project.tracks.some((t) => t.solo);
  for (const track of project.tracks) {
    const audible = opts.soloOnlyId ? track.id === opts.soloOnlyId
      : !track.mute && (!anySolo || track.solo);
    if (!audible) continue;
    for (const clip of track.clips) {
      const clipEnd = clip.startTime + clip.duration;
      if (clipEnd <= fromSec) continue;
      const channels = resampleChannels(prepareClipChannels(clip, track), clip.sampleRate, ctx.sampleRate);
      const len = channels[0]?.length ?? 0;
      if (len === 0) continue;
      const buf = ctx.createBuffer(Math.min(2, channels.length), len, ctx.sampleRate);
      for (let c = 0; c < buf.numberOfChannels; c++) {
        buf.copyToChannel(channels[Math.min(c, channels.length - 1)] as Float32Array<ArrayBuffer>, c);
      }
      const src = ctx.createBufferSource(); src.buffer = buf;
      sources.push(src);

      const trim = ctx.createGain();
      trim.gain.value = dbToGain(track.trimDb + clip.gainDb) * (track.phaseInvert ? -1 : 1);
      let node: AudioNode = src.connect(trim);

      const fx = track.fx;
      if (fx.eq.enabled) {
        if (fx.eq.hpfEnabled) {
          const hpf = ctx.createBiquadFilter(); hpf.type = "highpass"; hpf.frequency.value = fx.eq.hpfFreq;
          node = node.connect(hpf);
        }
        const low = ctx.createBiquadFilter(); low.type = "lowshelf"; low.frequency.value = fx.eq.lowFreq; low.gain.value = fx.eq.lowGain;
        const mid = ctx.createBiquadFilter(); mid.type = "peaking"; mid.frequency.value = fx.eq.midFreq; mid.Q.value = fx.eq.midQ; mid.gain.value = fx.eq.midGain;
        const high = ctx.createBiquadFilter(); high.type = "highshelf"; high.frequency.value = fx.eq.highFreq; high.gain.value = fx.eq.highGain;
        node = node.connect(low).connect(mid).connect(high);
      }
      if (fx.comp.enabled) {
        const comp = ctx.createDynamicsCompressor();
        comp.threshold.value = fx.comp.threshold; comp.ratio.value = fx.comp.ratio;
        comp.attack.value = fx.comp.attackMs / 1000; comp.release.value = fx.comp.releaseMs / 1000;
        comp.knee.value = fx.comp.knee;
        const makeup = ctx.createGain(); makeup.gain.value = dbToGain(fx.comp.makeupDb);
        node = node.connect(comp).connect(makeup);
        if (fx.comp.deEsserAmount > 0.01) {
          const de = ctx.createBiquadFilter(); de.type = "peaking";
          de.frequency.value = fx.comp.deEsserFreq; de.Q.value = 2.5;
          de.gain.value = -9 * fx.comp.deEsserAmount;
          node = node.connect(de);
        }
      }
      if (fx.sat.enabled && fx.sat.mix > 0.01) {
        const shaper = ctx.createWaveShaper();
        shaper.curve = buildWaveshaperCurve(fx.sat.mode, fx.sat.drive);
        shaper.oversample = "2x";
        const wet = ctx.createGain(); wet.gain.value = fx.sat.mix;
        const dry = ctx.createGain(); dry.gain.value = 1 - fx.sat.mix * 0.7;
        const sum = ctx.createGain();
        node.connect(dry).connect(sum);
        node.connect(shaper).connect(wet).connect(sum);
        node = sum;
      }
      if (fx.mod.enabled && fx.mod.mix > 0.01) {
        // Doubler/chorus: modulated short delay mixed under the dry signal.
        const dly = ctx.createDelay(0.1);
        dly.delayTime.value = fx.mod.mode === "doubler" ? 0.014 : 0.022;
        const lfo = ctx.createOscillator(); lfo.frequency.value = fx.mod.rate;
        const lfoGain = ctx.createGain(); lfoGain.gain.value = 0.004 * fx.mod.depth;
        lfo.connect(lfoGain).connect(dly.delayTime);
        const wet = ctx.createGain(); wet.gain.value = fx.mod.mix * 0.8;
        const sum = ctx.createGain();
        node.connect(sum);
        node.connect(dly).connect(wet).connect(sum);
        lfo.start(t0); sources.push(lfo);
        node = sum;
      }

      const vol = ctx.createGain();
      scheduleAutomation(vol.gain, track, "volumeDb", t0, fromSec, dbToGain, track.volumeDb);
      const pan = ctx.createStereoPanner();
      scheduleAutomation(pan.pan, track, "pan", t0, fromSec, (v) => Math.max(-1, Math.min(1, v)), track.pan);
      node.connect(vol).connect(pan).connect(masterIn);

      const sendR = ctx.createGain();
      scheduleAutomation(sendR.gain, track, "sendReverb", t0, fromSec, (v) => Math.max(0, Math.min(1, v)), track.sendReverb);
      pan.connect(sendR).connect(reverb);
      const sendD = ctx.createGain();
      scheduleAutomation(sendD.gain, track, "sendDelay", t0, fromSec, (v) => Math.max(0, Math.min(1, v)), track.sendDelay);
      pan.connect(sendD).connect(delay);

      const startAt = t0 + Math.max(0, clip.startTime - fromSec);
      const offsetInClip = clip.offset + Math.max(0, fromSec - clip.startTime);
      const playDur = Math.max(0, clip.duration - Math.max(0, fromSec - clip.startTime));
      if (playDur > 0) src.start(startAt, offsetInClip, playDur + 0.05);
    }
  }
  return {
    stop: () => { for (const s of sources) { try { s.stop(); } catch { /* already stopped */ } } },
    endTime: t0 + Math.max(0, dur - fromSec) + (opts.tailSec ?? 0),
  };
}

export interface RenderResult { channels: Float32Array[]; sampleRate: number }

/** Offline mix render. normalizeLufs=null keeps level; ceiling -1 dBTP. */
export async function renderMix(
  project: AppProject,
  opts: { sampleRate?: number; normalizeLufs?: number | null; soloOnlyId?: string | null; tailSec?: number } = {},
): Promise<RenderResult> {
  const sr = opts.sampleRate ?? SAMPLE_RATE;
  const tail = opts.tailSec ?? 1.2;
  const dur = Math.max(0.1, projectDuration(project) + tail);
  const ctx = new OfflineAudioContext(2, Math.ceil(dur * sr), sr);
  buildGraph(ctx, project, ctx.destination, { fromSec: 0, soloOnlyId: opts.soloOnlyId, tailSec: tail });
  const buf = await ctx.startRendering();
  let channels = [new Float32Array(buf.getChannelData(0)), new Float32Array(buf.getChannelData(1))];
  const target = opts.normalizeLufs === undefined ? project.master.targetLufs : opts.normalizeLufs;
  if (target != null && Number.isFinite(target)) {
    const gainDb = normalizationGainDb(channels, sr, target, -1);
    if (gainDb !== 0) channels = applyGainDb(channels, gainDb) as Float32Array<ArrayBuffer>[];
  }
  // Final safety: soft-clip anything still above 0 dBFS.
  for (const ch of channels) {
    for (let i = 0; i < ch.length; i++) {
      if (ch[i] > 0.999) ch[i] = 0.999;
      if (ch[i] < -0.999) ch[i] = -0.999;
    }
  }
  return { channels, sampleRate: sr };
}

export type { Lane };
