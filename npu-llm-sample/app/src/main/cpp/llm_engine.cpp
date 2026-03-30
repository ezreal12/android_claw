#include "llm_engine.h"
#include "llama.h"
#include "ggml.h"

#include <vector>
#include <chrono>
#include <cstring>

#ifdef __ANDROID__
#include <android/log.h>
#define TAG "NpuLlm"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// Redirect all ggml/llama internal logs to Android logcat
static void ggml_log_to_logcat(enum lm_ggml_log_level level, const char * text, void * /*user_data*/) {
    if (!text || text[0] == '\0') return;
    int prio = ANDROID_LOG_INFO;
    switch (level) {
        case LM_GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case LM_GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
        case LM_GGML_LOG_LEVEL_INFO:  prio = ANDROID_LOG_INFO;  break;
        case LM_GGML_LOG_LEVEL_DEBUG: prio = ANDROID_LOG_DEBUG; break;
        default: prio = ANDROID_LOG_VERBOSE; break;
    }
    __android_log_print(prio, "ggml", "%s", text);
}
#else
#include <cstdio>
#define LOGI(...) fprintf(stdout, __VA_ARGS__)
#define LOGE(...) fprintf(stderr, __VA_ARGS__)
#endif

// ============================================================
// Helpers
// ============================================================

using Clock = std::chrono::high_resolution_clock;

static inline float ms_between(Clock::time_point start, Clock::time_point end) {
    return std::chrono::duration<float, std::milli>(end - start).count();
}

// ============================================================
// Lifecycle
// ============================================================

LlmEngine::LlmEngine() {
    std::memset(&perf_, 0, sizeof(perf_));
}

LlmEngine::~LlmEngine() {
    release();
}

// ============================================================
// loadModel
// ============================================================

bool LlmEngine::loadModel(const std::string& model_path, const ModelConfig& config) {
    if (model_) {
        LOGE("loadModel: model already loaded, call release() first");
        return false;
    }

    auto t_start = Clock::now();

    // Redirect ggml logs to Android logcat so we can see Hexagon init
#ifdef __ANDROID__
    lm_ggml_log_set(ggml_log_to_logcat, nullptr);
#endif

    // Backend init (safe to call multiple times internally, but we call once)
    llama_backend_init();

    // Model params
    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = config.n_gpu_layers;
    mparams.use_mlock    = false;   // never lock model in RAM on mobile (avoids OOM)

    LOGI("loadModel: loading %s  (n_gpu_layers=%d)", model_path.c_str(), config.n_gpu_layers);

    model_ = llama_model_load_from_file(model_path.c_str(), mparams);
    if (!model_) {
        LOGE("loadModel: failed to load model from %s", model_path.c_str());
        llama_backend_free();
        return false;
    }

    auto t_end = Clock::now();
    perf_.load_time_ms = ms_between(t_start, t_end);

    LOGI("loadModel: loaded in %.1f ms", perf_.load_time_ms);
    return true;
}

// ============================================================
// createContext
// ============================================================

bool LlmEngine::createContext(const ModelConfig& config) {
    if (!model_) {
        LOGE("createContext: model not loaded");
        return false;
    }
    if (ctx_) {
        LOGE("createContext: context already exists, call release() first");
        return false;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx           = static_cast<uint32_t>(config.n_ctx);
    cparams.n_threads       = config.n_threads;
    cparams.n_threads_batch = config.n_threads;
    cparams.n_batch         = static_cast<uint32_t>(config.n_batch);
    cparams.n_ubatch        = static_cast<uint32_t>(config.n_batch);
    cparams.flash_attn_type = config.flash_attn ? LLAMA_FLASH_ATTN_TYPE_ENABLED
                                                : LLAMA_FLASH_ATTN_TYPE_DISABLED;
    cparams.offload_kqv     = true;
    cparams.no_perf         = false;   // enable perf counters

    // KV cache type from config
    lm_ggml_type kv_type = LM_GGML_TYPE_Q8_0;  // default
    if (config.kv_cache_type == "f16") {
        kv_type = LM_GGML_TYPE_F16;
    } else if (config.kv_cache_type == "q4_0") {
        kv_type = LM_GGML_TYPE_Q4_0;
    } else {
        kv_type = LM_GGML_TYPE_Q8_0;
    }
    cparams.type_k = kv_type;
    cparams.type_v = kv_type;

    LOGI("createContext: n_ctx=%d  n_batch=%d  n_threads=%d  flash_attn=%s  kv_type=%s",
         config.n_ctx, config.n_batch, config.n_threads,
         config.flash_attn ? "on" : "off", config.kv_cache_type.c_str());

    ctx_ = llama_init_from_model(model_, cparams);
    if (!ctx_) {
        LOGE("createContext: failed to create context");
        return false;
    }

    LOGI("createContext: success");
    return true;
}

// ============================================================
// generate
// ============================================================

std::string LlmEngine::generate(const std::string& prompt, const GenerateConfig& config,
                                 std::function<bool(const std::string&)> token_callback) {
    if (!model_ || !ctx_) {
        LOGE("generate: model or context not ready");
        return "";
    }
    if (generating_.load()) {
        LOGE("generate: already generating");
        return "";
    }

    generating_.store(true);
    stop_flag_.store(false);

    std::string result;

    // ---- Tokenize ----
    const llama_vocab* vocab = llama_model_get_vocab(model_);

    // First call: get required token count (returns negative value = -n_tokens)
    int n_tokens = llama_tokenize(vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                                  nullptr, 0, true, true);
    if (n_tokens == 0) {
        LOGE("generate: empty tokenization result");
        generating_.store(false);
        return "";
    }
    n_tokens = -n_tokens;  // actual required size

    std::vector<llama_token> tokens(n_tokens);
    int n_tokenized = llama_tokenize(vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                                     tokens.data(), static_cast<int32_t>(tokens.size()),
                                     true, true);
    if (n_tokenized < 0) {
        LOGE("generate: tokenization failed (returned %d)", n_tokenized);
        generating_.store(false);
        return "";
    }
    tokens.resize(n_tokenized);
    perf_.n_prompt_tokens = n_tokenized;

    LOGI("generate: prompt tokens=%d  max_tokens=%d", n_tokenized, config.max_tokens);

    // ---- Sampler chain ----
    if (sampler_) {
        llama_sampler_free(sampler_);
        sampler_ = nullptr;
    }

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    sampler_ = llama_sampler_chain_init(sparams);

    llama_sampler_chain_add(sampler_, llama_sampler_init_top_k(config.top_k));
    llama_sampler_chain_add(sampler_, llama_sampler_init_top_p(config.top_p, 1));
    llama_sampler_chain_add(sampler_, llama_sampler_init_temp(config.temperature));
    llama_sampler_chain_add(sampler_, llama_sampler_init_dist(config.seed));

    // ---- Prefill (prompt decode) ----
    auto t_prefill_start = Clock::now();

    int32_t decode_ret = llama_decode(ctx_, llama_batch_get_one(tokens.data(),
                                      static_cast<int32_t>(tokens.size())));
    if (decode_ret != 0) {
        LOGE("generate: prompt decode failed (ret=%d)", decode_ret);
        llama_sampler_free(sampler_);
        sampler_ = nullptr;
        generating_.store(false);
        return "";
    }

    auto t_prefill_end = Clock::now();
    float prefill_ms = ms_between(t_prefill_start, t_prefill_end);

    if (prefill_ms > 0.0f) {
        perf_.prompt_tok_per_sec = static_cast<float>(n_tokenized) / (prefill_ms / 1000.0f);
    }

    LOGI("generate: prefill done in %.1f ms (%.1f tok/s)",
         prefill_ms, perf_.prompt_tok_per_sec);

    // ---- Token generation loop ----
    auto t_gen_start = Clock::now();
    int  n_generated = 0;
    char piece_buf[256];

    for (int i = 0; i < config.max_tokens; i++) {
        if (stop_flag_.load()) {
            LOGI("generate: stopped by user at token %d", i);
            break;
        }

        // Sample next token
        llama_token new_token = llama_sampler_sample(sampler_, ctx_, -1);

        // Check EOS
        if (llama_vocab_is_eog(vocab, new_token)) {
            LOGI("generate: EOS at token %d", i);
            break;
        }

        // Detokenize
        int n_chars = llama_token_to_piece(vocab, new_token, piece_buf,
                                           sizeof(piece_buf), 0, false);
        if (n_chars > 0) {
            std::string piece(piece_buf, n_chars);
            result += piece;

            // Stream callback
            if (token_callback) {
                if (!token_callback(piece)) {
                    LOGI("generate: stopped by callback at token %d", i);
                    break;
                }
            }
        }

        n_generated++;

        // Decode the new token for next iteration
        decode_ret = llama_decode(ctx_, llama_batch_get_one(&new_token, 1));
        if (decode_ret != 0) {
            LOGE("generate: decode failed at token %d (ret=%d)", i, decode_ret);
            break;
        }
    }

    auto t_gen_end = Clock::now();
    float gen_ms = ms_between(t_gen_start, t_gen_end);

    perf_.n_generated_tokens = n_generated;
    if (gen_ms > 0.0f && n_generated > 0) {
        perf_.gen_tok_per_sec = static_cast<float>(n_generated) / (gen_ms / 1000.0f);
    }

    LOGI("generate: %d tokens in %.1f ms (%.1f tok/s)",
         n_generated, gen_ms, perf_.gen_tok_per_sec);

    // Cleanup sampler for this generation
    if (sampler_) {
        llama_sampler_free(sampler_);
        sampler_ = nullptr;
    }

    generating_.store(false);
    return result;
}

// ============================================================
// stop
// ============================================================

void LlmEngine::stop() {
    stop_flag_.store(true);
    LOGI("stop: requested");
}

// ============================================================
// release
// ============================================================

void LlmEngine::release() {
    stop();

    // Wait briefly for generation to finish
    // (in production, consider a condition variable)
    int wait_count = 0;
    while (generating_.load() && wait_count < 100) {
        // busy-wait up to ~1 second
        wait_count++;
    }

    if (sampler_) {
        llama_sampler_free(sampler_);
        sampler_ = nullptr;
    }

    if (ctx_) {
        llama_free(ctx_);
        ctx_ = nullptr;
    }

    if (model_) {
        llama_model_free(model_);
        model_ = nullptr;
    }

    llama_backend_free();

    std::memset(&perf_, 0, sizeof(perf_));
    stop_flag_.store(false);
    generating_.store(false);

    LOGI("release: all resources freed");
}

// ============================================================
// getPerf
// ============================================================

PerfInfo LlmEngine::getPerf() const {
    return perf_;
}

// ============================================================
// State queries
// ============================================================

bool LlmEngine::isModelLoaded() const {
    return model_ != nullptr;
}

bool LlmEngine::isGenerating() const {
    return generating_.load();
}
