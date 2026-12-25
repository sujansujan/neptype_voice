#include <jni.h>
#include <android/log.h>

#include "transcribe.h"
#include "cadence_punct.h"
#include "gguf_quantize_q4.h"
#include "ggml-backend.h"

#include <sched.h>
#include <sys/resource.h>

#include <atomic>
#include <cerrno>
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

std::mutex        g_affinity_mutex;
std::vector<int>  g_prime_cores;

// Temporarily raises thread priority and pins inference + spawned GGML workers to prime CPU cores.
struct PrimeCoreAffinityGuard {
    bool      had_affinity = false;
    cpu_set_t prev_mask{};
    bool      had_prio = false;
    int       prev_prio = 0;

    PrimeCoreAffinityGuard() {
        std::vector<int> cores;
        {
            std::lock_guard<std::mutex> lk(g_affinity_mutex);
            cores = g_prime_cores;
        }
        if (!cores.empty()) {
            CPU_ZERO(&prev_mask);
            if (sched_getaffinity(0, sizeof(prev_mask), &prev_mask) == 0) {
                cpu_set_t target;
                CPU_ZERO(&target);
                for (int c : cores) {
                    if (c >= 0 && c < CPU_SETSIZE) {
                        CPU_SET(c, &target);
                    }
                }
                if (sched_setaffinity(0, sizeof(target), &target) == 0) {
                    had_affinity = true;
                }
            }
        }
        errno = 0;
        int cur = getpriority(PRIO_PROCESS, 0);
        if (errno == 0 && cur > -8) {
            if (setpriority(PRIO_PROCESS, 0, -8) == 0) {
                prev_prio = cur;
                had_prio = true;
            }
        }
    }

    ~PrimeCoreAffinityGuard() {
        if (had_affinity) {
            sched_setaffinity(0, sizeof(prev_mask), &prev_mask);
        }
        if (had_prio) {
            setpriority(PRIO_PROCESS, 0, prev_prio);
        }
    }
};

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

JNIEXPORT jstring JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeGetGpuInfo(JNIEnv * env, jobject /*thiz*/) {
#if defined(NEPTYPE_HAS_VULKAN)
    const size_t n = ggml_backend_dev_count();
    for (size_t i = 0; i < n; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (dev == nullptr) continue;
        const auto dtype = ggml_backend_dev_type(dev);
        if (dtype == GGML_BACKEND_DEVICE_TYPE_GPU || dtype == GGML_BACKEND_DEVICE_TYPE_IGPU) {
            const char * desc = ggml_backend_dev_description(dev);
            const char * name = ggml_backend_dev_name(dev);
            std::string info = (desc != nullptr && desc[0] != '\0') ? desc : (name != nullptr ? name : "Vulkan GPU");
            return utf8_to_jstring(env, info.c_str());
        }
    }
#endif
    return utf8_to_jstring(env, "");
}

JNIEXPORT void JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeSetPrimeCores(
    JNIEnv * env,
    jobject /*thiz*/,
    jintArray jCores) {

    std::vector<int> cores;
    if (jCores != nullptr) {
        const jsize n = env->GetArrayLength(jCores);
        if (n > 0) {
            cores.resize(static_cast<size_t>(n));
            env->GetIntArrayRegion(jCores, 0, n, cores.data());
        }
    }
    std::lock_guard<std::mutex> lk(g_affinity_mutex);
    g_prime_cores = std::move(cores);
}

JNIEXPORT jlong JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeLoadModel(
    JNIEnv * env,
    jobject /*thiz*/,
    jstring jModelPath,
    jint threads,
    jboolean useMmap,
    jint backendMode) {

    PrimeCoreAffinityGuard affinity_guard;
    std::string model_path = jstring_to_utf8(env, jModelPath);
    if (model_path.empty()) {
        set_last_error("Model path is empty");
        return 0;
    }

    // backendMode: 0 = AUTO (Vulkan GPU -> CPU fallback), 1 = VULKAN (GPU -> CPU fallback), 2 = CPU only
    const bool allow_gpu = (backendMode != 2);

    auto try_load_with_backend = [&](transcribe_backend_request req, transcribe_model ** out_model, transcribe_session ** out_session) -> transcribe_status {
        struct transcribe_model_load_params lp;
        transcribe_model_load_params_init(&lp);
        lp.backend = req;
        lp.no_mmap = (useMmap == JNI_FALSE);

        transcribe_model * m = nullptr;
        const transcribe_status lst = transcribe_model_load_file(model_path.c_str(), &lp, &m);
        if (lst != TRANSCRIBE_OK || m == nullptr) {
            return lst != TRANSCRIBE_OK ? lst : TRANSCRIBE_ERR_BACKEND;
        }

        struct transcribe_session_params sp;
        transcribe_session_params_init(&sp);
        sp.n_threads = static_cast<int>(threads);
        sp.kv_type   = TRANSCRIBE_KV_TYPE_F16;
        // Right-size decoder KV cache (384 tokens -> ~39 MB instead of 105 MB) while preserving full 400s encoder limit
        sp.n_ctx     = 384;

        transcribe_session * s = nullptr;
        const transcribe_status sst = transcribe_session_init(m, &sp, &s);
        if (sst != TRANSCRIBE_OK || s == nullptr) {
            transcribe_model_free(m);
            return sst != TRANSCRIBE_OK ? sst : TRANSCRIBE_ERR_BACKEND;
        }

        *out_model   = m;
        *out_session = s;
        return TRANSCRIBE_OK;
    };

    transcribe_model *   model   = nullptr;
    transcribe_session * session = nullptr;
    transcribe_status    st      = TRANSCRIBE_ERR_BACKEND;

#if defined(NEPTYPE_HAS_VULKAN)
    auto gpu_prefers_kleidiai_cpu = []() -> bool {
        // ARM Mali / Immortalis GPUs lack INT8 cooperative-matrix tensor cores in Vulkan,
        // so ARMv9 KleidiAI I8MM CPU runs ~4-5x faster (~0.49s vs ~2.36s on Dimensity 9400).
        // Under AUTO, prefer KleidiAI CPU on Mali when CPU_KLEIDIAI is available; explicit
        // VULKAN selection still honors Vulkan GPU.
        bool is_mali = false;
        bool has_kleidiai = false;
        const size_t n = ggml_backend_dev_count();
        for (size_t i = 0; i < n; ++i) {
            ggml_backend_dev_t dev = ggml_backend_dev_get(i);
            if (dev == nullptr) continue;
            const auto dtype = ggml_backend_dev_type(dev);
            if (dtype == GGML_BACKEND_DEVICE_TYPE_GPU || dtype == GGML_BACKEND_DEVICE_TYPE_IGPU) {
                const char * desc = ggml_backend_dev_description(dev);
                if (desc != nullptr && (std::strstr(desc, "Mali") != nullptr || std::strstr(desc, "Immortalis") != nullptr)) {
                    is_mali = true;
                }
            } else if (dtype == GGML_BACKEND_DEVICE_TYPE_CPU) {
                ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(dev);
                using get_extra_bufts_fn = ggml_backend_buffer_type_t * (*)(ggml_backend_dev_t);
                auto fn = reg ? reinterpret_cast<get_extra_bufts_fn>(
                    ggml_backend_reg_get_proc_address(reg, "ggml_backend_dev_get_extra_bufts")) : nullptr;
                ggml_backend_buffer_type_t * bufts = fn ? fn(dev) : nullptr;
                if (bufts != nullptr) {
                    for (size_t j = 0; bufts[j] != nullptr; ++j) {
                        const char * bname = ggml_backend_buft_name(bufts[j]);
                        if (bname != nullptr && std::strcmp(bname, "CPU_KLEIDIAI") == 0) {
                            has_kleidiai = true;
                        }
                    }
                }
            }
        }
        return is_mali && has_kleidiai;
    };

    const bool try_gpu = allow_gpu && !(backendMode == 0 && gpu_prefers_kleidiai_cpu());
    if (try_gpu) {
        const transcribe_backend_request req =
            (backendMode == 1) ? TRANSCRIBE_BACKEND_VULKAN : TRANSCRIBE_BACKEND_AUTO;
        st = try_load_with_backend(req, &model, &session);
        if (st != TRANSCRIBE_OK) {
            __android_log_print(
                ANDROID_LOG_WARN,
                kLogTag,
                "GPU/Auto backend load failed (%s); falling back safely to CPU",
                transcribe_status_string(st));
        }
    } else if (backendMode == 0 && allow_gpu) {
        __android_log_print(
            ANDROID_LOG_INFO,
            kLogTag,
            "Auto backend: ARM Mali GPU + KleidiAI I8MM CPU detected -> selecting KleidiAI CPU (faster)");
    }
#else
    (void) allow_gpu;
#endif

    if (st != TRANSCRIBE_OK || model == nullptr || session == nullptr) {
        st = try_load_with_backend(TRANSCRIBE_BACKEND_CPU, &model, &session);
    }

    if (st != TRANSCRIBE_OK || model == nullptr || session == nullptr) {
        std::string err = std::string("Model load failed: ") + transcribe_status_string(st);
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "%s (%s)", err.c_str(), model_path.c_str());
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
        static_cast<int>(threads),
        384,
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

    PrimeCoreAffinityGuard affinity_guard;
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

    PrimeCoreAffinityGuard affinity_guard;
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

JNIEXPORT jlong JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeLoadPunctuatorFd(
    JNIEnv * /*env*/,
    jobject /*thiz*/,
    jint fd,
    jlong offset,
    jlong length,
    jint threads) {

    PrimeCoreAffinityGuard affinity_guard;
    std::string err;
    neptype::CadencePunctuator * p = neptype::cadence_load_fd(
        static_cast<int>(fd),
        static_cast<int64_t>(offset),
        static_cast<int64_t>(length),
        static_cast<int>(threads),
        err);
    if (p == nullptr) {
        set_last_error(err);
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Punctuator APK fd load failed: %s", err.c_str());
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

    PrimeCoreAffinityGuard affinity_guard;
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

JNIEXPORT jboolean JNICALL
Java_com_neptype_voice_engine_NativeTranscribeEngine_nativeOptimizeModelQ4_0(
    JNIEnv * env,
    jobject /*thiz*/,
    jstring jSrcPath,
    jstring jDstPath,
    jint threads,
    jobject jListener) {

    std::string src = jstring_to_utf8(env, jSrcPath);
    std::string dst = jstring_to_utf8(env, jDstPath);
    if (src.empty() || dst.empty()) {
        set_last_error("Source or destination path is empty");
        return JNI_FALSE;
    }

    jmethodID onProgressMethod = nullptr;
    if (jListener != nullptr) {
        jclass cls = env->GetObjectClass(jListener);
        if (cls != nullptr) {
            onProgressMethod = env->GetMethodID(cls, "onProgress", "(JJ)V");
            env->DeleteLocalRef(cls);
        }
    }

    PrimeCoreAffinityGuard affinity_guard;
    std::string err;
    const bool ok = neptype::optimize_gguf_q8_to_q4_0(
        src,
        dst,
        static_cast<int>(threads),
        [&](int64_t done, int64_t total) {
            if (jListener != nullptr && onProgressMethod != nullptr) {
                env->CallVoidMethod(jListener, onProgressMethod, static_cast<jlong>(done), static_cast<jlong>(total));
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                }
            }
        },
        err);

    if (!ok) {
        set_last_error(err);
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Q4_0 optimization failed: %s", err.c_str());
        return JNI_FALSE;
    }
    set_last_error("");
    return JNI_TRUE;
}

}  // extern "C"
