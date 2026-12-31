package com.mct.waverec;

import java.util.ArrayList;
import java.util.List;

/**
 * Harmony voice planning, ported from HanautAI src/dsp/harmony.ts:
 * upper/lower sandwich, four voices, octaves, chorus multiplication,
 * and chord-tone targeting. Extends the existing +3rd/+5th generation
 * (PitchEdit.harmony) instead of replacing it.
 */
public final class Harmony {

    private Harmony() {}

    public static final class Voice {
        public int semitones;
        public String label;
        public double volumeDb;
        public double pan;
        public double detuneCents;
        public int delayMs;

        Voice(int semitones, String label, double volumeDb, double pan,
              double detuneCents, int delayMs) {
            this.semitones = semitones;
            this.label = label;
            this.volumeDb = volumeDb;
            this.pan = pan;
            this.detuneCents = detuneCents;
            this.delayMs = delayMs;
        }
    }

    /** Named voice sets. Keys are the dialog ids used by the UI. */
    public static List<Voice> preset(String id) {
        List<Voice> out = new ArrayList<>();
        switch (id == null ? "" : id) {
            case "upper3":
                out.add(new Voice(4, "+3度", -5.5, 0.25, 0, 0));
                break;
            case "lower3":
                out.add(new Voice(-4, "-3度", -5.5, -0.25, 0, 0));
                break;
            case "upper5":
                out.add(new Voice(7, "+5度", -6, -0.18, 0, 0));
                break;
            case "lower5":
                out.add(new Voice(-7, "-5度", -6, 0.18, 0, 0));
                break;
            case "sandwich": // 上下一括
                out.add(new Voice(4, "+3度", -6, 0.3, 4, 6));
                out.add(new Voice(-4, "-3度", -6, -0.3, -4, 9));
                break;
            case "full": // 4声
                out.add(new Voice(4, "+3度", -6.5, 0.35, 5, 7));
                out.add(new Voice(7, "+5度", -8, -0.2, -6, 11));
                out.add(new Voice(-4, "-3度", -6.5, -0.35, -5, 9));
                out.add(new Voice(-7, "-5度", -8.5, 0.2, 6, 13));
                break;
            case "octave":
                out.add(new Voice(12, "+8度", -9, 0.15, 3, 5));
                out.add(new Voice(-12, "-8度", -9, -0.15, -3, 8));
                break;
            default:
                break;
        }
        return out;
    }

    /** Chorus multiplication: N near-unison copies, humanised offsets. */
    public static List<Voice> chorusVoices(int count) {
        int n = Math.max(1, Math.min(8, count));
        List<Voice> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int side = i % 2 == 0 ? 1 : -1;
            int depth = i / 2 + 1;
            out.add(new Voice(0, "コーラス" + (i + 1), -7 - depth,
                    side * Math.min(0.8, 0.25 * depth),
                    side * (6 + depth * 5), 8 + depth * 7));
        }
        return out;
    }

    // ------------------------------------------------------------ chords

    public static final class Chord {
        public int root;          // 0..11
        public String quality;    // major/minor/dom7/maj7/min7/dim/aug/sus4
        public String name;

        public int[] intervals() {
            switch (quality) {
                case "minor": return new int[]{0, 3, 7};
                case "dom7": return new int[]{0, 4, 7, 10};
                case "maj7": return new int[]{0, 4, 7, 11};
                case "min7": return new int[]{0, 3, 7, 10};
                case "dim": return new int[]{0, 3, 6};
                case "aug": return new int[]{0, 4, 8};
                case "sus4": return new int[]{0, 5, 7};
                default: return new int[]{0, 4, 7};
            }
        }

        public boolean isChordTone(int midi) {
            int pc = ((midi % 12) + 12) % 12;
            for (int iv : intervals()) {
                if ((root + iv) % 12 == pc) return true;
            }
            return false;
        }
    }

    /** Parse "C", "Am", "F#m7", "G7", "Bdim" etc. Null when unknown. */
    public static Chord parseChord(String name) {
        if (name == null) return null;
        String s = name.trim();
        if (s.isEmpty()) return null;
        int base;
        switch (Character.toUpperCase(s.charAt(0))) {
            case 'C': base = 0; break;
            case 'D': base = 2; break;
            case 'E': base = 4; break;
            case 'F': base = 5; break;
            case 'G': base = 7; break;
            case 'A': base = 9; break;
            case 'B': base = 11; break;
            default: return null;
        }
        int idx = 1;
        if (idx < s.length() && (s.charAt(idx) == '#' || s.charAt(idx) == 'b')) {
            base += s.charAt(idx) == '#' ? 1 : -1;
            idx++;
        }
        String q = s.substring(idx);
        String quality;
        switch (q) {
            case "": case "maj": quality = "major"; break;
            case "m": case "min": quality = "minor"; break;
            case "m7": case "min7": quality = "min7"; break;
            case "maj7": quality = "maj7"; break;
            case "7": quality = "dom7"; break;
            case "dim": quality = "dim"; break;
            case "aug": quality = "aug"; break;
            case "sus4": quality = "sus4"; break;
            default: return null;
        }
        Chord chord = new Chord();
        chord.root = ((base % 12) + 12) % 12;
        chord.quality = quality;
        chord.name = s;
        return chord;
    }

    /**
     * Target MIDI for one harmony note: shift, then snap to the scale,
     * or to the nearest chord tone when a chord is specified
     * (shift direction preferred).
     */
    public static int targetMidi(double sourceMidi, int semitones,
                                 int keyRoot, MusicTheory.Scale scale,
                                 Chord chord) {
        double shifted = sourceMidi + semitones;
        if (chord == null) {
            return MusicTheory.snapToScale(shifted, keyRoot, scale);
        }
        int dir = semitones >= 0 ? 1 : -1;
        int centre = (int) Math.round(shifted);
        for (int d = 0; d <= 6; d++) {
            int a = centre + dir * d;
            if (chord.isChordTone(a)) return a;
            int b = centre - dir * d;
            if (chord.isChordTone(b)) return b;
        }
        return centre;
    }

    /** Harmony blobs for one voice (detune carried in centsOffset). */
    public static List<PitchEdit.Blob> voiceBlobs(PitchEdit.Analysis a,
                                                  Voice voice, int keyRoot,
                                                  MusicTheory.Scale scale,
                                                  Chord chord) {
        List<PitchEdit.Blob> out = new ArrayList<>();
        if (a == null || voice == null) return out;
        for (PitchEdit.Blob b : a.blobs) {
            PitchEdit.Blob h = b.copy();
            int snapped = MusicTheory.snapToScale(b.rawMidi, keyRoot, scale);
            h.targetMidi = targetMidi(snapped, voice.semitones,
                    keyRoot, scale, chord);
            h.centsOffset = voice.detuneCents;
            out.add(h);
        }
        return out;
    }
}
