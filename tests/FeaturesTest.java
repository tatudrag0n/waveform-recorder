import com.mct.waverec.Automation;
import com.mct.waverec.Cleanup;
import com.mct.waverec.Harmony;
import com.mct.waverec.LiveMixer;
import com.mct.waverec.Mastering;
import com.mct.waverec.MidiExport;
import com.mct.waverec.Mixer;
import com.mct.waverec.MusicTheory;
import com.mct.waverec.PitchEdit;
import com.mct.waverec.Takes;
import com.mct.waverec.Timing;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Desktop JVM checks for the v2.10 feature ports: automation, cleanup,
 * timing, harmony, takes/comping/punch/loop, MIDI, mastering,
 * Flex-Tune, crossfade, normalised export. Synthetic signals only.
 */
public class FeaturesTest {
    static int passed = 0, failed = 0;
    static final int SR = 48000;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void near(String name, double actual, double expected, double eps) {
        check(name + " (actual=" + actual + " expected=" + expected + ")",
                Math.abs(actual - expected) <= eps);
    }

    static short[] sine(double freq, double sec, double amp) {
        int n = (int) Math.round(sec * SR);
        short[] out = new short[n];
        for (int i = 0; i < n; i++) {
            out[i] = (short) Math.round(
                    Math.sin(2 * Math.PI * freq * i / SR) * amp * 32767);
        }
        return out;
    }

    static double rms(short[] pcm, int start, int end) {
        double sum = 0;
        int n = Math.max(0, Math.min(end, pcm.length) - Math.max(0, start));
        for (int i = Math.max(0, start); i < Math.min(end, pcm.length); i++) {
            double v = pcm[i] / 32768.0;
            sum += v * v;
        }
        return n > 0 ? Math.sqrt(sum / n) : 0;
    }

    static PitchEdit.Blob blob(double start, double end, double raw, int target) {
        PitchEdit.Blob b = new PitchEdit.Blob();
        b.startTime = start;
        b.endTime = end;
        b.rawMidi = raw;
        b.targetMidi = target;
        b.meanEnergy = 0.2;
        return b;
    }

    public static void main(String[] args) {
        automation();
        cleanup();
        timing();
        harmony();
        takes();
        midi();
        mastering();
        flexTune();
        renderIntegration();
        System.out.println("FeaturesTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static void automation() {
        Automation.Lanes lanes = new Automation.Lanes();
        Automation.upsert(lanes, Automation.Param.VOLUME_DB, 0, 0);
        Automation.upsert(lanes, Automation.Param.VOLUME_DB, 2, -12);
        near("automation interp midpoint",
                Automation.valueAt(lanes.volumeDb, 1, 99), -6, 1e-9);
        near("automation holds before first",
                Automation.valueAt(lanes.volumeDb, -1, 99), 0, 1e-9);
        near("automation holds after last",
                Automation.valueAt(lanes.volumeDb, 9, 99), -12, 1e-9);
        near("automation empty fallback",
                Automation.valueAt(lanes.pan, 1, 0.25), 0.25, 1e-9);
        Automation.upsert(lanes, Automation.Param.VOLUME_DB, 2.01, -3);
        check("automation upsert replaces near point",
                lanes.volumeDb.size() == 2);
        Automation.upsert(lanes, Automation.Param.PAN, 1, 5);
        near("automation clamps to range", lanes.pan.get(0).value, 1, 1e-9);
        Automation.upsert(lanes, Automation.Param.SEND_REVERB, 0.5, 0.4);
        String encoded = Automation.encode(lanes);
        Automation.Lanes decoded = Automation.decode(encoded);
        check("automation encode/decode points",
                decoded.totalPoints() == lanes.totalPoints());
        near("automation encode/decode value",
                Automation.valueAt(decoded.volumeDb, 2.01, 0), -3, 0.01);
        check("automation decode garbage is empty",
                Automation.decode("nonsense;;x=y").isEmpty());
        check("automation encode empty", Automation.encode(new Automation.Lanes()).isEmpty());

        Mixer.Track track = new Mixer.Track("t", sine(440, 1, 0.5));
        track.gainDb = -2;
        near("automation track fallback", Automation.trackValue(
                track, Automation.Param.VOLUME_DB, 0), -2, 1e-9);
        track.automation = lanes;
        near("automation track value", Automation.trackValue(
                track, Automation.Param.VOLUME_DB, 0), 0, 1e-9);
    }

    static void cleanup() {
        // Loud tone, then quiet noise floor, then loud tone.
        short[] pcm = new short[SR];
        short[] loud = sine(440, 1, 0.5);
        System.arraycopy(loud, 0, pcm, 0, SR / 3);
        System.arraycopy(loud, 0, pcm, 2 * SR / 3, SR / 3);
        for (int i = SR / 3; i < 2 * SR / 3; i++) {
            pcm[i] = (short) (((i * 7919) % 200) - 100); // ~-50 dB noise
        }
        Cleanup.Settings s = new Cleanup.Settings();
        s.gateThresholdDb = -40;
        Cleanup.Result r = Cleanup.apply(pcm, SR, s, null);
        check("cleanup gate reduces quiet section",
                rms(r.pcm, SR / 3 + 4800, 2 * SR / 3 - 4800)
                        < rms(pcm, SR / 3 + 4800, 2 * SR / 3 - 4800) * 0.5);
        check("cleanup gate keeps loud section",
                rms(r.pcm, 4800, SR / 3 - 4800)
                        > rms(pcm, 4800, SR / 3 - 4800) * 0.9);
        check("cleanup report gatedRatio", r.report.gatedRatio > 0.1);

        Cleanup.Settings transparent = new Cleanup.Settings();
        check("cleanup transparent is identity",
                Arrays.equals(Cleanup.apply(pcm, SR, transparent, null).pcm, pcm));

        // Breath: quiet HF noise between loud voiced tones.
        short[] breathPcm = new short[SR];
        System.arraycopy(loud, 0, breathPcm, 0, SR / 3);
        System.arraycopy(loud, 0, breathPcm, 2 * SR / 3, SR / 3);
        // Silence either side of the breath so the noise floor is real.
        for (int i = SR / 3 + SR / 9; i < 2 * SR / 3 - SR / 9; i++) {
            breathPcm[i] = (short) ((i % 2 == 0 ? 1 : -1) * 900); // HF, -31dB
        }
        Cleanup.Settings bs = new Cleanup.Settings();
        bs.breathReduction = 1;
        boolean[] voiced = new boolean[100];
        Arrays.fill(voiced, 0, 33, true);
        Arrays.fill(voiced, 67, 100, true);
        Cleanup.Result br = Cleanup.apply(breathPcm, SR, bs, voiced);
        check("cleanup breath segments found", br.report.breathSegments >= 1);
        check("cleanup breath reduced",
                rms(br.pcm, SR / 3 + SR / 9 + 2400, 2 * SR / 3 - SR / 9 - 2400)
                        < rms(breathPcm, SR / 3 + SR / 9 + 2400,
                                2 * SR / 3 - SR / 9 - 2400) * 0.6);

        // Sibilance: loud HF burst.
        short[] sibPcm = sine(440, 1, 0.5);
        for (int i = SR / 3; i < 2 * SR / 3; i++) {
            sibPcm[i] = (short) ((i % 2 == 0 ? 1 : -1) * 16000);
        }
        Cleanup.Settings ss = new Cleanup.Settings();
        ss.sibilanceReduction = 1;
        Cleanup.Result sr2 = Cleanup.apply(sibPcm, SR, ss, null);
        check("cleanup sibilance segments found", sr2.report.sibilanceSegments >= 1);
        check("cleanup sibilance reduced",
                rms(sr2.pcm, SR / 3 + 4800, 2 * SR / 3 - 4800)
                        < rms(sibPcm, SR / 3 + 4800, 2 * SR / 3 - 4800) * 0.6);
        check("cleanup sibilance keeps vowel",
                rms(sr2.pcm, 4800, SR / 3 - 4800)
                        > rms(sibPcm, 4800, SR / 3 - 4800) * 0.9);

        Cleanup.Settings sil = new Cleanup.Settings();
        sil.silenceGate = true;
        short[] quiet = sine(440, 0.5, 0.0005);
        check("cleanup silence gate zeroes",
                rms(Cleanup.apply(quiet, SR, sil, null).pcm, 4800, 20000) < 1e-4);
    }

    static void timing() {
        List<PitchEdit.Blob> target = Arrays.asList(
                blob(0.10, 0.40, 60, 60), blob(0.60, 0.90, 62, 62));
        List<PitchEdit.Blob> guide = Arrays.asList(
                blob(0.20, 0.55, 60, 60), blob(0.55, 0.80, 62, 62));
        Timing.AlignResult aligned = Timing.alignToGuide(
                target, guide, 1.0, 0.25, true);
        check("timing align matched", aligned.matched == 2);
        near("timing align shift 1", aligned.blobs.get(0).timingShiftSec, 0.10, 1e-9);
        near("timing align shift 2", aligned.blobs.get(1).timingShiftSec, -0.05, 1e-9);
        check("timing align stretch set", aligned.blobs.get(0).timingStretch > 1);
        near("timing align mean ms", aligned.meanShiftMs, 75, 1e-6);
        check("timing align does not mutate input",
                target.get(0).timingShiftSec == 0);
        Timing.AlignResult none = Timing.alignToGuide(
                target, Arrays.asList(blob(5, 6, 60, 60)), 1, 0.25, false);
        check("timing align out of window", none.matched == 0);

        // Warp: a burst at 0.2s shifted +0.1s lands later.
        short[] pcm = new short[SR];
        short[] burst = sine(440, 0.1, 0.8);
        System.arraycopy(burst, 0, pcm, (int) (0.2 * SR), burst.length);
        List<PitchEdit.Blob> blobs = new ArrayList<>();
        PitchEdit.Blob b = blob(0.2, 0.3, 69, 69);
        b.timingShiftSec = 0.1;
        blobs.add(b);
        Timing.WarpResult warped = Timing.warp(pcm, SR, blobs);
        check("timing warp count", warped.warpedNotes == 1);
        check("timing warp moved energy later",
                rms(warped.pcm, (int) (0.3 * SR), (int) (0.4 * SR))
                        > rms(warped.pcm, (int) (0.2 * SR), (int) (0.3 * SR)));
        check("timing warp identity without edits",
                Arrays.equals(Timing.warp(pcm, SR,
                        Arrays.asList(blob(0, 1, 60, 60))).pcm, pcm));

        float[] in = new float[4800];
        for (int i = 0; i < in.length; i++) {
            in[i] = (float) Math.sin(2 * Math.PI * 440 * i / SR);
        }
        float[] longer = Timing.timeStretch(in, 1.5);
        near("timing stretch length", longer.length, 7200, 2);
        double peak = 0;
        for (float v : longer) peak = Math.max(peak, Math.abs(v));
        check("timing stretch keeps level", peak > 0.7 && peak < 1.3);
        float[] shorter = Timing.timeStretch(in, 0.5);
        near("timing compress length", shorter.length, 2400, 2);
    }

    static void harmony() {
        check("harmony sandwich voices", Harmony.preset("sandwich").size() == 2);
        check("harmony full 4 voices", Harmony.preset("full").size() == 4);
        check("harmony octave voices", Harmony.preset("octave").size() == 2);
        check("harmony chorus count", Harmony.chorusVoices(4).size() == 4);
        check("harmony chorus clamps", Harmony.chorusVoices(99).size() == 8);
        Harmony.Chord am = Harmony.parseChord("Am");
        check("harmony parse Am", am != null && am.root == 9
                && "minor".equals(am.quality));
        Harmony.Chord fs7 = Harmony.parseChord("F#m7");
        check("harmony parse F#m7", fs7 != null && fs7.root == 6
                && "min7".equals(fs7.quality));
        check("harmony parse garbage", Harmony.parseChord("H2O") == null);
        check("harmony parse empty", Harmony.parseChord("") == null);
        // C major chord: harmony above E(64) by +4 -> G(67) is a chord tone.
        Harmony.Chord c = Harmony.parseChord("C");
        int target = Harmony.targetMidi(64, 4, 0, MusicTheory.Scale.MAJOR, c);
        check("harmony chord tone target", c.isChordTone(target));
        int scaleTarget = Harmony.targetMidi(60, 4, 0, MusicTheory.Scale.MAJOR, null);
        check("harmony scale target in scale",
                MusicTheory.isInScale(scaleTarget, 0, MusicTheory.Scale.MAJOR));
        // Voice blobs carry detune.
        PitchEdit.Analysis a = new PitchEdit.Analysis();
        a.blobs.add(blob(0, 0.5, 60.1, 60));
        List<PitchEdit.Blob> vb = Harmony.voiceBlobs(a,
                Harmony.preset("sandwich").get(0), 0,
                MusicTheory.Scale.MAJOR, null);
        check("harmony voice blobs", vb.size() == 1 && vb.get(0).targetMidi > 60);
        near("harmony voice detune", vb.get(0).centsOffset, 4, 1e-9);
    }

    static void takes() {
        short[] base = sine(220, 1, 0.5);
        short[] takePcm = sine(440, 1, 0.5);
        List<Takes.Take> takes = Arrays.asList(new Takes.Take("テイク1", takePcm));
        List<Takes.Region> regions = Arrays.asList(new Takes.Region(0.25, 0.75, 0));
        short[] comp = Takes.renderComp(base, takes, regions, SR, 0.01);
        check("comp region replaced",
                Math.abs(comp[SR / 2] - takePcm[SR / 2]) < 200);
        check("comp outside kept",
                Math.abs(comp[1000] - base[1000]) < 200);
        // No click at the join: max step near boundary stays bounded.
        int maxStep = 0;
        for (int i = SR / 4 - 600; i < SR / 4 + 600; i++) {
            maxStep = Math.max(maxStep, Math.abs(comp[i] - comp[i - 1]));
        }
        check("comp join crossfaded (maxStep=" + maxStep + ")", maxStep < 4000);

        short[] punched = Takes.punchIn(base, sine(880, 0.25, 0.5),
                SR / 4, SR, 0.01);
        check("punch keeps length", punched.length == base.length);
        check("punch replaced middle",
                Math.abs(punched[SR / 4 + 6000]
                        - sine(880, 0.25, 0.5)[6000]) < 200);
        check("punch keeps head", Math.abs(punched[1000] - base[1000]) < 200);
        short[] extended = Takes.punchIn(sine(220, 0.5, 0.5),
                sine(440, 0.5, 0.5), SR / 2, SR, 0.01);
        check("punch extends length", extended.length == SR);

        Takes.LoopRecorder loop = new Takes.LoopRecorder(0, 4800);
        short[] chunk = sine(440, 0.3, 0.5); // 14400 = 3 passes
        int completed = loop.feed(chunk, 0, chunk.length);
        check("loop passes completed", completed == 3 && loop.takes.size() == 3);
        check("loop take length", loop.takes.get(0).pcm.length == 4800);
        loop.feed(chunk, 0, 2400);
        check("loop partial flushed", loop.finish(1000) && loop.takes.size() == 4);
        check("loop tiny partial dropped", !loop.finish(1000));

        String encoded = Takes.encodeRegions(regions);
        List<Takes.Region> decoded = Takes.decodeRegions(encoded);
        check("regions encode/decode", decoded.size() == 1
                && Math.abs(decoded.get(0).startSec - 0.25) < 1e-9);

        short[] a = new short[4800];
        Arrays.fill(a, (short) 10000);
        short[] b = new short[4800];
        Arrays.fill(b, (short) -10000);
        short[] mixed = Takes.crossfadeMix(a, b, 4800);
        check("crossfade start is a", mixed[0] > 9000);
        check("crossfade end approaches b", mixed[4799] < -9000);
        check("crossfade midpoint near zero", Math.abs(mixed[2400]) < 1500);
    }

    static void midi() {
        List<PitchEdit.Blob> blobs = Arrays.asList(
                blob(0.0, 0.5, 60, 60), blob(0.5, 1.0, 62, 62));
        blobs.get(1).timingShiftSec = 0.1;
        List<MidiExport.Note> notes = MidiExport.blobsToNotes(blobs, 0);
        check("midi notes count", notes.size() == 2);
        near("midi timing shift applied", notes.get(1).startSec, 0.6, 1e-9);
        check("midi velocity range",
                notes.get(0).velocity >= 30 && notes.get(0).velocity <= 127);
        byte[] smf = MidiExport.encode(notes, 120, "utAIte WR-25");
        check("midi header", smf[0] == 'M' && smf[1] == 'T'
                && smf[2] == 'h' && smf[3] == 'd');
        check("midi track chunk", smf[14] == 'M' && smf[15] == 'T'
                && smf[16] == 'r' && smf[17] == 'k');
        boolean hasNoteOn = false;
        for (byte v : smf) if ((v & 0xff) == 0x90) hasNoteOn = true;
        check("midi note-on present", hasNoteOn);
        check("midi empty notes still valid",
                MidiExport.encode(new ArrayList<>(), 120, "x").length > 22);
        PitchEdit.Blob muted = blob(0, 1, 60, 60);
        muted.muted = true;
        check("midi muted blob skipped",
                MidiExport.blobsToNotes(Arrays.asList(muted), 0).isEmpty());
    }

    static float[] stereoSine(double freq, double sec, double amp) {
        int frames = (int) Math.round(sec * SR);
        float[] out = new float[frames * 2];
        for (int i = 0; i < frames; i++) {
            float v = (float) (Math.sin(2 * Math.PI * freq * i / SR) * amp);
            out[i * 2] = v;
            out[i * 2 + 1] = v;
        }
        return out;
    }

    static void mastering() {
        float[] mix = stereoSine(100, 2, 0.5); // bass-heavy
        Mastering.BandProfile profile = Mastering.analyzeProfile(mix, SR);
        check("mastering low band dominates", profile.lowDb > profile.highDb);
        check("mastering lufs finite", profile.lufs > -40 && profile.lufs < 0);
        Mixer.Master master = new Mixer.Master();
        Mastering.Plan plan = Mastering.planProfile(mix, SR, master, "loud", 0.7);
        near("mastering profile target", plan.targetLufs, -8.5, 1e-9);
        check("mastering bass-heavy mix gets low cut", plan.eqLowDb < 0);
        check("mastering summary present", plan.summary.contains("LUFS"));
        Mastering.applyPlan(master, plan);
        check("mastering plan applied", master.loudness && master.limiter
                && master.targetLufs == -8.5);

        float[] reference = stereoSine(4000, 2, 0.5); // bright reference
        Mastering.Plan refPlan = Mastering.planReference(
                mix, reference, SR, new Mixer.Master(), 0.7);
        check("mastering reference brightens", refPlan.eqHighDb > 0);
        check("mastering reference target from ref",
                refPlan.targetLufs > -24 && refPlan.targetLufs <= -5);

        // Normalised export lands near target LUFS under ceiling.
        float[] quiet = stereoSine(1000, 2, 0.05);
        double gain = Mixer.normalizeExport(quiet, SR, -14, -1.0);
        double lufs = Mixer.measureLufs(quiet, SR);
        check("normalize export gain positive", gain > 0);
        near("normalize export lufs", lufs, -14, 1.5);
        check("normalize export true peak ceiling",
                Mixer.measureTruePeakDb(quiet) <= -0.9);
        float[] peakOnly = stereoSine(1000, 1, 0.25);
        Mixer.normalizeExport(peakOnly, SR, Double.NaN, -1.0);
        near("normalize peak only", Mixer.measureTruePeakDb(peakOnly), -1, 0.2);
    }

    static void flexTune() {
        near("flex off is identity", PitchEdit.flexCorrection(0.9, 10, 0), 0.9, 1e-9);
        check("flex reduces near-target correction",
                PitchEdit.flexCorrection(0.9, 10, 1) < 0.2);
        near("flex full correction far off",
                PitchEdit.flexCorrection(0.9, 80, 1), 0.9, 1e-9);
        check("flex monotonic in error",
                PitchEdit.flexCorrection(0.9, 30, 1)
                        < PitchEdit.flexCorrection(0.9, 45, 1));
    }

    static void renderIntegration() {
        // Automation volume ride in offline render: second half -24 dB.
        Mixer.Track track = new Mixer.Track("v", sine(440, 2, 0.5));
        Automation.upsert(track.automation, Automation.Param.VOLUME_DB, 0, 0);
        Automation.upsert(track.automation, Automation.Param.VOLUME_DB, 1, 0);
        Automation.upsert(track.automation, Automation.Param.VOLUME_DB, 1.01, -24);
        Automation.upsert(track.automation, Automation.Param.VOLUME_DB, 2, -24);
        Mixer.Master master = new Mixer.Master();
        master.normalize = false;
        float[] out = Mixer.render(Arrays.asList(track), SR, master);
        double first = 0, second = 0;
        for (int i = 0; i < SR; i++) first += out[i * 2] * out[i * 2];
        for (int i = SR; i < 2 * SR; i++) second += out[i * 2] * out[i * 2];
        check("render automation volume ride", second < first * 0.05);

        // Automation pan ride: left then right.
        Mixer.Track panTrack = new Mixer.Track("p", sine(440, 2, 0.5));
        Automation.upsert(panTrack.automation, Automation.Param.PAN, 0, -1);
        Automation.upsert(panTrack.automation, Automation.Param.PAN, 1, -1);
        Automation.upsert(panTrack.automation, Automation.Param.PAN, 1.01, 1);
        float[] panOut = Mixer.render(Arrays.asList(panTrack), SR, master);
        double lFirst = 0, rSecond = 0, lSecond = 0;
        for (int i = 0; i < SR; i++) lFirst += panOut[i * 2] * panOut[i * 2];
        for (int i = SR; i < 2 * SR; i++) {
            lSecond += panOut[i * 2] * panOut[i * 2];
            rSecond += panOut[i * 2 + 1] * panOut[i * 2 + 1];
        }
        check("render automation pan ride", lFirst > 0 && rSecond > lSecond * 10);

        // Send automation: reverb only in second half still renders wet.
        Mixer.Track sendTrack = new Mixer.Track("s", sine(440, 1, 0.5));
        sendTrack.reverb = 0;
        Automation.upsert(sendTrack.automation,
                Automation.Param.SEND_REVERB, 0, 0.8);
        float[] sendOut = Mixer.render(Arrays.asList(sendTrack), SR, master);
        double energy = 0;
        for (float v : sendOut) energy += v * v;
        check("render automation send from zero", energy > 0);

        // LiveMixer hears the same automation (volume -24 dB).
        Mixer.Track live = new Mixer.Track("l", sine(440, 1, 0.5));
        Automation.upsert(live.automation, Automation.Param.VOLUME_DB, 0, -24);
        LiveMixer liveMixer = new LiveMixer(SR);
        short[] block = new short[SR * 2];
        liveMixer.renderBlock(Arrays.asList(live), master, 1.0,
                0, SR, SR, block);
        double liveRms = rms(block, 9600, SR * 2 - 9600);
        check("live automation volume (rms=" + liveRms + ")", liveRms < 0.05);

        // Master EQ in render changes band balance.
        Mixer.Track bass = new Mixer.Track("b", sine(100, 1, 0.5));
        Mixer.Master eqMaster = new Mixer.Master();
        eqMaster.normalize = false;
        eqMaster.eqLowDb = -12;
        float[] eqOut = Mixer.render(Arrays.asList(bass), SR, eqMaster);
        float[] flatOut = Mixer.render(Arrays.asList(bass), SR, master);
        double eqEnergy = 0, flatEnergy = 0;
        for (int i = 9600; i < eqOut.length; i++) {
            eqEnergy += eqOut[i] * eqOut[i];
            flatEnergy += flatOut[i] * flatOut[i];
        }
        check("render master EQ cuts bass", eqEnergy < flatEnergy * 0.5);
    }
}
