package com.mct.waverec;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 歌ってみた一気通貫フローの純Java核（Android非依存・単体テスト対象）。
 *
 * <p>担当: フロー設定の保持、歌詞字幕のタイミング自動推定、ワンタップ
 * 仕上げ（弱めピッチ補正→上下ハモリ→おまかせミックス→-8.5 LUFS
 * マスター）とそのUndoスナップショット、投稿文生成、立ち絵の
 * 音量連動モーション（口パク・揺れ）の包絡計算、立ち絵配置の幾何。
 * 描画とファイル入出力は MainActivity / VideoExporter 側。
 */
public final class UtaiteFlow {

    private UtaiteFlow() {}

    // ------------------------------------------------------------- styles

    public static final String STYLE_CHARACTER = "character"; // 立ち絵＋歌詞
    public static final String STYLE_WAVEFORM = "waveform";   // 波形＋歌詞
    public static final String STYLE_TRACKS = "tracks";       // トラック映像
    public static final String STYLE_KARAOKE = "karaoke";     // カラオケ字幕
    public static final String STYLE_LYRICS = "lyrics";       // シンプル歌詞
    public static final String STYLE_JACKET = "jacket";       // ジャケット風
    public static final String STYLE_FULL_LYRICS = "full-lyrics"; // 全歌詞
    public static final String STYLE_TEXT_PV = "text-pv";     // 文字PV

    public static final String[] STYLE_IDS = {
            STYLE_CHARACTER, STYLE_WAVEFORM, STYLE_TRACKS,
            STYLE_KARAOKE, STYLE_LYRICS, STYLE_JACKET,
            STYLE_FULL_LYRICS, STYLE_TEXT_PV};
    public static final String[] STYLE_LABELS = {
            "立ち絵＋歌詞", "波形＋歌詞", "トラック映像",
            "カラオケ字幕", "シンプル歌詞", "ジャケット風",
            "全歌詞", "文字PV"};

    public static String normalizeStyle(String id) {
        if (id != null) {
            for (String s : STYLE_IDS) if (s.equals(id)) return id;
        }
        return STYLE_CHARACTER;
    }

    public static String styleLabel(String id) {
        String n = normalizeStyle(id);
        for (int i = 0; i < STYLE_IDS.length; i++) {
            if (STYLE_IDS[i].equals(n)) return STYLE_LABELS[i];
        }
        return STYLE_LABELS[0];
    }

    // ------------------------------------------------------------- settings

    /** フロー全体の設定。プロジェクトに保存され、途中再開できる。 */
    public static final class Settings {
        /** 0伴奏 1録音 2仕上げ 3動画 4投稿 */
        public int step = 0;
        public String lyrics = "";
        /**
         * 同期歌詞の生LRC（LRCLIB取り込み時）。行テキストが
         * lyrics と一致する間だけ字幕タイミングに使うので、
         * 歌詞を編集すれば自動で推定に戻る。
         */
        public String lyricsSyncedLrc = "";
        /** 歌詞の入手元: "" / "lrclib" / "paste" / "transcribe" */
        public String lyricsSource = "";
        public String lyricsTrackName = "";
        public String lyricsArtistName = "";
        /** かんたんモード（既定）/ くわしくモード。 */
        public boolean simpleMode = true;
        public boolean pitchOn = true;
        /** 音程補正の強さ 0..1（くわしくモードで調整）。 */
        public double pitchStrength = 0.45;
        public boolean harmonyOn = true;
        public boolean finished = false;
        public String styleId = STYLE_CHARACTER;
        /** 背景: theme（テーマ単色）/ image（画像） */
        public String bgMode = "theme";
        public String bgImageFile = "";
        /** 字幕の手動ずらし（秒、正で遅らせる） */
        public double subtitleOffsetSec = 0;
        // 立ち絵
        public boolean characterOn = true;
        public String characterFile = "";
        /** 口差分（閉→開の順、最大4枚）。空なら音量連動の動きのみ。 */
        public final List<String> mouthFiles = new ArrayList<>();
        /** none（透過そのまま）/ circle / rect */
        public String characterMask = "none";
        /** center / left / right / bottom */
        public String characterPosition = "center";
        /** 大きさ 0.4..1.6（1=標準） */
        public double characterScale = 1.0;
        /** プレビュー直接ドラッグの位置ずれ（画面幅/高さ比 -0.5..0.5）。 */
        public double characterOffsetX = 0;
        public double characterOffsetY = 0;
        public boolean characterShadow = true;
        public boolean characterOutline = false;
        public boolean lipSyncOn = true;
        public boolean swayOn = true;
        // YouTubeカラオケ（公式埋め込み再生＋歌声だけ録音）。
        // 伴奏は書き出しに含まれない。空なら未選択。
        public String ytVideoId = "";
        public String ytTitle = "";
        public String ytChannel = "";
        /** ずれ補正ms（-1000..1000、+で歌唱を前にずらす）。 */
        public int ytOffsetMs = 0;

        public boolean hasYoutube() {
            return YoutubeKaraoke.isValidVideoId(ytVideoId);
        }

        public Settings copy() {
            Settings s = new Settings();
            s.step = step;
            s.lyrics = lyrics;
            s.lyricsSyncedLrc = lyricsSyncedLrc;
            s.lyricsSource = lyricsSource;
            s.lyricsTrackName = lyricsTrackName;
            s.lyricsArtistName = lyricsArtistName;
            s.simpleMode = simpleMode;
            s.pitchOn = pitchOn;
            s.pitchStrength = pitchStrength;
            s.harmonyOn = harmonyOn;
            s.finished = finished;
            s.styleId = styleId;
            s.bgMode = bgMode;
            s.bgImageFile = bgImageFile;
            s.subtitleOffsetSec = subtitleOffsetSec;
            s.characterOn = characterOn;
            s.characterFile = characterFile;
            s.mouthFiles.addAll(mouthFiles);
            s.characterMask = characterMask;
            s.characterPosition = characterPosition;
            s.characterScale = characterScale;
            s.characterOffsetX = characterOffsetX;
            s.characterOffsetY = characterOffsetY;
            s.characterShadow = characterShadow;
            s.characterOutline = characterOutline;
            s.lipSyncOn = lipSyncOn;
            s.swayOn = swayOn;
            s.ytVideoId = ytVideoId;
            s.ytTitle = ytTitle;
            s.ytChannel = ytChannel;
            s.ytOffsetMs = ytOffsetMs;
            return s;
        }

        public boolean hasCharacter() {
            return characterOn && characterFile != null
                    && !characterFile.isEmpty();
        }
    }

    public static final String[] STEP_LABELS =
            {"伴奏", "録音", "仕上げ", "動画", "投稿"};

    // ------------------------------------------------------------- lyrics

    public static final class LyricLine {
        public String text = "";
        public double startSec;
        public double endSec;

        public LyricLine() {}

        public LyricLine(String text, double startSec, double endSec) {
            this.text = text;
            this.startSec = startSec;
            this.endSec = endSec;
        }
    }

    /** 貼られた歌詞を行に割る。空行は落とす（字幕は行単位）。 */
    public static List<String> parseLyricTexts(String lyrics) {
        List<String> out = new ArrayList<>();
        if (lyrics == null) return out;
        for (String raw : lyrics.split("\\r?\\n", -1)) {
            String line = raw.trim();
            if (!line.isEmpty()) out.add(line);
        }
        return out;
    }

    /**
     * 字幕タイミング自動推定。歌唱の音符ブロブ（無音区間で区切られた
     * 有声区間）の総有声時間へ、各行を文字数比例で割り付ける。
     * ブロブが無ければ歌唱PCMのエネルギー区間、それも無ければ
     * 全尺の等分。offsetSec は手動ずらし。
     */
    public static List<LyricLine> estimateTiming(String lyrics,
                                                 List<PitchEdit.Blob> blobs,
                                                 short[] vocalPcm,
                                                 int sampleRate,
                                                 double vocalOffsetSec,
                                                 double durationSec,
                                                 double offsetSec) {
        List<String> texts = parseLyricTexts(lyrics);
        List<LyricLine> out = new ArrayList<>();
        if (texts.isEmpty() || durationSec <= 0) return out;

        List<double[]> voiced = voicedIntervals(blobs, vocalOffsetSec);
        if (voiced.isEmpty() && vocalPcm != null && sampleRate > 0) {
            voiced = energyIntervals(vocalPcm, sampleRate, vocalOffsetSec);
        }
        // 有声区間を duration 内に丸める。
        List<double[]> clipped = new ArrayList<>();
        double totalVoiced = 0;
        for (double[] iv : voiced) {
            double a = Math.max(0, Math.min(durationSec, iv[0]));
            double b = Math.max(0, Math.min(durationSec, iv[1]));
            if (b - a >= 0.05) {
                clipped.add(new double[]{a, b});
                totalVoiced += b - a;
            }
        }

        double[] weights = new double[texts.size()];
        double weightSum = 0;
        for (int i = 0; i < texts.size(); i++) {
            weights[i] = Math.max(2, texts.get(i).length());
            weightSum += weights[i];
        }

        if (clipped.isEmpty() || totalVoiced <= 0) {
            // 等分（前後に少し余白）。
            double margin = Math.min(1.0, durationSec * 0.05);
            double span = Math.max(0.1, durationSec - margin * 2);
            double cursor = margin;
            for (int i = 0; i < texts.size(); i++) {
                double len = span * weights[i] / weightSum;
                out.add(new LyricLine(texts.get(i),
                        cursor + offsetSec, cursor + len + offsetSec));
                cursor += len;
            }
            return out;
        }

        // 有声時間軸（無音を詰めた軸）で割り付け、実時間へ戻す。
        double cursor = 0;
        for (int i = 0; i < texts.size(); i++) {
            double len = totalVoiced * weights[i] / weightSum;
            double start = voicedToReal(clipped, cursor);
            double end = voicedToReal(clipped, cursor + len);
            if (end <= start) end = start + 0.2;
            out.add(new LyricLine(texts.get(i),
                    start + offsetSec, end + offsetSec));
            cursor += len;
        }
        return out;
    }

    // ------------------------------------------------- synced lyrics (LRC)

    /**
     * LRC形式の同期歌詞を行タイミングへ変換する。
     * [mm:ss.xx] / [mm:ss.xxx] / [mm:ss]、1行に複数タイムスタンプ、
     * [offset:±ms]、行内ワードタグ &lt;mm:ss.xx&gt; の除去に対応。
     * 空行（間奏マーカー）は前行の終了時刻としてだけ使い、
     * 結果には含めない。終了は次行開始まで（最大8秒で打ち切り、
     * 間奏で字幕が張り付かないようにする）。最終行は+4秒。
     */
    public static List<LyricLine> parseLrc(String lrc) {
        List<LyricLine> entries = new ArrayList<>();
        if (lrc == null || lrc.trim().isEmpty()) return entries;
        double offsetSec = 0;
        for (String raw : lrc.split("\\r?\\n", -1)) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            java.util.regex.Matcher offset = java.util.regex.Pattern
                    .compile("^\\[offset:\\s*([+-]?\\d+)\\s*\\]$",
                            java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(line);
            if (offset.matches()) {
                try {
                    offsetSec = Long.parseLong(offset.group(1)) / 1000.0;
                } catch (NumberFormatException ignored) {
                    offsetSec = 0;
                }
                continue;
            }
            List<Double> stamps = new ArrayList<>();
            int pos = 0;
            while (pos < line.length() && line.charAt(pos) == '[') {
                int close = line.indexOf(']', pos);
                if (close < 0) break;
                Double stamp = parseLrcStamp(
                        line.substring(pos + 1, close));
                if (stamp == null) break;
                stamps.add(stamp);
                pos = close + 1;
            }
            if (stamps.isEmpty()) continue; // メタタグ・非同期行
            String text = line.substring(pos)
                    .replaceAll("<\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?>", "")
                    .trim();
            for (double stamp : stamps) {
                entries.add(new LyricLine(text,
                        Math.max(0, stamp - offsetSec), 0));
            }
        }
        entries.sort((a, b) -> Double.compare(a.startSec, b.startSec));
        List<LyricLine> out = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            LyricLine e = entries.get(i);
            double next = i + 1 < entries.size()
                    ? entries.get(i + 1).startSec : e.startSec + 4.0;
            e.endSec = Math.min(next, e.startSec + 8.0);
            if (e.endSec <= e.startSec) e.endSec = e.startSec + 0.2;
            if (!e.text.isEmpty()) out.add(e);
        }
        return out;
    }

    private static Double parseLrcStamp(String inside) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?$")
                .matcher(inside.trim());
        if (!m.matches()) return null;
        try {
            double sec = Long.parseLong(m.group(1)) * 60.0
                    + Long.parseLong(m.group(2));
            String frac = m.group(3);
            if (frac != null) {
                double scale = frac.length() == 1 ? 10.0
                        : frac.length() == 2 ? 100.0 : 1000.0;
                sec += Long.parseLong(frac) / scale;
            }
            return sec;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 同期歌詞の行テキストだけを歌詞欄用に取り出す。 */
    public static String lrcPlainText(String lrc) {
        StringBuilder sb = new StringBuilder();
        for (LyricLine line : parseLrc(lrc)) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(line.text);
        }
        return sb.toString();
    }

    /**
     * 字幕行の決定。同期歌詞（LRC）の行が現在の歌詞と一致すれば
     * そのタイミングを優先し、合わなければ（編集済み等）従来の
     * 自動推定へ戻す。offsetSec の全体ずらしはどちらにも効く。
     */
    public static List<LyricLine> subtitleLines(Settings settings,
                                                List<PitchEdit.Blob> blobs,
                                                short[] vocalPcm,
                                                int sampleRate,
                                                double vocalOffsetSec,
                                                double durationSec) {
        if (settings == null) return new ArrayList<>();
        List<LyricLine> synced = parseLrc(settings.lyricsSyncedLrc);
        List<String> texts = parseLyricTexts(settings.lyrics);
        boolean matches = !synced.isEmpty()
                && synced.size() == texts.size();
        if (matches) {
            for (int i = 0; i < texts.size(); i++) {
                if (!synced.get(i).text.equals(texts.get(i))) {
                    matches = false;
                    break;
                }
            }
        }
        if (matches) {
            List<LyricLine> out = new ArrayList<>();
            for (LyricLine line : synced) {
                double start = line.startSec + settings.subtitleOffsetSec;
                double end = line.endSec + settings.subtitleOffsetSec;
                if (durationSec > 0) {
                    start = Math.min(start, durationSec);
                    end = Math.min(end, durationSec);
                }
                if (end <= start) end = start + 0.2;
                out.add(new LyricLine(line.text, start, end));
            }
            return out;
        }
        return estimateTiming(settings.lyrics, blobs, vocalPcm,
                sampleRate, vocalOffsetSec, durationSec,
                settings.subtitleOffsetSec);
    }

    /** ブロブを無音ギャップ0.45秒未満でつないだ有声区間。 */
    static List<double[]> voicedIntervals(List<PitchEdit.Blob> blobs,
                                          double offsetSec) {
        List<double[]> out = new ArrayList<>();
        if (blobs == null) return out;
        List<PitchEdit.Blob> sorted = new ArrayList<>(blobs);
        sorted.sort((a, b) -> Double.compare(a.startTime, b.startTime));
        for (PitchEdit.Blob b : sorted) {
            if (b == null || b.muted) continue;
            double a = b.startTime + b.timingShiftSec + offsetSec;
            double e = b.endTime + b.timingShiftSec + offsetSec;
            if (e <= a) continue;
            if (!out.isEmpty() && a - out.get(out.size() - 1)[1] < 0.45) {
                double[] last = out.get(out.size() - 1);
                last[1] = Math.max(last[1], e);
            } else {
                out.add(new double[]{a, e});
            }
        }
        return out;
    }

    /** PCMのRMS包絡から有声らしい区間を拾う（ブロブが無いとき用）。 */
    static List<double[]> energyIntervals(short[] pcm, int sampleRate,
                                          double offsetSec) {
        List<double[]> out = new ArrayList<>();
        int hop = Math.max(1, sampleRate / 20); // 50ms
        int frames = pcm.length / hop;
        if (frames == 0) return out;
        double[] rms = new double[frames];
        double max = 0;
        for (int i = 0; i < frames; i++) {
            double sum = 0;
            int from = i * hop;
            int to = Math.min(pcm.length, from + hop);
            for (int k = from; k < to; k++) {
                double v = pcm[k] / 32768.0;
                sum += v * v;
            }
            rms[i] = Math.sqrt(sum / Math.max(1, to - from));
            max = Math.max(max, rms[i]);
        }
        if (max <= 0) return out;
        double gate = Math.max(0.004, max * 0.12);
        int runStart = -1;
        for (int i = 0; i <= frames; i++) {
            boolean on = i < frames && rms[i] >= gate;
            if (on && runStart < 0) runStart = i;
            if (!on && runStart >= 0) {
                double a = runStart * (double) hop / sampleRate + offsetSec;
                double b = i * (double) hop / sampleRate + offsetSec;
                if (b - a >= 0.15) {
                    if (!out.isEmpty()
                            && a - out.get(out.size() - 1)[1] < 0.45) {
                        out.get(out.size() - 1)[1] = b;
                    } else {
                        out.add(new double[]{a, b});
                    }
                }
                runStart = -1;
            }
        }
        return out;
    }

    private static double voicedToReal(List<double[]> intervals,
                                       double voicedT) {
        double acc = 0;
        for (double[] iv : intervals) {
            double len = iv[1] - iv[0];
            if (voicedT <= acc + len) return iv[0] + (voicedT - acc);
            acc += len;
        }
        return intervals.get(intervals.size() - 1)[1];
    }

    /** timeSec に表示する行のindex（無ければ-1）。 */
    public static int lineIndexAt(List<LyricLine> lines, double timeSec) {
        if (lines == null) return -1;
        for (int i = 0; i < lines.size(); i++) {
            LyricLine l = lines.get(i);
            if (timeSec >= l.startSec && timeSec < l.endSec) return i;
        }
        return -1;
    }

    /** カラオケ色変わりの進み具合 0..1。 */
    public static double karaokeFraction(LyricLine line, double timeSec) {
        if (line == null || line.endSec <= line.startSec) return 0;
        double f = (timeSec - line.startSec) / (line.endSec - line.startSec);
        return Math.max(0, Math.min(1, f));
    }

    // ------------------------------------------------------------- post text

    /** 投稿文の雛形（曲名とタグのみ。本文は本人が書く）。 */
    public static String postText(String title) {
        return postText(title, null);
    }

    /**
     * YouTubeカラオケ使用時は元動画リンク＋クレジット欄を足す。
     * settings が null / 動画未選択なら従来どおり。
     */
    public static String postText(String title, Settings settings) {
        String t = title == null ? "" : title.trim();
        StringBuilder sb = new StringBuilder();
        if (!t.isEmpty()) {
            sb.append("『").append(t).append("』歌ってみた\n\n");
        } else {
            sb.append("歌ってみた\n\n");
        }
        if (settings != null && settings.hasYoutube()) {
            sb.append(YoutubeKaraoke.creditText(settings.ytTitle,
                    settings.ytChannel, settings.ytVideoId));
            sb.append("\n\n");
        }
        sb.append("#歌ってみた #歌い手");
        if (!t.isEmpty()) {
            String tag = t.replaceAll("[\\s#＃]+", "");
            if (!tag.isEmpty()) sb.append(" #").append(tag);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------- finish

    public static final class FinishResult {
        public boolean ok;
        public String summary = "";
        public int vocalIndex = -1;
        public boolean pitchApplied;
        public boolean harmonyAdded;
        public String keyLabel = "";
        /** 字幕推定に使う歌唱ブロブ（仕上げ前の解析）。 */
        public List<PitchEdit.Blob> vocalBlobs = new ArrayList<>();
        public double vocalOffsetSec;
    }

    /** 仕上げ前の状態。Undoで丸ごと戻す（上書きにしない）。 */
    public static final class Snapshot {
        final List<Mixer.Track> tracks = new ArrayList<>();
        final Mixer.Master master = new Mixer.Master();
        int selectedTrack;
    }

    public static Snapshot snapshot(List<Mixer.Track> tracks,
                                    Mixer.Master master, int selectedTrack) {
        Snapshot s = new Snapshot();
        for (Mixer.Track t : tracks) s.tracks.add(copyTrack(t));
        copyMaster(master, s.master);
        s.selectedTrack = selectedTrack;
        return s;
    }

    /** スナップショットを現在のリストへ戻す。戻り値は選択index。 */
    public static int restore(Snapshot s, List<Mixer.Track> tracks,
                              Mixer.Master master) {
        if (s == null) return -1;
        tracks.clear();
        for (Mixer.Track t : s.tracks) tracks.add(copyTrack(t));
        copyMaster(s.master, master);
        return Math.max(-1, Math.min(s.selectedTrack, tracks.size() - 1));
    }

    static Mixer.Track copyTrack(Mixer.Track t) {
        Mixer.Track c = new Mixer.Track(t.name,
                t.pcm == null ? new short[0] : t.pcm.clone());
        c.gainDb = t.gainDb;
        c.pan = t.pan;
        c.eqLowDb = t.eqLowDb;
        c.eqMidDb = t.eqMidDb;
        c.eqHighDb = t.eqHighDb;
        c.comp = t.comp;
        c.reverb = t.reverb;
        c.mute = t.mute;
        c.solo = t.solo;
        c.offsetMs = t.offsetMs;
        c.role = t.role;
        c.deess = t.deess;
        c.saturation = t.saturation;
        c.doubler = t.doubler;
        c.delay = t.delay;
        c.automation = Automation.decode(Automation.encode(t.automation));
        c.compRegions.addAll(Takes.decodeRegions(
                Takes.encodeRegions(t.compRegions)));
        for (Takes.Take take : t.takes) {
            Takes.Take ct = new Takes.Take(take.name,
                    take.pcm == null ? new short[0] : take.pcm.clone());
            ct.file = take.file;
            ct.pcmDirty = take.pcmDirty;
            c.takes.add(ct);
        }
        c.file = t.file;
        c.pcmDirty = true; // PCMが変わり得るので保存し直す
        return c;
    }

    static void copyMaster(Mixer.Master from, Mixer.Master to) {
        to.normalize = from.normalize;
        to.fadeInSec = from.fadeInSec;
        to.fadeOutSec = from.fadeOutSec;
        to.glue = from.glue;
        to.limiter = from.limiter;
        to.loudness = from.loudness;
        to.targetLufs = from.targetLufs;
        to.eqLowDb = from.eqLowDb;
        to.eqMidDb = from.eqMidDb;
        to.eqHighDb = from.eqHighDb;
    }

    /** 歌唱トラックのindex（role=vocal優先、次にハモリ以外、無ければ-1）。 */
    public static int vocalIndex(List<Mixer.Track> tracks) {
        int fallback = -1;
        for (int i = 0; i < tracks.size(); i++) {
            Mixer.Track t = tracks.get(i);
            if (t == null || t.pcm == null || t.pcm.length == 0) continue;
            String role = TrackRole.normalize(t.role);
            if (TrackRole.VOCAL.equals(role)) return i;
            if (fallback < 0 && !TrackRole.HARMONY.equals(role)
                    && !TrackRole.INSTRUMENT.equals(role)
                    && !TrackRole.BASS.equals(role)
                    && !TrackRole.DRUMS.equals(role)) {
                fallback = i;
            }
        }
        return fallback;
    }

    /**
     * ワンタップ仕上げ。弱めピッチ補正（補正0.45・Flex-Tune強め）→
     * 上下ハモリ生成（1レーンに合算）→おまかせミックス→
     * -8.5 LUFS / TP -1.0 マスター。呼び出し側は事前に
     * {@link #snapshot} を取り、Undo可能にすること。
     * maxTracks を超える場合はハモリを足さない。
     */
    public static FinishResult finish(List<Mixer.Track> tracks,
                                      Mixer.Master master,
                                      int sampleRate,
                                      boolean pitchOn, boolean harmonyOn,
                                      int maxTracks) {
        return finish(tracks, master, sampleRate, pitchOn, 0.45,
                harmonyOn, maxTracks);
    }

    public static FinishResult finish(List<Mixer.Track> tracks,
                                      Mixer.Master master,
                                      int sampleRate,
                                      boolean pitchOn, double pitchStrength,
                                      boolean harmonyOn,
                                      int maxTracks) {
        FinishResult r = new FinishResult();
        int vi = vocalIndex(tracks);
        r.vocalIndex = vi;
        if (vi < 0) {
            r.summary = "歌唱トラックがありません。先に録音してください";
            return r;
        }
        Mixer.Track vocal = tracks.get(vi);
        r.vocalOffsetSec = vocal.offsetMs / 1000.0;
        short[] original = vocal.pcm.clone();

        // キー検出は C major 仮解析のブロブから。
        PitchEdit.Analysis probe = PitchEdit.analyze(
                original, sampleRate, 0, MusicTheory.Scale.MAJOR);
        MusicTheory.KeyResult key = MusicTheory.detectKey(probe.blobs);
        int keyRoot = key == null ? 0 : key.keyRoot;
        MusicTheory.Scale scale = key == null
                ? MusicTheory.Scale.MAJOR : key.scale;
        r.keyLabel = MusicTheory.NOTE_NAMES[((keyRoot % 12) + 12) % 12]
                + (scale == MusicTheory.Scale.MINOR ? "m" : "");
        PitchEdit.Analysis analysis = (keyRoot == 0
                && scale == MusicTheory.Scale.MAJOR) ? probe
                : PitchEdit.analyze(original, sampleRate, keyRoot, scale);
        r.vocalBlobs = new ArrayList<>();
        for (PitchEdit.Blob b : analysis.blobs) r.vocalBlobs.add(b.copy());

        List<String> done = new ArrayList<>();
        if (pitchOn && !analysis.blobs.isEmpty()) {
            double strength = Math.max(0, Math.min(1, pitchStrength));
            vocal.pcm = PitchEdit.synthesize(original, analysis,
                    analysis.blobs, strength, 80, 0.7);
            vocal.pcmDirty = true;
            r.pitchApplied = true;
            done.add("音程を整えた");
        }

        boolean hasHarmony = false;
        for (Mixer.Track t : tracks) {
            if (TrackRole.HARMONY.equals(TrackRole.normalize(t.role))) {
                hasHarmony = true;
                break;
            }
        }
        if (harmonyOn && !hasHarmony && !analysis.blobs.isEmpty()
                && tracks.size() < maxTracks) {
            List<Harmony.Voice> voices = Harmony.preset("sandwich");
            int len = original.length;
            float[] sum = new float[len];
            for (Harmony.Voice voice : voices) {
                List<PitchEdit.Blob> blobs = Harmony.voiceBlobs(
                        analysis, voice, keyRoot, scale, null);
                short[] rendered = PitchEdit.synthesize(
                        original, analysis, blobs, 1.0, 25);
                double g = Mixer.dbToGain(voice.volumeDb + 4);
                int delay = voice.delayMs * sampleRate / 1000;
                for (int n = 0; n < rendered.length && n + delay < len; n++) {
                    sum[n + delay] += rendered[n] / 32768f * (float) g;
                }
            }
            short[] harmonyPcm = new short[len];
            for (int i = 0; i < len; i++) {
                double v = Math.max(-1, Math.min(1, sum[i]));
                harmonyPcm[i] = (short) Math.round(v * 32767);
            }
            Mixer.Track harmony = new Mixer.Track(
                    vocal.name + " ハモリ上下", harmonyPcm);
            harmony.role = TrackRole.HARMONY;
            harmony.reverb = 0.3;
            harmony.offsetMs = vocal.offsetMs;
            harmony.pcmDirty = true;
            tracks.add(harmony);
            r.harmonyAdded = true;
            done.add("ハモリを足した");
        }

        AutoMix.Result mix = AutoMix.apply(tracks, master);
        if (mix != null) done.add("音量バランス");
        master.targetLufs = -8.5;
        master.loudness = true;
        master.limiter = true;
        if (master.glue <= 0) master.glue = 0.5;
        done.add("投稿向けの音圧");

        if (harmonyOn && !r.harmonyAdded) {
            done.add(hasHarmony ? "ハモリは既存を使用"
                    : "ハモリはレーン上限のため省略");
        }
        r.ok = true;
        r.summary = String.join(" → ", done)
                + "（キー推定 " + r.keyLabel + "）";
        return r;
    }

    // ------------------------------------------------------------- motion

    /**
     * 歌唱音量の包絡（30fps）。0..1に正規化し、平滑化済み。
     * 口パクと揺れはこの包絡だけから作る（無音では動かない）。
     */
    public static float[] envelope(short[] pcm, int sampleRate, int fps) {
        if (pcm == null || pcm.length == 0 || sampleRate <= 0 || fps <= 0) {
            return new float[0];
        }
        int hop = Math.max(1, sampleRate / fps);
        int frames = Math.max(1, (pcm.length + hop - 1) / hop);
        float[] raw = new float[frames];
        for (int i = 0; i < frames; i++) {
            int from = i * hop;
            int to = Math.min(pcm.length, from + hop);
            double sum = 0;
            for (int k = from; k < to; k++) {
                double v = pcm[k] / 32768.0;
                sum += v * v;
            }
            raw[i] = (float) Math.sqrt(sum / Math.max(1, to - from));
        }
        // 95パーセンタイルで正規化（外れ値のピークに引っ張られない）。
        float[] sorted = raw.clone();
        java.util.Arrays.sort(sorted);
        float ref = sorted[Math.min(sorted.length - 1,
                (int) (sorted.length * 0.95))];
        if (ref <= 0) return new float[frames];
        float[] out = new float[frames];
        float prev = 0;
        for (int i = 0; i < frames; i++) {
            float v = Math.min(1f, raw[i] / ref);
            // 立ち上がり速く、減衰は少し遅く（口の開閉らしく）。
            float alpha = v > prev ? 0.65f : 0.30f;
            prev = prev + (v - prev) * alpha;
            out[i] = prev < 0.04f ? 0f : prev;
        }
        return out;
    }

    public static float envelopeAt(float[] envelope, int fps,
                                   double timeSec, double offsetSec) {
        if (envelope == null || envelope.length == 0) return 0f;
        int idx = (int) Math.floor((timeSec - offsetSec) * fps);
        if (idx < 0 || idx >= envelope.length) return 0f;
        return envelope[idx];
    }

    /** 立ち絵モーション。すべて音量包絡由来（無意味な動きなし）。 */
    public static final class Motion {
        public double scale = 1;      // 拡縮
        public double dxFrac;         // 横ずれ（画面幅比）
        public double dyFrac;         // 縦ずれ（画面高比、下が正）
        public double rotationDeg;
        public double mouth;          // 0閉 .. 1開
    }

    /**
     * timeSec のモーション。level=その瞬間の包絡、onset=直近の
     * 立ち上がり（ビート感の跳ね）。lipSync/sway のON/OFFで分ける。
     */
    public static Motion motionAt(float[] envelope, int fps,
                                  double timeSec, double offsetSec,
                                  boolean lipSyncOn, boolean swayOn) {
        Motion m = new Motion();
        float level = envelopeAt(envelope, fps, timeSec, offsetSec);
        float before = envelopeAt(envelope, fps, timeSec - 0.09, offsetSec);
        double onset = Math.max(0, level - before);
        if (lipSyncOn) {
            m.mouth = level;
            // 口パクの微振動・拡縮は音量に比例する分だけ。
            m.scale = 1.0 + level * 0.018;
            m.dyFrac = -level * 0.004;
        }
        if (swayOn) {
            // 歌っている間だけ、オンセットで軽く跳ねて横に揺れる。
            m.dyFrac += -onset * 0.012;
            m.scale *= 1.0 + onset * 0.02;
            double phase = timeSec * 2.2;
            m.dxFrac = Math.sin(phase) * 0.006 * level;
            m.rotationDeg = Math.sin(phase + 0.6) * 1.1 * level;
        }
        return m;
    }

    /** 口差分のindex（0=閉）。差分枚数に応じて開き具合で切替。 */
    public static int mouthIndex(double mouth, int variantCount) {
        if (variantCount <= 1) return 0;
        double v = Math.max(0, Math.min(1, mouth));
        return Math.min(variantCount - 1,
                (int) Math.round(v * (variantCount - 1)));
    }

    // ------------------------------------------------------------- geometry

    /**
     * 立ち絵の配置矩形（画面比 0..1 の {left, top, right, bottom}）。
     * 画像アスペクトを保ち、位置と大きさで置く。下寄せは画面下端に
     * 接する（字幕と重ならないよう呼び出し側で下余白を引く）。
     */
    public static double[] characterRect(String position, double scale,
                                         double imageAspect,
                                         double frameAspect) {
        return characterRect(position, scale, imageAspect, frameAspect, 0);
    }

    /**
     * @param heightFrac 標準の高さ（配置領域の高さ比）。0以下なら既定。
     *                   スタイルごとに立ち絵の占有率を変えるための口。
     */
    public static double[] characterRect(String position, double scale,
                                         double imageAspect,
                                         double frameAspect,
                                         double heightFrac) {
        double s = Math.max(0.4, Math.min(1.6, scale));
        double imgA = imageAspect > 0 ? imageAspect : 0.6;
        double baseH = heightFrac > 0 ? heightFrac
                : frameAspect < 0.8 ? 0.78 : frameAspect > 1.2 ? 0.78 : 0.82;
        double h = Math.min(0.98, baseH * s);
        double w = h * imgA / Math.max(0.2, frameAspect);
        if (w > 0.96) {
            w = 0.96;
            h = w * frameAspect / imgA;
        }
        double cx = 0.5;
        double bottom = 0.97;
        switch (position == null ? "center" : position) {
            case "left": cx = 0.30; break;
            case "right": cx = 0.70; break;
            case "bottom": bottom = 1.0; break;
            default: break;
        }
        double left = Math.max(0.01, Math.min(0.99 - w, cx - w / 2));
        double top = Math.max(0.01, bottom - h);
        return new double[]{left, top, left + w, top + h};
    }

    // ------------------------------------------------- subtitle layout

    /**
     * 字幕レイアウト（動画実寸px）。根拠は UTAITE-VIDEO-ANALYSIS.md:
     * 縦型は安全領域（上12-15%・下24-28%・右12-16%を避ける）内へ
     * 歌詞を置き、下端65-72%・最大幅72-80%・中心45%・56-84px
     * （カラオケ強調72-96px）。横型は下部型48-72px・最大幅84-90%・
     * 下端82-90%（カラオケ72-110px）。次行は現在行の60-75%。
     * アスペクト比で配置系を分ける（同じ比率配置を使い回さない）。
     */
    public static final class SubtitleLayout {
        public double currentSize;
        public double nextSize;
        public double maxWidth;
        /** 字幕ブロック（現在行＋次行）の下端（画面高比）。 */
        public double bottomFrac;
        /** 字幕の中心（画面幅比）。縦型は右ボタン列を避けて45%。 */
        public double centerXFrac;
    }

    public static SubtitleLayout subtitleLayout(int width, int height,
                                                boolean karaoke) {
        SubtitleLayout l = new SubtitleLayout();
        boolean portrait = height > width * 1.2;
        boolean landscape = width > height * 1.2;
        if (portrait) {
            l.currentSize = width * (karaoke ? 0.082 : 0.070);
            l.maxWidth = width * 0.76;
            l.bottomFrac = karaoke ? 0.68 : 0.70;
            l.centerXFrac = 0.45;
        } else if (landscape) {
            l.currentSize = height * (karaoke ? 0.085 : 0.066);
            l.maxWidth = width * 0.87;
            l.bottomFrac = 0.88;
            l.centerXFrac = 0.5;
        } else {
            l.currentSize = width * (karaoke ? 0.082 : 0.070);
            l.maxWidth = width * 0.84;
            l.bottomFrac = 0.86;
            l.centerXFrac = 0.5;
        }
        l.nextSize = l.currentSize * 0.66;
        return l;
    }

    /**
     * シンプル歌詞の現在行サイズ。分析の中央型目安
     * （縦型72-96px / 横型72-110px）の上寄り。
     */
    public static double centerLyricSize(int width, int height) {
        boolean portrait = height > width * 1.2;
        boolean landscape = width > height * 1.2;
        if (portrait) return width * 0.082;
        if (landscape) return height * 0.095;
        return width * 0.085;
    }

    // ------------------------------------------- full lyrics / text PV

    /**
     * 全歌詞のレイアウト（動画実寸px）。安全領域（縦型は上部UIと
     * 下部UI・右ボタン列を避ける）の中に全行を並べ、行数が少ない
     * ときは文字を大きくして画面を使い、多いときは読める下限を
     * 保って現在行中心にスクロールする。
     */
    public static final class FullLyricsLayout {
        public double size;
        public double currentSize;
        public double lineHeight;
        public double maxWidth;
        public double centerXFrac;
        /** 歌詞領域の上端・下端（画面高比）。曲名はこの上。 */
        public double topFrac;
        public double bottomFrac;
    }

    public static FullLyricsLayout fullLyricsLayout(int width, int height,
                                                    int lineCount) {
        FullLyricsLayout l = new FullLyricsLayout();
        boolean portrait = height > width * 1.2;
        boolean landscape = width > height * 1.2;
        double minDim = Math.min(width, height);
        if (portrait) {
            l.topFrac = 0.215;
            l.bottomFrac = 0.72;
            l.centerXFrac = 0.45;
            l.maxWidth = width * 0.76;
        } else if (landscape) {
            l.topFrac = 0.12;
            l.bottomFrac = 0.86;
            l.centerXFrac = 0.5;
            l.maxWidth = width * 0.86;
        } else {
            l.topFrac = 0.165;
            l.bottomFrac = 0.86;
            l.centerXFrac = 0.5;
            l.maxWidth = width * 0.84;
        }
        double areaH = height * (l.bottomFrac - l.topFrac);
        double cap = minDim * (landscape ? 0.072 : 0.064);
        double floor = minDim * 0.034;
        double size = minDim * (landscape ? 0.050 : 0.044);
        if (lineCount > 0) {
            // 全行が収まる大きさに合わせる（行間1.55倍で見積もる）。
            // 多すぎる場合は読める下限を保ってスクロールする。
            double fit = areaH / (lineCount * 1.55);
            size = Math.max(floor, Math.min(cap, fit));
        }
        l.size = size;
        l.currentSize = size * 1.32;
        l.lineHeight = size * 1.55;
        return l;
    }

    /**
     * 全歌詞スクロールの焦点（行indexの連続値）。行の開始前後
     * 0.45秒で前行から現在行へ滑らかに移り、それ以外は現在行に
     * 留まる。間奏（行間ギャップ）では次行の直前まで前行に留まる
     * ので、タイミングが粗くても流れ続けない。
     */
    public static double fullLyricsFocus(List<LyricLine> lines,
                                         double timeSec) {
        if (lines == null || lines.isEmpty()) return 0;
        if (timeSec <= lines.get(0).startSec) return 0;
        int idx = lineIndexAt(lines, timeSec);
        int target;
        if (idx >= 0) {
            target = idx;
        } else {
            // ギャップ中: 次に始まる行の1つ前（無ければ最終行）。
            target = lines.size() - 1;
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).startSec > timeSec) {
                    target = Math.max(0, i - 1);
                    break;
                }
            }
        }
        if (target == 0) return 0;
        double start = lines.get(target).startSec;
        double from = start - 0.15;
        double to = start + 0.30;
        if (timeSec <= from) return target - 1;
        if (timeSec >= to) return target;
        double f = (timeSec - from) / (to - from);
        double smooth = f * f * (3 - 2 * f);
        return target - 1 + smooth;
    }

    /** 文字PVの出現アニメーション（フレーズ番号で切り替え）。 */
    public static final int TEXT_PV_FADE = 0;
    public static final int TEXT_PV_SLIDE = 1;
    public static final int TEXT_PV_SCALE = 2;
    public static final int TEXT_PV_TYPEWRITER = 3;

    public static int textPvEffect(int phraseIndex) {
        return Math.floorMod(phraseIndex, 4);
    }

    /**
     * 文字PVで表示するフレーズindex。現在行があればそれ、間奏中は
     * 直前のフレーズを保持し、最初の行より前は -1（曲名を出す）。
     */
    public static int textPvPhraseIndex(List<LyricLine> lines,
                                        double timeSec) {
        if (lines == null || lines.isEmpty()) return -1;
        int idx = lineIndexAt(lines, timeSec);
        if (idx >= 0) return idx;
        int prev = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startSec <= timeSec) prev = i;
            else break;
        }
        return prev;
    }

    /**
     * サムネイル等で大きく出す代表フレーズ。特大にできる長さ
     * （20単位以下）の中で最長の行。全部長ければ最短の行。
     */
    public static int representativePhraseIndex(List<LyricLine> lines) {
        if (lines == null || lines.isEmpty()) return -1;
        int best = -1;
        double bestUnits = -1;
        int shortest = 0;
        double shortestUnits = Double.MAX_VALUE;
        for (int i = 0; i < lines.size(); i++) {
            double units = lyricUnits(lines.get(i).text);
            if (units < shortestUnits) {
                shortestUnits = units;
                shortest = i;
            }
            if (units <= 20 && units > bestUnits) {
                bestUnits = units;
                best = i;
            }
        }
        return best >= 0 ? best : shortest;
    }

    /**
     * 文字PVの1フレーズのレイアウト（動画実寸px）。短いほど特大、
     * 長いものは最大3行に収める。縦位置はフレーズごとに少し変え、
     * 安全領域からはみ出さない範囲に丸める。
     */
    public static final class TextPvLayout {
        public double size;
        public int maxLines;
        public double maxWidth;
        public double centerXFrac;
        public double centerYFrac;
        public int effect;
    }

    public static TextPvLayout textPvLayout(String text, int width,
                                            int height, int phraseIndex) {
        TextPvLayout l = new TextPvLayout();
        boolean portrait = height > width * 1.2;
        boolean landscape = width > height * 1.2;
        double minDim = Math.min(width, height);
        l.maxWidth = width * (portrait ? 0.80 : 0.88);
        l.centerXFrac = portrait ? 0.45 : 0.5;
        l.effect = textPvEffect(phraseIndex);
        double availH = height * (portrait ? 0.50 : landscape ? 0.64 : 0.58);
        double cap = minDim * (landscape ? 0.26 : 0.21);
        double floor = minDim * 0.045;
        double units = Math.max(1, lyricUnits(text));
        // 行数ごとに「幅・高さの両方に収まる最大サイズ」を出し、
        // 一番大きくできる行数を選ぶ（僅差なら行数が少ない方）。
        double bestSize = -1;
        int bestLines = 1;
        for (int lines = 1; lines <= 3; lines++) {
            double perLine = units / lines * 1.08; // 折り返しの余り分
            double byWidth = l.maxWidth / perLine;
            double byHeight = availH / (lines * 1.18);
            double size = Math.min(cap, Math.min(byWidth, byHeight));
            if (size > bestSize * 1.06) {
                bestSize = size;
                bestLines = lines;
            }
        }
        l.size = Math.max(floor, bestSize);
        l.maxLines = bestLines;
        double[] yPattern = {0.50, 0.43, 0.56, 0.46, 0.53};
        double centerY = yPattern[Math.floorMod(phraseIndex,
                yPattern.length)];
        if (portrait) centerY = 0.47 + (centerY - 0.50) * 0.8;
        double halfBlock = l.size * bestLines * 1.18 / 2 / height;
        double topSafe = portrait ? 0.17 : 0.10;
        double bottomSafe = portrait ? 0.72 : 0.88;
        l.centerYFrac = Math.max(topSafe + halfBlock,
                Math.min(bottomSafe - halfBlock, centerY));
        return l;
    }

    /** 文字の概算幅（全角=1）。描画前の折り返し判定用。 */
    public static double lyricUnits(String text) {
        if (text == null) return 0;
        double units = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ' ' || c == '　') units += 0.35;
            else if (c < 0x1100) units += 0.55; // ASCII・半角
            else units += 1.0;                  // かな・漢字・全角
        }
        return units;
    }

    /**
     * 歌詞1行を最大 maxLines 行へ折り返す。英語は単語境界で切り、
     * 単語自体が長ければ文字で切る。収まらない分は末尾を…にする。
     * 空行は空リスト。
     */
    public static List<String> wrapLyric(String text, double maxUnits,
                                         int maxLines) {
        List<String> lines = new ArrayList<>();
        if (text == null || maxLines < 1 || maxUnits < 1) return lines;
        String rest = text.trim();
        if (rest.isEmpty()) return lines;
        // 2行に収まる場合は行長を均す（「そう」だけ残る折り返し回避）。
        if (maxLines == 2 && lyricUnits(rest) > maxUnits
                && lyricUnits(rest) <= maxUnits * 2) {
            int cut = balancedCut(rest, maxUnits);
            if (cut > 0 && cut < rest.length()) {
                lines.add(rest.substring(0, cut).trim());
                lines.add(rest.substring(cut).trim());
                return lines;
            }
        }
        while (!rest.isEmpty() && lines.size() < maxLines) {
            if (lyricUnits(rest) <= maxUnits) {
                lines.add(rest);
                rest = "";
                break;
            }
            if (lines.size() == maxLines - 1) {
                String line = cutUnits(rest, maxUnits - 0.6);
                lines.add(line.trim() + "…");
                rest = "";
                break;
            }
            // 収まる最大の接頭辞を取り、英語なら直前の空白へ戻す。
            String head = cutUnits(rest, maxUnits);
            int cut = head.length();
            int space = head.lastIndexOf(' ');
            boolean asciiWord = space > 0
                    && rest.charAt(Math.min(cut, rest.length() - 1)) != ' '
                    && isAscii(rest.charAt(space + 1));
            if (asciiWord && space >= head.length() / 2) cut = space;
            if (cut <= 0) cut = 1;
            lines.add(rest.substring(0, cut).trim());
            rest = rest.substring(cut).trim();
        }
        return lines;
    }

    /**
     * 2行の長い方を最小にする切り位置。空白がある文は空白境界
     * だけを候補にする（英語の単語を割らない）。空白境界で
     * 収まらなければ -1（通常の折り返しへ落とす）。
     */
    private static int balancedCut(String text, double maxUnits) {
        boolean hasSpace = text.contains(" ");
        int best = -1;
        double bestScore = Double.MAX_VALUE;
        for (int i = 1; i < text.length(); i++) {
            boolean spaceCut = text.charAt(i - 1) == ' '
                    || text.charAt(i) == ' ';
            if (hasSpace && !spaceCut) continue;
            double a = lyricUnits(text.substring(0, i).trim());
            double b = lyricUnits(text.substring(i).trim());
            if (a > maxUnits || b > maxUnits || a == 0 || b == 0) continue;
            double score = Math.max(a, b);
            if (score < bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    private static boolean isAscii(char c) {
        return c >= 0x21 && c < 0x7F;
    }

    /** 概算幅 maxUnits に収まる最大の接頭辞。 */
    private static String cutUnits(String text, double maxUnits) {
        double units = 0;
        int i = 0;
        while (i < text.length()) {
            double w = lyricUnits(text.substring(i, i + 1));
            if (units + w > maxUnits && i > 0) break;
            units += w;
            i++;
        }
        return text.substring(0, Math.max(1, i));
    }

    /**
     * プレビュー枠（boxW×boxH）へ画面比を保って最大限入れた実寸。
     * 枠いっぱいに広げ、黒帯は枠側に残さない（呼び出し側はこの
     * 実寸でViewを測る）。
     */
    public static int[] previewFit(int boxW, int boxH,
                                   int aspectW, int aspectH) {
        if (boxW <= 0 || boxH <= 0 || aspectW <= 0 || aspectH <= 0) {
            return new int[]{Math.max(1, boxW), Math.max(1, boxH)};
        }
        double scale = Math.min(boxW / (double) aspectW,
                boxH / (double) aspectH);
        return new int[]{
                Math.max(1, (int) Math.round(aspectW * scale)),
                Math.max(1, (int) Math.round(aspectH * scale))};
    }

    public static String describeStep(int step) {
        int s = Math.max(0, Math.min(STEP_LABELS.length - 1, step));
        return String.format(Locale.US, "%d/%d %s",
                s + 1, STEP_LABELS.length, STEP_LABELS[s]);
    }
}
