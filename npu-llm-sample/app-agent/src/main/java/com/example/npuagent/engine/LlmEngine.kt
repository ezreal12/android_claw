package com.example.npuagent.engine

import android.content.Context
import com.example.npullmengine.AppLogger as Log
import com.example.npullmengine.NpuLlmConfig
import com.example.npullmengine.NpuLlmEngine

/**
 * Wrapper around NpuLlmEngine that adapts our ModelConfig/GenerateConfig
 * to the engine library's NpuLlmConfig API.
 */
class LlmEngine {
    private val engine = NpuLlmEngine()

    companion object {
        private const val TAG = "LlmEngine"
    }

    val isLoaded: Boolean get() = engine.isLoaded

    suspend fun loadModel(
        context: Context,
        modelPath: String,
        config: ModelConfig
    ): Boolean {
        Log.i(TAG, "Loading model: $modelPath")
        val npuConfig = NpuLlmConfig(
            modelPath = modelPath,
            contextSize = config.nCtx,
            batchSize = config.nBatch,
            nThreads = config.nThreads,
            nGpuLayers = config.nGpuLayers,
            flashAttention = config.flashAttn,
            kvCacheType = config.kvCacheType
        )
        return try {
            engine.init(context, npuConfig)
            Log.i(TAG, "Model loaded successfully")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load model", e)
            false
        }
    }

    /**
     * Update the underlying engine's sampling parameters to match a GenerateConfig preset.
     * Call this before generate() to switch between CHAT and TOOL_CALLING modes.
     */
    fun updateSamplingParams(config: GenerateConfig) {
        engine.updateSamplingParams(config.topK, config.topP, config.temperature, config.seed)
    }

    suspend fun generate(prompt: String, config: GenerateConfig = GenerateConfig(), grammar: String = ""): String {
        Log.d(TAG, "Generate: maxTokens=${config.maxTokens}, temp=${config.temperature}, topK=${config.topK}, grammar=${if (grammar.isEmpty()) "none" else "active"}")
        if (!isLoaded) return "[오류: 모델 미로딩]"
        return try {
            // Update engine's sampling params to match this config before generating
            updateSamplingParams(config)
            val result = engine.generate(prompt, config.maxTokens, grammar)
            Log.d(TAG, "Generated ${result.length} chars")
            result
        } catch (e: Exception) {
            Log.e(TAG, "Generation failed", e)
            "[오류: 생성 실패 - ${e.message}]"
        }
    }

    fun stop() {
        Log.d(TAG, "Stop requested")
        engine.stop()
    }

    fun release() {
        Log.d(TAG, "Engine released")
        engine.release()
    }

    fun getPerf(): PerfInfo {
        val p = engine.getPerf()
        Log.d(TAG, "Perf: ${p.tgTokPerSec} tok/s")
        return PerfInfo(
            ppTokPerSec = p.ppTokPerSec,
            tgTokPerSec = p.tgTokPerSec,
            nPromptTokens = p.nPromptTokens,
            nGeneratedTokens = p.nGeneratedTokens,
            loadTimeMs = p.loadTimeMs
        )
    }
}
