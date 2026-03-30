package com.example.npullmengine

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NpuLlmConfigTest {

    @Test
    fun `default config has sensible values`() {
        val cfg = NpuLlmConfig(modelPath = "/path/to/model.gguf")
        assertEquals(0, cfg.contextSize)
        assertEquals(0, cfg.batchSize)
        assertEquals(4, cfg.nThreads)
        assertEquals(99, cfg.nGpuLayers)
        assertEquals(256, cfg.maxTokens)
        assertEquals(40, cfg.topK)
        assertEquals(0.9f, cfg.topP, 0.01f)
        assertEquals(0.8f, cfg.temperature, 0.01f)
        assertEquals(42, cfg.seed)
        assertTrue(cfg.flashAttention)
        assertEquals("q8_0", cfg.kvCacheType)
        assertFalse(cfg.useMlock)
    }

    @Test
    fun `validate passes with valid config`() {
        val cfg = NpuLlmConfig(modelPath = "/path/to/model.gguf")
        cfg.validate() // should not throw
    }

    @Test(expected = IllegalArgumentException::class)
    fun `validate fails with blank modelPath`() {
        NpuLlmConfig(modelPath = "").validate()
    }

    @Test(expected = IllegalArgumentException::class)
    fun `validate fails with negative contextSize`() {
        NpuLlmConfig(modelPath = "/m.gguf", contextSize = -1).validate()
    }

    @Test(expected = IllegalArgumentException::class)
    fun `validate fails with invalid kvCacheType`() {
        NpuLlmConfig(modelPath = "/m.gguf", kvCacheType = "q2_k").validate()
    }

    @Test(expected = IllegalArgumentException::class)
    fun `validate fails with temperature out of range`() {
        NpuLlmConfig(modelPath = "/m.gguf", temperature = 3.0f).validate()
    }

    @Test
    fun `toJson contains all fields`() {
        val cfg = NpuLlmConfig(
            modelPath = "/data/model.gguf",
            contextSize = 512,
            batchSize = 256,
            nThreads = 2,
            nGpuLayers = 32,
            maxTokens = 128,
            topK = 50,
            topP = 0.95f,
            temperature = 0.7f,
            seed = 123,
            flashAttention = false,
            kvCacheType = "f16",
            useMlock = true
        )
        val json = cfg.toJson()

        // Verify JSON string contains all key-value pairs
        assertTrue(json.contains("\"model_path\":\"/data/model.gguf\""))
        assertTrue(json.contains("\"context_size\":512"))
        assertTrue(json.contains("\"batch_size\":256"))
        assertTrue(json.contains("\"n_threads\":2"))
        assertTrue(json.contains("\"n_gpu_layers\":32"))
        assertTrue(json.contains("\"max_tokens\":128"))
        assertTrue(json.contains("\"top_k\":50"))
        assertTrue(json.contains("\"seed\":123"))
        assertTrue(json.contains("\"flash_attention\":false"))
        assertTrue(json.contains("\"kv_cache_type\":\"f16\""))
        assertTrue(json.contains("\"use_mlock\":true"))
    }

    @Test
    fun `NPU_ALL_LAYERS constant is 99`() {
        assertEquals(99, NpuLlmConfig.NPU_ALL_LAYERS)
    }

    @Test
    fun `config for Yi-1_5 6B recommended settings`() {
        val cfg = NpuLlmConfig(
            modelPath = "/data/Yi-1.5-6B-Chat-Q4_K_M.gguf",
            contextSize = 512,
            batchSize = 256,
            flashAttention = true,
            kvCacheType = "q8_0",
            useMlock = false
        )
        cfg.validate()
        assertEquals(512, cfg.contextSize)
        assertEquals(256, cfg.batchSize)
    }

    @Test
    fun `config for Qwen2_5 3B default settings`() {
        val cfg = NpuLlmConfig(
            modelPath = "/data/Qwen2.5-3B-Instruct-Q4_0.gguf"
        )
        cfg.validate()
        assertEquals(0, cfg.contextSize) // auto
    }
}
