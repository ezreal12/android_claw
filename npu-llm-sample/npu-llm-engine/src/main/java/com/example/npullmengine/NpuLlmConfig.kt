package com.example.npullmengine

import org.json.JSONObject

/**
 * Configuration for the NPU LLM Engine.
 *
 * All LLM-related, memory-related, and NPU-related values are configurable.
 * Pass an instance to [NpuLlmEngine.init] to create an engine.
 */
data class NpuLlmConfig(
    // ── Model ────────────────────────────────────────────
    /** Absolute path to the GGUF model file. */
    val modelPath: String,

    // ── Context / Memory ─────────────────────────────────
    /** Context size (KV cache tokens). 0 = auto-detect from model file size. */
    val contextSize: Int = 0,
    /** Batch size for prompt processing. 0 = auto (matches context heuristic). */
    val batchSize: Int = 0,
    /** Number of CPU threads for decode. */
    val nThreads: Int = 4,

    // ── NPU ──────────────────────────────────────────────
    /** Number of layers offloaded to NPU. 99 = all layers. */
    val nGpuLayers: Int = NPU_ALL_LAYERS,

    // ── Generation ───────────────────────────────────────
    /** Maximum tokens to generate per call (can be overridden per-call). */
    val maxTokens: Int = 256,
    /** Top-K sampling. */
    val topK: Int = 40,
    /** Top-P (nucleus) sampling. */
    val topP: Float = 0.9f,
    /** Sampling temperature. */
    val temperature: Float = 0.8f,
    /** Random seed for reproducibility. */
    val seed: Int = 42,

    // ── Memory Optimization ──────────────────────────────
    /** Enable Flash Attention (reduces compute buffer memory). */
    val flashAttention: Boolean = true,
    /**
     * KV cache quantization type: "f16" (default precision), "q8_0" (50% savings),
     * "q4_0" (75% savings, lower quality).
     */
    val kvCacheType: String = "q8_0",
    /** Lock model in physical RAM. false recommended for mobile. */
    val useMlock: Boolean = false,
) {
    companion object {
        const val NPU_ALL_LAYERS = 99

        const val KV_TYPE_F16 = "f16"
        const val KV_TYPE_Q8_0 = "q8_0"
        const val KV_TYPE_Q4_0 = "q4_0"
    }

    /** Serialize to JSON for passing through JNI. */
    fun toJson(): String {
        val obj = JSONObject()
        obj.put("model_path", modelPath)
        obj.put("context_size", contextSize)
        obj.put("batch_size", batchSize)
        obj.put("n_threads", nThreads)
        obj.put("n_gpu_layers", nGpuLayers)
        obj.put("max_tokens", maxTokens)
        obj.put("top_k", topK)
        obj.put("top_p", topP.toDouble())
        obj.put("temperature", temperature.toDouble())
        obj.put("seed", seed)
        obj.put("flash_attention", flashAttention)
        obj.put("kv_cache_type", kvCacheType)
        obj.put("use_mlock", useMlock)
        return obj.toString()
    }

    /** Validate configuration. Throws [IllegalArgumentException] on invalid values. */
    fun validate() {
        require(modelPath.isNotBlank()) { "modelPath must not be blank" }
        require(contextSize >= 0) { "contextSize must be >= 0 (0 = auto)" }
        require(batchSize >= 0) { "batchSize must be >= 0 (0 = auto)" }
        require(nThreads in 1..16) { "nThreads must be 1..16" }
        require(nGpuLayers in 1..99) { "nGpuLayers must be 1..99" }
        require(maxTokens in 1..4096) { "maxTokens must be 1..4096" }
        require(topK in 1..1000) { "topK must be 1..1000" }
        require(topP in 0f..1f) { "topP must be 0.0..1.0" }
        require(temperature in 0f..2f) { "temperature must be 0.0..2.0" }
        require(kvCacheType in listOf(KV_TYPE_F16, KV_TYPE_Q8_0, KV_TYPE_Q4_0)) {
            "kvCacheType must be one of: $KV_TYPE_F16, $KV_TYPE_Q8_0, $KV_TYPE_Q4_0"
        }
    }
}
