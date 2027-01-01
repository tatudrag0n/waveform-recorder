import com.mct.waverec.PitchEdit;
import com.mct.waverec.Transcribe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 文字起こしパイプライン（モックASRセグメント）のテスト。 */
public class TranscribeTest {
    static int passed = 0;
    static int failed = 0;

    static void check(String name, boolean cond) {
        if (cond) passed++;
        else { failed++; System.out.println("FAIL: " + name); }
    }

    static PitchEdit.Blob blob(double start, double end) {
        PitchEdit.Blob b = new PitchEdit.Blob();
        b.startTime = start;
        b.endTime = end;
        return b;
    }

    public static void main(String[] args) {
        // 16kHz化とオフセット無音
        short[] pcm = new short[48000];
        Arrays.fill(pcm, (short) 16384);
        float[] out = Transcribe.toWhisperPcm(pcm, 48000, 0.5);
        check("pcm length", out.length == 8000 + 16000);
        check("pcm lead silence", out[0] == 0f && out[7999] == 0f);
        check("pcm level", Math.abs(out[16000] - 0.5f) < 0.01f);
        check("pcm empty", Transcribe.toWhisperPcm(null, 48000, 0).length == 0);

        check("silent null", Transcribe.isSilent(null));
        check("silent zeros", Transcribe.isSilent(new short[1000]));
        check("not silent", !Transcribe.isSilent(pcm));

        // セグメント整形: 非音声表記の除去、フレーズ境界スナップ
        List<PitchEdit.Blob> blobs = Arrays.asList(
                blob(1.0, 2.0), blob(2.2, 3.5), blob(5.0, 7.0));
        List<Transcribe.Segment> raw = Arrays.asList(
                new Transcribe.Segment(0.0, 0.8, "[音楽]"),
                new Transcribe.Segment(1.2, 3.4, "  一行目  です "),
                new Transcribe.Segment(5.3, 6.8, "二行目"));
        Transcribe.Result r = Transcribe.buildResult(raw, blobs, 0, null);
        check("segments kept", r.segments.size() == 2);
        check("snap start to phrase", Math.abs(r.segments.get(0).startSec - 1.0) < 0.001);
        check("text cleaned", r.segments.get(0).text.equals("一行目 です"));
        check("no existing lyrics", !r.usedExistingLyrics);
        check("lrc", r.toLrc().startsWith("[00:01.00]一行目 です\n[00:05.00]二行目\n"));
        check("plain", r.plainText().equals("一行目 です\n二行目"));

        // 既存歌詞の行数が合えば割り当て、合わなければそのまま
        Transcribe.Result matched = Transcribe.buildResult(raw, blobs, 0,
                Arrays.asList("正しい一行目", "正しい二行目"));
        check("existing assigned", matched.usedExistingLyrics
                && matched.segments.get(1).text.equals("正しい二行目"));
        Transcribe.Result unmatched = Transcribe.buildResult(raw, blobs, 0,
                Arrays.asList("一行だけ"));
        check("existing not forced", !unmatched.usedExistingLyrics
                && unmatched.segments.get(0).text.equals("一行目 です"));

        // 空・無音系
        check("empty raw", !Transcribe.buildResult(null, blobs, 0, null).ok());
        check("only noise", !Transcribe.buildResult(
                Arrays.asList(new Transcribe.Segment(0, 1, "(拍手)")),
                blobs, 0, null).ok());
        check("clean bracket", Transcribe.cleanText("【間奏】").isEmpty());
        check("clean keeps lyric", Transcribe.cleanText("歌詞（コーラス）")
                .equals("歌詞（コーラス）"));

        // モデル情報
        check("model url", Transcribe.MODEL_URL.startsWith(
                "https://huggingface.co/ggerganov/whisper.cpp/"));
        check("model size label", Transcribe.formatSize(
                Transcribe.MODEL_SIZE).equals("56.9 MB"));
        check("sha length", Transcribe.MODEL_SHA256.length() == 64);

        System.out.println("TranscribeTest: " + passed + " passed, "
                + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
