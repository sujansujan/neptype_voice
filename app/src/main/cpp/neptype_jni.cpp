#include <jni.h>
#include <android/log.h>

#include "transcribe.h"
#include "cadence_punct.h"

#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

namespace {

constexpr const char * kLogTag = "NepTypeNative";

std::mutex        g_error_mutex;
std::string       g_last_error;
std::atomic<bool> g_log_initialized{false};

void set_last_error(const std::string & msg) {
    std::lock_guard<std::mutex> lock(g_error_mutex);
    g_last_error = msg;
}

std::string get_last_error() {
    std::lock_guard<std::mutex> lock(g_error_mutex);
    return g_last_error;
}

// Convert UTF-8 to UTF-16 so ART never aborts on Modified UTF-8 for supplementary codepoints.
jstring utf8_to_jstring(JNIEnv * env, const char * utf8) {
    if (utf8 == nullptr || utf8[0] == '\0') {
        return env->NewStringUTF("");
    }
    std::u16string out;
    const auto * p = reinterpret_cast<const uint8_t *>(utf8);
    while (*p != 0) {
        uint32_t cp = 0;
        if (*p < 0x80) {
            cp = *p++;
        } else if ((*p & 0xE0) == 0xC0 && (p[1] & 0xC0) == 0x80) {
            cp = ((p[0] & 0x1Fu) << 6) | (p[1] & 0x3Fu);
            p += 2;
        } else if ((*p & 0xF0) == 0xE0 && (p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80) {
            cp = ((p[0] & 0x0Fu) << 12) | ((p[1] & 0x3Fu) << 6) | (p[2] & 0x3Fu);
            p += 3;
        } else if ((*p & 0xF8) == 0xF0 && (p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80 && (p[3] & 0xC0) == 0x80) {
            cp = ((p[0] & 0x07u) << 18) | ((p[1] & 0x3Fu) << 12) | ((p[2] & 0x3Fu) << 6) | (p[3] & 0x3Fu);
            p += 4;
        } else {
            cp = 0xFFFD;
            ++p;
        }

        if (cp <= 0xFFFFu) {
            out.push_back(static_cast<char16_t>(cp));
        } else if (cp <= 0x10FFFFu) {
            cp -= 0x10000u;
            out.push_back(static_cast<char16_t>(0xD800u + (cp >> 10)));
            out.push_back(static_cast<char16_t>(0xDC00u + (cp & 0x3FFu)));
        } else {
            out.push_back(static_cast<char16_t>(0xFFFDu));
        }
    }
    return env->NewString(reinterpret_cast<const jchar *>(out.data()), static_cast<jsize>(out.size()));
}

std::string jstring_to_utf8(JNIEnv * env, jstring jstr) {
    if (jstr == nullptr) {
        return {};
    }
    // Convert via UTF-16 so non-BMP characters survive cleanly across JNI
    const jchar * chars = env->GetStringChars(jstr, nullptr);
    const jsize   len   = env->GetStringLength(jstr);
    if (chars == nullptr || len <= 0) {
        if (chars != nullptr) env->ReleaseStringChars(jstr, chars);
        return {};
    }
    std::string out;
    out.reserve(static_cast<size_t>(len) * 3);
    for (jsize i = 0; i < len; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800u && cp <= 0xDBFFu && i + 1 < len) {
            uint32_t lo = chars[i + 1];
            if (lo >= 0xDC00u && lo <= 0xDFFFu) {
                cp = 0x10000u + (((cp - 0xD800u) << 10) | (lo - 0xDC00u));
                ++i;
            }
        }
        if (cp < 0x80u) {
            out.push_back(static_cast<char>(cp));
        } else if (cp < 0x800u) {
            out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        } else if (cp < 0x10000u) {
            out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        } else {
            out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        }
    }
    env->ReleaseStringChars(jstr, chars);
    return out;
}

void android_log_callback(transcribe_log_level level, const char * msg, void * /*userdata*/) {
    if (msg == nullptr) {
        return;
    }
    int prio = ANDROID_LOG_INFO;
    switch (level) {
        case TRANSCRIBE_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case TRANSCRIBE_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN; break;
        case TRANSCRIBE_LOG_LEVEL_DEBUG: prio = ANDROID_LOG_DEBUG; break;
        case TRANSCRIBE_LOG_LEVEL_NONE:  return;
        default:                         prio = ANDROID_LOG_INFO; break;
    }
    __android_log_print(prio, kLogTag, "%s", msg);
}

struct NativeHandle {
    std::mutex           mutex;
    transcribe_model *   model   = nullptr;
    transcribe_session * session = nullptr;
    std::atomic<bool>    abort_flag{false};
    float                load_ms      = 0.0f;
    int64_t              max_audio_ms = 0;
};

bool abort_callback(void * user_data) {
    auto * handle = static_cast<NativeHandle *>(user_data);
    return handle != nullptr && handle->abort_flag.load(std::memory_order_relaxed);
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeInitLogging(JNIEnv * /*env*/, jobject /*thiz*/) {
    bool expected = false;
    if (g_log_initialized.compare_exchange_strong(expected, true)) {
        transcribe_log_set(android_log_callback, nullptr);
    }
}

JNIEXPORT jstring JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeVersion(JNIEnv * env, jobject /*thiz*/) {
    return utf8_to_jstring(env, transcribe_version());
}

JNIEXPORT jstring JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeGetLastError(JNIEnv * env, jobject /*thiz*/) {
    return utf8_to_jstring(env, get_last_error().c_str());
}

JNIEXPORT jlong JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeLoadModel(
    JNIEnv * env,
    jobject /*thiz*/,
    jstring jModelPath,
    jint threads,
    jboolean useMmap) {

    std::string model_path = jstring_to_utf8(env, jModelPath);
    if (model_path.empty()) {
        set_last_error("Model path is empty");
        return 0;
    }

    struct transcribe_model_load_params lp;
    transcribe_model_load_params_init(&lp);
    lp.backend = TRANSCRIBE_BACKEND_CPU;
    lp.no_mmap = (useMmap == JNI_FALSE);

    transcribe_model * model = nullptr;
    const transcribe_status load_st = transcribe_model_load_file(model_path.c_str(), &lp, &model);
    if (load_st != TRANSCRIBE_OK || model == nullptr) {
        std::string err = std::string("Model load failed: ") + transcribe_status_string(load_st);
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "%s (%s)", err.c_str(), model_path.c_str());
        set_last_error(err);
        return 0;
    }

    struct transcribe_session_params sp;
    transcribe_session_params_init(&sp);
    sp.n_threads = static_cast<int>(threads);
    sp.kv_type   = TRANSCRIBE_KV_TYPE_F16;
    // Right-size decoder KV cache (384 tokens -> ~39 MB instead of 105 MB) while preserving full 400s encoder limit
    sp.n_ctx     = 384;

    transcribe_session * session = nullptr;
    const transcribe_status sess_st = transcribe_session_init(model, &sp, &session);
    if (sess_st != TRANSCRIBE_OK || session == nullptr) {
        std::string err = std::string("Session init failed: ") + transcribe_status_string(sess_st);
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "%s", err.c_str());
        transcribe_model_free(model);
        set_last_error(err);
        return 0;
    }

    auto * handle   = new NativeHandle();
    handle->model   = model;
    handle->session = session;

    transcribe_set_abort_callback(session, abort_callback, handle);

    struct transcribe_timings tm;
    transcribe_timings_init(&tm);
    if (transcribe_get_timings(session, &tm) == TRANSCRIBE_OK) {
        handle->load_ms = tm.load_ms;
    }

    struct transcribe_session_limits lim;
    transcribe_session_limits_init(&lim);
    if (transcribe_session_get_limits(session, &lim) == TRANSCRIBE_OK && lim.effective_max_audio_ms > 0) {
        handle->max_audio_ms = lim.effective_max_audio_ms;
    } else {
        struct transcribe_capabilities caps;
        transcribe_capabilities_init(&caps);
        if (transcribe_model_get_capabilities(model, &caps) == TRANSCRIBE_OK) {
            handle->max_audio_ms = caps.max_audio_ms;
        }
    }

    set_last_error("");
    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "Loaded model arch=%s variant=%s backend=%s threads=%d n_ctx=%d load_ms=%.1f max_audio_ms=%lld",
        transcribe_model_arch_string(model),
        transcribe_model_variant_string(model),
        transcribe_model_backend(model),
        sp.n_threads,
        sp.n_ctx,
        static_cast<double>(handle->load_ms),
        static_cast<long long>(handle->max_audio_ms));

    return reinterpret_cast<jlong>(handle);
}

JNIEXPORT jobject JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeGetModelInfo(
    JNIEnv * env,
    jobject /*thiz*/,
    jlong jHandle) {

    if (jHandle == 0) {
        return nullptr;
    }
    auto * handle = reinterpret_cast<NativeHandle *>(jHandle);
    std::lock_guard<std::mutex> lock(handle->mutex);
    if (handle->model == nullptr) {
        return nullptr;
    }

    jclass cls = env->FindClass("com/neptype/voice/engine/NativeModelInfo");
    if (cls == nullptr) {
        return nullptr;
    }
    jmethodID ctor = env->GetMethodID(cls, "<init>", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;JF)V");
    if (ctor == nullptr) {
        return nullptr;
    }

    jstring arch    = utf8_to_jstring(env, transcribe_model_arch_string(handle->model));
    jstring variant = utf8_to_jstring(env, transcribe_model_variant_string(handle->model));
    jstring backend = utf8_to_jstring(env, transcribe_model_backend(handle->model));

    return env->NewObject(cls, ctor, arch, variant, backend, static_cast<jlong>(handle->max_audio_ms), static_cast<jfloat>(handle->load_ms));
}

JNIEXPORT jobject JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeTranscribe(
    JNIEnv * env,
    jobject /*thiz*/,
    jlong jHandle,
    jfloatArray jPcm,
    jstring jLanguage,
    jint itnMode) {

    jclass resCls = env->FindClass("com/neptype/voice/engine/NativeTranscribeResult");
    jmethodID resCtor = env->GetMethodID(resCls, "<init>", "(ILjava/lang/String;Ljava/lang/String;ZFFF)V");

    auto make_result = [&](int code, const char * msg, const char * text, bool truncated, float melMs, float encMs, float decMs) -> jobject {
        return env->NewObject(
            resCls,
            resCtor,
            static_cast<jint>(code),
            utf8_to_jstring(env, msg),
            utf8_to_jstring(env, text),
            truncated ? JNI_TRUE : JNI_FALSE,
            static_cast<jfloat>(melMs),
            static_cast<jfloat>(encMs),
            static_cast<jfloat>(decMs));
    };

    if (jHandle == 0 || jPcm == nullptr) {
        return make_result(TRANSCRIBE_ERR_INVALID_ARG, "Engine not loaded or PCM is null", "", false, 0.f, 0.f, 0.f);
    }

    const jsize n_samples = env->GetArrayLength(jPcm);
    if (n_samples <= 0) {
        return make_result(TRANSCRIBE_ERR_INVALID_ARG, "Empty audio buffer", "", false, 0.f, 0.f, 0.f);
    }

    std::vector<float> pcm(static_cast<size_t>(n_samples));
    env->GetFloatArrayRegion(jPcm, 0, n_samples, pcm.data());

    std::string language = jstring_to_utf8(env, jLanguage);

    auto * handle = reinterpret_cast<NativeHandle *>(jHandle);
    std::lock_guard<std::mutex> lock(handle->mutex);
    if (handle->session == nullptr) {
        return make_result(TRANSCRIBE_ERR_INVALID_ARG, "Session closed", "", false, 0.f, 0.f, 0.f);
    }

    handle->abort_flag.store(false, std::memory_order_relaxed);
    transcribe_reset_timings(handle->session);

    struct transcribe_run_params rp;
    transcribe_run_params_init(&rp);
    rp.task       = TRANSCRIBE_TASK_TRANSCRIBE;
    rp.timestamps = TRANSCRIBE_TIMESTAMPS_NONE;
    if (!language.empty()) {
        rp.language = language.c_str();
    }
    switch (itnMode) {
        case 1:  rp.itn = TRANSCRIBE_ITN_MODE_OFF; break;
        case 2:  rp.itn = TRANSCRIBE_ITN_MODE_ON; break;
        default: rp.itn = TRANSCRIBE_ITN_MODE_DEFAULT; break;
    }

    const transcribe_status st = transcribe_run(handle->session, pcm.data(), static_cast<int>(pcm.size()), &rp);

    const bool has_result = (st == TRANSCRIBE_OK ||
                             st == TRANSCRIBE_ERR_OUTPUT_TRUNCATED ||
                             st == TRANSCRIBE_ERR_OUTPUT_REPETITION);
    const char * text = has_result ? transcribe_full_text(handle->session) : "";
    if (text == nullptr) {
        text = "";
    }

    struct transcribe_timings tm;
    transcribe_timings_init(&tm);
    (void) transcribe_get_timings(handle->session, &tm);

    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "Run (%s) mel=%.1fms enc=%.1fms dec=%.1fms",
        language.c_str(),
        static_cast<double>(tm.mel_ms),
        static_cast<double>(tm.encode_ms),
        static_cast<double>(tm.decode_ms));

    const bool truncated = transcribe_was_truncated(handle->session);
    const char * status_str = transcribe_status_string(st);
    if (st != TRANSCRIBE_OK) {
        set_last_error(status_str ? status_str : "Transcription failed");
    }

    return make_result(
        static_cast<int>(st),
        status_str ? status_str : "",
        text,
        truncated,
        tm.mel_ms,
        tm.encode_ms,
        tm.decode_ms);
}

JNIEXPORT void JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeRequestAbort(
    JNIEnv * /*env*/,
    jobject /*thiz*/,
    jlong jHandle) {

    if (jHandle == 0) {
        return;
    }
    auto * handle = reinterpret_cast<NativeHandle *>(jHandle);
    handle->abort_flag.store(true, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeUnloadModel(
    JNIEnv * /*env*/,
    jobject /*thiz*/,
    jlong jHandle) {

    if (jHandle == 0) {
        return;
    }
    auto * handle = reinterpret_cast<NativeHandle *>(jHandle);
    handle->abort_flag.store(true, std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> lock(handle->mutex);
        if (handle->session != nullptr) {
            transcribe_session_free(handle->session);
            handle->session = nullptr;
        }
        if (handle->model != nullptr) {
            transcribe_model_free(handle->model);
            handle->model = nullptr;
        }
    }
    delete handle;
    __android_log_print(ANDROID_LOG_INFO, kLogTag, "Model unloaded");
}

// =========================================================================
// Native Cadence-Fast Punctuation Restoration JNI
// =========================================================================

JNIEXPORT jlong JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeLoadPunctuator(
    JNIEnv * env,
    jobject /*thiz*/,
    jstring jModelPath,
    jint threads) {

    std::string path = jstring_to_utf8(env, jModelPath);
    std::string err;
    neptype::CadencePunctuator * p = neptype::cadence_load_file(path.c_str(), static_cast<int>(threads), err);
    if (p == nullptr) {
        set_last_error(err);
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Punctuator load failed: %s", err.c_str());
        return 0;
    }
    return reinterpret_cast<jlong>(p);
}

JNIEXPORT jstring JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativePunctuate(
    JNIEnv * env,
    jobject /*thiz*/,
    jlong jHandle,
    jstring jText,
    jboolean latinOnly,
    jint sensitivity) {

    if (jHandle == 0 || jText == nullptr) {
        return jText;
    }
    std::string input = jstring_to_utf8(env, jText);
    if (input.empty()) {
        return jText;
    }

    auto * p = reinterpret_cast<neptype::CadencePunctuator *>(jHandle);
    std::string output;
    std::string err;
    float ms = 0.0f;
    if (!neptype::cadence_punctuate(p, input, latinOnly == JNI_TRUE, static_cast<int>(sensitivity), output, ms, err)) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "Cadence punctuate failed: %s", err.c_str());
        return jText;
    }
    return utf8_to_jstring(env, output.c_str());
}

JNIEXPORT void JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeUnloadPunctuator(
    JNIEnv * /*env*/,
    jobject /*thiz*/,
    jlong jHandle) {

    if (jHandle == 0) {
        return;
    }
    neptype::cadence_free(reinterpret_cast<neptype::CadencePunctuator *>(jHandle));
}

}  // extern "C"
