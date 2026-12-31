package com.mct.waverec;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Stereo audio exporter: interleaved PCM16 in, file out.
 *
 * Formats (ids match {@link Formats#audioFormats()}):
 *   wav  - hand-written PCM16 WAV, always available.
 *   m4a  - MediaCodec AAC-LC 192 kbps + MediaMuxer (MPEG-4 container).
 *   flac - MediaCodec audio/flac; raw output buffers (including the
 *          codec-config buffer) are written to the file in order.
 *   mp3  - MediaCodec audio/mpeg 192 kbps; raw output frames are
 *          written to the file in order.
 *
 * FLAC/MP3 caveat: whether an encoder exists at all, and exactly what
 * its raw output stream looks like, is device-dependent. Some devices
 * have no FLAC/MP3 encoder (Formats reports those as unavailable), and
 * even when encoding succeeds, playback of the result can vary by
 * player/device. AAC/M4A and WAV are the safe choices.
 *
 * Runs synchronously; call from a background thread. On cancellation or
 * failure the partial output file is deleted so a broken file is never
 * shared by mistake.
 */
public final class AudioExporter {

    public interface ProgressListener {
        void onProgress(float fraction);
    }

    private static final int CHANNELS = 2;
    private static final int BIT_RATE = 192_000;
    private static final int CHUNK_FRAMES = 4096;
    /** Give up if the codec makes no progress for this long. */
    private static final long STALL_TIMEOUT_MS = 15_000;

    private AudioExporter() {}

    /**
     * Encode stereo interleaved PCM16 ({@code stereoInterleaved} is
     * L,R,L,R,...) at {@code sampleRate} Hz into {@code outFile} using
     * the format id from {@link Formats#audioFormats()}.
     *
     * @throws VideoExporter.CancelledException if {@code cancelled} is set
     */
    public static void encode(short[] stereoInterleaved, int sampleRate, String formatId,
                              File outFile, ProgressListener progress,
                              AtomicBoolean cancelled) throws Exception {
        if (stereoInterleaved == null) throw new IllegalArgumentException("no audio data");
        if (sampleRate <= 0) throw new IllegalArgumentException("bad sample rate: " + sampleRate);
        if (formatId == null) throw new IllegalArgumentException("no format");
        if (outFile == null) throw new IllegalArgumentException("no output file");
        checkCancelled(cancelled);

        File dir = outFile.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();

        // Whole stereo frames only; drop a trailing half-frame if present.
        int frames = stereoInterleaved.length / CHANNELS;
        try {
            switch (formatId) {
                case "wav":
                    writeWav(stereoInterleaved, frames, sampleRate, outFile,
                            progress, cancelled);
                    break;
                case "m4a":
                    encodeWithCodec(stereoInterleaved, frames, sampleRate,
                            "audio/mp4a-latm", true, outFile, progress, cancelled);
                    break;
                case "flac":
                    encodeWithCodec(stereoInterleaved, frames, sampleRate,
                            "audio/flac", false, outFile, progress, cancelled);
                    break;
                case "mp3":
                    encodeWithCodec(stereoInterleaved, frames, sampleRate,
                            "audio/mpeg", false, outFile, progress, cancelled);
                    break;
                default:
                    throw new IllegalArgumentException("unknown format: " + formatId);
            }
        } catch (Exception e) {
            // Never leave a partial/broken file behind.
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
            throw e;
        }
        if (progress != null) progress.onProgress(1f);
    }

    private static void checkCancelled(AtomicBoolean cancelled)
            throws VideoExporter.CancelledException {
        if (cancelled != null && cancelled.get()) {
            throw new VideoExporter.CancelledException();
        }
    }

    // ------------------------------------------------------------------ wav

    private static void writeWav(short[] pcm, int frames, int sampleRate, File outFile,
                                 ProgressListener progress, AtomicBoolean cancelled)
            throws Exception {
        int dataBytes = frames * CHANNELS * 2;
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(outFile))) {
            // 44-byte canonical PCM WAV header.
            writeAscii(out, "RIFF");
            writeIntLE(out, 36 + dataBytes);
            writeAscii(out, "WAVE");
            writeAscii(out, "fmt ");
            writeIntLE(out, 16);                       // fmt chunk size
            writeShortLE(out, 1);                      // PCM
            writeShortLE(out, CHANNELS);
            writeIntLE(out, sampleRate);
            writeIntLE(out, sampleRate * CHANNELS * 2); // byte rate
            writeShortLE(out, CHANNELS * 2);            // block align
            writeShortLE(out, 16);                      // bits per sample
            writeAscii(out, "data");
            writeIntLE(out, dataBytes);

            byte[] buf = new byte[8192 * 2];
            int totalSamples = frames * CHANNELS;
            int done = 0;
            while (done < totalSamples) {
                checkCancelled(cancelled);
                int n = Math.min(buf.length / 2, totalSamples - done);
                for (int i = 0; i < n; i++) {
                    short s = pcm[done + i];
                    buf[i * 2] = (byte) (s & 0xff);
                    buf[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
                }
                out.write(buf, 0, n * 2);
                done += n;
                if (progress != null && totalSamples > 0) {
                    progress.onProgress((float) done / totalSamples);
                }
            }
            out.flush();
        }
    }

    private static void writeAscii(OutputStream out, String s) throws IOException {
        for (int i = 0; i < s.length(); i++) out.write(s.charAt(i));
    }

    private static void writeIntLE(OutputStream out, int v) throws IOException {
        out.write(v & 0xff);
        out.write((v >> 8) & 0xff);
        out.write((v >> 16) & 0xff);
        out.write((v >> 24) & 0xff);
    }

    private static void writeShortLE(OutputStream out, int v) throws IOException {
        out.write(v & 0xff);
        out.write((v >> 8) & 0xff);
    }

    // ----------------------------------------------------------- MediaCodec

    /**
     * Shared MediaCodec loop. When {@code mux} is true the encoded
     * samples go through a MediaMuxer (M4A); otherwise raw output
     * buffers are written straight to the file (FLAC/MP3), including
     * codec-config buffers, in the order the encoder emits them.
     */
    private static void encodeWithCodec(short[] pcm, int frames, int sampleRate,
                                        String mime, boolean mux, File outFile,
                                        ProgressListener progress,
                                        AtomicBoolean cancelled) throws Exception {
        if (frames <= 0) throw new IllegalArgumentException("no audio data");

        MediaFormat format = MediaFormat.createAudioFormat(mime, sampleRate, CHANNELS);
        format.setInteger(MediaFormat.KEY_PCM_ENCODING,
                android.media.AudioFormat.ENCODING_PCM_16BIT);
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK_FRAMES * CHANNELS * 2);
        if ("audio/mp4a-latm".equals(mime)) {
            format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
            format.setInteger(MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        } else if ("audio/mpeg".equals(mime)) {
            format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
        }
        // FLAC is lossless: no bit rate. Compression level is left at the
        // encoder default because support for the key varies by device.

        MediaCodec codec = MediaCodec.createEncoderByType(mime);
        OutputSink sink = null;
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            sink = mux ? new MuxerSink(outFile) : new RawFileSink(outFile);

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int fedFrames = 0;
            boolean inputDone = false;
            boolean outputDone = false;
            long lastProgressMs = System.currentTimeMillis();

            while (!outputDone) {
                checkCancelled(cancelled);

                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10_000);
                    if (inIndex >= 0) {
                        ByteBuffer in = codec.getInputBuffer(inIndex);
                        if (in == null) throw new IOException("no input buffer");
                        in.clear();
                        int remaining = frames - fedFrames;
                        int n = Math.min(CHUNK_FRAMES, remaining);
                        // Respect the buffer's actual capacity (4 bytes/frame).
                        n = Math.min(n, in.capacity() / (CHANNELS * 2));
                        if (n <= 0 && remaining > 0) {
                            throw new IOException("encoder input buffer too small");
                        }
                        int base = fedFrames * CHANNELS;
                        for (int i = 0; i < n * CHANNELS; i++) {
                            short s = pcm[base + i];
                            in.put((byte) (s & 0xff));
                            in.put((byte) ((s >> 8) & 0xff));
                        }
                        long ptsUs = (long) fedFrames * 1_000_000L / sampleRate;
                        fedFrames += n;
                        boolean eos = fedFrames >= frames;
                        codec.queueInputBuffer(inIndex, 0, n * CHANNELS * 2, ptsUs,
                                eos ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        inputDone = eos;
                        lastProgressMs = System.currentTimeMillis();
                        if (progress != null) {
                            progress.onProgress(0.99f * fedFrames / frames);
                        }
                    }
                }

                int status = codec.dequeueOutputBuffer(info, 10_000);
                if (status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    sink.onFormatChanged(codec.getOutputFormat());
                    lastProgressMs = System.currentTimeMillis();
                } else if (status >= 0) {
                    ByteBuffer data = codec.getOutputBuffer(status);
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    try {
                        if (data != null && info.size > 0) {
                            data.position(info.offset);
                            data.limit(info.offset + info.size);
                            sink.write(data, info);
                        }
                    } finally {
                        codec.releaseOutputBuffer(status, false);
                    }
                    lastProgressMs = System.currentTimeMillis();
                    if (eos) outputDone = true;
                }

                if (System.currentTimeMillis() - lastProgressMs > STALL_TIMEOUT_MS) {
                    throw new IOException("encoder stalled (" + mime + ")");
                }
            }
            sink.finish();
        } finally {
            try { codec.stop(); } catch (Exception ignored) {}
            codec.release();
            if (sink != null) sink.closeQuietly();
        }
    }

    /** Where encoded output goes: a muxer (M4A) or the raw file (FLAC/MP3). */
    private interface OutputSink {
        void onFormatChanged(MediaFormat format) throws IOException;
        void write(ByteBuffer data, MediaCodec.BufferInfo info) throws IOException;
        /** Called once encoding completed successfully. */
        void finish() throws IOException;
        /** Release resources; must not throw. */
        void closeQuietly();
    }

    private static final class MuxerSink implements OutputSink {
        private final MediaMuxer muxer;
        private int trackIndex = -1;
        private boolean started = false;
        private boolean finished = false;

        MuxerSink(File outFile) throws IOException {
            muxer = new MediaMuxer(outFile.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        }

        @Override
        public void onFormatChanged(MediaFormat format) {
            if (started) throw new IllegalStateException("format changed twice");
            trackIndex = muxer.addTrack(format);
            muxer.start();
            started = true;
        }

        @Override
        public void write(ByteBuffer data, MediaCodec.BufferInfo info) {
            // Codec-config data already reached the muxer via the track
            // format; writing it again as a sample would corrupt the file.
            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) return;
            if (!started) throw new IllegalStateException("sample before format");
            muxer.writeSampleData(trackIndex, data, info);
        }

        @Override
        public void finish() throws IOException {
            if (!started) throw new IOException("encoder produced no format");
            muxer.stop();
            finished = true;
        }

        @Override
        public void closeQuietly() {
            if (started && !finished) {
                try { muxer.stop(); } catch (Exception ignored) {}
            }
            try { muxer.release(); } catch (Exception ignored) {}
        }
    }

    private static final class RawFileSink implements OutputSink {
        private final OutputStream out;
        private boolean closed = false;

        RawFileSink(File outFile) throws IOException {
            out = new BufferedOutputStream(new FileOutputStream(outFile));
        }

        @Override
        public void onFormatChanged(MediaFormat format) {
            // Raw stream: nothing to do. Any header bytes arrive as
            // codec-config output buffers and are written by write().
        }

        @Override
        public void write(ByteBuffer data, MediaCodec.BufferInfo info) throws IOException {
            // Write every buffer as-is, codec-config included, in order.
            // For FLAC the first buffer carries the stream header; for
            // MP3 each buffer is one or more complete frames.
            byte[] bytes = new byte[data.remaining()];
            data.get(bytes);
            out.write(bytes);
        }

        @Override
        public void finish() throws IOException {
            out.flush();
        }

        @Override
        public void closeQuietly() {
            if (closed) return;
            closed = true;
            try { out.close(); } catch (Exception ignored) {}
        }
    }
}
