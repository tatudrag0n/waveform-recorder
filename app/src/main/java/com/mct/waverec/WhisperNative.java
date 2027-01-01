package com.mct.waverec;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * whisper.cpp（端末内推論）への橋渡しとモデル管理。
 * 音声は外部へ送らない。モデルは本人が押したときだけ
 * ダウンロードし、SHA-256照合後にアプリ専用領域へ置く。
 */
final class WhisperNative {

    private WhisperNative() {}

    private static boolean libraryLoaded;
    private static boolean libraryFailed;

    static synchronized boolean ensureLibrary() {
        if (libraryLoaded) return true;
        if (libraryFailed) return false;
        try {
            System.loadLibrary("utaite_whisper");
            libraryLoaded = true;
        } catch (Throwable t) {
            libraryFailed = true;
        }
        return libraryLoaded;
    }

    /**
     * @return "開始cs\t終了cs\tテキスト" の配列。失敗時はnull。
     *         cs はセンチ秒（whisper の t0/t1 単位）。
     */
    private static native String[] transcribe(String modelPath,
                                              float[] pcm16k,
                                              int nThreads);

    static List<Transcribe.Segment> run(File model, float[] pcm16k)
            throws Exception {
        if (!ensureLibrary()) {
            throw new IllegalStateException(
                    "文字起こしエンジンを読み込めませんでした");
        }
        int threads = Math.max(2, Math.min(8,
                Runtime.getRuntime().availableProcessors()));
        String[] lines = transcribe(model.getAbsolutePath(), pcm16k,
                threads);
        if (lines == null) {
            throw new IllegalStateException(
                    "文字起こしに失敗しました。モデルを再取得してください");
        }
        List<Transcribe.Segment> out = new ArrayList<>();
        for (String line : lines) {
            String[] parts = line.split("\t", 3);
            if (parts.length < 3) continue;
            try {
                double start = Long.parseLong(parts[0]) / 100.0;
                double end = Long.parseLong(parts[1]) / 100.0;
                out.add(new Transcribe.Segment(start, end, parts[2]));
            } catch (NumberFormatException ignored) {
                // 壊れた行は捨てる。
            }
        }
        return out;
    }

    static File modelFile(File filesDir) {
        return new File(new File(filesDir, "models"),
                Transcribe.MODEL_FILE);
    }

    static boolean modelReady(File filesDir) {
        File f = modelFile(filesDir);
        return f.isFile() && f.length() == Transcribe.MODEL_SIZE;
    }

    interface Progress {
        void onProgress(long done, long total);
    }

    /**
     * モデルをダウンロードしてSHA-256を照合する。
     * 失敗時は一時ファイルを消し、例外を投げる。
     */
    static void downloadModel(File filesDir, Progress progress)
            throws Exception {
        File dest = modelFile(filesDir);
        File dir = dest.getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("保存先を作れませんでした");
        }
        File tmp = new File(dir, Transcribe.MODEL_FILE + ".part");
        HttpURLConnection conn = (HttpURLConnection)
                new URL(Transcribe.MODEL_URL).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", Lrclib.USER_AGENT);
        conn.setInstanceFollowRedirects(true);
        try {
            int status = conn.getResponseCode();
            if (status != 200) {
                throw new IllegalStateException(
                        "ダウンロードに失敗しました（HTTP " + status + "）");
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long done = 0;
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(tmp)) {
                int read;
                while ((read = in.read(buf)) > 0) {
                    out.write(buf, 0, read);
                    digest.update(buf, 0, read);
                    done += read;
                    if (progress != null) {
                        progress.onProgress(done, Transcribe.MODEL_SIZE);
                    }
                }
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) {
                hex.append(String.format("%02x", b));
            }
            if (done != Transcribe.MODEL_SIZE
                    || !Transcribe.MODEL_SHA256.equals(hex.toString())) {
                tmp.delete();
                throw new IllegalStateException(
                        "モデルファイルが壊れています。再取得してください");
            }
            if (dest.exists() && !dest.delete()) {
                tmp.delete();
                throw new IllegalStateException("保存できませんでした");
            }
            if (!tmp.renameTo(dest)) {
                tmp.delete();
                throw new IllegalStateException("保存できませんでした");
            }
        } finally {
            conn.disconnect();
        }
    }

    static boolean deleteModel(File filesDir) {
        File f = modelFile(filesDir);
        return !f.exists() || f.delete();
    }

    /** 保存済みモデルのSHA-256照合（重いので必要なときだけ）。 */
    static boolean verifyModel(File filesDir) {
        File f = modelFile(filesDir);
        if (!modelReady(filesDir)) return false;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = new FileInputStream(f)) {
                int read;
                while ((read = in.read(buf)) > 0) {
                    digest.update(buf, 0, read);
                }
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) {
                hex.append(String.format("%02x", b));
            }
            return Transcribe.MODEL_SHA256.equals(hex.toString());
        } catch (Exception e) {
            return false;
        }
    }
}
