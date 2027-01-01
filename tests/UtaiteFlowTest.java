import com.mct.waverec.Mixer;
import com.mct.waverec.PitchEdit;
import com.mct.waverec.ProjectStore;
import com.mct.waverec.TrackRole;
import com.mct.waverec.UtaiteFlow;

import java.util.ArrayList;
import java.util.List;

/**
 * 歌ってみたフロー核の検証: 仕上げパイプライン、字幕タイミング推定、
 * 投稿文生成、音量連動モーション、立ち絵配置、プロジェクト保存。
 * 合成信号のみ。
 */
public class UtaiteFlowTest {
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

    /** デモ相当: 伴奏コード＋少しずれたボーカル。 */
    static List<Mixer.Track> demoTracks() {
        int[] notes = {60, 64, 67, 64, 69, 67, 64, 62};
        int[] detune = {35, -42, 28, 12, -38, 45, -20, 30};
        double noteSec = 1.1, gapSec = 0.18;
        int total = (int) ((noteSec + gapSec) * notes.length * SR);
        short[] vocal = new short[total];
        short[] backing = new short[total];
        int[][] chords = {{48, 52, 55}, {45, 48, 52}};
        for (int n = 0; n < notes.length; n++) {
            double freq = 440.0 * Math.pow(2,
                    (notes[n] + detune[n] / 100.0 - 69) / 12.0);
            int start = (int) (n * (noteSec + gapSec) * SR);
            int len = (int) (noteSec * SR);
            double phase = 0;
            for (int i = 0; i < len && start + i < total; i++) {
                double t = i / (double) SR;
                phase += 2 * Math.PI * freq / SR;
                double env = Math.min(1, t / 0.06)
                        * Math.min(1, (noteSec - t) / 0.12);
                double v = Math.sin(phase) * 0.62
                        + Math.sin(phase * 2) * 0.24;
                vocal[start + i] = (short) Math.round(v * env * 20000);
            }
            int[] chord = chords[(n / 4) % chords.length];
            int chordLen = (int) ((noteSec + gapSec) * SR);
            for (int i = 0; i < chordLen && start + i < total; i++) {
                double t = i / (double) SR;
                double v = 0;
                for (int midi : chord) {
                    v += Math.sin(2 * Math.PI * 440.0
                            * Math.pow(2, (midi - 69) / 12.0) * t) * 0.16;
                }
                backing[start + i] = (short) Math.round(v * 16000);
            }
        }
        List<Mixer.Track> tracks = new ArrayList<>();
        Mixer.Track acc = new Mixer.Track("伴奏", backing);
        acc.role = TrackRole.INSTRUMENT;
        tracks.add(acc);
        Mixer.Track vox = new Mixer.Track("ボーカル", vocal);
        vox.role = TrackRole.VOCAL;
        tracks.add(vox);
        return tracks;
    }

    public static void main(String[] args) {
        finishPipeline();
        subtitleTiming();
        postText();
        motion();
        geometry();
        styles();
        subtitleLayout();
        projectRoundTrip();
        System.out.println("UtaiteFlowTest: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    static void finishPipeline() {
        List<Mixer.Track> tracks = demoTracks();
        Mixer.Master master = new Mixer.Master();
        short[] vocalBefore = tracks.get(1).pcm.clone();
        UtaiteFlow.Snapshot snapshot =
                UtaiteFlow.snapshot(tracks, master, 1);
        UtaiteFlow.FinishResult r = UtaiteFlow.finish(
                tracks, master, SR, true, true, 4);
        check("finish ok", r.ok);
        check("finish pitch applied", r.pitchApplied);
        check("finish harmony added", r.harmonyAdded);
        check("finish track count 3", tracks.size() == 3);
        check("harmony length equals vocal length",
                tracks.get(2).pcm.length == tracks.get(1).pcm.length);
        check("finish harmony role",
                TrackRole.HARMONY.equals(tracks.get(2).role));
        check("finish vocal changed",
                !java.util.Arrays.equals(vocalBefore, tracks.get(1).pcm));
        check("finish vocal length kept",
                tracks.get(1).pcm.length == vocalBefore.length);
        near("finish target lufs", master.targetLufs, -8.5, 1e-9);
        check("finish loudness+limiter", master.loudness && master.limiter);
        check("finish blobs for subtitles", !r.vocalBlobs.isEmpty());
        check("finish summary plain words",
                r.summary.contains("投稿向けの音圧")
                        && !r.summary.contains("LUFS"));

        // ミックス実測: ラウドネスが目標近傍、ピークは天井以下。
        float[] mix = Mixer.render(tracks, SR, master);
        double lufs = Mixer.measureLufs(mix, SR);
        double peakDb = Mixer.measureTruePeakDb(mix);
        System.out.println("  mix lufs=" + lufs + " peakDb=" + peakDb);
        check("mix lufs near -8.5", Math.abs(lufs + 8.5) < 1.5);
        check("mix peak <= -0.9dB", peakDb <= -0.9);

        // Undoで仕上げ前に戻る。
        int selected = UtaiteFlow.restore(snapshot, tracks, master);
        check("undo track count", tracks.size() == 2);
        check("undo vocal restored",
                java.util.Arrays.equals(vocalBefore, tracks.get(1).pcm));
        check("undo selected", selected == 1);
        check("undo master loudness off", !master.loudness);

        // ハモリOFF・ピッチOFFでもミックスとマスターは入る。
        List<Mixer.Track> tracks2 = demoTracks();
        Mixer.Master master2 = new Mixer.Master();
        UtaiteFlow.FinishResult r2 = UtaiteFlow.finish(
                tracks2, master2, SR, false, false, 4);
        check("finish toggles off ok", r2.ok && !r2.pitchApplied
                && !r2.harmonyAdded && tracks2.size() == 2);
        check("finish toggles vocal untouched", java.util.Arrays.equals(
                demoTracks().get(1).pcm, tracks2.get(1).pcm));

        // 歌唱なしは失敗を返す（例外にしない）。
        List<Mixer.Track> onlyAcc = new ArrayList<>();
        onlyAcc.add(demoTracks().get(0));
        UtaiteFlow.FinishResult r3 = UtaiteFlow.finish(
                onlyAcc, new Mixer.Master(), SR, true, true, 4);
        check("finish without vocal fails softly", !r3.ok);
    }

    static PitchEdit.Blob blob(double start, double end) {
        PitchEdit.Blob b = new PitchEdit.Blob();
        b.startTime = start;
        b.endTime = end;
        b.rawMidi = 60;
        b.targetMidi = 60;
        return b;
    }

    static void subtitleTiming() {
        String lyrics = "あさのひかりに\nかぜのなかへ\nきみのこえが\nあしたもきっと";
        // 前奏2秒、フレーズが2つ（間に無音）。
        List<PitchEdit.Blob> blobs = new ArrayList<>();
        blobs.add(blob(2.0, 3.0));
        blobs.add(blob(3.2, 4.2));
        blobs.add(blob(6.0, 7.0));
        blobs.add(blob(7.2, 8.2));
        List<UtaiteFlow.LyricLine> lines = UtaiteFlow.estimateTiming(
                lyrics, blobs, null, SR, 0, 10, 0);
        check("subtitle line count", lines.size() == 4);
        check("subtitle starts after intro",
                lines.get(0).startSec >= 1.9 && lines.get(0).startSec < 2.6);
        boolean monotonic = true;
        for (int i = 1; i < lines.size(); i++) {
            if (lines.get(i).startSec < lines.get(i - 1).startSec) {
                monotonic = false;
            }
        }
        check("subtitle monotonic", monotonic);
        check("subtitle ends within duration",
                lines.get(3).endSec <= 8.6);
        check("subtitle index at time",
                UtaiteFlow.lineIndexAt(lines, lines.get(1).startSec + 0.05)
                        == 1);
        near("karaoke fraction mid",
                UtaiteFlow.karaokeFraction(lines.get(0),
                        (lines.get(0).startSec + lines.get(0).endSec) / 2),
                0.5, 0.01);

        // 手動ずらしが効く。
        List<UtaiteFlow.LyricLine> shifted = UtaiteFlow.estimateTiming(
                lyrics, blobs, null, SR, 0, 10, 0.5);
        near("subtitle offset applied",
                shifted.get(0).startSec - lines.get(0).startSec, 0.5, 1e-9);

        // ブロブなし・PCMなしは等分。
        List<UtaiteFlow.LyricLine> equal = UtaiteFlow.estimateTiming(
                lyrics, null, null, SR, 0, 20, 0);
        check("subtitle equal split", equal.size() == 4
                && equal.get(3).endSec <= 20
                && equal.get(0).startSec >= 0);

        // PCMエネルギー推定（前半無音・後半有声）。
        short[] pcm = new short[SR * 6];
        for (int i = SR * 3; i < pcm.length; i++) {
            pcm[i] = (short) (Math.sin(2 * Math.PI * 440.0 * i / SR)
                    * 12000);
        }
        List<UtaiteFlow.LyricLine> energy = UtaiteFlow.estimateTiming(
                "いちぎょうめ\nにぎょうめ", null, pcm, SR, 0, 6, 0);
        check("subtitle energy start", energy.size() == 2
                && energy.get(0).startSec > 2.5);

        check("lyrics empty", UtaiteFlow.estimateTiming(
                "  \n\n", blobs, null, SR, 0, 10, 0).isEmpty());
        check("lyric parse trims blanks",
                UtaiteFlow.parseLyricTexts(" a \n\n b \n").size() == 2);
    }

    static void postText() {
        String text = UtaiteFlow.postText("デモ曲");
        check("post has title", text.contains("『デモ曲』歌ってみた"));
        check("post has tags", text.contains("#歌ってみた")
                && text.contains("#デモ曲"));
        String noTitle = UtaiteFlow.postText("  ");
        check("post without title", noTitle.startsWith("歌ってみた")
                && noTitle.contains("#歌ってみた"));
        check("post strips spaces in tag",
                UtaiteFlow.postText("A B").contains("#AB"));
    }

    static void motion() {
        short[] pcm = new short[SR * 2];
        for (int i = SR; i < pcm.length; i++) {
            pcm[i] = (short) (Math.sin(2 * Math.PI * 440.0 * i / SR)
                    * 16000);
        }
        float[] env = UtaiteFlow.envelope(pcm, SR, 30);
        check("envelope length", env.length >= 59 && env.length <= 61);
        check("envelope silent head", env[5] == 0f);
        check("envelope loud tail", env[env.length - 2] > 0.5f);

        UtaiteFlow.Motion silent = UtaiteFlow.motionAt(
                env, 30, 0.3, 0, true, true);
        check("motion silent still", silent.mouth == 0
                && silent.scale == 1.0 && silent.dxFrac == 0
                && silent.rotationDeg == 0);
        UtaiteFlow.Motion loud = UtaiteFlow.motionAt(
                env, 30, 1.6, 0, true, true);
        check("motion loud mouth open", loud.mouth > 0.5);
        check("motion loud scale up", loud.scale > 1.0);
        UtaiteFlow.Motion off = UtaiteFlow.motionAt(
                env, 30, 1.6, 0, false, false);
        check("motion off still", off.mouth == 0 && off.scale == 1.0
                && off.dxFrac == 0 && off.rotationDeg == 0);
        check("mouth index closed", UtaiteFlow.mouthIndex(0, 3) == 0);
        check("mouth index open", UtaiteFlow.mouthIndex(1, 3) == 2);
        check("mouth index single", UtaiteFlow.mouthIndex(1, 1) == 0);
    }

    static void geometry() {
        double[] center = UtaiteFlow.characterRect(
                "center", 1.0, 0.67, 9.0 / 16);
        check("rect center inside", center[0] >= 0 && center[2] <= 1
                && center[1] >= 0 && center[3] <= 1);
        near("rect center cx", (center[0] + center[2]) / 2, 0.5, 0.02);
        double[] left = UtaiteFlow.characterRect(
                "left", 1.0, 0.67, 9.0 / 16);
        double[] right = UtaiteFlow.characterRect(
                "right", 1.0, 0.67, 9.0 / 16);
        check("rect left<right", left[0] < right[0]);
        double[] bottom = UtaiteFlow.characterRect(
                "bottom", 1.0, 0.67, 9.0 / 16);
        near("rect bottom touches", bottom[3], 1.0, 0.02);
        double[] big = UtaiteFlow.characterRect(
                "center", 1.6, 0.67, 16.0 / 9);
        check("rect landscape inside", big[0] >= 0 && big[2] <= 1
                && big[3] <= 1.01);
        check("style normalize", UtaiteFlow.STYLE_CHARACTER.equals(
                UtaiteFlow.normalizeStyle("bogus")));
        check("eight styles", UtaiteFlow.STYLE_IDS.length == 8);
    }

    static void styles() {
        // 8種のID/ラベル対応と正規化（未知・nullは既定へ）。
        check("style ids/labels same length",
                UtaiteFlow.STYLE_IDS.length
                        == UtaiteFlow.STYLE_LABELS.length);
        java.util.Set<String> ids = new java.util.HashSet<>(
                java.util.Arrays.asList(UtaiteFlow.STYLE_IDS));
        check("style ids unique", ids.size() == 8);
        boolean labelsOk = true;
        for (int i = 0; i < UtaiteFlow.STYLE_IDS.length; i++) {
            String id = UtaiteFlow.STYLE_IDS[i];
            if (!id.equals(UtaiteFlow.normalizeStyle(id))
                    || !UtaiteFlow.STYLE_LABELS[i].equals(
                            UtaiteFlow.styleLabel(id))
                    || UtaiteFlow.STYLE_LABELS[i].isEmpty()) {
                labelsOk = false;
            }
        }
        check("style id/label correspondence", labelsOk);
        check("full lyrics id/label",
                "full-lyrics".equals(UtaiteFlow.STYLE_FULL_LYRICS)
                        && "全歌詞".equals(UtaiteFlow.styleLabel(
                                UtaiteFlow.STYLE_FULL_LYRICS))
                        && UtaiteFlow.STYLE_FULL_LYRICS.equals(
                                UtaiteFlow.normalizeStyle("full-lyrics")));
        check("text pv id/label",
                "text-pv".equals(UtaiteFlow.STYLE_TEXT_PV)
                        && "文字PV".equals(UtaiteFlow.styleLabel(
                                UtaiteFlow.STYLE_TEXT_PV))
                        && UtaiteFlow.STYLE_TEXT_PV.equals(
                                UtaiteFlow.normalizeStyle("text-pv")));
        check("style normalize unknown/null",
                UtaiteFlow.STYLE_CHARACTER.equals(
                        UtaiteFlow.normalizeStyle("bogus"))
                        && UtaiteFlow.STYLE_CHARACTER.equals(
                                UtaiteFlow.normalizeStyle(null))
                        && UtaiteFlow.STYLE_CHARACTER.equals(
                                UtaiteFlow.normalizeStyle("")));

        // 全歌詞レイアウト: 少ない行は大きく、多い行は下限でスクロール。
        UtaiteFlow.FullLyricsLayout few =
                UtaiteFlow.fullLyricsLayout(1080, 1920, 6);
        UtaiteFlow.FullLyricsLayout many =
                UtaiteFlow.fullLyricsLayout(1080, 1920, 60);
        check("full lyrics few bigger", few.size > many.size);
        check("full lyrics floor readable", many.size >= 1080 * 0.034 - 1);
        check("full lyrics current bigger",
                few.currentSize > few.size);
        check("full lyrics portrait safe area",
                few.topFrac >= 0.15 && few.bottomFrac <= 0.72
                        && Math.abs(few.centerXFrac - 0.45) < 0.01
                        && few.maxWidth <= 1080 * 0.80);
        UtaiteFlow.FullLyricsLayout land =
                UtaiteFlow.fullLyricsLayout(1920, 1080, 20);
        check("full lyrics landscape safe area",
                land.bottomFrac <= 0.88 && land.maxWidth <= 1920 * 0.90
                        && land.size >= 1080 * 0.034 - 1);
        UtaiteFlow.FullLyricsLayout square =
                UtaiteFlow.fullLyricsLayout(1080, 1080, 20);
        check("full lyrics square safe area",
                square.bottomFrac <= 0.88 && square.topFrac >= 0.10);

        // 全歌詞の焦点: 開始前は0、行中はその行、間奏は前行で保持、
        // 切り替え前後は滑らかに中間値を取る。
        List<UtaiteFlow.LyricLine> lines = new ArrayList<>();
        lines.add(new UtaiteFlow.LyricLine("いち", 2, 4));
        lines.add(new UtaiteFlow.LyricLine("に", 4, 6));
        lines.add(new UtaiteFlow.LyricLine("さん", 10, 12));
        near("full focus before first",
                UtaiteFlow.fullLyricsFocus(lines, 0), 0, 1e-9);
        near("full focus in line",
                UtaiteFlow.fullLyricsFocus(lines, 5), 1, 1e-9);
        double mid = UtaiteFlow.fullLyricsFocus(lines, 4.05);
        check("full focus smooth transition", mid > 0 && mid < 1);
        near("full focus holds in gap",
                UtaiteFlow.fullLyricsFocus(lines, 8), 1, 1e-9);
        near("full focus after last",
                UtaiteFlow.fullLyricsFocus(lines, 20), 2, 1e-9);
        near("full focus empty",
                UtaiteFlow.fullLyricsFocus(new ArrayList<>(), 5), 0, 1e-9);

        // 文字PV: 演出はフレーズ番号で4種を循環する。
        check("text pv effects cycle",
                UtaiteFlow.textPvEffect(0) == UtaiteFlow.TEXT_PV_FADE
                        && UtaiteFlow.textPvEffect(1)
                                == UtaiteFlow.TEXT_PV_SLIDE
                        && UtaiteFlow.textPvEffect(2)
                                == UtaiteFlow.TEXT_PV_SCALE
                        && UtaiteFlow.textPvEffect(3)
                                == UtaiteFlow.TEXT_PV_TYPEWRITER
                        && UtaiteFlow.textPvEffect(4)
                                == UtaiteFlow.TEXT_PV_FADE);
        // 短いフレーズほど特大、長いものは最大3行。
        UtaiteFlow.TextPvLayout shortPv =
                UtaiteFlow.textPvLayout("ゆめ", 1080, 1920, 0);
        UtaiteFlow.TextPvLayout longPv = UtaiteFlow.textPvLayout(
                "あさのひかりにうたをのせてかぜのなかへあるきだそう",
                1080, 1920, 1);
        check("text pv short huge", shortPv.size > longPv.size * 1.8
                && shortPv.maxLines == 1);
        check("text pv long max 3 lines",
                longPv.maxLines >= 2 && longPv.maxLines <= 3
                        && longPv.size >= 1080 * 0.045 - 1);
        check("text pv portrait safe area",
                shortPv.centerYFrac >= 0.17 && shortPv.centerYFrac <= 0.72
                        && Math.abs(shortPv.centerXFrac - 0.45) < 0.01);
        // 縦位置はフレーズごとに少し変わる。
        double y0 = UtaiteFlow.textPvLayout("かぜのなかへ", 1920, 1080, 0)
                .centerYFrac;
        double y1 = UtaiteFlow.textPvLayout("かぜのなかへ", 1920, 1080, 1)
                .centerYFrac;
        check("text pv y varies by phrase", Math.abs(y0 - y1) > 0.02);
        // フレーズ選択: 開始前は-1、間奏は直前を保持。
        check("text pv index before first",
                UtaiteFlow.textPvPhraseIndex(lines, 1) == -1);
        check("text pv index in line",
                UtaiteFlow.textPvPhraseIndex(lines, 5) == 1);
        check("text pv index holds in gap",
                UtaiteFlow.textPvPhraseIndex(lines, 8) == 1);
        check("text pv index empty",
                UtaiteFlow.textPvPhraseIndex(new ArrayList<>(), 5) == -1);
        // 代表フレーズ: 特大にできる長さの中で最長。
        List<UtaiteFlow.LyricLine> rep = new ArrayList<>();
        rep.add(new UtaiteFlow.LyricLine("ゆめ", 0, 2));
        rep.add(new UtaiteFlow.LyricLine("かぜのなかへあるきだそう", 2, 4));
        rep.add(new UtaiteFlow.LyricLine("あ".repeat(40), 4, 6));
        check("representative phrase",
                UtaiteFlow.representativePhraseIndex(rep) == 1);
        check("representative empty",
                UtaiteFlow.representativePhraseIndex(
                        new ArrayList<>()) == -1);
    }

    static void subtitleLayout() {
        // 縦型9:16（分析: 56-84px・最大幅72-80%・下端65-72%・中心45%）。
        UtaiteFlow.SubtitleLayout p =
                UtaiteFlow.subtitleLayout(1080, 1920, false);
        check("subtitle portrait size 56-84px",
                p.currentSize >= 56 && p.currentSize <= 84);
        check("subtitle portrait bottom safe 65-72%",
                p.bottomFrac >= 0.65 && p.bottomFrac <= 0.72);
        check("subtitle portrait center 45%",
                Math.abs(p.centerXFrac - 0.45) < 0.01);
        check("subtitle next 60-75%",
                p.nextSize >= p.currentSize * 0.60
                        && p.nextSize <= p.currentSize * 0.75);
        check("subtitle portrait max width 72-80%",
                p.maxWidth >= 1080 * 0.72 && p.maxWidth <= 1080 * 0.80);
        // 横型16:9（分析: 下部型48-72px・最大幅84-90%・下端82-90%）。
        UtaiteFlow.SubtitleLayout l =
                UtaiteFlow.subtitleLayout(1920, 1080, false);
        check("subtitle landscape size 48-72px",
                l.currentSize >= 48 && l.currentSize <= 72);
        check("subtitle landscape bottom 82-90%",
                l.bottomFrac >= 0.82 && l.bottomFrac <= 0.90);
        check("subtitle landscape max width 84-90%",
                l.maxWidth >= 1920 * 0.84 && l.maxWidth <= 1920 * 0.90);
        // 正方形は中央からやや下。
        UtaiteFlow.SubtitleLayout s =
                UtaiteFlow.subtitleLayout(1080, 1080, false);
        check("subtitle square size", s.currentSize >= 56
                && s.bottomFrac >= 0.80 && s.bottomFrac <= 0.90);
        // カラオケ強調サイズ（縦72-96px / 横72-110px）。
        double kp = UtaiteFlow.subtitleLayout(1080, 1920, true).currentSize;
        double kl = UtaiteFlow.subtitleLayout(1920, 1080, true).currentSize;
        check("karaoke portrait 72-96px", kp >= 72 && kp <= 96);
        check("karaoke landscape 72-110px", kl >= 72 && kl <= 110);
        // カラオケは通常字幕より大きい。シンプル歌詞はさらに大きい。
        check("karaoke bigger", UtaiteFlow.subtitleLayout(1080, 1920, true)
                .currentSize > p.currentSize);
        check("center lyric biggest",
                UtaiteFlow.centerLyricSize(1080, 1920) > p.currentSize);

        // 折り返し: 短い行は1行、長い行は2行まで、空行は空。
        check("wrap short", UtaiteFlow.wrapLyric("かぜのなかへ", 11, 2)
                .size() == 1);
        List<String> longJa = UtaiteFlow.wrapLyric(
                "あさのひかりにうたをのせてかぜのなかへあるきだそう", 11, 2);
        check("wrap long ja two lines", longJa.size() == 2);
        boolean fits = true;
        for (String line : longJa) {
            if (UtaiteFlow.lyricUnits(line) > 11.6) fits = false;
        }
        check("wrap long ja fits", fits);
        // 2行折り返しは行長を均し、孤立した短い2行目を作らない。
        List<String> balanced = UtaiteFlow.wrapLyric(
                "かぜのなかへ あるきだそう", 10.8, 2);
        check("wrap balanced", balanced.size() == 2
                && balanced.get(0).equals("かぜのなかへ")
                && balanced.get(1).equals("あるきだそう"));
        check("wrap empty", UtaiteFlow.wrapLyric("  ", 11, 2).isEmpty());
        check("wrap null", UtaiteFlow.wrapLyric(null, 11, 2).isEmpty());
        // 英語は単語境界で切れ、単語が割れない。
        List<String> en = UtaiteFlow.wrapLyric(
                "walking through the morning light with you", 11, 2);
        check("wrap english two lines", en.size() == 2);
        check("wrap english word boundary",
                !en.get(0).endsWith("mornin")
                        && en.get(0).trim().endsWith("the")
                        || en.get(0).trim().endsWith("morning"));
        // 極端に長い行は…で終わり、行数は上限内。
        List<String> huge = UtaiteFlow.wrapLyric(
                "あ".repeat(80), 11, 2);
        check("wrap huge ellipsized", huge.size() == 2
                && huge.get(1).endsWith("…"));

        // プレビューfit: 縦は高さ、横は幅、正方形は短辺に張り付く。
        int[] fitP = UtaiteFlow.previewFit(760, 1000, 9, 16);
        check("preview fit portrait", fitP[1] == 1000 && fitP[0] == 562
                || fitP[0] == 563);
        int[] fitL = UtaiteFlow.previewFit(760, 1000, 16, 9);
        check("preview fit landscape", fitL[0] == 760 && fitL[1] == 427
                || fitL[1] == 428);
        int[] fitS = UtaiteFlow.previewFit(760, 1000, 1, 1);
        check("preview fit square", fitS[0] == 760 && fitS[1] == 760);
        int[] fitTall = UtaiteFlow.previewFit(760, 500, 9, 16);
        check("preview fit short box", fitTall[1] == 500
                && fitTall[0] < 760);
    }

    static void projectRoundTrip() {
        ProjectStore.ProjectData d = new ProjectStore.ProjectData();
        d.id = "ptest";
        d.name = "テスト";
        d.title = "デモ曲";
        d.videoStyle = UtaiteFlow.STYLE_KARAOKE;
        d.flowStep = 3;
        d.flowLyrics = "いちぎょうめ\nにぎょうめ";
        d.flowFinished = true;
        d.flowBgMode = "image";
        d.flowBgImageFile = "background.png";
        d.flowSubtitleOffsetSec = 0.5;
        d.flowCharacterFile = "character.png";
        d.flowMouthFiles.add("mouth_1.png");
        d.flowMouthFiles.add("../evil.png");
        d.flowCharacterMask = "circle";
        d.flowCharacterPosition = "left";
        d.flowCharacterScale = 1.25;
        d.flowCharacterOutline = true;
        d.flowSwayOn = false;
        d.flowSimpleMode = false;
        d.flowPitchStrength = 0.7;
        ProjectStore.ProjectData back =
                ProjectStore.fromJson(ProjectStore.toJson(d));
        check("project style", UtaiteFlow.STYLE_KARAOKE.equals(back.videoStyle));
        check("project flow step", back.flowStep == 3);
        check("project lyrics", back.flowLyrics.contains("にぎょうめ"));
        check("project finished", back.flowFinished);
        check("project bg", "background.png".equals(back.flowBgImageFile));
        near("project subtitle offset", back.flowSubtitleOffsetSec, 0.5, 1e-6);
        check("project character", "character.png".equals(
                back.flowCharacterFile));
        check("project mouth sanitized", back.flowMouthFiles.size() == 2
                && "evil.png".equals(back.flowMouthFiles.get(1)));
        check("project mask/position", "circle".equals(back.flowCharacterMask)
                && "left".equals(back.flowCharacterPosition));
        near("project scale", back.flowCharacterScale, 1.25, 1e-6);
        check("project toggles", back.flowCharacterOutline
                && !back.flowSwayOn && back.flowLipSyncOn);
        check("project mode saved", !back.flowSimpleMode
                && Math.abs(back.flowPitchStrength - 0.7) < 1e-6);
    }
}
