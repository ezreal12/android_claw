#include <jni.h>
#include <string>
#include <sys/stat.h>
#include <android/log.h>
#include "llm_engine.h"

#define TAG "NpuLlm"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// ============================================================
// Helper: safely convert jstring -> std::string
// ============================================================

static std::string jstringToString(JNIEnv* env, jstring jstr) {
    if (!jstr) return "";
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return "";
    std::string result(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return result;
}

// Safely create a jstring from a C string that may contain invalid UTF-8.
// JNI's NewStringUTF() aborts on invalid Modified UTF-8, so we sanitize first
// by replacing invalid bytes with the Unicode replacement character (U+FFFD).
static jstring safeNewStringUTF(JNIEnv* env, const char* src) {
    if (!src || src[0] == '\0') return env->NewStringUTF("");

    std::string safe;
    safe.reserve(strlen(src));
    const unsigned char* p = reinterpret_cast<const unsigned char*>(src);
    while (*p) {
        if (*p < 0x80) {                         // ASCII
            safe += static_cast<char>(*p++);
        } else if ((*p & 0xE0) == 0xC0) {        // 2-byte
            if ((p[1] & 0xC0) == 0x80) {
                safe += static_cast<char>(*p++);
                safe += static_cast<char>(*p++);
            } else { safe += "\xEF\xBF\xBD"; p++; }
        } else if ((*p & 0xF0) == 0xE0) {        // 3-byte
            if ((p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80) {
                safe += static_cast<char>(*p++);
                safe += static_cast<char>(*p++);
                safe += static_cast<char>(*p++);
            } else { safe += "\xEF\xBF\xBD"; p++; }
        } else if ((*p & 0xF8) == 0xF0) {        // 4-byte
            if ((p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80 && (p[3] & 0xC0) == 0x80) {
                // Modified UTF-8 does not support 4-byte sequences directly.
                // Convert U+10000..U+10FFFF to a surrogate pair encoded as
                // two 3-byte Modified-UTF-8 sequences (CESU-8 style).
                uint32_t cp = ((*p & 0x07) << 18) | ((p[1] & 0x3F) << 12)
                            | ((p[2] & 0x3F) << 6) | (p[3] & 0x3F);
                if (cp >= 0x10000 && cp <= 0x10FFFF) {
                    uint16_t hi = 0xD800 + ((cp - 0x10000) >> 10);
                    uint16_t lo = 0xDC00 + ((cp - 0x10000) & 0x3FF);
                    auto encode3 = [&](uint16_t u) {
                        safe += static_cast<char>(0xE0 | (u >> 12));
                        safe += static_cast<char>(0x80 | ((u >> 6) & 0x3F));
                        safe += static_cast<char>(0x80 | (u & 0x3F));
                    };
                    encode3(hi);
                    encode3(lo);
                } else {
                    safe += "\xEF\xBF\xBD";
                }
                p += 4;
            } else { safe += "\xEF\xBF\xBD"; p++; }
        } else {
            safe += "\xEF\xBF\xBD"; p++;         // invalid lead byte
        }
    }
    return env->NewStringUTF(safe.c_str());
}

extern "C" {

// ============================================================
// nativeLoadModel
//   - Creates LlmEngine, loads model, creates context
//   - Returns engine pointer as jlong (0 on failure)
// ============================================================

JNIEXPORT jlong JNICALL
Java_com_example_npullm_LlmEngine_nativeLoadModel(
        JNIEnv* env, jobject /* thiz */,
        jstring modelPath, jint nGpuLayers) {

    std::string path = jstringToString(env, modelPath);
    if (path.empty()) {
        LOGE("nativeLoadModel: modelPath is null or empty");
        return 0;
    }

    LOGI("nativeLoadModel: path=%s  nGpuLayers=%d", path.c_str(), (int)nGpuLayers);

    auto* engine = new(std::nothrow) LlmEngine();
    if (!engine) {
        LOGE("nativeLoadModel: failed to allocate LlmEngine");
        return 0;
    }

    if (!engine->loadModel(path, static_cast<int>(nGpuLayers))) {
        LOGE("nativeLoadModel: loadModel failed");
        delete engine;
        return 0;
    }

    // Determine n_ctx based on model file size to avoid OOM on large models
    // ≥3GB (6B models) → 512,  ≥1.5GB (3B models) → 1024,  others → 2048
    int n_ctx = 2048;
    struct stat st;
    if (stat(path.c_str(), &st) == 0) {
        int64_t file_mb = st.st_size / (1024 * 1024);
        if (file_mb >= 3000) {
            n_ctx = 512;
        } else if (file_mb >= 1500) {
            n_ctx = 1024;
        }
        LOGI("nativeLoadModel: file_size=%lldMB -> n_ctx=%d", (long long)file_mb, n_ctx);
    }

    if (!engine->createContext(n_ctx, 4)) {
        LOGE("nativeLoadModel: createContext failed");
        engine->release();
        delete engine;
        return 0;
    }

    LOGI("nativeLoadModel: success, engine=%p", engine);
    return reinterpret_cast<jlong>(engine);
}

// ============================================================
// nativeGenerate
//   - Runs text generation (blocking, full result)
//   - Returns generated text as jstring
// ============================================================

JNIEXPORT jstring JNICALL
Java_com_example_npullm_LlmEngine_nativeGenerate(
        JNIEnv* env, jobject /* thiz */,
        jlong enginePtr, jstring prompt, jint maxTokens) {

    if (enginePtr == 0) {
        LOGE("nativeGenerate: null engine pointer");
        return env->NewStringUTF("");
    }

    auto* engine = reinterpret_cast<LlmEngine*>(enginePtr);
    std::string promptStr = jstringToString(env, prompt);

    LOGI("nativeGenerate: prompt_len=%zu  maxTokens=%d",
         promptStr.size(), (int)maxTokens);

    std::string result;
    try {
        result = engine->generate(promptStr, static_cast<int>(maxTokens));
    } catch (const std::exception& e) {
        LOGE("nativeGenerate: exception: %s", e.what());
        return env->NewStringUTF("[error: native exception]");
    } catch (...) {
        LOGE("nativeGenerate: unknown exception");
        return env->NewStringUTF("[error: unknown native exception]");
    }

    LOGI("nativeGenerate: result_len=%zu bytes", result.size());
    return safeNewStringUTF(env, result.c_str());
}

// ============================================================
// nativeStop
//   - Requests generation to stop
// ============================================================

JNIEXPORT void JNICALL
Java_com_example_npullm_LlmEngine_nativeStop(
        JNIEnv* /* env */, jobject /* thiz */,
        jlong enginePtr) {

    if (enginePtr == 0) {
        LOGE("nativeStop: null engine pointer");
        return;
    }

    auto* engine = reinterpret_cast<LlmEngine*>(enginePtr);
    engine->stop();
}

// ============================================================
// nativeRelease
//   - Releases all resources and deletes the engine
// ============================================================

JNIEXPORT void JNICALL
Java_com_example_npullm_LlmEngine_nativeRelease(
        JNIEnv* /* env */, jobject /* thiz */,
        jlong enginePtr) {

    if (enginePtr == 0) {
        LOGE("nativeRelease: null engine pointer");
        return;
    }

    auto* engine = reinterpret_cast<LlmEngine*>(enginePtr);
    LOGI("nativeRelease: releasing engine=%p", engine);

    engine->release();
    delete engine;
}

// ============================================================
// nativeGetPerf
//   - Returns performance info as JSON string
// ============================================================

JNIEXPORT jstring JNICALL
Java_com_example_npullm_LlmEngine_nativeGetPerf(
        JNIEnv* env, jobject /* thiz */,
        jlong enginePtr) {

    if (enginePtr == 0) {
        LOGE("nativeGetPerf: null engine pointer");
        return env->NewStringUTF("{}");
    }

    auto* engine = reinterpret_cast<LlmEngine*>(enginePtr);
    PerfInfo perf = engine->getPerf();

    // Build JSON manually (avoids pulling in a JSON library)
    char json[512];
    snprintf(json, sizeof(json),
             "{\"pp_tok_s\":%.2f,"
             "\"tg_tok_s\":%.2f,"
             "\"n_prompt_tokens\":%d,"
             "\"n_generated_tokens\":%d,"
             "\"load_time_ms\":%.1f}",
             perf.prompt_tok_per_sec,
             perf.gen_tok_per_sec,
             perf.n_prompt_tokens,
             perf.n_generated_tokens,
             perf.load_time_ms);

    return env->NewStringUTF(json);
}

} // extern "C"
