#include <jni.h>
#include <string>
#include <cstdlib>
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

// ============================================================
// JSON config parsing helpers (lightweight, no external library)
// ============================================================

static ModelConfig parseModelConfig(JNIEnv* env, jstring configJson) {
    ModelConfig config;
    std::string json = jstringToString(env, configJson);
    if (json.empty()) return config;

    auto getInt = [&](const char* key, int def) -> int {
        std::string k = std::string("\"") + key + "\":";
        auto pos = json.find(k);
        if (pos == std::string::npos) return def;
        return atoi(json.c_str() + pos + k.size());
    };
    auto getFloat = [&](const char* key, float def) -> float {
        std::string k = std::string("\"") + key + "\":";
        auto pos = json.find(k);
        if (pos == std::string::npos) return def;
        return static_cast<float>(atof(json.c_str() + pos + k.size()));
    };
    auto getBool = [&](const char* key, bool def) -> bool {
        std::string k = std::string("\"") + key + "\":";
        auto pos = json.find(k);
        if (pos == std::string::npos) return def;
        return json.substr(pos + k.size(), 4) == "true";
    };
    auto getString = [&](const char* key, const std::string& def) -> std::string {
        std::string k = std::string("\"") + key + "\":\"";
        auto pos = json.find(k);
        if (pos == std::string::npos) return def;
        auto start = pos + k.size();
        auto end = json.find('"', start);
        if (end == std::string::npos) return def;
        return json.substr(start, end - start);
    };

    config.n_gpu_layers  = getInt("n_gpu_layers", config.n_gpu_layers);
    config.n_ctx         = getInt("n_ctx", config.n_ctx);
    config.n_threads     = getInt("n_threads", config.n_threads);
    config.n_batch       = getInt("n_batch", config.n_batch);
    config.flash_attn    = getBool("flash_attn", config.flash_attn);
    config.kv_cache_type = getString("kv_cache_type", config.kv_cache_type);
    return config;
}

static GenerateConfig parseGenerateConfig(JNIEnv* env, jstring configJson) {
    GenerateConfig config;
    std::string json = jstringToString(env, configJson);
    if (json.empty()) return config;

    auto getInt = [&](const char* key, int def) -> int {
        std::string k = std::string("\"") + key + "\":";
        auto pos = json.find(k);
        if (pos == std::string::npos) return def;
        return atoi(json.c_str() + pos + k.size());
    };
    auto getFloat = [&](const char* key, float def) -> float {
        std::string k = std::string("\"") + key + "\":";
        auto pos = json.find(k);
        if (pos == std::string::npos) return def;
        return static_cast<float>(atof(json.c_str() + pos + k.size()));
    };

    config.max_tokens   = getInt("max_tokens", config.max_tokens);
    config.temperature  = getFloat("temperature", config.temperature);
    config.top_k        = getInt("top_k", config.top_k);
    config.top_p        = getFloat("top_p", config.top_p);
    config.seed         = getInt("seed", config.seed);
    return config;
}

extern "C" {

// ============================================================
// Legacy JNI functions (com.example.npullm) - adapter pattern
//   Uses default configs to maintain backward compatibility
// ============================================================

// nativeLoadModel (legacy: npullm)
//   - Creates LlmEngine, loads model, creates context
//   - Returns engine pointer as jlong (0 on failure)
JNIEXPORT jlong JNICALL
Java_com_example_npullm_LlmEngine_nativeLoadModel(
        JNIEnv* env, jobject /* thiz */,
        jstring modelPath, jint nGpuLayers) {

    std::string path = jstringToString(env, modelPath);
    if (path.empty()) {
        LOGE("nativeLoadModel[npullm]: modelPath is null or empty");
        return 0;
    }

    LOGI("nativeLoadModel[npullm]: path=%s  nGpuLayers=%d", path.c_str(), (int)nGpuLayers);

    auto* engine = new(std::nothrow) LlmEngine();
    if (!engine) {
        LOGE("nativeLoadModel[npullm]: failed to allocate LlmEngine");
        return 0;
    }

    // Build a default ModelConfig, overriding n_gpu_layers from the legacy param
    ModelConfig config;
    config.n_gpu_layers = static_cast<int>(nGpuLayers);

    // Determine n_ctx based on model file size to avoid OOM on large models
    // >=3GB (6B models) -> 512,  >=1.5GB (3B models) -> 1024,  others -> 2048
    config.n_ctx = 2048;
    struct stat st;
    if (stat(path.c_str(), &st) == 0) {
        int64_t file_mb = st.st_size / (1024 * 1024);
        if (file_mb >= 3000) {
            config.n_ctx = 512;
        } else if (file_mb >= 1500) {
            config.n_ctx = 1024;
        }
        LOGI("nativeLoadModel[npullm]: file_size=%lldMB -> n_ctx=%d", (long long)file_mb, config.n_ctx);
    }

    // Adapt batch size to context size (legacy behavior)
    config.n_batch = (config.n_ctx <= 512) ? 256 : 512;

    if (!engine->loadModel(path, config)) {
        LOGE("nativeLoadModel[npullm]: loadModel failed");
        delete engine;
        return 0;
    }

    if (!engine->createContext(config)) {
        LOGE("nativeLoadModel[npullm]: createContext failed");
        engine->release();
        delete engine;
        return 0;
    }

    LOGI("nativeLoadModel[npullm]: success, engine=%p", engine);
    return reinterpret_cast<jlong>(engine);
}

// nativeGenerate (legacy: npullm)
//   - Runs text generation (blocking, full result)
//   - Returns generated text as jstring
JNIEXPORT jstring JNICALL
Java_com_example_npullm_LlmEngine_nativeGenerate(
        JNIEnv* env, jobject /* thiz */,
        jlong enginePtr, jstring prompt, jint maxTokens) {

    if (enginePtr == 0) {
        LOGE("nativeGenerate[npullm]: null engine pointer");
        return env->NewStringUTF("");
    }

    auto* engine = reinterpret_cast<LlmEngine*>(enginePtr);
    std::string promptStr = jstringToString(env, prompt);

    LOGI("nativeGenerate[npullm]: prompt_len=%zu  maxTokens=%d",
         promptStr.size(), (int)maxTokens);

    // Build a default GenerateConfig, overriding max_tokens from the legacy param
    GenerateConfig genConfig;
    genConfig.max_tokens = static_cast<int>(maxTokens);

    std::string result;
    try {
        result = engine->generate(promptStr, genConfig);
    } catch (const std::exception& e) {
        LOGE("nativeGenerate[npullm]: exception: %s", e.what());
        return env->NewStringUTF("[error: native exception]");
    } catch (...) {
        LOGE("nativeGenerate[npullm]: unknown exception");
        return env->NewStringUTF("[error: unknown native exception]");
    }

    LOGI("nativeGenerate[npullm]: result_len=%zu bytes", result.size());
    return safeNewStringUTF(env, result.c_str());
}

// nativeStop (legacy: npullm)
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

// nativeRelease (legacy: npullm)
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

// nativeGetPerf (legacy: npullm)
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

// ============================================================
// New JNI functions (com.example.npuagent) - JSON config based
// ============================================================

// nativeLoadModel (npuagent: JSON config)
//   - Creates LlmEngine, loads model, creates context
//   - All parameters controlled via JSON config string
//   - Returns engine pointer as jlong (0 on failure)
JNIEXPORT jlong JNICALL
Java_com_example_npuagent_LlmEngine_nativeLoadModel(
        JNIEnv* env, jobject /* thiz */,
        jstring modelPath, jstring modelConfigJson) {

    std::string path = jstringToString(env, modelPath);
    if (path.empty()) {
        LOGE("nativeLoadModel[npuagent]: modelPath is null or empty");
        return 0;
    }

    ModelConfig config = parseModelConfig(env, modelConfigJson);

    LOGI("nativeLoadModel[npuagent]: path=%s  n_gpu_layers=%d  n_ctx=%d  n_batch=%d  "
         "n_threads=%d  flash_attn=%s  kv_cache=%s",
         path.c_str(), config.n_gpu_layers, config.n_ctx, config.n_batch,
         config.n_threads, config.flash_attn ? "on" : "off", config.kv_cache_type.c_str());

    auto* engine = new(std::nothrow) LlmEngine();
    if (!engine) {
        LOGE("nativeLoadModel[npuagent]: failed to allocate LlmEngine");
        return 0;
    }

    if (!engine->loadModel(path, config)) {
        LOGE("nativeLoadModel[npuagent]: loadModel failed");
        delete engine;
        return 0;
    }

    if (!engine->createContext(config)) {
        LOGE("nativeLoadModel[npuagent]: createContext failed");
        engine->release();
        delete engine;
        return 0;
    }

    LOGI("nativeLoadModel[npuagent]: success, engine=%p", engine);
    return reinterpret_cast<jlong>(engine);
}

// nativeGenerate (npuagent: JSON config)
//   - Runs text generation (blocking, full result)
//   - All generation parameters controlled via JSON config string
//   - Returns generated text as jstring
JNIEXPORT jstring JNICALL
Java_com_example_npuagent_LlmEngine_nativeGenerate(
        JNIEnv* env, jobject /* thiz */,
        jlong enginePtr, jstring prompt, jstring generateConfigJson) {

    if (enginePtr == 0) {
        LOGE("nativeGenerate[npuagent]: null engine pointer");
        return env->NewStringUTF("");
    }

    auto* engine = reinterpret_cast<LlmEngine*>(enginePtr);
    std::string promptStr = jstringToString(env, prompt);
    GenerateConfig genConfig = parseGenerateConfig(env, generateConfigJson);

    LOGI("nativeGenerate[npuagent]: prompt_len=%zu  max_tokens=%d  temp=%.2f  "
         "top_k=%d  top_p=%.2f  seed=%d",
         promptStr.size(), genConfig.max_tokens, genConfig.temperature,
         genConfig.top_k, genConfig.top_p, genConfig.seed);

    std::string result;
    try {
        result = engine->generate(promptStr, genConfig);
    } catch (const std::exception& e) {
        LOGE("nativeGenerate[npuagent]: exception: %s", e.what());
        return env->NewStringUTF("[error: native exception]");
    } catch (...) {
        LOGE("nativeGenerate[npuagent]: unknown exception");
        return env->NewStringUTF("[error: unknown native exception]");
    }

    LOGI("nativeGenerate[npuagent]: result_len=%zu bytes", result.size());
    return safeNewStringUTF(env, result.c_str());
}

// nativeStop (npuagent: same as legacy, shared impl)
JNIEXPORT void JNICALL
Java_com_example_npuagent_LlmEngine_nativeStop(
        JNIEnv* /* env */, jobject /* thiz */,
        jlong enginePtr) {

    if (enginePtr == 0) {
        LOGE("nativeStop[npuagent]: null engine pointer");
        return;
    }

    auto* engine = reinterpret_cast<LlmEngine*>(enginePtr);
    engine->stop();
}

// nativeRelease (npuagent: same as legacy, shared impl)
JNIEXPORT void JNICALL
Java_com_example_npuagent_LlmEngine_nativeRelease(
        JNIEnv* /* env */, jobject /* thiz */,
        jlong enginePtr) {

    if (enginePtr == 0) {
        LOGE("nativeRelease[npuagent]: null engine pointer");
        return;
    }

    auto* engine = reinterpret_cast<LlmEngine*>(enginePtr);
    LOGI("nativeRelease[npuagent]: releasing engine=%p", engine);

    engine->release();
    delete engine;
}

// nativeGetPerf (npuagent: same as legacy, shared impl)
JNIEXPORT jstring JNICALL
Java_com_example_npuagent_LlmEngine_nativeGetPerf(
        JNIEnv* env, jobject /* thiz */,
        jlong enginePtr) {

    if (enginePtr == 0) {
        LOGE("nativeGetPerf[npuagent]: null engine pointer");
        return env->NewStringUTF("{}");
    }

    auto* engine = reinterpret_cast<LlmEngine*>(enginePtr);
    PerfInfo perf = engine->getPerf();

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
