package com.mct.waverec;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaMuxer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Export format catalog with on-device encoder detection.
 *
 * Availability is decided by whether {@link MediaCodecList} reports an
 * encoder for the required MIME type on this device. WAV is written by
 * hand (see {@link AudioExporter}), so it is always available. The other
 * formats depend on the device: e.g. many Android devices have no FLAC
 * or MP3 encoder at all, and VP8/VP9 + Opus/Vorbis encoders vary widely.
 * Unavailable formats carry a user-facing {@code reason} so the UI can
 * explain why the option is disabled instead of hiding it.
 *
 * {@code mime} is the file/container MIME type (for sharing intents);
 * for video, {@code videoMime}/{@code audioMime} are the encoder MIME
 * types to configure MediaCodec with.
 */
public final class Formats {

    public static final class AudioFormatInfo {
        public final String id;
        public final String label;
        public final String ext;
        public final String mime;
        public final boolean available;
        /** Empty when available; otherwise why it cannot be used. */
        public final String reason;

        public AudioFormatInfo(String id, String label, String ext, String mime,
                               boolean available, String reason) {
            this.id = id;
            this.label = label;
            this.ext = ext;
            this.mime = mime;
            this.available = available;
            this.reason = reason == null ? "" : reason;
        }
    }

    public static final class VideoFormatInfo {
        public final String id;
        public final String label;
        public final String ext;
        public final String mime;
        public final String videoMime;
        public final String audioMime;
        public final boolean available;
        /** Empty when available; otherwise why it cannot be used. */
        public final String reason;
        /** MediaMuxer.OutputFormat value for this container. */
        public final int muxerFormat;

        public VideoFormatInfo(String id, String label, String ext, String mime,
                               String videoMime, String audioMime,
                               boolean available, String reason, int muxerFormat) {
            this.id = id;
            this.label = label;
            this.ext = ext;
            this.mime = mime;
            this.videoMime = videoMime;
            this.audioMime = audioMime;
            this.available = available;
            this.reason = reason == null ? "" : reason;
            this.muxerFormat = muxerFormat;
        }
    }

    // Encoder MIME types (literal strings so this works on any API level).
    private static final String MIME_AAC = "audio/mp4a-latm";
    private static final String MIME_FLAC = "audio/flac";
    private static final String MIME_MP3 = "audio/mpeg";
    private static final String MIME_AVC = "video/avc";
    private static final String MIME_VP8 = "video/x-vnd.on2.vp8";
    private static final String MIME_VP9 = "video/x-vnd.on2.vp9";
    private static final String MIME_OPUS = "audio/opus";
    private static final String MIME_VORBIS = "audio/vorbis";

    private Formats() {}

    /** Audio export formats: wav, m4a, flac, mp3 (in UI order). */
    public static List<AudioFormatInfo> audioFormats() {
        Set<String> encoders = encoderMimes();
        List<AudioFormatInfo> list = new ArrayList<>(4);
        // WAV is hand-written PCM, no encoder needed.
        list.add(new AudioFormatInfo("wav", "WAV", "wav", "audio/wav", true, ""));
        list.add(audio("m4a", "M4A", "m4a", "audio/mp4", encoders, MIME_AAC, "AAC"));
        list.add(audio("flac", "FLAC", "flac", "audio/flac", encoders, MIME_FLAC, "FLAC"));
        list.add(audio("mp3", "MP3", "mp3", "audio/mpeg", encoders, MIME_MP3, "MP3"));
        return Collections.unmodifiableList(list);
    }

    private static AudioFormatInfo audio(String id, String label, String ext, String mime,
                                         Set<String> encoders, String encoderMime,
                                         String encoderName) {
        boolean available = encoders.contains(encoderMime);
        String reason = available ? ""
                : "この端末に" + encoderName + "エンコーダがありません";
        return new AudioFormatInfo(id, label, ext, mime, available, reason);
    }

    /** Video export formats: mp4, webm (in UI order). */
    public static List<VideoFormatInfo> videoFormats() {
        Set<String> encoders = encoderMimes();
        List<VideoFormatInfo> list = new ArrayList<>(2);

        // MP4: H.264 video + AAC audio.
        boolean mp4Video = encoders.contains(MIME_AVC);
        boolean mp4Audio = encoders.contains(MIME_AAC);
        list.add(new VideoFormatInfo(
                "mp4", "MP4", "mp4", "video/mp4",
                MIME_AVC, MIME_AAC,
                mp4Video && mp4Audio,
                joinReasons(
                        mp4Video ? "" : "この端末にH.264エンコーダがありません",
                        mp4Audio ? "" : "この端末にAACエンコーダがありません"),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4));

        // WebM: VP8 preferred, VP9 fallback; Opus preferred, Vorbis fallback.
        String webmVideoMime = encoders.contains(MIME_VP8) ? MIME_VP8
                : encoders.contains(MIME_VP9) ? MIME_VP9 : MIME_VP8;
        boolean webmVideo = encoders.contains(MIME_VP8) || encoders.contains(MIME_VP9);
        String webmAudioMime = encoders.contains(MIME_OPUS) ? MIME_OPUS
                : encoders.contains(MIME_VORBIS) ? MIME_VORBIS : MIME_OPUS;
        boolean webmAudio = encoders.contains(MIME_OPUS) || encoders.contains(MIME_VORBIS);
        list.add(new VideoFormatInfo(
                "webm", "WebM", "webm", "video/webm",
                webmVideoMime, webmAudioMime,
                webmVideo && webmAudio,
                joinReasons(
                        webmVideo ? "" : "この端末にVP8/VP9エンコーダがありません",
                        webmAudio ? "" : "この端末にOpus/Vorbisエンコーダがありません"),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM));

        return Collections.unmodifiableList(list);
    }

    private static String joinReasons(String a, String b) {
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        return a + "。" + b;
    }

    // ------------------------------------------------------- encoder scan

    private static volatile Set<String> cachedEncoderMimes;

    /**
     * Lower-cased set of MIME types this device can encode, scanned once
     * and cached (the codec list does not change while the app runs).
     */
    private static Set<String> encoderMimes() {
        Set<String> cached = cachedEncoderMimes;
        if (cached != null) return cached;
        synchronized (Formats.class) {
            if (cachedEncoderMimes != null) return cachedEncoderMimes;
            Set<String> mimes = new HashSet<>();
            try {
                MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
                for (MediaCodecInfo info : list.getCodecInfos()) {
                    if (!info.isEncoder()) continue;
                    for (String type : info.getSupportedTypes()) {
                        if (type != null) mimes.add(type.toLowerCase(java.util.Locale.ROOT));
                    }
                }
            } catch (RuntimeException e) {
                // If the codec list cannot be read, report only the
                // encoder-free format (WAV) as available rather than
                // offering formats that would fail at encode time.
                mimes.clear();
            }
            cachedEncoderMimes = Collections.unmodifiableSet(mimes);
            return cachedEncoderMimes;
        }
    }
}
