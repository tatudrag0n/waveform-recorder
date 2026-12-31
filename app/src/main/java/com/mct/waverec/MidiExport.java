package com.mct.waverec;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Audio-to-MIDI, ported from HanautAI src/dsp/midiExport.ts: detected /
 * corrected note blobs become a Standard MIDI File (format 0, one
 * track). Velocity follows note energy. Pure Java.
 */
public final class MidiExport {

    private MidiExport() {}

    public static final class Note {
        public double startSec;
        public double endSec;
        public int midi;
        public int velocity;
    }

    public static List<Note> blobsToNotes(List<PitchEdit.Blob> blobs,
                                          double clipStartSec) {
        List<Note> out = new ArrayList<>();
        if (blobs == null) return out;
        for (PitchEdit.Blob b : blobs) {
            if (b.endTime <= b.startTime || b.muted) continue;
            Note n = new Note();
            n.startSec = clipStartSec + b.startTime + b.timingShiftSec;
            n.endSec = n.startSec
                    + (b.endTime - b.startTime) * b.timingStretch;
            n.midi = Math.max(0, Math.min(127, b.targetMidi));
            n.velocity = Math.max(30, Math.min(127,
                    (int) Math.round(70 + b.meanEnergy * 120)));
            out.add(n);
        }
        out.sort(Comparator.comparingDouble(n -> n.startSec));
        return out;
    }

    public static byte[] encode(List<Note> notes, double bpm, String trackName) {
        final int ticksPerQuarter = 480;
        double safeBpm = Math.max(20, bpm);
        List<long[]> events = new ArrayList<>(); // tick, packed bytes index
        List<byte[]> payloads = new ArrayList<>();

        byte[] nameBytes = (trackName == null ? "utAIte WR-25" : trackName)
                .getBytes(StandardCharsets.UTF_8);
        addEvent(events, payloads, 0, concat(
                new byte[]{(byte) 0xff, 0x03}, varLen(nameBytes.length), nameBytes));
        long usPerQuarter = Math.round(60_000_000 / safeBpm);
        addEvent(events, payloads, 0, new byte[]{
                (byte) 0xff, 0x51, 0x03,
                (byte) (usPerQuarter >> 16), (byte) (usPerQuarter >> 8),
                (byte) usPerQuarter});

        if (notes != null) {
            for (Note note : notes) {
                long onTick = Math.max(0, secToTicks(note.startSec, safeBpm, ticksPerQuarter));
                long offTick = Math.max(onTick + 1,
                        secToTicks(note.endSec, safeBpm, ticksPerQuarter));
                addEvent(events, payloads, onTick, new byte[]{
                        (byte) 0x90, (byte) note.midi, (byte) note.velocity});
                addEvent(events, payloads, offTick, new byte[]{
                        (byte) 0x80, (byte) note.midi, 0});
            }
        }
        // Sort by tick; note-off before note-on at the same tick.
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) order.add(i);
        order.sort((a, b) -> {
            int byTick = Long.compare(events.get(a)[0], events.get(b)[0]);
            if (byTick != 0) return byTick;
            return Integer.compare(payloads.get(a)[0] & 0xf0,
                    payloads.get(b)[0] & 0xf0);
        });

        ByteArrayOutputStream track = new ByteArrayOutputStream();
        long lastTick = 0;
        for (int idx : order) {
            long tick = events.get(idx)[0];
            writeAll(track, varLen(Math.max(0, tick - lastTick)));
            writeAll(track, payloads.get(idx));
            lastTick = tick;
        }
        writeAll(track, new byte[]{0x00, (byte) 0xff, 0x2f, 0x00});
        byte[] trackData = track.toByteArray();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeAll(out, new byte[]{'M', 'T', 'h', 'd', 0, 0, 0, 6, 0, 0, 0, 1,
                (byte) (ticksPerQuarter >> 8), (byte) ticksPerQuarter,
                'M', 'T', 'r', 'k',
                (byte) (trackData.length >> 24), (byte) (trackData.length >> 16),
                (byte) (trackData.length >> 8), (byte) trackData.length});
        writeAll(out, trackData);
        return out.toByteArray();
    }

    private static long secToTicks(double sec, double bpm, int tpq) {
        return Math.round(sec * bpm * tpq / 60.0);
    }

    private static void addEvent(List<long[]> events, List<byte[]> payloads,
                                 long tick, byte[] payload) {
        events.add(new long[]{tick});
        payloads.add(payload);
    }

    static byte[] varLen(long value) {
        long v = Math.max(0, value);
        byte[] tmp = new byte[8];
        int n = 0;
        tmp[n++] = (byte) (v & 0x7f);
        v >>= 7;
        while (v > 0) {
            tmp[n++] = (byte) ((v & 0x7f) | 0x80);
            v >>= 7;
        }
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) out[i] = tmp[n - 1 - i];
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) len += p.length;
        byte[] out = new byte[len];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    private static void writeAll(ByteArrayOutputStream out, byte[] bytes) {
        out.write(bytes, 0, bytes.length);
    }
}
