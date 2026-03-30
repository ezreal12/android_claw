package com.example.npuagent.engine

import org.json.JSONObject

data class ModelConfig(
    val nGpuLayers: Int = 99,
    val nCtx: Int = 1024,
    val nThreads: Int = 4,
    val nBatch: Int = 512,
    val flashAttn: Boolean = true,
    val kvCacheType: String = "q8_0"  // "f16", "q8_0", "q4_0"
) {
    fun toJson(): String = JSONObject().apply {
        put("n_gpu_layers", nGpuLayers)
        put("n_ctx", nCtx)
        put("n_threads", nThreads)
        put("n_batch", nBatch)
        put("flash_attn", flashAttn)
        put("kv_cache_type", kvCacheType)
    }.toString()
}
