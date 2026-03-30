#pragma once

#include <string>
#include <functional>
#include <atomic>

// llama.cpp forward declarations
struct llama_model;
struct llama_context;
struct llama_sampler;

struct PerfInfo {
    float prompt_tok_per_sec;   // prefill speed (tokens/sec)
    float gen_tok_per_sec;      // generation speed (tokens/sec)
    int   n_prompt_tokens;      // number of prompt tokens
    int   n_generated_tokens;   // number of generated tokens
    float load_time_ms;         // model loading time (ms)
};

// JSON-configurable model loading & context parameters
struct ModelConfig {
    int n_gpu_layers = 99;
    int n_ctx = 1024;
    int n_threads = 4;
    int n_batch = 512;
    bool flash_attn = true;
    std::string kv_cache_type = "q8_0";  // "f16", "q8_0", "q4_0"
};

// JSON-configurable generation parameters
struct GenerateConfig {
    int max_tokens = 256;
    float temperature = 0.8f;
    int top_k = 40;
    float top_p = 0.9f;
    int seed = 42;
};

class LlmEngine {
public:
    LlmEngine();
    ~LlmEngine();

    // Load model with config (n_gpu_layers, etc.)
    bool loadModel(const std::string& model_path, const ModelConfig& config);

    // Create context with config (n_ctx, n_threads, n_batch, flash_attn, kv_cache_type)
    bool createContext(const ModelConfig& config);

    // Generate text (stream tokens via callback)
    // callback: receives generated text pieces, return false to stop
    std::string generate(const std::string& prompt, const GenerateConfig& config,
                         std::function<bool(const std::string&)> token_callback = nullptr);

    // Stop generation
    void stop();

    // Release all resources
    void release();

    // Get performance info
    PerfInfo getPerf() const;

    // State queries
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
