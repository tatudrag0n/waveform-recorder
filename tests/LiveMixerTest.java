import com.mct.waverec.LiveMixer;
import com.mct.waverec.Mixer;
import com.mct.waverec.Presets;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Desktop JVM checks for LiveMixer (click-free live mixing) + Presets. */
public class LiveMixerTest {
    static int passed = 0, failed = 0;
    static final int FS = 48000;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static short[] sinePcm(double freq, double amp, int frames) {
        short[] pcm = new short[frames];
        for (int i = 0; i < frames; i++) {
            pcm[i] = (short) Math.round(amp * 32767
                    * Math.sin(2 * Math.PI * freq * i / FS));
        }
        return pcm;
    }

    static int maxDelta(short[] stereo, int fromFrame, int toFrame) {
        int max = 0;
        for (int i = Math.max(1, fromFrame); i < toFrame; i++) {
            max = Math.max(max, Math.abs(stereo[i * 2] - stereo[(i - 1) * 2]));
            max = Math.max(max, Math.abs(stereo[i * 2 + 1] - stereo[(i - 1) * 2 + 1]));
        }
        return max;
    }

    public static void main(String[] args) {
        Mixer.Master master = new Mixer.Master();
        master.normalize = false;

        // ---- block rendering has no gaps: sequential blocks == one long render
        {
            Mixer.Track track = new Mixer.Track("t", sinePcm(440, 0.5, FS));
            List<Mixer.Track> tracks = Collections.singletonList(track);
            LiveMixer a = new LiveMixer(FS);
            short[] whole = new short[FS * 2];
            a.renderBlock(tracks, master, 1.0, 0, FS, FS, whole);
            LiveMixer b = new LiveMixer(FS);
            short[] blocked = new short[FS * 2];
            short[] block = new short[1024 * 2];
            int pos = 0;
            while (pos < FS) {
                int n = Math.min(1024, FS - pos);
                b.renderBlock(tracks, master, 1.0, pos, n, FS, block);
                System.arraycopy(block, 0, blocked, pos * 2, n * 2);
                pos += n;
            }
            check("blocks == whole (no dropped samples)",
                    Arrays.equals(whole, blocked));
            check("output non-silent", maxDelta(whole, 0, FS) > 100);
        }

        // ---- gain step mid-stream is smoothed (no click)
        {
            // Constant DC signal makes any gain step directly visible.
            short[] dc = new short[FS];
            Arrays.fill(dc, (short) 16000);
            Mixer.Track track = new Mixer.Track("dc", dc);
            List<Mixer.Track> tracks = Collections.singletonList(track);
            LiveMixer mixer = new LiveMixer(FS);
            short[] out = new short[FS * 2];
            short[] block = new short[1024 * 2];
            int pos = 0;
            boolean stepped = false;
            while (pos < FS) {
                int n = Math.min(1024, FS - pos);
                if (!stepped && pos >= FS / 2) {
                    track.gainDb = -24; // abrupt -24 dB step, worst case
                    stepped = true;
                }
                mixer.renderBlock(tracks, master, 1.0, pos, n, FS, block);
                System.arraycopy(block, 0, out, pos * 2, n * 2);
                pos += n;
            }
            int delta = maxDelta(out, FS / 2 - 10, FS);
            // Unsmoothed, this step would jump by ~7500 in one sample.
            check("gain step smoothed (maxDelta=" + delta + ")", delta < 200);
            check("gain reaches new level",
                    Math.abs(out[(FS - 1) * 2]) < 1200);
        }

        // ---- mute toggle mid-stream is smoothed too
        {
            short[] dc = new short[FS];
            Arrays.fill(dc, (short) 16000);
            Mixer.Track track = new Mixer.Track("dc", dc);
            List<Mixer.Track> tracks = Collections.singletonList(track);
            LiveMixer mixer = new LiveMixer(FS);
            short[] out = new short[FS * 2];
            short[] block = new short[1024 * 2];
            int pos = 0;
            while (pos < FS) {
                int n = Math.min(1024, FS - pos);
                if (pos >= FS / 2) track.mute = true;
                mixer.renderBlock(tracks, master, 1.0, pos, n, FS, block);
                System.arraycopy(block, 0, out, pos * 2, n * 2);
                pos += n;
            }
            int delta = maxDelta(out, FS / 2 - 10, FS);
            check("mute smoothed (maxDelta=" + delta + ")", delta < 200);
            check("mute reaches silence", out[(FS - 1) * 2] == 0);
        }

        // ---- EQ coefficient change does not reset state / click
        {
            Mixer.Track track = new Mixer.Track("t", sinePcm(1000, 0.5, FS));
            track.eqMidDb = 6;
            List<Mixer.Track> tracks = Collections.singletonList(track);
            LiveMixer mixer = new LiveMixer(FS);
            short[] out = new short[FS * 2];
            short[] block = new short[1024 * 2];
            int pos = 0;
            while (pos < FS) {
                int n = Math.min(1024, FS - pos);
                if (pos >= FS / 2) track.eqMidDb = -12; // big coefficient jump
                if (pos >= FS * 3 / 4) { track.comp = 1.0; track.reverb = 0.8; }
                mixer.renderBlock(tracks, master, 1.0, pos, n, FS, block);
                System.arraycopy(block, 0, out, pos * 2, n * 2);
                pos += n;
            }
            int delta = maxDelta(out, 100, FS);
            // A 1 kHz sine at 0.5 amp naturally moves ~2100/sample at
            // steepest; a state reset would spike far beyond that.
            check("EQ/comp/reverb changes click-free (maxDelta=" + delta + ")",
                    delta < 6000);
        }

        // ---- master gain (normalize) step is ramped
        {
            short[] dc = new short[FS];
            Arrays.fill(dc, (short) 8000);
            Mixer.Track track = new Mixer.Track("dc", dc);
            List<Mixer.Track> tracks = Collections.singletonList(track);
            LiveMixer mixer = new LiveMixer(FS);
            short[] out = new short[FS * 2];
            short[] block = new short[1024 * 2];
            int pos = 0;
            while (pos < FS) {
                int n = Math.min(1024, FS - pos);
                double target = pos < FS / 2 ? 1.0 : 0.25;
                mixer.renderBlock(tracks, master, target, pos, n, FS, block);
                System.arraycopy(block, 0, out, pos * 2, n * 2);
                pos += n;
            }
            int delta = maxDelta(out, FS / 2 - 10, FS);
            check("master gain ramped (maxDelta=" + delta + ")", delta < 100);
        }

        // ---- pan / offset / totalFrames / loop position math
        {
            Mixer.Track left = new Mixer.Track("l", sinePcm(440, 0.5, FS / 2));
            left.pan = -1;
            left.offsetMs = 100;
            LiveMixer mixer = new LiveMixer(FS);
            short[] out = new short[FS * 2];
            mixer.renderBlock(Collections.singletonList(left), master, 1.0,
                    0, FS, FS, out);
            boolean rightSilent = true;
            for (int i = 0; i < FS; i++) if (out[i * 2 + 1] != 0) rightSilent = false;
            check("pan hard left", rightSilent);
            boolean headSilent = true;
            for (int i = 0; i < FS / 10; i++) if (out[i * 2] != 0) headSilent = false;
            check("offset head silent", headSilent);
            check("totalFrames with offset",
                    LiveMixer.totalFrames(Collections.singletonList(left), FS)
                            == FS / 2 + FS / 10);
            check("advance inside", LiveMixer.advancePosition(100, 50, 0, 1000, false) == 150);
            check("advance end no loop", LiveMixer.advancePosition(990, 50, 0, 1000, false) == -1);
            check("advance loop wraps", LiveMixer.advancePosition(990, 50, 100, 1000, true) == 140);
            check("advance loop exact end", LiveMixer.advancePosition(900, 100, 0, 1000, true) == 0);
        }

        // ---- presets
        {
            List<Presets.Preset> builtIns = Presets.builtIns();
            check("built-in presets exist", builtIns.size() >= 5);
            Mixer.Track track = new Mixer.Track("t", new short[10]);
            builtIns.get(0).applyTo(track);
            check("preset applies", track.comp > 0 && track.reverb > 0);
            Presets.Preset custom = Presets.Preset.fromTrack("私の設定 \"x\"", track);
            String json = Presets.toJson(Collections.singletonList(custom));
            List<Presets.Preset> back = Presets.fromJson(json);
            check("user preset roundtrip", back.size() == 1
                    && back.get(0).name.equals("私の設定 \"x\"")
                    && Math.abs(back.get(0).comp - track.comp) < 1e-9);
            check("preset corrupt empty", Presets.fromJson("{broken").isEmpty());
            check("preset null empty", Presets.fromJson(null).isEmpty());
            check("preset clamps", Presets.fromJson(
                    "[{\"name\":\"x\",\"comp\":99,\"pan\":-99}]").get(0).comp == 1.0);
        }

        System.out.println("---- " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
