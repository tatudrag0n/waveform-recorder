import com.mct.waverec.Pitch;

import java.util.Random;

/** Desktop JVM checks for Pitch. Run via tests/run.sh. */
public class PitchTest {
    static int passed = 0, failed = 0;
    static final int FS = 48000;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void near(String name, double actual, double expected, double eps) {
        check(name + " (actual=" + actual + " expected=" + expected + ")",
                Math.abs(actual - expected) <= eps);
    }

    /** Harmonic tone: fundamental + decaying harmonics, deterministic phases. */
    static short[] harmonic(double f0, double amp, int samples, int harmonics) {
        short[] x = new short[samples];
        double norm = 0;
        for (int h = 1; h <= harmonics; h++) norm += 1.0 / h;
        for (int i = 0; i < samples; i++) {
            double v = 0;
            for (int h = 1; h <= harmonics; h++) {
                v += Math.sin(2 * Math.PI * f0 * h * i / FS + 0.7 * h) / h;
            }
            x[i] = (short) Math.round(amp * 32767 * v / norm);
        }
        return x;
    }

    static short[] sine(double freq, double amp, int samples) {
        return harmonic(freq, amp, samples, 1);
    }

    public static void main(String[] args) {
        // ---------- conversion helpers ----------
        near("freqToMidi 440", Pitch.freqToMidi(440), 69, 1e-9);
        near("midiToFreq 69", Pitch.midiToFreq(69), 440, 1e-9);
        near("midiToFreq 60 (C4)", Pitch.midiToFreq(60), 261.6256, 1e-3);
        check("noteNameForMidi 69=A4", Pitch.noteNameForMidi(69).equals("A4"));
        check("noteNameForMidi 60=C4", Pitch.noteNameForMidi(60).equals("C4"));
        check("noteNameForMidi 61=C#4", Pitch.noteNameForMidi(61).equals("C#4"));
        check("noteNameForMidi 36=C2", Pitch.noteNameForMidi(36).equals("C2"));
        check("noteNameForFreq 440=A4", Pitch.noteNameForFreq(440).equals("A4"));
        check("noteNameForFreq invalid", Pitch.noteNameForFreq(0).equals("--"));
        near("cents 440", Pitch.centsFromNearestNote(440), 0, 1e-9);
        near("cents 445 ~+19.6", Pitch.centsFromNearestNote(445), 19.56, 0.1);
        near("cents 435 ~-19.8", Pitch.centsFromNearestNote(435), -19.79, 0.1);

        // ---------- pure tones, every semitone C2..D6 (65..1175 Hz) ----------
        int toneCount = 0, toneMatch = 0;
        double centsSum = 0, centsMax = 0;
        for (int midi = 36; midi <= 86; midi++) {
            double f = Pitch.midiToFreq(midi);
            short[] x = sine(f, 0.5, 8192);
            Pitch.Result r = Pitch.estimate(x, 2048, Pitch.FRAME_SIZE, FS);
            toneCount++;
            if (r.voiced && r.midiNote == midi) toneMatch++;
            else System.out.println("  miss midi=" + midi + " f=" + f + " -> " + r);
            if (r.voiced) {
                double err = Math.abs(1200 * Math.log(r.freqHz / f) / Math.log(2));
                centsSum += err;
                centsMax = Math.max(centsMax, err);
            }
        }
        System.out.printf("pure tones: %d/%d note match, mean |cents err|=%.2f, max=%.2f%n",
                toneMatch, toneCount, centsSum / toneCount, centsMax);
        check("pure tone note match >= 95%", toneMatch >= 0.95 * toneCount);
        check("pure tone max cents err < 10 (" + centsMax + ")", centsMax < 10);

        // range edges explicitly
        Pitch.Result low = Pitch.estimate(sine(65.41, 0.5, 8192), 2048, 4096, FS);
        check("65Hz voiced C2 (" + low + ")", low.voiced && low.noteName.equals("C2"));
        Pitch.Result high = Pitch.estimate(sine(1174.66, 0.5, 8192), 2048, 4096, FS);
        check("1175Hz voiced D6 (" + high + ")", high.voiced && high.noteName.equals("D6"));

        // detuned tone reports cents, not the wrong note
        double sharp = Pitch.midiToFreq(69) * Math.pow(2, 30.0 / 1200);
        Pitch.Result rSharp = Pitch.estimate(sine(sharp, 0.5, 8192), 2048, 4096, FS);
        check("A4+30cents note A4 (" + rSharp + ")",
                rSharp.voiced && rSharp.noteName.equals("A4"));
        near("A4+30cents cents", rSharp.cents, 30, 5);

        // ---------- harmonic vocal-like tones (octave-error check) ----------
        double[] f0s = {82.41, 110, 164.81, 220, 261.63, 330, 440, 659.25, 880};
        int harmMatch = 0;
        double harmCentsMax = 0;
        for (double f0 : f0s) {
            short[] x = harmonic(f0, 0.6, 8192, 6);
            Pitch.Result r = Pitch.estimate(x, 2048, 4096, FS);
            int expectMidi = (int) Math.round(Pitch.freqToMidi(f0));
            if (r.voiced && r.midiNote == expectMidi) harmMatch++;
            else System.out.println("  harmonic miss f0=" + f0 + " -> " + r);
            if (r.voiced) {
                harmCentsMax = Math.max(harmCentsMax,
                        Math.abs(1200 * Math.log(r.freqHz / f0) / Math.log(2)));
            }
        }
        System.out.printf("harmonic tones: %d/%d note match, max |cents err|=%.2f%n",
                harmMatch, f0s.length, harmCentsMax);
        check("harmonic note match all", harmMatch == f0s.length);
        check("harmonic max cents err < 15 (" + harmCentsMax + ")", harmCentsMax < 15);

        // strong 2nd harmonic (fundamental weaker than octave) must not
        // jump an octave up
        short[] strong2nd = new short[8192];
        for (int i = 0; i < strong2nd.length; i++) {
            double v = 0.4 * Math.sin(2 * Math.PI * 220 * i / FS)
                    + 0.9 * Math.sin(2 * Math.PI * 440 * i / FS)
                    + 0.3 * Math.sin(2 * Math.PI * 660 * i / FS);
            strong2nd[i] = (short) Math.round(0.5 * 32767 * v / 1.6);
        }
        Pitch.Result r2 = Pitch.estimate(strong2nd, 2048, 4096, FS);
        check("strong 2nd harmonic stays A3 (" + r2 + ")",
                r2.voiced && r2.noteName.equals("A3"));

        // ---------- vibrato: 440 Hz, +/-1% at 5 Hz ----------
        short[] vib = new short[FS];
        double phase = 0;
        for (int i = 0; i < vib.length; i++) {
            double f = 440 * (1 + 0.01 * Math.sin(2 * Math.PI * 5 * i / FS));
            phase += 2 * Math.PI * f / FS;
            vib[i] = (short) Math.round(0.5 * 32767 * Math.sin(phase));
        }
        Pitch.Result rVib = Pitch.estimate(vib, FS / 2, 4096, FS);
        check("vibrato voiced A4 (" + rVib + ")",
                rVib.voiced && rVib.noteName.equals("A4"));
        check("vibrato within 30 cents of centre (" + rVib.cents + ")",
                Math.abs(rVib.cents) < 30);

        // ---------- unvoiced: silence, noise, too quiet ----------
        Pitch.Result rSil = Pitch.estimate(new short[4096], 0, 4096, FS);
        check("silence unvoiced", !rSil.voiced && rSil.freqHz == 0
                && rSil.noteName.equals("--"));
        Random rnd = new Random(42);
        short[] noise = new short[8192];
        for (int i = 0; i < noise.length; i++) {
            noise[i] = (short) Math.round(rnd.nextGaussian() * 0.3 * 32767);
        }
        Pitch.Result rNoise = Pitch.estimate(noise, 2048, 4096, FS);
        check("white noise unvoiced (conf=" + rNoise.confidence + ")",
                !rNoise.voiced && rNoise.confidence < 0.5);
        Pitch.Result rQuiet = Pitch.estimate(sine(440, 0.001, 4096), 0, 4096, FS);
        check("below RMS floor unvoiced", !rQuiet.voiced);

        // confidence of a clean tone is near 1
        Pitch.Result rClean = Pitch.estimate(sine(440, 0.5, 4096), 0, 4096, FS);
        check("clean tone confidence > 0.95 (" + rClean.confidence + ")",
                rClean.voiced && rClean.confidence > 0.95);

        // input not modified, odd lengths clamped
        short[] x = sine(440, 0.5, 8192);
        short[] copy = x.clone();
        Pitch.estimate(x, 100, 4096, FS);
        check("input not modified", java.util.Arrays.equals(x, copy));
        check("offset/length clamp does not crash",
                Pitch.estimate(x, 8000, 99999, FS) != null);
        check("null input unvoiced", !Pitch.estimate(null, 0, 0, FS).voiced);
        check("tiny frame unvoiced", !Pitch.estimate(sine(440, 0.5, 64), 0, 64, FS).voiced);

        // ---------- analyzeTrack: A4 (0.5s) -> silence (0.25s) -> C5 (0.5s) ----------
        short[] track = new short[FS * 5 / 4];
        System.arraycopy(sine(440, 0.5, FS / 2), 0, track, 0, FS / 2);
        System.arraycopy(sine(523.25, 0.5, FS / 2), 0, track, FS * 3 / 4, FS / 2);
        Pitch.Result[] results = Pitch.analyzeTrack(track, FS, Pitch.DEFAULT_HOP);
        int a4 = 0, c5 = 0, unvoiced = 0;
        for (Pitch.Result r : results) {
            if (!r.voiced) unvoiced++;
            else if (r.noteName.equals("A4")) a4++;
            else if (r.noteName.equals("C5")) c5++;
        }
        System.out.printf("track: %d frames, A4=%d C5=%d unvoiced=%d%n",
                results.length, a4, c5, unvoiced);
        check("track frame count ~62 (" + results.length + ")",
                results.length >= 60 && results.length <= 64);
        check("track finds A4 segment", a4 >= 15);
        check("track finds C5 segment", c5 >= 15);
        check("track silence gap unvoiced", unvoiced >= 3);
        check("track default hop overload",
                Pitch.analyzeTrack(track, FS).length == results.length);
        check("track empty", Pitch.analyzeTrack(new short[0], FS, 960).length == 0);
        check("track short single frame",
                Pitch.analyzeTrack(sine(440, 0.5, 2048), FS, 960).length == 1);

        System.out.println("---- " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
