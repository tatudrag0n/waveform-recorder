package com.mct.waverec;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Waveform-video exporter: video (H.264 / VP8 / VP9 via MediaCodec,
 * COLOR_FormatSurface) + stereo audio (AAC / Opus / Vorbis), muxed with
 * MediaMuxer into MP4 or WebM depending on the chosen
 * {@link Formats.VideoFormatInfo}. Frame colors come from a
 * {@link Themes.Theme}.
 *
 * Frames are drawn with Canvas into a reusable Bitmap, uploaded as a
 * GLES2 texture, and rendered onto the encoder's input Surface. This is
 * the standard surface-input path (same approach as Grafika's
 * EncodeAndMuxTest): lockCanvas() directly on an encoder Surface is
 * avoided because its behavior varies by device/vendor. The same path
 * is used for VP8/VP9; whether a given device's VP encoder accepts
 * surface input is part of format availability (see Formats).
 *
 * Video and audio are first encoded to separate temporary files (same
 * container format as the final output), then remuxed (stream copy)
 * into the final file. That keeps each encoder loop simple and avoids
 * interleaving deadlocks while the muxer waits for both track formats.
 */
public final class VideoExporter {

    public interface ProgressListener {
        void onProgress(float fraction);
    }

    public static final class CancelledException extends Exception {
        public CancelledException() { super("cancelled"); }
    }

    public static final int FPS = 30;

    /** Video visual style: single waveform, or scrolling track lanes. */
    public enum Style { WAVEFORM, TRACKS }

    /** One lane for the TRACKS style. Peaks are per-second-rate buckets. */
    public static final class Lane {
        public String name = "";
        public float[] peaks = new float[0];
        public double peaksPerSec = 20;
        public double offsetSec = 0;
        public double durationSec = 0;
        public boolean audible = true;

        public Lane() {}

        public Lane(String name, float[] peaks, double peaksPerSec,
                    double offsetSec, double durationSec, boolean audible) {
            this.name = name;
            this.peaks = peaks;
            this.peaksPerSec = peaksPerSec;
            this.offsetSec = offsetSec;
            this.durationSec = durationSec;
            this.audible = audible;
        }
    }

    /** Stereo audio bitrate for every format (AAC / Opus / Vorbis). */
    private static final int AUDIO_BIT_RATE = 192_000;

    private VideoExporter() {}

    /**
     * Export stereoInterleaved[startFrame, endFrame) as a waveform video
     * at outFile, drawn with {@code theme} and encoded as {@code format}.
     * Frame indices are in stereo frames (1 frame = 2 samples: L, R).
     * Runs synchronously; call from a background thread.
     */
    public static void export(short[] stereoInterleaved, int sampleRate,
                              int startFrame, int endFrame,
                              String title, int width, int height, File outFile,
                              Themes.Theme theme, Formats.VideoFormatInfo format,
                              boolean bgEffect,
                              ProgressListener progress, AtomicBoolean cancelled)
            throws Exception {
        export(stereoInterleaved, sampleRate, startFrame, endFrame, title,
                width, height, outFile, theme, format, bgEffect,
                Style.WAVEFORM, null, progress, cancelled);
    }

    public static void export(short[] stereoInterleaved, int sampleRate,
                              int startFrame, int endFrame,
                              String title, int width, int height, File outFile,
                              Themes.Theme theme, Formats.VideoFormatInfo format,
                              boolean bgEffect, Style style,
                              java.util.List<Lane> lanes,
                              ProgressListener progress, AtomicBoolean cancelled)
            throws Exception {
        exportScene(stereoInterleaved, sampleRate, startFrame, endFrame,
                title, width, height, outFile, theme, format, bgEffect,
                style, lanes, null, progress, cancelled);
    }

    /** 歌ってみた6スタイル描画（VideoScene）での書き出し。 */
    public static void export(short[] stereoInterleaved, int sampleRate,
                              int startFrame, int endFrame,
                              int width, int height, File outFile,
                              Formats.VideoFormatInfo format,
                              VideoScene.Scene scene,
                              ProgressListener progress, AtomicBoolean cancelled)
            throws Exception {
        exportScene(stereoInterleaved, sampleRate, startFrame, endFrame,
                scene.title, width, height, outFile, scene.theme, format,
                scene.bgEffect,
                UtaiteFlow.STYLE_TRACKS.equals(scene.styleId)
                        ? Style.TRACKS : Style.WAVEFORM,
                scene.lanes, scene, progress, cancelled);
    }

    private static void exportScene(short[] stereoInterleaved, int sampleRate,
                              int startFrame, int endFrame,
                              String title, int width, int height, File outFile,
                              Themes.Theme theme, Formats.VideoFormatInfo format,
                              boolean bgEffect, Style style,
                              java.util.List<Lane> lanes,
                              VideoScene.Scene scene,
                              ProgressListener progress, AtomicBoolean cancelled)
            throws Exception {
        int availFrames = stereoInterleaved == null ? 0 : stereoInterleaved.length / 2;
        startFrame = WaveMath.clamp(startFrame, 0, availFrames);
        endFrame = WaveMath.clamp(endFrame, startFrame, availFrames);
        int frames = Math.max(1, endFrame - startFrame);
        double durationSec = frames / (double) sampleRate;
        // 4:2:0 encoders (VP8/VP9 in particular) reject odd dimensions.
        width = Math.max(2, width & ~1);
        height = Math.max(2, height & ~1);

        File dir = outFile.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        String ext = tempExt(format);
        File videoTmp = new File(dir, "export-video-tmp." + ext);
        File audioTmp = new File(dir, "export-audio-tmp." + ext);
        try {
            encodeVideo(stereoInterleaved, startFrame, endFrame, durationSec, title,
                    width, height, videoTmp, theme, format, bgEffect,
                    style, lanes, scene, startFrame / (double) sampleRate,
                    progress, cancelled);
            checkCancelled(cancelled);
            encodeAudio(stereoInterleaved, sampleRate, startFrame, endFrame,
                    audioTmp, format, progress, cancelled);
            checkCancelled(cancelled);
            remux(videoTmp, audioTmp, outFile, format.muxerFormat, cancelled);
            if (progress != null) progress.onProgress(1f);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            videoTmp.delete();
            //noinspection ResultOfMethodCallIgnored
            audioTmp.delete();
        }
    }

    /** Container extension without a leading dot, for temp file names. */
    private static String tempExt(Formats.VideoFormatInfo format) {
        String ext = format.ext;
        if (ext == null || ext.isEmpty()) return "mp4";
        return ext.startsWith(".") ? ext.substring(1) : ext;
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws CancelledException {
        if (cancelled != null && cancelled.get()) throw new CancelledException();
    }

    // ---------------------------------------------------------------- video

    private static void encodeVideo(short[] stereoInterleaved, int startFrame, int endFrame,
                                    double durationSec, String title,
                                    int width, int height, File outFile,
                                    Themes.Theme theme, Formats.VideoFormatInfo format,
                                    boolean bgEffect, Style style,
                                    java.util.List<Lane> lanes,
                                    VideoScene.Scene scene, double trimStartSec,
                                    ProgressListener progress, AtomicBoolean cancelled)
            throws Exception {
        int barCount = width > height ? 96 : 72;
        float[] peaks = WaveMath.peaksStereo(stereoInterleaved, startFrame, endFrame, barCount);
        int frameCount = WaveMath.frameCount(durationSec, FPS);

        MediaFormat mediaFormat = MediaFormat.createVideoFormat(
                format.videoMime, width, height);
        // VP8 is less efficient than H.264 at the same bitrate (and the
        // software VP9 encoder is quality-limited by speed anyway), so
        // give the VP family a somewhat higher budget.
        boolean vp = MediaFormat.MIMETYPE_VIDEO_VP8.equals(format.videoMime)
                || MediaFormat.MIMETYPE_VIDEO_VP9.equals(format.videoMime);
        double bitsPerPixel = vp ? 0.16 : 0.12;
        long bitRateCap = vp ? 16_000_000L : 12_000_000L;
        int bitRate = (int) Math.min(bitRateCap,
                Math.max(4_000_000L, (long) ((long) width * height * FPS * bitsPerPixel)));
        mediaFormat.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
        mediaFormat.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
        mediaFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        mediaFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);

        MediaCodec codec = MediaCodec.createEncoderByType(format.videoMime);
        MediaMuxer muxer = null;
        EglCore egl = null;
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            codec.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            Surface inputSurface = codec.createInputSurface();
            codec.start();
            muxer = new MediaMuxer(outFile.getAbsolutePath(), format.muxerFormat);
            egl = new EglCore(inputSurface, width, height);
            TextureRenderer renderer = new TextureRenderer();
            renderer.uploadBitmap(bitmap, true);

            int trackIndex = -1;
            boolean muxerStarted = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            for (int i = 0; i < frameCount; i++) {
                checkCancelled(cancelled);
                float frac = WaveMath.frameProgress(i, frameCount);
                double elapsed = durationSec * frac;
                if (scene != null) {
                    if (scene.peaks == null || scene.peaks.length == 0) {
                        scene.peaks = peaks;
                    }
                    VideoScene.draw(bitmap, scene, trimStartSec + elapsed,
                            trimStartSec + durationSec, false);
                } else if (style == Style.TRACKS && lanes != null && !lanes.isEmpty()) {
                    drawTracksFrame(bitmap, lanes, trimStartSec + elapsed,
                            elapsed, durationSec, title, width, height, theme);
                } else {
                    drawFrame(bitmap, peaks, frac, title, elapsed, durationSec,
                            width, height, theme, bgEffect);
                }
                renderer.uploadBitmap(bitmap, false);
                renderer.draw();
                egl.setPresentationTime(WaveMath.framePtsUs(i, FPS) * 1000L);
                egl.swapBuffers();

                // Drain whatever the encoder has produced so far.
                int[] state = drainEncoder(codec, muxer, trackIndex, muxerStarted, info, false);
                trackIndex = state[0];
                muxerStarted = state[1] != 0;
                if (progress != null) {
                    progress.onProgress(0.8f * (i + 1) / frameCount);
                }
            }
            codec.signalEndOfInputStream();
            drainEncoder(codec, muxer, trackIndex, muxerStarted, info, true);
        } finally {
            bitmap.recycle();
            if (egl != null) egl.release();
            try { codec.stop(); } catch (Exception ignored) {}
            codec.release();
            if (muxer != null) {
                try { muxer.stop(); } catch (Exception ignored) {}
                muxer.release();
            }
        }
    }

    /**
     * Drain encoder output into the muxer. Returns {trackIndex, muxerStarted?1:0}.
     * When endOfStream is true, drains until the EOS sample arrives.
     */
    private static int[] drainEncoder(MediaCodec codec, MediaMuxer muxer,
                                      int trackIndex, boolean muxerStarted,
                                      MediaCodec.BufferInfo info, boolean endOfStream) {
        while (true) {
            int status = codec.dequeueOutputBuffer(info, endOfStream ? 10_000 : 0);
            if (status == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!endOfStream) break;
                // EOS not seen yet; keep waiting briefly.
                continue;
            } else if (status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxerStarted) throw new IllegalStateException("format changed twice");
                trackIndex = muxer.addTrack(codec.getOutputFormat());
                muxer.start();
                muxerStarted = true;
            } else if (status >= 0) {
                ByteBuffer data = codec.getOutputBuffer(status);
                if (data != null && info.size > 0 && muxerStarted) {
                    data.position(info.offset);
                    data.limit(info.offset + info.size);
                    muxer.writeSampleData(trackIndex, data, info);
                }
                codec.releaseOutputBuffer(status, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
                if (!endOfStream) {
                    // One sample per call is enough to keep up; loop would
                    // also be fine, but avoid starving frame production.
                    // Continue draining while data is immediately ready.
                    continue;
                }
            }
        }
        return new int[]{trackIndex, muxerStarted ? 1 : 0};
    }

    // ---------------------------------------------------------------- audio

    private static void encodeAudio(short[] stereoInterleaved, int sampleRate,
                                    int startFrame, int endFrame, File outFile,
                                    Formats.VideoFormatInfo format,
                                    ProgressListener progress, AtomicBoolean cancelled)
            throws Exception {
        MediaFormat mediaFormat = MediaFormat.createAudioFormat(
                format.audioMime, sampleRate, 2);
        mediaFormat.setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BIT_RATE);
        if (MediaFormat.MIMETYPE_AUDIO_AAC.equals(format.audioMime)) {
            // AAC-LC profile; Opus/Vorbis take no profile key.
            mediaFormat.setInteger(MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        }
        mediaFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32_768);

        MediaCodec codec = MediaCodec.createEncoderByType(format.audioMime);
        MediaMuxer muxer = null;
        try {
            codec.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            muxer = new MediaMuxer(outFile.getAbsolutePath(), format.muxerFormat);

            int trackIndex = -1;
            boolean muxerStarted = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int totalFrames = endFrame - startFrame;
            int fedFrames = 0;
            boolean inputDone = false;
            boolean outputDone = false;
            final int chunkFrames = 4096;

            while (!outputDone) {
                checkCancelled(cancelled);
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10_000);
                    if (inIndex >= 0) {
                        ByteBuffer in = codec.getInputBuffer(inIndex);
                        if (in == null) throw new IOException("no input buffer");
                        in.clear();
                        int remaining = totalFrames - fedFrames;
                        int n = Math.min(chunkFrames, remaining);
                        // Respect the buffer's actual capacity
                        // (4 bytes per stereo frame: L + R, 16-bit each).
                        n = Math.min(n, in.capacity() / 4);
                        if (n <= 0 && remaining > 0) {
                            throw new IOException("audio input buffer too small");
                        }
                        int base = (startFrame + fedFrames) * 2;
                        for (int i = 0; i < n * 2; i++) {
                            short s = stereoInterleaved[base + i];
                            in.put((byte) (s & 0xff));
                            in.put((byte) ((s >> 8) & 0xff));
                        }
                        long ptsUs = (long) fedFrames * 1_000_000L / sampleRate;
                        fedFrames += n;
                        boolean eos = fedFrames >= totalFrames;
                        codec.queueInputBuffer(inIndex, 0, n * 4, ptsUs,
                                eos ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        inputDone = eos;
                        if (progress != null && totalFrames > 0) {
                            progress.onProgress(0.8f + 0.15f * fedFrames / totalFrames);
                        }
                    }
                }
                int status = codec.dequeueOutputBuffer(info, 10_000);
                if (status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (muxerStarted) throw new IllegalStateException("format changed twice");
                    trackIndex = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                } else if (status >= 0) {
                    ByteBuffer data = codec.getOutputBuffer(status);
                    if (data != null && info.size > 0 && muxerStarted) {
                        data.position(info.offset);
                        data.limit(info.offset + info.size);
                        muxer.writeSampleData(trackIndex, data, info);
                    }
                    codec.releaseOutputBuffer(status, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }
        } finally {
            try { codec.stop(); } catch (Exception ignored) {}
            codec.release();
            if (muxer != null) {
                try { muxer.stop(); } catch (Exception ignored) {}
                muxer.release();
            }
        }
    }

    // ---------------------------------------------------------------- remux

    private static void remux(File videoFile, File audioFile, File outFile,
                              int muxerFormat, AtomicBoolean cancelled) throws Exception {
        MediaExtractor videoEx = new MediaExtractor();
        MediaExtractor audioEx = new MediaExtractor();
        MediaMuxer muxer = null;
        try {
            videoEx.setDataSource(videoFile.getAbsolutePath());
            audioEx.setDataSource(audioFile.getAbsolutePath());
            int vTrackIn = selectTrack(videoEx, "video/");
            int aTrackIn = selectTrack(audioEx, "audio/");
            if (vTrackIn < 0 || aTrackIn < 0) {
                throw new IOException("temporary encode missing a track");
            }
            videoEx.selectTrack(vTrackIn);
            audioEx.selectTrack(aTrackIn);

            muxer = new MediaMuxer(outFile.getAbsolutePath(), muxerFormat);
            int vTrackOut = muxer.addTrack(videoEx.getTrackFormat(vTrackIn));
            int aTrackOut = muxer.addTrack(audioEx.getTrackFormat(aTrackIn));
            muxer.start();

            ByteBuffer buffer = ByteBuffer.allocate(1024 * 1024);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean vDone = false, aDone = false;
            while (!vDone || !aDone) {
                checkCancelled(cancelled);
                long vPts = vDone ? Long.MAX_VALUE : videoEx.getSampleTime();
                long aPts = aDone ? Long.MAX_VALUE : audioEx.getSampleTime();
                if (vPts < 0 && aPts < 0) break;
                if (vPts <= aPts && vPts >= 0) {
                    vDone = !copySample(videoEx, muxer, vTrackOut, buffer, info);
                } else if (aPts >= 0) {
                    aDone = !copySample(audioEx, muxer, aTrackOut, buffer, info);
                } else {
                    vDone = !copySample(videoEx, muxer, vTrackOut, buffer, info);
                }
            }
        } finally {
            videoEx.release();
            audioEx.release();
            if (muxer != null) {
                try { muxer.stop(); } catch (Exception ignored) {}
                muxer.release();
            }
        }
    }

    /** @return true if a sample was copied and more may follow. */
    private static boolean copySample(MediaExtractor extractor, MediaMuxer muxer,
                                      int trackOut, ByteBuffer buffer,
                                      MediaCodec.BufferInfo info) {
        buffer.clear();
        int size = extractor.readSampleData(buffer, 0);
        if (size < 0) return false;
        info.offset = 0;
        info.size = size;
        info.presentationTimeUs = extractor.getSampleTime();
        int flags = extractor.getSampleFlags();
        info.flags = (flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
        muxer.writeSampleData(trackOut, buffer, info);
        return extractor.advance();
    }

    private static int selectTrack(MediaExtractor extractor, String mimePrefix) {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(mimePrefix)) return i;
        }
        return -1;
    }

    // ------------------------------------------------------------- drawing

    static void drawFrame(Bitmap bitmap, float[] peaks, float progress, String title,
                          double elapsedSec, double totalSec, int width, int height,
                          Themes.Theme theme, boolean bgEffect) {
        drawFrame(bitmap, peaks, progress, title, elapsedSec, totalSec,
                width, height, theme, bgEffect, 0);
    }

    /**
     * @param subtitleTopFrac 字幕ブロック上端（画面高比）。0で字幕なし。
     *                        字幕があるときは波形パネルを上へ寄せて大きくし、
     *                        時刻・フッターは字幕と重なるので省く。
     */
    static void drawFrame(Bitmap bitmap, float[] peaks, float progress, String title,
                          double elapsedSec, double totalSec, int width, int height,
                          Themes.Theme theme, boolean bgEffect,
                          double subtitleTopFrac) {
        Canvas canvas = new Canvas(bitmap);
        float u = Math.min(width, height) / 1080f; // unit scale
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setDither(true);
        // Ground gradient, same light as the app (no flat fill).
        int groundTop = theme.dark ? Material.shift(theme.bg, 0.045f)
                : theme.bg;
        int groundBottom = theme.dark ? theme.bg
                : Material.shift(theme.bg, -0.052f);
        paint.setShader(new LinearGradient(0, 0, 0, height,
                groundTop, groundBottom, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, width, height, paint);
        paint.setShader(null);

        // Decorative background effect (soft discs + accent dot).
        // Off by default: plain background, waveform/title/time only.
        if (bgEffect) {
            paint.setColor(theme.surface);
            float discR = Math.min(width, height) * 0.42f;
            canvas.drawCircle(width * 0.82f, height * 0.30f, discR, paint);
            paint.setColor(theme.pale);
            canvas.drawCircle(width * 0.14f, height * 0.78f, discR * 0.45f, paint);
            paint.setColor(theme.accent);
            canvas.drawCircle(width * 0.5f, height * 0.075f, 10f * u, paint);
        }

        // Title (up to 2 lines, ellipsized).
        String text = title == null ? "" : title.trim();
        if (!text.isEmpty()) {
            paint.setColor(theme.text);
            paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            paint.setTextAlign(Paint.Align.CENTER);
            boolean portraitTitle = height > width * 1.2f;
            float textSize = (portraitTitle ? 72f
                    : subtitleTopFrac > 0 ? 60f : 68f) * u;
            paint.setTextSize(textSize);
            float maxWidth = width * (portraitTitle ? 0.76f : 0.86f);
            java.util.List<String> lines = wrapText(paint, text, maxWidth, 2);
            float lineH = textSize * 1.25f;
            // 縦型は上部UI（12-15%）を避けて曲名を置く。
            float firstBaseline = height * (portraitTitle ? 0.20f : 0.13f)
                    + (lines.size() == 1 ? lineH * 0.5f : 0f);
            float titleCx = width * (portraitTitle ? 0.45f : 0.5f);
            for (int i = 0; i < lines.size(); i++) {
                canvas.drawText(lines.get(i), titleCx,
                        firstBaseline + i * lineH, paint);
            }
        }

        // Waveform bars on the matte-black panel, as in the app.
        // 分析: 波形の動く高さは画面高10-18%に抑える脇役。縦型は
        // 右ボタン列を避け幅76%・中心45%、字幕の上へ置く。
        boolean hasSubtitle = subtitleTopFrac > 0;
        boolean portrait = height > width * 1.2f;
        float panelW = width * (portrait ? 0.76f : 0.88f);
        float centerX = width * (portrait ? 0.45f : 0.5f);
        float padX = centerX - panelW / 2f + 34f * u;
        float innerW = panelW - 68f * u;
        float midY = height * (hasSubtitle
                ? (portrait ? 0.40f : 0.44f) : 0.52f);
        float maxBarH = height * (portrait ? 0.13f : 0.17f);
        RectF panelRect = new RectF(centerX - panelW / 2f,
                midY - maxBarH / 2f - 44f * u, centerX + panelW / 2f,
                midY + maxBarH / 2f + 44f * u);
        // Soft shadow under the panel, then the matte chassis.
        paint.setColor(Color.argb(theme.dark ? 110 : 44, 0, 0, 0));
        RectF shadowRect = new RectF(panelRect);
        shadowRect.offset(0, 10f * u);
        canvas.drawRoundRect(shadowRect, 8f * u, 8f * u, paint);
        Material.drawPanel(canvas, panelRect, 8f * u, theme, 3f * u);
        // Bar light falloff (narrow, as in the app).
        Shader playedShader = new LinearGradient(0, midY - maxBarH / 2f, 0,
                midY + maxBarH / 2f, Material.shift(theme.panelAccent, 0.16f),
                Material.shift(theme.panelAccent, 0.02f),
                Shader.TileMode.CLAMP);
        Shader unplayedShader = new LinearGradient(0, midY - maxBarH / 2f, 0,
                midY + maxBarH / 2f, Color.argb(225, 255, 255, 255),
                Color.argb(130, 255, 255, 255), Shader.TileMode.CLAMP);
        int n = peaks.length;
        // 小さいピークでも波形として読めるよう最大値で正規化する。
        float peakMax = 0;
        for (float v : peaks) peakMax = Math.max(peakMax, v);
        float peakScale = peakMax > 0.05f
                ? Math.min(3f, 0.95f / peakMax) : 1f;
        float slot = innerW / n;
        float barW = Math.max(4f, slot * 0.72f);
        RectF rect = new RectF();
        for (int i = 0; i < n; i++) {
            float frac = (i + 0.5f) / n;
            paint.setShader(frac <= progress ? playedShader : unplayedShader);
            float barH = Math.max(10f * u,
                    Math.min(1f, peaks[i] * peakScale) * maxBarH);
            float x = padX + slot * i + (slot - barW) / 2f;
            rect.set(x, midY - barH / 2f, x + barW, midY + barH / 2f);
            canvas.drawRect(rect, paint);
        }
        paint.setShader(null);
        // Playhead with a restrained glow on the panel.
        float headX = padX + innerW * Math.max(0f, Math.min(1f, progress));
        paint.setColor(Color.argb(42, 255, 255, 255));
        paint.setStrokeWidth(16f * u);
        canvas.drawLine(headX, midY - maxBarH / 2f - 18f * u,
                headX, midY + maxBarH / 2f + 18f * u, paint);
        paint.setColor(Color.WHITE);
        paint.setStrokeWidth(5f * u);
        canvas.drawLine(headX, midY - maxBarH / 2f - 18f * u,
                headX, midY + maxBarH / 2f + 18f * u, paint);
        canvas.drawCircle(headX, midY - maxBarH / 2f - 18f * u, 11f * u, paint);

        // Time + progress bar. 字幕ありでは時刻を省き、進捗は最下部へ。
        paint.setTypeface(Typeface.DEFAULT);
        paint.setTextAlign(Paint.Align.CENTER);
        if (!hasSubtitle) {
            paint.setColor(theme.text);
            paint.setTextSize(46f * u);
            String time = WaveMath.formatTime(elapsedSec) + " / "
                    + WaveMath.formatTime(totalSec);
            canvas.drawText(time, width / 2f, height * 0.74f, paint);
        }

        // 縦型の進行バーはプラットフォーム表示と重なるので出さない。
        if (hasSubtitle && portrait) return;
        float pillW = width * 0.6f;
        float pillH = 12f * u;
        float pillX = (width - pillW) / 2f;
        float pillY = height * (hasSubtitle ? 0.94f : 0.78f);
        // Inset groove + gradient fill.
        paint.setShader(new LinearGradient(0, pillY, 0, pillY + pillH,
                Material.shift(theme.pale, -0.045f),
                Material.shift(theme.pale, 0.035f), Shader.TileMode.CLAMP));
        rect.set(pillX, pillY, pillX + pillW, pillY + pillH);
        canvas.drawRect(rect, paint);
        paint.setShader(new LinearGradient(0, pillY, 0, pillY + pillH,
                Material.shift(theme.accent, 0.07f),
                Material.shift(theme.accent, -0.03f), Shader.TileMode.CLAMP));
        float fillW = Math.max(pillH, pillW * Math.max(0f, Math.min(1f, progress)));
        rect.set(pillX, pillY, pillX + fillW, pillY + pillH);
        canvas.drawRect(rect, paint);
        paint.setShader(null);

        // Footer（字幕ありでは字幕が主役なので省く）。
        if (!hasSubtitle) {
            paint.setColor(theme.muted);
            paint.setTextSize(34f * u);
            canvas.drawText("utAIte WR-25", width / 2f, height * 0.94f, paint);
        }
    }


    /**
     * TRACKS style: lanes stacked like a DAW timeline, playhead fixed
     * at 38% width, waveforms scrolling past it. The lane sounding at
     * the playhead is lit in the accent; muted lanes stay dim. The
     * bitmap is reused across frames by the caller.
     */
    static void drawTracksFrame(Bitmap bitmap, java.util.List<Lane> lanes,
                                double playheadSec, double elapsedSec,
                                double totalSec, String title,
                                int width, int height, Themes.Theme theme) {
        drawTracksFrame(bitmap, lanes, playheadSec, elapsedSec, totalSec,
                title, width, height, theme, 0);
    }

    /** @param subtitleTopFrac 字幕ブロック上端（画面高比）。0で字幕なし。 */
    static void drawTracksFrame(Bitmap bitmap, java.util.List<Lane> lanes,
                                double playheadSec, double elapsedSec,
                                double totalSec, String title,
                                int width, int height, Themes.Theme theme,
                                double subtitleTopFrac) {
        Canvas canvas = new Canvas(bitmap);
        float u = Math.min(width, height) / 1080f;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setDither(true);
        int groundTop = theme.dark ? Material.shift(theme.bg, 0.045f) : theme.bg;
        int groundBottom = theme.dark ? theme.bg
                : Material.shift(theme.bg, -0.052f);
        paint.setShader(new LinearGradient(0, 0, 0, height,
                groundTop, groundBottom, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, width, height, paint);
        paint.setShader(null);

        boolean portrait = height > width * 1.2f;
        String text = title == null ? "" : title.trim();
        if (!text.isEmpty()) {
            paint.setColor(theme.text);
            paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize((portrait ? 72f : 64f) * u);
            java.util.List<String> lines = wrapText(paint, text,
                    width * (portrait ? 0.76f : 0.86f), 1);
            canvas.drawText(lines.get(0),
                    width * (portrait ? 0.45f : 0.5f),
                    height * (portrait ? 0.195f : 0.10f), paint);
        }

        boolean hasSubtitle = subtitleTopFrac > 0;
        // 縦型はレーン領域を画面高21-55%・右16%を空ける（安全領域）。
        float panelLeft = width * 0.04f;
        float panelRight = width * (portrait ? 0.84f : 0.96f);
        float panelTop = height * (portrait ? 0.215f : 0.14f);
        float panelBottom = hasSubtitle
                ? height * (float) subtitleTopFrac - 24f * u
                : height * 0.84f;
        RectF panelRect = new RectF(panelLeft, panelTop,
                panelRight, panelBottom);
        paint.setColor(Color.argb(theme.dark ? 110 : 44, 0, 0, 0));
        RectF shadowRect = new RectF(panelRect);
        shadowRect.offset(0, 10f * u);
        canvas.drawRoundRect(shadowRect, 8f * u, 8f * u, paint);
        Material.drawPanel(canvas, panelRect, 8f * u, theme, 3f * u);

        float innerLeft = panelRect.left + 26f * u;
        float innerRight = panelRect.right - 26f * u;
        float innerW = innerRight - innerLeft;
        float headX = innerLeft + innerW * 0.38f;
        double windowSec = 12.0;
        double pxPerSec = innerW / windowSec;
        int laneCount = Math.max(1, lanes.size());
        float lanesTop = panelRect.top + 30f * u;
        float lanesH = panelRect.height() - 60f * u;
        float laneH = lanesH / laneCount;
        RectF rect = new RectF();

        canvas.save();
        canvas.clipRect(innerLeft, lanesTop, innerRight, lanesTop + lanesH);
        for (int li = 0; li < lanes.size(); li++) {
            Lane lane = lanes.get(li);
            float laneTop = lanesTop + li * laneH;
            float midY = laneTop + laneH / 2f;
            float maxBarH = laneH * 0.72f;
            // Lane separator + centre line.
            paint.setColor(Color.argb(36, 255, 255, 255));
            canvas.drawRect(innerLeft, laneTop, innerRight,
                    laneTop + Math.max(1f, u), paint);
            paint.setColor(Color.argb(28, 255, 255, 255));
            canvas.drawRect(innerLeft, midY, innerRight,
                    midY + Math.max(1f, u), paint);
            // Is this lane sounding at the playhead?
            double localT = playheadSec - lane.offsetSec;
            boolean inClip = localT >= 0 && localT <= lane.durationSec;
            float headPeak = 0;
            if (inClip && lane.peaks.length > 0) {
                int idx = (int) (localT * lane.peaksPerSec);
                if (idx >= 0 && idx < lane.peaks.length) headPeak = lane.peaks[idx];
            }
            boolean sounding = lane.audible && inClip && headPeak > 0.03f;
            // Waveform bars scrolling past the fixed playhead.
            double barSec = 1.0 / lane.peaksPerSec;
            double startLocal = playheadSec - lane.offsetSec
                    - (headX - innerLeft) / pxPerSec;
            int firstIdx = Math.max(0, (int) Math.floor(startLocal / barSec));
            int lastIdx = Math.min(lane.peaks.length - 1,
                    (int) Math.ceil((startLocal + windowSec) / barSec));
            float barW = Math.max(3f * u, (float) (barSec * pxPerSec * 0.62));
            for (int i = firstIdx; i <= lastIdx; i++) {
                double t = lane.offsetSec + i * barSec;
                float x = headX + (float) ((t - playheadSec) * pxPerSec);
                if (x < innerLeft - barW || x > innerRight) continue;
                boolean past = t <= playheadSec;
                if (!lane.audible) {
                    paint.setColor(Color.argb(52, 255, 255, 255));
                } else if (sounding && past) {
                    paint.setColor(theme.panelAccent);
                } else if (past) {
                    paint.setColor(Color.argb(190, 255, 255, 255));
                } else {
                    paint.setColor(Color.argb(96, 255, 255, 255));
                }
                float barH = Math.max(6f * u, lane.peaks[i] * maxBarH);
                rect.set(x, midY - barH / 2f, x + barW, midY + barH / 2f);
                canvas.drawRect(rect, paint);
            }
            // Lane name silk, lit when sounding.
            paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            // レーン名はパート名として読める大きさ（分析: 36-48px相当）。
            paint.setTextSize(40f * u);
            paint.setTextAlign(Paint.Align.LEFT);
            paint.setColor(sounding ? theme.panelAccent
                    : Color.argb(200, 255, 255, 255));
            String name = lane.name == null ? "" : lane.name;
            if (!name.isEmpty()) {
                canvas.drawText(name, innerLeft + 8f * u,
                        laneTop + 46f * u, paint);
            }
        }
        canvas.restore();

        // Fixed playhead.
        paint.setColor(Color.argb(42, 255, 255, 255));
        paint.setStrokeWidth(16f * u);
        canvas.drawLine(headX, panelTop + 16f * u, headX,
                panelBottom - 16f * u, paint);
        paint.setColor(Color.WHITE);
        paint.setStrokeWidth(5f * u);
        canvas.drawLine(headX, panelTop + 16f * u, headX,
                panelBottom - 16f * u, paint);
        canvas.drawCircle(headX, panelTop + 16f * u, 11f * u, paint);

        if (!hasSubtitle) {
            paint.setTypeface(Typeface.DEFAULT);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setColor(theme.text);
            paint.setTextSize(46f * u);
            canvas.drawText(WaveMath.formatTime(elapsedSec) + " / "
                    + WaveMath.formatTime(totalSec), width / 2f,
                    height * 0.905f, paint);
            paint.setColor(theme.muted);
            paint.setTextSize(34f * u);
            canvas.drawText("utAIte WR-25", width / 2f, height * 0.955f,
                    paint);
        }
    }

    private static java.util.List<String> wrapText(Paint paint, String text,
                                                   float maxWidth, int maxLines) {
        java.util.List<String> lines = new java.util.ArrayList<>();
        String rest = text;
        while (!rest.isEmpty() && lines.size() < maxLines) {
            int count = paint.breakText(rest, true, maxWidth, null);
            if (count <= 0) count = 1;
            if (count >= rest.length()) {
                lines.add(rest);
                rest = "";
            } else if (lines.size() == maxLines - 1) {
                String line = rest.substring(0, count);
                while (line.length() > 1
                        && paint.measureText(line + "…") > maxWidth) {
                    line = line.substring(0, line.length() - 1);
                }
                lines.add(line + "…");
                rest = "";
            } else {
                lines.add(rest.substring(0, count));
                rest = rest.substring(count);
            }
        }
        return lines;
    }

    // ------------------------------------------------------------------ EGL

    /** Minimal EGL14 context bound to the encoder input Surface. */
    private static final class EglCore {
        private EGLDisplay display;
        private EGLContext context;
        private EGLSurface surface;

        EglCore(Surface inputSurface, int width, int height) {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] version = new int[2];
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                throw new RuntimeException("eglInitialize failed");
            }
            int[] attribList = {
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    0x3142 /* EGL_RECORDABLE_ANDROID */, 1,
                    EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] numConfigs = new int[1];
            if (!EGL14.eglChooseConfig(display, attribList, 0, configs, 0, 1,
                    numConfigs, 0) || numConfigs[0] == 0) {
                throw new RuntimeException("eglChooseConfig failed");
            }
            int[] contextAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
            context = EGL14.eglCreateContext(display, configs[0],
                    EGL14.EGL_NO_CONTEXT, contextAttribs, 0);
            int[] surfaceAttribs = {EGL14.EGL_NONE};
            surface = EGL14.eglCreateWindowSurface(display, configs[0],
                    inputSurface, surfaceAttribs, 0);
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
                throw new RuntimeException("eglMakeCurrent failed");
            }
            GLES20.glViewport(0, 0, width, height);
        }

        void setPresentationTime(long nsecs) {
            android.opengl.EGLExt.eglPresentationTimeANDROID(display, surface, nsecs);
        }

        void swapBuffers() {
            if (!EGL14.eglSwapBuffers(display, surface)) {
                throw new RuntimeException("eglSwapBuffers failed");
            }
        }

        void release() {
            if (display != null) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (surface != null) EGL14.eglDestroySurface(display, surface);
                if (context != null) EGL14.eglDestroyContext(display, context);
                EGL14.eglTerminate(display);
            }
            display = null;
            context = null;
            surface = null;
        }
    }

    /** Full-screen textured quad; bitmap uploaded per frame. */
    private static final class TextureRenderer {
        private final int program;
        private final int textureId;
        private final FloatBuffer vertexBuffer;
        private final FloatBuffer texCoordBuffer;

        private static final String VERTEX_SHADER =
                "attribute vec4 aPosition;\n"
                        + "attribute vec2 aTexCoord;\n"
                        + "varying vec2 vTexCoord;\n"
                        + "void main() {\n"
                        + "  gl_Position = aPosition;\n"
                        + "  vTexCoord = aTexCoord;\n"
                        + "}\n";
        private static final String FRAGMENT_SHADER =
                "precision mediump float;\n"
                        + "varying vec2 vTexCoord;\n"
                        + "uniform sampler2D uTexture;\n"
                        + "void main() {\n"
                        + "  gl_FragColor = texture2D(uTexture, vTexCoord);\n"
                        + "}\n";

        TextureRenderer() {
            program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER);
            int[] textures = new int[1];
            GLES20.glGenTextures(1, textures, 0);
            textureId = textures[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

            // Triangle strip covering the screen. Texture V is flipped
            // because Bitmap rows run top-down while GL UVs run bottom-up.
            float[] vertices = {-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f};
            float[] texCoords = {0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f};
            vertexBuffer = toFloatBuffer(vertices);
            texCoordBuffer = toFloatBuffer(texCoords);
        }

        void uploadBitmap(Bitmap bitmap, boolean first) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
            if (first) {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
            } else {
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap);
            }
        }

        void draw() {
            GLES20.glUseProgram(program);
            int posLoc = GLES20.glGetAttribLocation(program, "aPosition");
            int texLoc = GLES20.glGetAttribLocation(program, "aTexCoord");
            int samplerLoc = GLES20.glGetUniformLocation(program, "uTexture");
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId);
            GLES20.glUniform1i(samplerLoc, 0);
            GLES20.glEnableVertexAttribArray(posLoc);
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer);
            GLES20.glEnableVertexAttribArray(texLoc);
            GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(posLoc);
            GLES20.glDisableVertexAttribArray(texLoc);
        }

        private static FloatBuffer toFloatBuffer(float[] values) {
            ByteBuffer bb = ByteBuffer.allocateDirect(values.length * 4);
            bb.order(ByteOrder.nativeOrder());
            FloatBuffer fb = bb.asFloatBuffer();
            fb.put(values);
            fb.position(0);
            return fb;
        }

        private static int createProgram(String vertexSource, String fragmentSource) {
            int vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexSource);
            int fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource);
            int program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vertexShader);
            GLES20.glAttachShader(program, fragmentShader);
            GLES20.glLinkProgram(program);
            int[] linkStatus = new int[1];
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0);
            if (linkStatus[0] != GLES20.GL_TRUE) {
                throw new RuntimeException("program link failed: "
                        + GLES20.glGetProgramInfoLog(program));
            }
            return program;
        }

        private static int loadShader(int type, String source) {
            int shader = GLES20.glCreateShader(type);
            GLES20.glShaderSource(shader, source);
            GLES20.glCompileShader(shader);
            int[] compiled = new int[1];
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
            if (compiled[0] == 0) {
                throw new RuntimeException("shader compile failed: "
                        + GLES20.glGetShaderInfoLog(shader));
            }
            return shader;
        }
    }
}
