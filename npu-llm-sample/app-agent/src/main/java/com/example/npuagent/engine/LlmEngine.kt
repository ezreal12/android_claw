package com.example.npuagent.engine

import android.content.Context
import android.util.Log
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

    suspend fun generate(prompt: String, config: GenerateConfig = GenerateConfig()): String {
        Log.d(TAG, "Generate: maxTokens=${config.maxTokens}")
        if (!isLoaded) return "[오류: 모델 미로딩]"
        return try {
            // Update engine's internal config for this generation
            val result = engine.generate(prompt, config.maxTokens)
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
