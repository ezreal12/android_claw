#include <jni.h>
#include <string>
#include <sys/stat.h>
#include <android/log.h>
#include "native_file_log.h"
#include "llm_engine.h"

#define TAG "NpuLlmEngine"
#define LOGI(...) do { __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__); npu_log::fileLog("I", TAG, __VA_ARGS__); } while(0)
#define LOGE(...) do { __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__); npu_log::fileLog("E", TAG, __VA_ARGS__); } while(0)

// ── Helpers ──────────────────────────────────────────────

static std::string jstringToString(JNIEnv* env, jstring jstr) {
    if (!jstr) return "";
    const char* c = env->GetStringUTFChars(jstr, nullptr);
    if (!c) return "";
    std::string s(c);
    env->ReleaseStringUTFChars(jstr, c);
    return s;
}

static jstring safeNewStringUTF(JNIEnv* env, const char* src) {
    if (!src || src[0] == '\0') return env->NewStringUTF("");
    std::string safe;
    safe.reserve(strlen(src));
    const unsigned char* p = reinterpret_cast<const unsigned char*>(src);
    while (*p) {
        if (*p < 0x80) {
            safe += static_cast<char>(*p++);
        } else if ((*p & 0xE0) == 0xC0) {
            if ((p[1] & 0xC0) == 0x80) { safe += static_cast<char>(*p++); safe += static_cast<char>(*p++); }
            else { safe += "\xEF\xBF\xBD"; p++; }
        } else if ((*p & 0xF0) == 0xE0) {
            if ((p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80) {
                safe += static_cast<char>(*p++); safe += static_cast<char>(*p++); safe += static_cast<char>(*p++);
            } else { safe += "\xEF\xBF\xBD"; p++; }
        } else if ((*p & 0xF8) == 0xF0) {
            if ((p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80 && (p[3] & 0xC0) == 0x80) {
                uint32_t cp = ((*p & 0x07) << 18) | ((p[1] & 0x3F) << 12)
                            | ((p[2] & 0x3F) << 6) | (p[3] & 0x3F);
                if (cp >= 0x10000 && cp <= 0x10FFFF) {
                    uint16_t hi = 0xD800 + ((cp - 0x10000) >> 10);
                    uint16_t lo = 0xDC00 + ((cp - 0x10000) & 0x3FF);
                    auto enc = [&](uint16_t u) {
                        safe += static_cast<char>(0xE0 | (u >> 12));
                        safe += static_cast<char>(0x80 | ((u >> 6) & 0x3F));
                        safe += static_cast<char>(0x80 | (u & 0x3F));
                    };
                    enc(hi); enc(lo);
                } else { safe += "\xEF\xBF\xBD"; }
                p += 4;
            } else { safe += "\xEF\xBF\xBD"; p++; }
        } else { safe += "\xEF\xBF\xBD"; p++; }
    }
    return env->NewStringUTF(safe.c_str());
}

// ── Simple JSON parser (avoids external dependency) ──────

#include <cstdlib>
#include <cstring>

static std::string jsonUnescape(const std::string& s) {
    std::string out;
    out.reserve(s.size());
    for (size_t i = 0; i < s.size(); i++) {
        if (s[i] == '\\' && i + 1 < s.size()) {
            switch (s[i + 1]) {
                case '/':  out += '/';  i++; break;
                case '\\': out += '\\'; i++; break;
                case '"':  out += '"';  i++; break;
                case 'n':  out += '\n'; i++; break;
                case 't':  out += '\t'; i++; break;
                default:   out += s[i]; break;
            }
        } else {
            out += s[i];
        }
    }
    return out;
}

static std::string jsonStr(const std::string& json, const char* key) {
    std::string needle = std::string("\"") + key + "\"";
    auto pos = json.find(needle);
    if (pos == std::string::npos) return "";
    pos = json.find(':', pos);
    if (pos == std::string::npos) return "";
    auto q1 = json.find('"', pos + 1);
    if (q1 == std::string::npos) return "";
    auto q2 = json.find('"', q1 + 1);
    if (q2 == std::string::npos) return "";
    return jsonUnescape(json.substr(q1 + 1, q2 - q1 - 1));
}

static int jsonInt(const std::string& json, const char* key, int def) {
    std::string needle = std::string("\"") + key + "\"";
    auto pos = json.find(needle);
    if (pos == std::string::npos) return def;
    pos = json.find(':', pos);
    if (pos == std::string::npos) return def;
    return atoi(json.c_str() + pos + 1);
}

static float jsonFloat(const std::string& json, const char* key, float def) {
    std::string needle = std::string("\"") + key + "\"";
    auto pos = json.find(needle);
    if (pos == std::string::npos) return def;
    pos = json.find(':', pos);
    if (pos == std::string::npos) return def;
    return strtof(json.c_str() + pos + 1, nullptr);
}

static bool jsonBool(const std::string& json, const char* key, bool def) {
    std::string needle = std::string("\"") + key + "\"";
    auto pos = json.find(needle);
    if (pos == std::string::npos) return def;
    pos = json.find(':', pos);
    if (pos == std::string::npos) return def;
    auto rest = json.substr(pos + 1);
    if (rest.find("true") < rest.find("false")) return true;
    if (rest.find("false") < 10) return false;
    return def;
}

static EngineConfig parseConfig(const std::string& json) {
    EngineConfig c;
    c.model_path      = jsonStr(json, "model_path");
    c.context_size    = jsonInt(json, "context_size", 0);
    c.batch_size      = jsonInt(json, "batch_size", 0);
    c.n_threads       = jsonInt(json, "n_threads", 4);
    c.n_gpu_layers    = jsonInt(json, "n_gpu_layers", 99);
    c.max_tokens      = jsonInt(json, "max_tokens", 256);
    c.top_k           = jsonInt(json, "top_k", 40);
    c.top_p           = jsonFloat(json, "top_p", 0.9f);
    c.temperature     = jsonFloat(json, "temperature", 0.8f);
    c.seed            = jsonInt(json, "seed", 42);
    c.flash_attention = jsonBool(json, "flash_attention", true);
    c.kv_cache_type   = jsonStr(json, "kv_cache_type");
    c.use_mlock       = jsonBool(json, "use_mlock", false);
    if (c.kv_cache_type.empty()) c.kv_cache_type = "q8_0";
    return c;
}

// ── JNI exports ──────────────────────────────────────────

extern "C" {

JNIEXPORT void JNICALL
Java_com_example_qwenagent_npu_NpuLlmEngine_nativeSetLogPath(
        JNIEnv* env, jclass, jstring path) {
    const char* p = env->GetStringUTFChars(path, nullptr);
    if (p) { npu_log::setPath(p); env->ReleaseStringUTFChars(path, p); }
}

JNIEXPORT jlong JNICALL
Java_com_example_qwenagent_npu_NpuLlmEngine_nativeInit(
        JNIEnv* env, jobject, jstring configJson) {

    std::string json = jstringToString(env, configJson);
    EngineConfig cfg = parseConfig(json);

    if (cfg.model_path.empty()) { LOGE("nativeInit: empty model_path"); return 0; }

    auto* engine = new(std::nothrow) LlmEngine();
    if (!engine) { LOGE("nativeInit: alloc failed"); return 0; }

    if (!engine->loadModel(cfg)) {
        LOGE("nativeInit: loadModel failed"); delete engine; return 0;
    }
    if (!engine->createContext(cfg)) {
        LOGE("nativeInit: createContext failed"); engine->release(); delete engine; return 0;
    }

    LOGI("nativeInit: success engine=%p", engine);
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT jstring JNICALL
Java_com_example_qwenagent_npu_NpuLlmEngine_nativeGenerate(
        JNIEnv* env, jobject, jlong ptr, jstring prompt,
        jint maxTokens, jint topK, jfloat topP, jfloat temperature,
        jfloat repetitionPenalty, jint seed,
        jstring grammar) {

    if (ptr == 0) return env->NewStringUTF("");
    auto* engine = reinterpret_cast<LlmEngine*>(ptr);
    std::string p = jstringToString(env, prompt);
    std::string g = jstringToString(env, grammar);

    std::string result;
    try {
        result = engine->generate(p, (int)maxTokens, (int)topK, topP, temperature, repetitionPenalty, (int)seed, g);
    } catch (const std::exception& e) {
        LOGE("nativeGenerate: %s", e.what());
        return env->NewStringUTF("[error]");
    } catch (...) {
        return env->NewStringUTF("[error: unknown]");
    }
    return safeNewStringUTF(env, result.c_str());
}

JNIEXPORT void JNICALL
Java_com_example_qwenagent_npu_NpuLlmEngine_nativeStop(JNIEnv*, jobject, jlong ptr) {
    if (ptr) reinterpret_cast<LlmEngine*>(ptr)->stop();
}

JNIEXPORT void JNICALL
Java_com_example_qwenagent_npu_NpuLlmEngine_nativeRelease(JNIEnv*, jobject, jlong ptr) {
    if (!ptr) return;
    auto* e = reinterpret_cast<LlmEngine*>(ptr);
    e->release(); delete e;
}

JNIEXPORT jstring JNICALL
Java_com_example_qwenagent_npu_NpuLlmEngine_nativeGetPerf(JNIEnv* env, jobject, jlong ptr) {
    if (!ptr) return env->NewStringUTF("{}");
    PerfInfo p = reinterpret_cast<LlmEngine*>(ptr)->getPerf();
    char buf[512];
    snprintf(buf, sizeof(buf),
             "{\"pp_tok_s\":%.2f,\"tg_tok_s\":%.2f,"
             "\"n_prompt_tokens\":%d,\"n_generated_tokens\":%d,"
             "\"load_time_ms\":%.1f}",
             p.prompt_tok_per_sec, p.gen_tok_per_sec,
             p.n_prompt_tokens, p.n_generated_tokens, p.load_time_ms);
    return env->NewStringUTF(buf);
}

} // extern "C"
