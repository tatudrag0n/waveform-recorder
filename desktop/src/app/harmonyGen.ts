/**
 * Harmony/chorus voice generation: clone the source lane, retarget every
 * pitch blob via harmonyTargetMidi (scale- or chord-snapped), and let the
 * PSOLA engine bake it. Detune/delay/formant come from the voice spec.
 */
import type { PitchBlob } from "../types/studio";
import { chorusVoices, harmonyTargetMidi, parseChord, HARMONY_PRESETS, type HarmonyVoiceSpec } from "../dsp/harmony";
import { ensureAnalysis } from "./engine";
import { clipFromChannels, newLane, uid, type Lane } from "./model";

/** Android MCP preset names -> desktop voice specs. */
export function voicesForPreset(preset: string): HarmonyVoiceSpec[] | null {
  switch (preset) {
    case "upper": case "upper3": return HARMONY_PRESETS.upper;
    case "lower": case "lower3": return HARMONY_PRESETS.lower;
    case "upper5": return [{ semitones: 7, label: "+5度", volumeDb: -7, pan: 0.25, formantShift: 0, detuneCents: 0, delayMs: 0 }];
    case "lower5": return [{ semitones: -7, label: "-5度", volumeDb: -7, pan: -0.25, formantShift: 0, detuneCents: 0, delayMs: 0 }];
    case "sandwich": return HARMONY_PRESETS.sandwich;
    case "full": return HARMONY_PRESETS.full;
    case "octave": return HARMONY_PRESETS.octave;
    case "chorus2": return chorusVoices(2);
    case "chorus4": return chorusVoices(4);
    default: return null;
  }
}

export function generateHarmonyLanes(
  source: Lane, preset: string, chordName?: string,
): Lane[] {
  const specs = voicesForPreset(preset);
  const clip = source.clips[0];
  if (!specs || !clip) return [];
  ensureAnalysis(clip, source);
  const chord = chordName ? parseChord(chordName) : null;
  const scale = { keyRoot: source.pitch.keyRoot, scale: source.pitch.scale, customNotes: source.pitch.customNotes };
  return specs.map((spec) => {
    const lane = newLane(`${source.name} ${spec.label}`, "harmony");
    lane.volumeDb = spec.volumeDb;
    lane.pan = spec.pan;
    lane.sendReverb = Math.min(1, source.sendReverb + 0.1);
    lane.pitch = {
      ...source.pitch, enabled: true, bypass: false, correction: 1,
      formantShift: spec.formantShift,
    };
    lane.fx = JSON.parse(JSON.stringify(source.fx));
    const shifted = spec.delayMs > 0
      ? clip.rawChannels.map((ch) => {
          const n = Math.round((spec.delayMs / 1000) * clip.sampleRate);
          const out = new Float32Array(ch.length + n);
          out.set(ch, n);
          return out;
        })
      : clip.rawChannels.map((c) => new Float32Array(c));
    const newClip = clipFromChannels(lane.name, shifted, clip.sampleRate, clip.startTime);
    newClip.offset = clip.offset;
    newClip.duration = clip.duration + spec.delayMs / 1000;
    newClip.analysis = clip.analysis;
    newClip.blobs = clip.blobs.map((b): PitchBlob => ({
      ...b, id: uid("blob"),
      targetMidi: harmonyTargetMidi(b.targetMidi, spec.semitones, scale, chord) + spec.detuneCents / 100,
    }));
    lane.clips = [newClip];
    return lane;
  });
}
