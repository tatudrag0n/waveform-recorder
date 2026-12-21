package com.mct.waverec;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Decode an existing audio file (WAV/MP3/AAC/…) to mono 48 kHz PCM16 so
 * it can be trimmed and turned into a waveform video, same as a fresh
 * recording. Uses MediaExtractor + MediaCodec; downmixes channels and
 * linearly resamples when the source rate differs.
 */
public final class AudioImporter {

    public static final int TARGET_RATE = 48_000;
    /** Safety cap so a huge file cannot OOM the app (~30 min mono). */
    private static final int MAX_FRAMES = TARGET_RATE * 60 * 30;

    private AudioImporter() {}

    public static short[] decode(Context context, Uri uri) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(context, uri, null);
            int track = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    format = f;
                    break;
                }
            }
            if (track < 0 || format == null) {
                throw new IOException("音声トラックが見つかりません");
            }
            extractor.selectTrack(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            GrowableShorts out = new GrowableShorts();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            int channels = 1;
            int srcRate = TARGET_RATE;
            // Fractional read position for linear resampling across chunks.
            double resamplePos = 0;
            short[] prevTail = null; // last mono sample of previous chunk

            while (!outputDone) {
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10_000);
                    if (inIndex >= 0) {
                        ByteBuffer in = codec.getInputBuffer(inIndex);
                        int size = in == null ? -1 : extractor.readSampleData(in, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size,
                                    extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int status = codec.dequeueOutputBuffer(info, 10_000);
                if (status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFormat = codec.getOutputFormat();
                    if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = Math.max(1, outFormat.getInteger(
                                MediaFormat.KEY_CHANNEL_COUNT));
                    }
                    if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        srcRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                } else if (status >= 0) {
                    ByteBuffer data = codec.getOutputBuffer(status);
                    if (data != null && info.size > 0) {
                        data.position(info.offset);
                        data.limit(info.offset + info.size);
                        data.order(ByteOrder.LITTLE_ENDIAN);
                        int frames = info.size / (2 * channels);
                        // Downmix to mono.
                        short[] mono = new short[frames + 1];
                        int monoLen = 0;
                        if (prevTail != null) mono[monoLen++] = prevTail[0];
                        for (int i = 0; i < frames; i++) {
                            int sum = 0;
                            for (int c = 0; c < channels; c++) {
                                sum += data.getShort();
                            }
                            mono[monoLen++] = (short) (sum / channels);
                        }
                        prevTail = new short[]{mono[monoLen - 1]};
                        // Resample srcRate -> TARGET_RATE (linear).
                        double step = (double) srcRate / TARGET_RATE;
                        double pos = resamplePos;
                        while (pos < monoLen - 1) {
                            int idx = (int) pos;
                            double frac = pos - idx;
                            double v = mono[idx] * (1 - frac) + mono[idx + 1] * frac;
                            out.add((short) Math.max(-32768, Math.min(32767, Math.round(v))));
                            if (out.size() > MAX_FRAMES) {
                                throw new IOException("ファイルが長すぎます（30分まで）");
                            }
                            pos += step;
                        }
                        // Carry the fractional offset into the next chunk;
                        // mono[monoLen-1] becomes index 0 there via prevTail.
                        resamplePos = pos - (monoLen - 1);
                    }
                    codec.releaseOutputBuffer(status, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }
            if (out.size() == 0) throw new IOException("音声を読み取れませんでした");
            return out.toArray();
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                codec.release();
            }
            extractor.release();
        }
    }

    /** Minimal growable short array (avoids boxing millions of samples). */
    static final class GrowableShorts {
        private short[] buf = new short[48_000];
        private int size = 0;

        void add(short v) {
            if (size == buf.length) {
                short[] next = new short[buf.length * 2];
                System.arraycopy(buf, 0, next, 0, size);
                buf = next;
            }
            buf[size++] = v;
        }

        void addAll(short[] src, int offset, int length) {
            if (size + length > buf.length) {
                int cap = buf.length;
                while (cap < size + length) cap *= 2;
                short[] next = new short[cap];
                System.arraycopy(buf, 0, next, 0, size);
                buf = next;
            }
            System.arraycopy(src, offset, buf, size, length);
            size += length;
        }

        int size() { return size; }

        short[] snapshot() {
            short[] copy = new short[size];
            System.arraycopy(buf, 0, copy, 0, size);
            return copy;
        }

        short[] toArray() { return snapshot(); }

        /** Copy of the last {@code count} samples (fewer if not enough). */
        short[] tail(int count) {
            int n = Math.min(count, size);
            short[] copy = new short[n];
            System.arraycopy(buf, size - n, copy, 0, n);
            return copy;
        }
    }
}
