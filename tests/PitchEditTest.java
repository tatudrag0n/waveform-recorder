import com.mct.waverec.Mixer;
import com.mct.waverec.MusicTheory;
import com.mct.waverec.PitchEdit;
import com.mct.waverec.TrackRole;

import java.util.List;

/** Desktop JVM checks for the HanautAI-derived pitch editing. */
public class PitchEditTest {
    static int passed = 0, failed = 0;
    static final int FS = 48000;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    /** Harmonic tone at a (possibly fractional) MIDI note. */
    static short[] tone(double midi, double amp, double seconds) {
        int samples = (int) (seconds * FS);
        short[] x = new short[samples];
        double f0 = MusicTheory.midiToFreq(midi);
        double norm = 0;
        for (int h = 1; h <= 5; h++) norm += 1.0 / h;
        for (int i = 0; i < samples; i++) {
            double v = 0;
            for (int h = 1; h <= 5; h++) {
                v += Math.sin(2 * Math.PI * f0 * h * i / FS + 0.7 * h) / h;
            }
            double env = Math.min(1, Math.min(i, samples - i) / (0.02 * FS));
            x[i] = (short) Math.round(amp * 32767 * v / norm * env);
        }
        return x;
    }

    static short[] concat(short[]... parts) {
        int len = 0;
        for (short[] p : parts) len += p.length;
        short[] out = new short[len];
        int pos = 0;
        for (short[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    static short[] silence(double seconds) {
        return new short[(int) (seconds * FS)];
    }

    public static void main(String[] args) {
        // ---------- music theory ----------
        check("snap C major: F#->F or G",
                MusicTheory.snapToScale(66, 0, MusicTheory.Scale.MAJOR) == 65
                        || MusicTheory.snapToScale(66, 0, MusicTheory.Scale.MAJOR) == 67);
        check("snap in-scale stays",
                MusicTheory.snapToScale(64.3, 0, MusicTheory.Scale.MAJOR) == 64);
        check("diatonic third C->E",
                MusicTheory.diatonicStep(60, 0, MusicTheory.Scale.MAJOR, 2) == 64);
        check("diatonic fifth C->G",
                MusicTheory.diatonicStep(60, 0, MusicTheory.Scale.MAJOR, 4) == 67);
        check("diatonic third D->F (minor third in C major)",
                MusicTheory.diatonicStep(62, 0, MusicTheory.Scale.MAJOR, 2) == 65);
        check("diatonic fifth B->F wraps octave",
                MusicTheory.diatonicStep(71, 0, MusicTheory.Scale.MAJOR, 4) == 77);
        check("diatonic down third E->C",
                MusicTheory.diatonicStep(64, 0, MusicTheory.Scale.MAJOR, -2) == 60);

        // ---------- role guessing ----------
        check("role backing -> instrument",
                TrackRole.INSTRUMENT.equals(TrackRole.guessFromFileName("song_backing.wav")));
        check("role inst -> instrument",
                TrackRole.INSTRUMENT.equals(TrackRole.guessFromFileName("track inst.mp3")));
        check("role 伴奏 -> instrument",
                TrackRole.INSTRUMENT.equals(TrackRole.guessFromFileName("伴奏.wav")));
        check("role vocals -> vocal",
                TrackRole.VOCAL.equals(TrackRole.guessFromFileName("Vocals.wav")));
        check("role drums -> drums",
                TrackRole.DRUMS.equals(TrackRole.guessFromFileName("drums.wav")));
        check("role bass -> bass",
                TrackRole.BASS.equals(TrackRole.guessFromFileName("bass_line.wav")));
        check("role harmony -> harmony",
                TrackRole.HARMONY.equals(TrackRole.guessFromFileName("harmony1.wav")));
        check("role unknown -> vocal",
                TrackRole.VOCAL.equals(TrackRole.guessFromFileName("take3.wav")));
        check("instrument not vocal-like", !TrackRole.isVocalLike(TrackRole.INSTRUMENT));
        check("harmony vocal-like", TrackRole.isVocalLike(TrackRole.HARMONY));

        // ---------- analysis + blobs: C E G melody in C major ----------
        short[] melody = concat(
                tone(60, 0.5, 0.5), silence(0.08),
                tone(64, 0.5, 0.5), silence(0.08),
                tone(67, 0.5, 0.5), silence(0.08),
                tone(72, 0.5, 0.6));
        PitchEdit.Analysis a = PitchEdit.analyze(
                melody, FS, 0, MusicTheory.Scale.MAJOR);
        System.out.println("blobs=" + a.blobs.size());
        for (PitchEdit.Blob b : a.blobs) {
            System.out.printf("  blob %.2f-%.2f raw=%.2f target=%d%n",
                    b.startTime, b.endTime, b.rawMidi, b.targetMidi);
        }
        check("melody blobs >= 3", a.blobs.size() >= 3);
        check("first blob near C4",
                !a.blobs.isEmpty() && Math.abs(a.blobs.get(0).rawMidi - 60) < 0.5);
        check("blob targets in C major", a.blobs.stream().allMatch(
                b -> MusicTheory.isInScale(b.targetMidi, 0, MusicTheory.Scale.MAJOR)));

        MusicTheory.KeyResult key = MusicTheory.detectKey(a.blobs);
        System.out.println("detected key: " + key.label()
                + " conf=" + key.confidence);
        check("key detection C major",
                key.keyRoot == 0 && key.scale == MusicTheory.Scale.MAJOR);

        // ---------- correction reduces cents deviation ----------
        // Sung 45 cents sharp of A4 the whole time.
        short[] sharp = tone(69.45, 0.5, 1.2);
        PitchEdit.Analysis sa = PitchEdit.analyze(
                sharp, FS, 0, MusicTheory.Scale.CHROMATIC);
        check("sharp blob raw ~69.45",
                !sa.blobs.isEmpty() && Math.abs(sa.blobs.get(0).rawMidi - 69.45) < 0.25);
        double devBefore = sa.meanDeviationCents();
        short[] corrected = PitchEdit.synthesize(sharp, sa, sa.blobs, 1.0, 25);
        check("corrected same length", corrected.length == sharp.length);
        PitchEdit.Analysis ca = PitchEdit.analyze(
                corrected, FS, 0, MusicTheory.Scale.CHROMATIC);
        double devAfter = ca.meanDeviationCents();
        System.out.printf("deviation before=%.1f after=%.1f cents%n",
                devBefore, devAfter);
        check("correction reduces deviation", devAfter < devBefore - 15);
        check("corrected near A4",
                !ca.blobs.isEmpty() && Math.abs(ca.blobs.get(0).rawMidi - 69) < 0.3);
        // Non-destructive: input untouched.
        check("synthesize does not modify input",
                java.util.Arrays.equals(sharp, tone(69.45, 0.5, 1.2)));
        // Zero correction is identity.
        check("correction 0 identity",
                java.util.Arrays.equals(sharp,
                        PitchEdit.synthesize(sharp, sa, sa.blobs, 0, 25)));

        // ---------- harmony lands on diatonic third / fifth ----------
        short[] cNote = tone(60, 0.5, 1.0);
        PitchEdit.Analysis na = PitchEdit.analyze(
                cNote, FS, 0, MusicTheory.Scale.MAJOR);
        List<PitchEdit.Blob> third = PitchEdit.harmonyBlobs(
                na, 0, MusicTheory.Scale.MAJOR, 2);
        check("harmony third target E4",
                !third.isEmpty() && third.get(0).targetMidi == 64);
        List<PitchEdit.Blob> fifth = PitchEdit.harmonyBlobs(
                na, 0, MusicTheory.Scale.MAJOR, 4);
        check("harmony fifth target G4",
                !fifth.isEmpty() && fifth.get(0).targetMidi == 67);
        short[] harmPcm = PitchEdit.harmony(cNote, na, 0, MusicTheory.Scale.MAJOR, 2);
        PitchEdit.Analysis ha = PitchEdit.analyze(
                harmPcm, FS, 0, MusicTheory.Scale.MAJOR);
        System.out.println("harmony blob raw="
                + (ha.blobs.isEmpty() ? "none" : ha.blobs.get(0).rawMidi));
        check("harmony audio near E4",
                !ha.blobs.isEmpty() && Math.abs(ha.blobs.get(0).rawMidi - 64) < 0.4);

        // ---------- backing lane is never pitch-corrected by auto-mix ----------
        Mixer.Track backing = new Mixer.Track("backing", tone(57, 0.4, 1.0));
        backing.role = TrackRole.INSTRUMENT;
        short[] backingBefore = backing.pcm.clone();
        Mixer.Track vocal = new Mixer.Track("vocal", tone(69, 0.3, 1.0));
        vocal.role = TrackRole.VOCAL;
        Mixer.Master master = new Mixer.Master();
        com.mct.waverec.AutoMix.Result res = com.mct.waverec.AutoMix.apply(
                java.util.Arrays.asList(vocal, backing), master);
        check("auto-mix mixed 2", res != null && res.mixedTracks == 2);
        check("auto-mix does not touch backing audio",
                java.util.Arrays.equals(backingBefore, backing.pcm));
        check("auto-mix backing deess 0", backing.deess == 0);
        check("auto-mix vocal deess > 0", vocal.deess > 0);
        check("auto-mix instrument below vocal",
                backing.gainDb < vocal.gainDb + 0.01);
        check("auto-mix master loudness on", master.loudness && master.limiter);

        // ---------- loudness / limiter ----------
        float[] loud = new float[FS * 2 * 2];
        for (int i = 0; i < loud.length / 2; i++) {
            float v = (float) (0.9 * Math.sin(2 * Math.PI * 440 * i / FS));
            loud[i * 2] = v;
            loud[i * 2 + 1] = v;
        }
        double lufsBefore = Mixer.measureLufs(loud, FS);
        Mixer.applyLoudness(loud, FS, -8.5, -1.0);
        double lufsAfter = Mixer.measureLufs(loud, FS);
        double peak = 0;
        for (float v : loud) peak = Math.max(peak, Math.abs(v));
        System.out.printf("LUFS before=%.2f after=%.2f peak=%.4f%n",
                lufsBefore, lufsAfter, peak);
        check("loudness near -8.5", Math.abs(lufsAfter + 8.5) < 1.5);
        check("limiter ceiling -1dB", peak <= Math.pow(10, -1.0 / 20) + 0.01);

        float[] quiet = new float[FS * 2];
        for (int i = 0; i < quiet.length / 2; i++) {
            float v = (float) (0.05 * Math.sin(2 * Math.PI * 440 * i / FS));
            quiet[i * 2] = v;
            quiet[i * 2 + 1] = v;
        }
        Mixer.applyLoudness(quiet, FS, -8.5, -1.0);
        double quietLufs = Mixer.measureLufs(quiet, FS);
        System.out.printf("quiet LUFS after=%.2f%n", quietLufs);
        check("quiet raised toward -8.5", Math.abs(quietLufs + 8.5) < 1.5);

        // ---------- channel FX sanity ----------
        float[] fx = new float[FS];
        for (int i = 0; i < FS; i++) {
            fx[i] = (float) (0.5 * Math.sin(2 * Math.PI * 8000 * i / FS));
        }
        float[] fxCopy = fx.clone();
        Mixer.applyDeesser(fx, FS, 1.0);
        double eBefore = 0, eAfter = 0;
        for (int i = FS / 2; i < FS; i++) {
            eBefore += fxCopy[i] * fxCopy[i];
            eAfter += fx[i] * fx[i];
        }
        check("deesser reduces sibilance band", eAfter < eBefore * 0.8);

        float[] sat = new float[FS];
        for (int i = 0; i < FS; i++) {
            sat[i] = (float) (0.8 * Math.sin(2 * Math.PI * 220 * i / FS));
        }
        Mixer.applySaturation(sat, 0.8);
        double satPeak = 0;
        for (float v : sat) satPeak = Math.max(satPeak, Math.abs(v));
        check("saturation bounded", satPeak <= 1.05 && satPeak > 0.3);

        System.out.println("---- " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
