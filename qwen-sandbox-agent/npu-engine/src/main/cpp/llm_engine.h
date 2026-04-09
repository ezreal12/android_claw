#pragma once

#include <string>
#include <functional>
#include <atomic>

struct llama_model;
struct llama_context;
struct llama_sampler;

struct PerfInfo {
    float prompt_tok_per_sec;
    float gen_tok_per_sec;
    int   n_prompt_tokens;
    int   n_generated_tokens;
    float load_time_ms;
};

/** Configuration parsed from JSON. */
struct EngineConfig {
    std::string model_path;
    int context_size    = 0;      // 0 = auto
    int batch_size      = 0;      // 0 = auto
    int n_threads       = 4;
    int n_gpu_layers    = 99;
    int max_tokens      = 256;
    int top_k           = 40;
    float top_p         = 0.9f;
    float temperature   = 0.8f;
    int seed            = 42;
    bool flash_attention = true;
    std::string kv_cache_type = "q8_0";  // "f16", "q8_0", "q4_0"
    bool use_mlock      = false;
};

class LlmEngine {
public:
    LlmEngine();
    ~LlmEngine();

    bool loadModel(const EngineConfig& config);
    bool createContext(const EngineConfig& config);
    std::string generate(const std::string& prompt, int max_tokens,
                         int top_k, float top_p, float temperature,
                         float repetition_penalty, int seed,
                         const std::string& grammar = "",
                         std::function<bool(const std::string&)> token_callback = nullptr);
    void stop();
    void release();
    PerfInfo getPerf() const;
    bool isModelLoaded() const;
    bool isGenerating() const;

private:
    llama_model*   model_    = nullptr;
    llama_context* ctx_      = nullptr;
    llama_sampler* sampler_  = nullptr;
    std::atomic<bool> stop_flag_{false};
    std::atomic<bool> generating_{false};
    PerfInfo perf_{};
};
