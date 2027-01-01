// utAIte WR-25: whisper.cpp JNI ブリッジ。
// 歌声PCM(16kHz float)を端末内で文字起こしし、
// "開始cs\t終了cs\tテキスト" の行配列で返す。外部送信はしない。
#include <jni.h>
#include <string>
#include <vector>

#include "whisper/include/whisper.h"

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_mct_waverec_WhisperNative_transcribe(
        JNIEnv* env, jclass, jstring modelPath, jfloatArray pcm,
        jint nThreads) {
    const char* path = env->GetStringUTFChars(modelPath, nullptr);
    whisper_context_params cparams = whisper_context_default_params();
    whisper_context* ctx =
            whisper_init_from_file_with_params(path, cparams);
    env->ReleaseStringUTFChars(modelPath, path);
    if (ctx == nullptr) return nullptr;

    jsize n = env->GetArrayLength(pcm);
    std::vector<float> samples(n);
    env->GetFloatArrayRegion(pcm, 0, n, samples.data());

    whisper_full_params params =
            whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = nThreads > 0 ? nThreads : 4;
    params.language = "ja";
    params.translate = false;
    params.no_timestamps = false;
    params.single_segment = false;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.suppress_blank = true;
    params.temperature = 0.0f;

    int rc = whisper_full(ctx, params, samples.data(), n);
    if (rc != 0) {
        whisper_free(ctx);
        return nullptr;
    }

    int segments = whisper_full_n_segments(ctx);
    jclass stringClass = env->FindClass("java/lang/String");
    jobjectArray out = env->NewObjectArray(segments, stringClass, nullptr);
    for (int i = 0; i < segments; i++) {
        int64_t t0 = whisper_full_get_segment_t0(ctx, i);
        int64_t t1 = whisper_full_get_segment_t1(ctx, i);
        const char* text = whisper_full_get_segment_text(ctx, i);
        std::string line = std::to_string(t0) + "\t" + std::to_string(t1)
                + "\t" + (text ? text : "");
        env->SetObjectArrayElement(
                out, i, env->NewStringUTF(line.c_str()));
    }
    whisper_free(ctx);
    return out;
}
