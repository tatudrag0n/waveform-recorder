import com.mct.waverec.EditGeometry;
import com.mct.waverec.PitchEdit;

import java.util.ArrayList;
import java.util.List;

/** Desktop JVM checks for pitch-editor viewport/hit geometry. */
public class EditGeometryTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static PitchEdit.Blob blob(double s, double e, int midi) {
        PitchEdit.Blob b = new PitchEdit.Blob();
        b.startTime = s;
        b.endTime = e;
        b.rawMidi = midi;
        b.targetMidi = midi;
        return b;
    }

    public static void main(String[] args) {
        // Default viewport: long take shows a finger-sized window.
        EditGeometry.Viewport vp = new EditGeometry.Viewport(60);
        check("default window 8s", Math.abs(vp.window - 8) < 0.01);
        check("default start 0", vp.start == 0);
        EditGeometry.Viewport shortVp = new EditGeometry.Viewport(6);
        check("short take fits whole", Math.abs(shortVp.window - 6) < 0.01);

        // Zoom keeps the anchor time at the same fraction.
        vp.window = 10;
        vp.start = 10;
        double anchor = 14;
        double fracBefore = (anchor - vp.start) / vp.window;
        vp.zoom(2.0, anchor);
        double fracAfter = (anchor - vp.start) / vp.window;
        check("zoom halves window", Math.abs(vp.window - 5) < 0.01);
        check("zoom keeps anchor", Math.abs(fracBefore - fracAfter) < 0.01);

        // Zoom limits.
        vp.zoom(1000, 14);
        check("zoom-in floor 1.5s", Math.abs(vp.window - 1.5) < 0.01);
        vp.zoom(0.0001, 14);
        check("zoom-out cap = duration", Math.abs(vp.window - 60) < 0.01);
        check("zoom-out start clamped", vp.start == 0);

        // Pan clamps at both ends.
        vp.window = 10;
        vp.panBy(-100);
        check("pan clamps left", vp.start == 0);
        vp.panBy(1000);
        check("pan clamps right", Math.abs(vp.start - 50) < 0.01);

        // Time<->x round trip.
        vp.start = 20;
        vp.window = 8;
        double x = vp.timeToX(24, 100, 800);
        check("timeToX centre", Math.abs(x - 500) < 0.01);
        check("xToTime round trip",
                Math.abs(vp.xToTime(x, 100, 800) - 24) < 0.001);

        // Follow keeps playhead inside the window.
        vp.follow(24);
        check("follow no-op inside", Math.abs(vp.start - 20) < 0.01);
        vp.follow(40);
        check("follow pans to playhead",
                40 >= vp.start && 40 <= vp.end());

        // Hit testing: short note still gets a finger-sized target.
        List<PitchEdit.Blob> blobs = new ArrayList<>();
        blobs.add(blob(1.0, 1.2, 60));
        blobs.add(blob(2.0, 3.0, 64));
        blobs.add(blob(5.0, 6.0, 67));
        EditGeometry.Viewport hv = new EditGeometry.Viewport(10);
        hv.fitAll();
        // left=0 width=1000 => 100px per second; top=0 height=240,
        // midi 55..79 (range 24) => 10px rows.
        double y60 = 240 - (60 - 55 + 0.5) * 10;
        PitchEdit.Blob hit = EditGeometry.hitBlob(blobs, hv,
                110, y60, 0, 1000, 0, 240, 55, 79, 120);
        check("hit short blob centre", hit == blobs.get(0));
        // 40px right of the short blob (outside its 20px body) still hits.
        hit = EditGeometry.hitBlob(blobs, hv,
                150, y60, 0, 1000, 0, 240, 55, 79, 120);
        check("hit expanded target", hit == blobs.get(0));
        // Far away misses.
        hit = EditGeometry.hitBlob(blobs, hv,
                900, 20, 0, 1000, 0, 240, 55, 79, 120);
        check("miss far point", hit == null);
        // Nearest wins between adjacent notes.
        double y64 = 240 - (64 - 55 + 0.5) * 10;
        hit = EditGeometry.hitBlob(blobs, hv,
                250, y64, 0, 1000, 0, 240, 55, 79, 120);
        check("hit second blob", hit == blobs.get(1));

        // Drag snapping.
        check("drag up 2 rows = +2",
                EditGeometry.dragSemitones(200, 180, 10) == 2);
        check("drag down 1 row = -1",
                EditGeometry.dragSemitones(200, 212, 10) == -1);
        check("drag tiny = 0",
                EditGeometry.dragSemitones(200, 203, 10) == 0);

        // Nearest index for prev/next.
        check("nearest inside", EditGeometry.nearestIndex(blobs, 2.5) == 1);
        check("nearest before first",
                EditGeometry.nearestIndex(blobs, 0) == 0);
        check("nearest after last",
                EditGeometry.nearestIndex(blobs, 9) == 2);

        // Split blob.
        List<PitchEdit.Blob> split = new ArrayList<>();
        PitchEdit.Blob whole = blob(1.0, 3.0, 62);
        whole.centsOffset = 20;
        split.add(whole);
        PitchEdit.Blob right = PitchEdit.splitBlob(split, whole, 2.0);
        check("split creates right half", right != null && split.size() == 2);
        check("split edges meet",
                Math.abs(whole.endTime - 2.0) < 0.001
                        && Math.abs(right.startTime - 2.0) < 0.001);
        check("split keeps cents", right.centsOffset == 20);
        check("split too close to edge rejected",
                PitchEdit.splitBlob(split, whole, 1.02) == null);

        // Muted blob silences its region even at zero correction.
        short[] pcm = new short[48000];
        java.util.Arrays.fill(pcm, (short) 10000);
        PitchEdit.Analysis a = new PitchEdit.Analysis();
        a.sampleRate = 48000;
        a.duration = 1.0;
        List<PitchEdit.Blob> muted = new ArrayList<>();
        PitchEdit.Blob mb = blob(0.25, 0.75, 60);
        mb.muted = true;
        muted.add(mb);
        short[] out = PitchEdit.synthesize(pcm, a, muted, 0.0, 25);
        check("mute silences centre", out[24000] == 0);
        check("mute keeps outside", out[1000] == 10000);
        check("mute input untouched", pcm[24000] == 10000);

        // Cents offset moves the effective target.
        PitchEdit.Blob cb = blob(0, 1, 60);
        cb.centsOffset = -35;
        check("targetPitch with cents",
                Math.abs(cb.targetPitch() - 59.65) < 0.001);

        System.out.println("EditGeometryTest: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
