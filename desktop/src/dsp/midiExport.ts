import type { PitchBlob } from "../types/studio";

/**
 * Audio-to-MIDI: write detected/corrected note blobs as a Standard MIDI
 * File (format 0, one track). Velocity follows note energy.
 */

function varLen(value: number): number[] {
  const bytes = [value & 0x7f];
  let v = value >> 7;
  while (v > 0) {
    bytes.unshift((v & 0x7f) | 0x80);
    v >>= 7;
  }
  return bytes;
}

export interface MidiNote {
  startSec: number;
  endSec: number;
  midi: number;
  velocity: number;
}

export function blobsToMidiNotes(blobs: PitchBlob[], clipStartSec = 0): MidiNote[] {
  return blobs
    .filter((b) => b.endTime > b.startTime)
    .map((b) => ({
      startSec: clipStartSec + b.startTime + (b.timingShiftSec ?? 0),
      endSec:
        clipStartSec +
        b.startTime +
        (b.timingShiftSec ?? 0) +
        (b.endTime - b.startTime) * (b.timingStretch ?? 1),
      midi: Math.max(0, Math.min(127, Math.round(b.targetMidi))),
      velocity: Math.max(
        30,
        Math.min(127, Math.round(70 + (b.meanEnergy ?? 0) * 120 + b.gainDb * 2)),
      ),
    }))
    .sort((a, b) => a.startSec - b.startSec);
}

export function encodeMidiFile(notes: MidiNote[], bpm = 120, trackName = "HanautAI"): Uint8Array {
  const ticksPerQuarter = 480;
  const secToTicks = (sec: number) => Math.round((sec * bpm * ticksPerQuarter) / 60);
  type Event = { tick: number; bytes: number[] };
  const events: Event[] = [];

  const nameBytes = [...new TextEncoder().encode(trackName)];
  events.push({ tick: 0, bytes: [0xff, 0x03, ...varLen(nameBytes.length), ...nameBytes] });
  const usPerQuarter = Math.round(60_000_000 / Math.max(20, bpm));
  events.push({
    tick: 0,
    bytes: [0xff, 0x51, 0x03, (usPerQuarter >> 16) & 0xff, (usPerQuarter >> 8) & 0xff, usPerQuarter & 0xff],
  });

  for (const note of notes) {
    const onTick = Math.max(0, secToTicks(note.startSec));
    const offTick = Math.max(onTick + 1, secToTicks(note.endSec));
    events.push({ tick: onTick, bytes: [0x90, note.midi, note.velocity] });
    events.push({ tick: offTick, bytes: [0x80, note.midi, 0] });
  }
  events.sort((a, b) => a.tick - b.tick || (a.bytes[0] & 0xf0) - (b.bytes[0] & 0xf0));

  const trackData: number[] = [];
  let lastTick = 0;
  for (const ev of events) {
    trackData.push(...varLen(Math.max(0, ev.tick - lastTick)), ...ev.bytes);
    lastTick = ev.tick;
  }
  trackData.push(0x00, 0xff, 0x2f, 0x00);

  const header = [
    0x4d, 0x54, 0x68, 0x64, // MThd
    0, 0, 0, 6,
    0, 0, // format 0
    0, 1, // one track
    (ticksPerQuarter >> 8) & 0xff, ticksPerQuarter & 0xff,
    0x4d, 0x54, 0x72, 0x6b, // MTrk
    (trackData.length >> 24) & 0xff,
    (trackData.length >> 16) & 0xff,
    (trackData.length >> 8) & 0xff,
    trackData.length & 0xff,
  ];
  return new Uint8Array([...header, ...trackData]);
}
