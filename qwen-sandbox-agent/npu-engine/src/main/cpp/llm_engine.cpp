#include "llm_engine.h"
#include "llama.h"
#include "ggml.h"

#include <vector>
#include <chrono>
#include <cstring>
#include <sys/stat.h>
#include "native_file_log.h"

#ifdef __ANDROID__
#include <android/log.h>
#define TAG "NpuLlmEngine"
#define LOGI(...) do { __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__); npu_log::fileLog("I", TAG, __VA_ARGS__); } while(0)
#define LOGE(...) do { __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__); npu_log::fileLog("E", TAG, __VA_ARGS__); } while(0)

static void ggml_log_to_logcat(enum lm_ggml_log_level level, const char* text, void*) {
    if (!text || text[0] == '\0') return;
    int prio = ANDROID_LOG_INFO;
    switch (level) {
        case LM_GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case LM_GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
        case LM_GGML_LOG_LEVEL_INFO:  prio = ANDROID_LOG_INFO;  break;
        case LM_GGML_LOG_LEVEL_DEBUG: prio = ANDROID_LOG_DEBUG; break;
        default: break;
    }
    __android_log_print(prio, "ggml", "%s", text);
}
#else
#include <cstdio>
#define LOGI(...) fprintf(stdout, __VA_ARGS__)
#define LOGE(...) fprintf(stderr, __VA_ARGS__)
#endif

using Clock = std::chrono::high_resolution_clock;
static inline float ms_between(Clock::time_point s, Clock::time_point e) {
    return std::chrono::duration<float, std::milli>(e - s).count();
}

static int resolveGgmlType(const std::string& name) {
    if (name == "q8_0") return LM_GGML_TYPE_Q8_0;
    if (name == "q4_0") return LM_GGML_TYPE_Q4_0;
    return LM_GGML_TYPE_F16;
}

static int autoContextSize(const std::string& path) {
    struct stat st;
    if (stat(path.c_str(), &st) != 0) return 2048;
    int64_t mb = st.st_size / (1024 * 1024);
    if (mb >= 3000) return 512;
    if (mb >= 1500) return 1024;
    return 2048;
}

LlmEngine::LlmEngine() { std::memset(&perf_, 0, sizeof(perf_)); }
LlmEngine::~LlmEngine() { release(); }

bool LlmEngine::loadModel(const EngineConfig& config) {
    if (model_) { LOGE("loadModel: already loaded"); return false; }
    auto t0 = Clock::now();

#ifdef __ANDROID__
    lm_ggml_log_set(ggml_log_to_logcat, nullptr);
#endif
    llama_backend_init();

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = config.n_gpu_layers;
    mp.use_mlock    = config.use_mlock;

    LOGI("loadModel: %s  gpu_layers=%d  mlock=%d",
         config.model_path.c_str(), config.n_gpu_layers, config.use_mlock);

    model_ = llama_model_load_from_file(config.model_path.c_str(), mp);
    if (!model_) {
        LOGE("loadModel: failed to load %s", config.model_path.c_str());
        llama_backend_free();
        return false;
    }

    perf_.load_time_ms = ms_between(t0, Clock::now());
    LOGI("loadModel: loaded in %.1f ms", perf_.load_time_ms);
    return true;
}

bool LlmEngine::createContext(const EngineConfig& config) {
    if (!model_) { LOGE("createContext: no model"); return false; }
    if (ctx_)    { LOGE("createContext: already exists"); return false; }

    int n_ctx = config.context_size > 0 ? config.context_size
                                        : autoContextSize(config.model_path);

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx           = static_cast<uint32_t>(n_ctx);
    cp.n_threads       = config.n_threads;
    cp.n_threads_batch = config.n_threads;
    cp.offload_kqv     = true;
    cp.no_perf         = false;

    if (config.flash_attention) {
        cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    }

    int kv_type = resolveGgmlType(config.kv_cache_type);
    cp.type_k = static_cast<lm_ggml_type>(kv_type);
    cp.type_v = static_cast<lm_ggml_type>(kv_type);

    uint32_t batch = config.batch_size > 0
        ? static_cast<uint32_t>(config.batch_size)
        : (n_ctx <= 512 ? 256u : 512u);
    cp.n_batch  = batch;
    cp.n_ubatch = batch;

    LOGI("createContext: n_ctx=%d batch=%u threads=%d flash=%d kv=%s",
         n_ctx, batch, config.n_threads, config.flash_attention,
         config.kv_cache_type.c_str());

    ctx_ = llama_init_from_model(model_, cp);
    if (!ctx_) { LOGE("createContext: failed"); return false; }

    LOGI("createContext: success");
    return true;
}

std::string LlmEngine::generate(const std::string& prompt, int max_tokens,
                                 int top_k, float top_p, float temperature,
                                 float repetition_penalty, int seed,
                                 const std::string& grammar,
                                 std::function<bool(const std::string&)> cb) {
    if (!model_ || !ctx_) { LOGE("generate: not ready"); return ""; }
    if (generating_.load()) { LOGE("generate: busy"); return ""; }

    // Clear KV cache from previous generation.
    // Our app reconstructs the full prompt each turn, so old cache is invalid.
    llama_memory_clear(llama_get_memory(ctx_), true);

    generating_.store(true);
    stop_flag_.store(false);
    std::string result;

    const llama_vocab* vocab = llama_model_get_vocab(model_);
    int n_tok = llama_tokenize(vocab, prompt.c_str(), (int)prompt.size(), nullptr, 0, true, true);
    if (n_tok == 0) { generating_.store(false); return ""; }
    n_tok = -n_tok;

    std::vector<llama_token> tokens(n_tok);
    int n = llama_tokenize(vocab, prompt.c_str(), (int)prompt.size(),
                           tokens.data(), (int)tokens.size(), true, true);
    if (n < 0) { generating_.store(false); return ""; }
    tokens.resize(n);
    perf_.n_prompt_tokens = n;

    LOGI("generate: prompt_tok=%d max=%d top_k=%d top_p=%.2f temp=%.2f grammar=%s",
         n, max_tokens, top_k, top_p, temperature, grammar.empty() ? "none" : "active");

    if (sampler_) { llama_sampler_free(sampler_); sampler_ = nullptr; }
    auto sp = llama_sampler_chain_default_params();
    sampler_ = llama_sampler_chain_init(sp);
    if (!grammar.empty()) {
        auto* gs = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
        if (gs) llama_sampler_chain_add(sampler_, gs);
    }
    if (repetition_penalty > 1.0f) {
        llama_sampler_chain_add(sampler_, llama_sampler_init_penalties(
            64,                    // penalty_last_n: 최근 64 토큰에 대해 적용
            repetition_penalty,    // penalty_repeat: 반복 패널티 (1.0 = 비활성)
            0.0f,                  // penalty_freq: 빈도 패널티 (비활성)
            0.0f                   // penalty_present: 존재 패널티 (비활성)
        ));
    }
    llama_sampler_chain_add(sampler_, llama_sampler_init_top_k(top_k));
    llama_sampler_chain_add(sampler_, llama_sampler_init_top_p(top_p, 1));
    llama_sampler_chain_add(sampler_, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(sampler_, llama_sampler_init_dist(seed));

    auto t0 = Clock::now();
    int batch_size = llama_n_batch(ctx_);
    bool prefill_ok = true;
    for (size_t i = 0; i < (size_t)n; i += batch_size) {
        int chunk = std::min(batch_size, (int)((size_t)n - i));
        if (llama_decode(ctx_, llama_batch_get_one(tokens.data() + i, chunk)) != 0) {
            LOGE("generate: prefill chunk failed at offset %zu (chunk=%d, total=%d, batch=%d)", i, chunk, n, batch_size);
            prefill_ok = false;
            break;
        }
    }
    if (!prefill_ok) {
        llama_sampler_free(sampler_); sampler_ = nullptr;
        generating_.store(false);
        return "";
    }
    float pfms = ms_between(t0, Clock::now());
    if (pfms > 0) perf_.prompt_tok_per_sec = (float)n / (pfms / 1000.f);
    LOGI("generate: prefill %.1f ms (%.1f tok/s, %d chunks of batch=%d)",
         pfms, perf_.prompt_tok_per_sec, (n + batch_size - 1) / batch_size, batch_size);

    auto t1 = Clock::now();
    int gen = 0;
    char buf[256];

    for (int i = 0; i < max_tokens; i++) {
        if (stop_flag_.load()) break;
        llama_token tok = llama_sampler_sample(sampler_, ctx_, -1);
        if (llama_vocab_is_eog(vocab, tok)) { LOGI("generate: EOS at %d", i); break; }

        int nc = llama_token_to_piece(vocab, tok, buf, sizeof(buf), 0, false);
        if (nc > 0) {
            std::string piece(buf, nc);
            result += piece;
            if (cb && !cb(piece)) break;
        }
        gen++;
        if (llama_decode(ctx_, llama_batch_get_one(&tok, 1)) != 0) break;
    }

    float gms = ms_between(t1, Clock::now());
    perf_.n_generated_tokens = gen;
    if (gms > 0 && gen > 0) perf_.gen_tok_per_sec = (float)gen / (gms / 1000.f);
    LOGI("generate: %d tok in %.1f ms (%.1f tok/s)", gen, gms, perf_.gen_tok_per_sec);

    if (sampler_) { llama_sampler_free(sampler_); sampler_ = nullptr; }
    generating_.store(false);
    return result;
}

void LlmEngine::stop() { stop_flag_.store(true); }

void LlmEngine::release() {
    stop();
    int w = 0;
    while (generating_.load() && w++ < 100) {}
    if (sampler_) { llama_sampler_free(sampler_); sampler_ = nullptr; }
    if (ctx_) { llama_free(ctx_); ctx_ = nullptr; }
    if (model_) { llama_model_free(model_); model_ = nullptr; }
    llama_backend_free();
    std::memset(&perf_, 0, sizeof(perf_));
    stop_flag_.store(false);
    generating_.store(false);
    LOGI("release: done");
}

PerfInfo LlmEngine::getPerf() const { return perf_; }
bool LlmEngine::isModelLoaded() const { return model_ != nullptr; }
bool LlmEngine::isGenerating() const { return generating_.load(); }
