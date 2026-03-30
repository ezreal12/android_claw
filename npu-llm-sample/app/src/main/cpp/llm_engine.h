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

class LlmEngine {
public:
    LlmEngine();
    ~LlmEngine();

    // Load model (n_gpu_layers: 0=CPU only, 99=max NPU offload)
    bool loadModel(const std::string& model_path, int n_gpu_layers);

    // Create context
    bool createContext(int n_ctx, int n_threads);

    // Generate text (stream tokens via callback)
    // callback: receives generated text pieces, return false to stop
    std::string generate(const std::string& prompt, int max_tokens,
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
