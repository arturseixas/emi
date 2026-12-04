// Ponte JNI mínima para o whisper.cpp: carregar modelo, transcrever PCM float 16 kHz, cancelar e liberar.
#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <string>
#include <vector>
#include "whisper.h"

#define TAG "EmiWhisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

namespace {
struct Handle {
    whisper_context *ctx = nullptr;
    std::atomic<bool> cancel{false};
    std::atomic<int> progress{0};
};

bool abort_cb(void *user) {
    auto *h = static_cast<Handle *>(user);
    return h->cancel.load();
}

void progress_cb(whisper_context *, whisper_state *, int p, void *user) {
    static_cast<Handle *>(user)->progress.store(p);
}

std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

// O texto do whisper vem em UTF-8 e pode cortar um caractere ao meio no fim do segmento;
// NewStringUTF exige "modified UTF-8" válido, então montamos a string via byte[] + String(bytes, "UTF-8").
jstring utf8(JNIEnv *env, const std::string &s) {
    jbyteArray bytes = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(bytes, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    jclass strCls = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(strCls, "<init>", "([BLjava/lang/String;)V");
    jstring enc = env->NewStringUTF("UTF-8");
    auto out = (jstring) env->NewObject(strCls, ctor, bytes, enc);
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(enc);
    env->DeleteLocalRef(strCls);
    return out;
}
}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_app_emi_audio_WhisperNative_nativeInit(JNIEnv *env, jclass, jstring path) {
    auto params = whisper_context_default_params();
    params.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(jstr(env, path).c_str(), params);
    if (!ctx) return 0;
    auto *h = new Handle();
    h->ctx = ctx;
    LOGI("modelo carregado: %s", whisper_print_system_info());
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT jobjectArray JNICALL
Java_app_emi_audio_WhisperNative_nativeTranscribe(JNIEnv *env, jclass, jlong ptr, jfloatArray samples,
                                                  jstring language, jint threads) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    jclass strCls = env->FindClass("java/lang/String");
    if (!h || !h->ctx) return env->NewObjectArray(0, strCls, nullptr);
    h->cancel.store(false);
    h->progress.store(0);

    jsize n = env->GetArrayLength(samples);
    std::vector<float> pcm((size_t) n);
    env->GetFloatArrayRegion(samples, 0, n, pcm.data());

    std::string lang = jstr(env, language);
    auto wp = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wp.n_threads = threads > 0 ? threads : 4;
    wp.language = lang.empty() ? "auto" : lang.c_str();
    wp.translate = false;
    wp.print_progress = false;
    wp.print_realtime = false;
    wp.print_timestamps = false;
    wp.print_special = false;
    wp.no_context = true;
    wp.suppress_blank = true;
    wp.abort_callback = abort_cb;
    wp.abort_callback_user_data = h;
    wp.progress_callback = progress_cb;
    wp.progress_callback_user_data = h;

    int rc = whisper_full(h->ctx, wp, pcm.data(), (int) pcm.size());
    if (rc != 0) {
        return env->NewObjectArray(0, strCls, nullptr);
    }
    int segs = whisper_full_n_segments(h->ctx);
    // Primeiro elemento: idioma detectado. Depois: "t0ms\tt1ms\ttexto".
    jobjectArray out = env->NewObjectArray(segs + 1, strCls, nullptr);
    const char *detected = whisper_lang_str(whisper_full_lang_id(h->ctx));
    jstring jl = utf8(env, detected ? detected : "");
    env->SetObjectArrayElement(out, 0, jl);
    env->DeleteLocalRef(jl);
    for (int i = 0; i < segs; ++i) {
        long long t0 = whisper_full_get_segment_t0(h->ctx, i) * 10LL;  // centésimos de segundo -> ms
        long long t1 = whisper_full_get_segment_t1(h->ctx, i) * 10LL;
        const char *txt = whisper_full_get_segment_text(h->ctx, i);
        std::string line = std::to_string(t0) + "\t" + std::to_string(t1) + "\t" + (txt ? txt : "");
        jstring js = utf8(env, line);
        env->SetObjectArrayElement(out, i + 1, js);
        env->DeleteLocalRef(js);
    }
    h->progress.store(100);
    return out;
}

JNIEXPORT void JNICALL
Java_app_emi_audio_WhisperNative_nativeCancel(JNIEnv *, jclass, jlong ptr) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (h) h->cancel.store(true);
}

JNIEXPORT jint JNICALL
Java_app_emi_audio_WhisperNative_nativeProgress(JNIEnv *, jclass, jlong ptr) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    return h ? h->progress.load() : 0;
}

JNIEXPORT void JNICALL
Java_app_emi_audio_WhisperNative_nativeFree(JNIEnv *, jclass, jlong ptr) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (!h) return;
    if (h->ctx) whisper_free(h->ctx);
    delete h;
}

}  // extern "C"
