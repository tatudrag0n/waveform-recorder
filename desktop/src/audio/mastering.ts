import type { MasterSettings } from "../types/studio";
import { integratedLufs, truePeak } from "../dsp/loudness";

/**
 * AI mastering / reference matching (auto-mix extension):
 * analyze a reference (or a target profile) for band balance + loudness,
 * then derive master EQ / glue / volume settings that move the mix
 * toward it. Pure analysis; the store applies the returned settings.
 */

export interface BandProfile {
  lowDb: number;
  midDb: number;
  highDb: number;
  lufs: number;
  truePeakDb: number;
  crestDb: number;
}

function bandEnergyDb(channels: Float32Array[], sampleRate: number): [number, number, number] {
  // One-pole crossover approximations: low <250Hz, mid 250-4k, high >4k.
  const alpha = (freq: number) => 1 - Math.exp((-2 * Math.PI * freq) / sampleRate);
  const aLow = alpha(250);
  const aHigh = alpha(4000);
  let low = 0, mid = 0, high = 0, count = 0;
  for (const ch of channels) {
    let lpLow = 0;
    let lpHigh = 0;
    for (let i = 0; i < ch.length; i++) {
      const x = ch[i];
      lpLow += aLow * (x - lpLow);
      lpHigh += aHigh * (x - lpHigh);
      const lo = lpLow;
      const hi = x - lpHigh;
      const mi = lpHigh - lpLow;
      low += lo * lo;
      mid += mi * mi;
      high += hi * hi;
      count++;
    }
  }
  const toDb = (e: number) => (e > 0 && count > 0 ? 10 * Math.log10(e / count) : -120);
  return [toDb(low), toDb(mid), toDb(high)];
}

export function analyzeProfile(channels: Float32Array[], sampleRate: number): BandProfile {
  const [lowDb, midDb, highDb] = bandEnergyDb(channels, sampleRate);
  const lufs = integratedLufs(channels, sampleRate);
  const tp = truePeak(channels);
  const truePeakDb = tp > 0 ? 20 * Math.log10(tp) : -Infinity;
  return {
    lowDb,
    midDb,
    highDb,
    lufs,
    truePeakDb,
    crestDb: Number.isFinite(lufs) ? truePeakDb - lufs : 0,
  };
}

export interface MasteringPlan {
  master: MasterSettings;
  summary: string;
  reference: BandProfile;
  mix: BandProfile;
}

/**
 * Derive master settings moving `mix` toward `reference` band balance and
 * loudness. EQ moves are damped (strength) and clamped to the master EQ
 * range; volume aims at the reference LUFS (or targetLufs) under a -1dBTP
 * ceiling estimate.
 */
export function planReferenceMastering(
  mixChannels: Float32Array[],
  referenceChannels: Float32Array[],
  sampleRate: number,
  current: MasterSettings,
  options: { strength?: number; targetLufs?: number } = {},
): MasteringPlan {
  const strength = Math.max(0, Math.min(1, options.strength ?? 0.7));
  const mix = analyzeProfile(mixChannels, sampleRate);
  const reference = analyzeProfile(referenceChannels, sampleRate);

  // Band balance relative to mid, so overall level differences don't skew EQ.
  const rel = (p: BandProfile) => ({
    low: p.lowDb - p.midDb,
    high: p.highDb - p.midDb,
  });
  const mixRel = rel(mix);
  const refRel = rel(reference);
  const clampEq = (v: number) => Math.max(-6, Math.min(6, v));
  const eqLowDb = clampEq(current.eqLowDb + (refRel.low - mixRel.low) * strength);
  const eqHighDb = clampEq(current.eqHighDb + (refRel.high - mixRel.high) * strength);
  const eqMidDb = clampEq(current.eqMidDb);

  const targetLufs = options.targetLufs ?? (Number.isFinite(reference.lufs) ? reference.lufs : -9);
  const wantedGain = Number.isFinite(mix.lufs) ? targetLufs - mix.lufs : 0;
  const ceilingGain = -1 - mix.truePeakDb;
  const volumeDb = Math.max(
    -24,
    Math.min(6, current.volumeDb + Math.min(wantedGain, ceilingGain) * strength),
  );

  // Glue: denser reference (lower crest) -> a bit more glue compression.
  const crestDelta = mix.crestDb - reference.crestDb;
  const glueThreshold = Math.max(
    -24,
    Math.min(-6, current.glueThreshold - Math.max(0, crestDelta) * 0.5 * strength),
  );

  const master: MasterSettings = {
    ...current,
    eqLowDb,
    eqMidDb,
    eqHighDb,
    volumeDb,
    glueEnabled: true,
    glueThreshold,
    glueRatio: Math.max(current.glueRatio, 2),
    limiterEnabled: true,
    limiterCeilingDb: Math.min(current.limiterCeilingDb, -1),
    targetLufs,
  };
  const fmt = (v: number) => (Number.isFinite(v) ? v.toFixed(1) : "-inf");
  return {
    master,
    reference,
    mix,
    summary:
      `リファレンス ${fmt(reference.lufs)} LUFS / mix ${fmt(mix.lufs)} LUFS、` +
      `EQ low ${eqLowDb.toFixed(1)}dB high ${eqHighDb.toFixed(1)}dB、` +
      `目標 ${fmt(targetLufs)} LUFS`,
  };
}

/** Built-in target profiles when no reference file is given. */
export const MASTERING_PROFILES: Record<string, { lufs: number; lowRel: number; highRel: number; label: string }> = {
  streaming: { lufs: -14, lowRel: -2, highRel: -6, label: "配信 (-14 LUFS)" },
  loud: { lufs: -8.5, lowRel: -1, highRel: -4, label: "歌ってみた投稿 (-8.5 LUFS)" },
  natural: { lufs: -16, lowRel: -3, highRel: -8, label: "ナチュラル (-16 LUFS)" },
};

export function planProfileMastering(
  mixChannels: Float32Array[],
  sampleRate: number,
  current: MasterSettings,
  profileId: string,
  strength = 0.7,
): MasteringPlan {
  const profile = MASTERING_PROFILES[profileId] ?? MASTERING_PROFILES.loud;
  const mix = analyzeProfile(mixChannels, sampleRate);
  const reference: BandProfile = {
    lowDb: mix.midDb + profile.lowRel,
    midDb: mix.midDb,
    highDb: mix.midDb + profile.highRel,
    lufs: profile.lufs,
    truePeakDb: -1,
    crestDb: profile.lufs + 9,
  };
  // Reuse the reference planner with a synthetic reference profile by
  // temporarily treating mix channels as both and overriding via target.
  const plan = planReferenceMastering(mixChannels, mixChannels, sampleRate, current, {
    strength,
    targetLufs: profile.lufs,
  });
  const mixRelLow = mix.lowDb - mix.midDb;
  const mixRelHigh = mix.highDb - mix.midDb;
  const clampEq = (v: number) => Math.max(-6, Math.min(6, v));
  plan.master.eqLowDb = clampEq(current.eqLowDb + (profile.lowRel - mixRelLow) * strength);
  plan.master.eqHighDb = clampEq(current.eqHighDb + (profile.highRel - mixRelHigh) * strength);
  plan.reference = reference;
  plan.summary = `${profile.label}: mix ${Number.isFinite(mix.lufs) ? mix.lufs.toFixed(1) : "-inf"} LUFS → 目標 ${profile.lufs} LUFS`;
  return plan;
}
