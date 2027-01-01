package com.mct.waverec;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 歌声からの文字起こし（v2.15.0）。推論は端末内 whisper.cpp
 * （WhisperNative）で、音声を外部へ送らない。ここは純Javaの
 * パイプライン: 16kHz化、ASRセグメントのフレーズ境界への
 * スナップ、既存歌詞行との組み合わせ、LRC化。モデルは同梱せず、
 * 本人が押したときだけ任意ダウンロードする。
 */
public final class Transcribe {

    private Transcribe() {}

    // モデル: OpenAI Whisper base 多言語 q5_1 量子化（MIT）。
    // 配布元は whisper.cpp 公式の Hugging Face リポジトリ。
    public static final String MODEL_FILE = "ggml-base-q5_1.bin";
    public static final String MODEL_URL =
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"
                    + MODEL_FILE;
    public static final long MODEL_SIZE = 59707625L;
    public static final String MODEL_SHA256 =
            "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898";
    public static final String MODEL_LABEL =
            "Whisper base（多言語・約60MB・MIT）";

    public static final class Segment {
        public double startSec;
        public double endSec;
        public String text;

        public Segment(double startSec, double endSec, String text) {
            this.startSec = startSec;
            this.endSec = endSec;
            this.text = text == null ? "" : text.trim();
        }
    }

    public static final class Result {
        public final List<Segment> segments = new ArrayList<>();
        /** 既存歌詞行をタイミングに割り当てたか。 */
        public boolean usedExistingLyrics;
        public String message = "";

        public boolean ok() {
            return !segments.isEmpty();
        }

        public String plainText() {
            StringBuilder sb = new StringBuilder();
            for (Segment s : segments) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(s.text);
            }
            return sb.toString();
        }

        public String toLrc() {
            return Transcribe.toLrc(segments);
        }
    }

    /**
     * ボーカルPCMを whisper 用 16kHz float へ。offsetSec 分の
     * 無音を頭に足し、字幕タイミングの原点を伴奏と揃える。
     */
    public static float[] toWhisperPcm(short[] pcm, int sampleRate,
                                double offsetSec) {
        if (pcm == null || pcm.length == 0 || sampleRate <= 0) {
            return new float[0];
        }
        int lead = (int) Math.round(Math.max(0, offsetSec) * 16000);
        int outLen = lead + (int) Math.round(
                (double) pcm.length * 16000 / sampleRate);
        float[] out = new float[outLen];
        for (int i = lead; i < outLen; i++) {
            double src = (double) (i - lead) * sampleRate / 16000;
            int idx = (int) src;
            double frac = src - idx;
            int a = pcm[Math.min(idx, pcm.length - 1)];
            int b = pcm[Math.min(idx + 1, pcm.length - 1)];
            out[i] = (float) ((a + (b - a) * frac) / 32768.0);
        }
        return out;
    }

    /** 無音・極小音量なら true（推論を回す意味がない）。 */
    public static boolean isSilent(short[] pcm) {
        if (pcm == null || pcm.length == 0) return true;
        long sum = 0;
        int peak = 0;
        for (short s : pcm) {
            int v = Math.abs(s);
            if (v > peak) peak = v;
            sum += (long) v * v;
        }
        double rms = Math.sqrt((double) sum / pcm.length);
        return peak < 300 || rms < 40;
    }

    /**
     * ASRセグメントを整える。空・記号だけの行を落とし、開始/終了を
     * 音符ブロブ由来の有声区間（フレーズ）境界へ0.6秒以内で寄せる。
     * 既存歌詞の行数が一致すれば、文字起こしのタイミングに
     * 正しい歌詞行を割り当てる（合わなければ無理にやらない）。
     */
    public static Result buildResult(List<Segment> raw,
                              List<PitchEdit.Blob> blobs,
                              double vocalOffsetSec,
                              List<String> existingLyricLines) {
        Result result = new Result();
        if (raw == null) {
            result.message = "文字起こし結果が空でした";
            return result;
        }
        List<double[]> phrases =
                UtaiteFlow.voicedIntervals(blobs, vocalOffsetSec);
        for (Segment s : raw) {
            String text = cleanText(s.text);
            if (text.isEmpty()) continue;
            double start = Math.max(0, s.startSec);
            double end = Math.max(start + 0.1, s.endSec);
            start = snap(start, phrases, true);
            end = Math.max(start + 0.1, snap(end, phrases, false));
            result.segments.add(new Segment(start, end, text));
        }
        result.segments.sort((a, b) -> Double.compare(a.startSec, b.startSec));
        if (result.segments.isEmpty()) {
            result.message = "歌詞として読める部分がありませんでした。"
                    + "録音の音量と伴奏のかぶりを確認してください";
            return result;
        }
        if (existingLyricLines != null
                && existingLyricLines.size() == result.segments.size()) {
            for (int i = 0; i < result.segments.size(); i++) {
                result.segments.get(i).text = existingLyricLines.get(i);
            }
            result.usedExistingLyrics = true;
        }
        return result;
    }

    /** whisper の非音声表記（[音楽]、(拍手) 等）だけの行を空にする。 */
    public static String cleanText(String text) {
        if (text == null) return "";
        String t = text.trim();
        if (t.matches("^[\\[\\(（【].*[\\]\\)）】]$")) return "";
        return t.replaceAll("\\s+", " ");
    }

    private static double snap(double time, List<double[]> phrases,
                               boolean start) {
        double best = time;
        double bestDist = 0.6;
        for (double[] iv : phrases) {
            double boundary = start ? iv[0] : iv[1];
            double dist = Math.abs(boundary - time);
            if (dist < bestDist) {
                bestDist = dist;
                best = boundary;
            }
        }
        return best;
    }

    public static String toLrc(List<Segment> segments) {
        StringBuilder sb = new StringBuilder();
        for (Segment s : segments) {
            int totalCs = (int) Math.round(Math.max(0, s.startSec) * 100);
            sb.append(String.format(Locale.US, "[%02d:%02d.%02d]",
                    totalCs / 6000, (totalCs / 100) % 60, totalCs % 100));
            sb.append(s.text).append('\n');
        }
        return sb.toString();
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.1f MB",
                bytes / (1024.0 * 1024.0));
    }
}
