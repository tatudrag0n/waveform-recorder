import { snapMidiToScale } from "./musicTheory";
import type { ScaleType } from "../types/studio";

/**
 * Harmony voice planning: multi-voice generation, chord-tone targeting,
 * and chorus multiplication (detune/delay/formant offsets).
 */

export type ChordQuality = "major" | "minor" | "dom7" | "maj7" | "min7" | "dim" | "aug" | "sus4";

export const CHORD_INTERVALS: Record<ChordQuality, number[]> = {
  major: [0, 4, 7],
  minor: [0, 3, 7],
  dom7: [0, 4, 7, 10],
  maj7: [0, 4, 7, 11],
  min7: [0, 3, 7, 10],
  dim: [0, 3, 6],
  aug: [0, 4, 8],
  sus4: [0, 5, 7],
};

export interface HarmonyVoiceSpec {
  /** Semitone offset before scale/chord snapping. */
  semitones: number;
  label: string;
  volumeDb: number;
  pan: number;
  formantShift: number;
  detuneCents: number;
  delayMs: number;
}

/** Standard voice sets: upper/lower thirds and fifths, octave. */
export const HARMONY_PRESETS: Record<string, HarmonyVoiceSpec[]> = {
  upper: [
    { semitones: 4, label: "+3度", volumeDb: -5.5, pan: 0.25, formantShift: 0, detuneCents: 0, delayMs: 0 },
  ],
  lower: [
    { semitones: -4, label: "-3度", volumeDb: -5.5, pan: -0.25, formantShift: 0, detuneCents: 0, delayMs: 0 },
  ],
  sandwich: [
    { semitones: 4, label: "+3度", volumeDb: -6, pan: 0.3, formantShift: 0, detuneCents: 4, delayMs: 6 },
    { semitones: -4, label: "-3度", volumeDb: -6, pan: -0.3, formantShift: 0, detuneCents: -4, delayMs: 9 },
  ],
  full: [
    { semitones: 4, label: "+3度", volumeDb: -6.5, pan: 0.35, formantShift: 0.5, detuneCents: 5, delayMs: 7 },
    { semitones: 7, label: "+5度", volumeDb: -8, pan: -0.2, formantShift: 0, detuneCents: -6, delayMs: 11 },
    { semitones: -4, label: "-3度", volumeDb: -6.5, pan: -0.35, formantShift: -0.5, detuneCents: -5, delayMs: 9 },
    { semitones: -7, label: "-5度", volumeDb: -8.5, pan: 0.2, formantShift: -1, detuneCents: 6, delayMs: 13 },
  ],
  octave: [
    { semitones: 12, label: "+8度", volumeDb: -9, pan: 0.15, formantShift: 2, detuneCents: 3, delayMs: 5 },
    { semitones: -12, label: "-8度", volumeDb: -9, pan: -0.15, formantShift: -2, detuneCents: -3, delayMs: 8 },
  ],
};

/** Chorus multiplication: N near-unison copies with humanized offsets. */
export function chorusVoices(count: number): HarmonyVoiceSpec[] {
  const n = Math.max(1, Math.min(8, Math.round(count)));
  const voices: HarmonyVoiceSpec[] = [];
  for (let i = 0; i < n; i++) {
    const side = i % 2 === 0 ? 1 : -1;
    const depth = Math.floor(i / 2) + 1;
    voices.push({
      semitones: 0,
      label: `コーラス${i + 1}`,
      volumeDb: -7 - depth,
      pan: side * Math.min(0.8, 0.25 * depth),
      formantShift: side * 0.4 * depth,
      detuneCents: side * (6 + depth * 5),
      delayMs: 8 + depth * 7,
    });
  }
  return voices;
}

/**
 * Target MIDI for one harmony note: shift then snap to scale, or to the
 * nearest chord tone when a chord is specified (direction preserved).
 */
export function harmonyTargetMidi(
  sourceTargetMidi: number,
  semitones: number,
  scale: { keyRoot: number; scale: ScaleType; customNotes?: boolean[] },
  chord?: { root: number; quality: ChordQuality } | null,
): number {
  const shifted = sourceTargetMidi + semitones;
  if (!chord) {
    return snapMidiToScale(shifted, scale.keyRoot, scale.scale, scale.customNotes);
  }
  const tones = new Set(CHORD_INTERVALS[chord.quality].map((i) => (chord.root + i) % 12));
  // Search outward from the shifted note, preferring the shift direction.
  const dir = semitones >= 0 ? 1 : -1;
  for (let d = 0; d <= 6; d++) {
    const candA = Math.round(shifted) + dir * d;
    if (tones.has(((candA % 12) + 12) % 12)) return candA;
    const candB = Math.round(shifted) - dir * d;
    if (tones.has(((candB % 12) + 12) % 12)) return candB;
  }
  return Math.round(shifted);
}

/** Parse "C", "Am", "F#m7", "G7", "Bdim" etc. Returns null when unknown. */
export function parseChord(name: string): { root: number; quality: ChordQuality } | null {
  const m = name.trim().match(/^([A-G])([#b]?)(maj7|min7|m7|dim|aug|sus4|maj|min|m|7)?$/);
  if (!m) return null;
  const base: Record<string, number> = { C: 0, D: 2, E: 4, F: 5, G: 7, A: 9, B: 11 };
  let root = base[m[1]];
  if (m[2] === "#") root += 1;
  if (m[2] === "b") root -= 1;
  root = ((root % 12) + 12) % 12;
  const q = m[3] ?? "";
  const quality: ChordQuality =
    q === "m" || q === "min" ? "minor"
    : q === "m7" || q === "min7" ? "min7"
    : q === "maj7" ? "maj7"
    : q === "7" ? "dom7"
    : q === "dim" ? "dim"
    : q === "aug" ? "aug"
    : q === "sus4" ? "sus4"
    : "major";
  return { root, quality };
}
