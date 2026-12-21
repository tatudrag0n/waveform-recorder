package com.mct.waverec;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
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
 * Waveform-video exporter: H.264 (MediaCodec, COLOR_FormatSurface) +
 * AAC, muxed with MediaMuxer into MP4.
 *
 * Frames are drawn with Canvas into a reusable Bitmap, uploaded as a
 * GLES2 texture, and rendered onto the encoder's input Surface. This is
 * the standard surface-input path (same approach as Grafika's
 * EncodeAndMuxTest): lockCanvas() directly on an encoder Surface is
 * avoided because its behavior varies by device/vendor.
 *
 * Video and audio are first encoded to separate temporary MP4s, then
 * remuxed (stream copy) into the final file. That keeps each encoder
 * loop simple and avoids interleaving deadlocks while the muxer waits
 * for both track formats.
 */
public final class VideoExporter {

    public interface ProgressListener {
        void onProgress(float fraction);
    }

    public static final class CancelledException extends Exception {
        public CancelledException() { super("cancelled"); }
    }

    public static final int FPS = 30;

    private VideoExporter() {}

    /**
     * Export pcm[startFrame, endFrame) as a waveform MP4 at outFile.
     * Runs synchronously; call from a background thread.
     */
    public static void export(short[] pcm, int sampleRate, int startFrame, int endFrame,
                              String title, int width, int height, File outFile,
                              ProgressListener progress, AtomicBoolean cancelled)
            throws Exception {
        int frames = Math.max(1, endFrame - startFrame);
        double durationSec = frames / (double) sampleRate;
        File dir = outFile.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        File videoTmp = new File(dir, "export-video-tmp.mp4");
        File audioTmp = new File(dir, "export-audio-tmp.m4a");
        try {
            encodeVideo(pcm, startFrame, endFrame, durationSec, title,
                    width, height, videoTmp, progress, cancelled);
            checkCancelled(cancelled);
            encodeAudio(pcm, sampleRate, startFrame, endFrame, audioTmp, progress, cancelled);
            checkCancelled(cancelled);
            remux(videoTmp, audioTmp, outFile, cancelled);
            if (progress != null) progress.onProgress(1f);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            videoTmp.delete();
            //noinspection ResultOfMethodCallIgnored
            audioTmp.delete();
        }
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws CancelledException {
        if (cancelled != null && cancelled.get()) throw new CancelledException();
    }

    // ---------------------------------------------------------------- video

    private static void encodeVideo(short[] pcm, int startFrame, int endFrame,
                                    double durationSec, String title,
                                    int width, int height, File outFile,
                                    ProgressListener progress, AtomicBoolean cancelled)
            throws Exception {
        int barCount = width > height ? 96 : 72;
        float[] peaks = WaveMath.peaks(pcm, startFrame, endFrame, barCount);
        int frameCount = WaveMath.frameCount(durationSec, FPS);

        MediaFormat format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        int bitRate = (int) Math.min(12_000_000L,
                Math.max(4_000_000L, (long) width * height * FPS * 0.12));
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);

        MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        MediaMuxer muxer = null;
        EglCore egl = null;
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            Surface inputSurface = codec.createInputSurface();
            codec.start();
            muxer = new MediaMuxer(outFile.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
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
                drawFrame(bitmap, peaks, frac, title, elapsed, durationSec, width, height);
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

    private static void encodeAudio(short[] pcm, int sampleRate,
                                    int startFrame, int endFrame, File outFile,
                                    ProgressListener progress, AtomicBoolean cancelled)
            throws Exception {
        MediaFormat format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1);
        format.setInteger(MediaFormat.KEY_BIT_RATE, 128_000);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384);

        MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        MediaMuxer muxer = null;
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            muxer = new MediaMuxer(outFile.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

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
                        // Respect the buffer's actual capacity (2 bytes/sample).
                        n = Math.min(n, in.capacity() / 2);
                        for (int i = 0; i < n; i++) {
                            short s = pcm[startFrame + fedFrames + i];
                            in.put((byte) (s & 0xff));
                            in.put((byte) ((s >> 8) & 0xff));
                        }
                        long ptsUs = (long) fedFrames * 1_000_000L / sampleRate;
                        fedFrames += n;
                        boolean eos = fedFrames >= totalFrames;
                        codec.queueInputBuffer(inIndex, 0, n * 2, ptsUs,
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
                              AtomicBoolean cancelled) throws Exception {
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

            muxer = new MediaMuxer(outFile.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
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

    private static final int COL_BG = Color.WHITE;
    private static final int COL_PURPLE = Color.rgb(124, 58, 237);
    private static final int COL_PURPLE_DARK = Color.rgb(91, 33, 182);
    private static final int COL_PALE = Color.rgb(221, 214, 254);
    private static final int COL_SOFT = Color.rgb(245, 243, 255);
    private static final int COL_TEXT = Color.rgb(36, 27, 58);

    static void drawFrame(Bitmap bitmap, float[] peaks, float progress, String title,
                          double elapsedSec, double totalSec, int width, int height) {
        Canvas canvas = new Canvas(bitmap);
        float u = Math.min(width, height) / 1080f; // unit scale
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        canvas.drawColor(COL_BG);

        // Soft lavender disc behind the waveform + small accent dots.
        paint.setColor(COL_SOFT);
        float discR = Math.min(width, height) * 0.42f;
        canvas.drawCircle(width * 0.82f, height * 0.30f, discR, paint);
        paint.setColor(COL_PALE);
        canvas.drawCircle(width * 0.14f, height * 0.78f, discR * 0.45f, paint);
        paint.setColor(COL_PURPLE);
        canvas.drawCircle(width * 0.5f, height * 0.075f, 10f * u, paint);

        // Title (up to 2 lines, ellipsized).
        String text = title == null ? "" : title.trim();
        if (!text.isEmpty()) {
            paint.setColor(COL_TEXT);
            paint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            paint.setTextAlign(Paint.Align.CENTER);
            float textSize = 68f * u;
            paint.setTextSize(textSize);
            float maxWidth = width * 0.86f;
            java.util.List<String> lines = wrapText(paint, text, maxWidth, 2);
            float lineH = textSize * 1.25f;
            float firstBaseline = height * 0.16f + (lines.size() == 1 ? lineH * 0.5f : 0f);
            for (int i = 0; i < lines.size(); i++) {
                canvas.drawText(lines.get(i), width / 2f, firstBaseline + i * lineH, paint);
            }
        }

        // Waveform bars.
        float padX = width * 0.07f;
        float innerW = width - padX * 2;
        float midY = height * 0.52f;
        float maxBarH = height * 0.30f;
        int n = peaks.length;
        float slot = innerW / n;
        float barW = Math.max(4f, slot * 0.6f);
        RectF rect = new RectF();
        for (int i = 0; i < n; i++) {
            float frac = (i + 0.5f) / n;
            paint.setColor(frac <= progress ? COL_PURPLE : COL_PALE);
            float barH = Math.max(10f * u, peaks[i] * maxBarH);
            float x = padX + slot * i + (slot - barW) / 2f;
            rect.set(x, midY - barH / 2f, x + barW, midY + barH / 2f);
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint);
        }
        // Playhead.
        float headX = padX + innerW * Math.max(0f, Math.min(1f, progress));
        paint.setColor(COL_PURPLE_DARK);
        paint.setStrokeWidth(5f * u);
        canvas.drawLine(headX, midY - maxBarH / 2f - 18f * u,
                headX, midY + maxBarH / 2f + 18f * u, paint);
        canvas.drawCircle(headX, midY - maxBarH / 2f - 18f * u, 11f * u, paint);

        // Time + progress pill.
        paint.setTypeface(Typeface.DEFAULT);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setColor(COL_PURPLE_DARK);
        paint.setTextSize(46f * u);
        String time = WaveMath.formatTime(elapsedSec) + " / " + WaveMath.formatTime(totalSec);
        canvas.drawText(time, width / 2f, height * 0.74f, paint);

        float pillW = width * 0.6f;
        float pillH = 12f * u;
        float pillX = (width - pillW) / 2f;
        float pillY = height * 0.78f;
        paint.setColor(COL_PALE);
        rect.set(pillX, pillY, pillX + pillW, pillY + pillH);
        canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, paint);
        paint.setColor(COL_PURPLE);
        float fillW = Math.max(pillH, pillW * Math.max(0f, Math.min(1f, progress)));
        rect.set(pillX, pillY, pillX + fillW, pillY + pillH);
        canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, paint);

        // Footer.
        paint.setColor(Color.rgb(139, 125, 184));
        paint.setTextSize(34f * u);
        canvas.drawText("波形レコーダー", width / 2f, height * 0.94f, paint);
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
