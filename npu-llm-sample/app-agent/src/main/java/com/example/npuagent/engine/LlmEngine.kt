package com.example.npuagent.engine

import android.content.Context
import com.example.npullmengine.NpuLlmConfig
import com.example.npullmengine.NpuLlmEngine

/**
 * Wrapper around NpuLlmEngine that adapts our ModelConfig/GenerateConfig
 * to the engine library's NpuLlmConfig API.
 */
class LlmEngine {
    private val engine = NpuLlmEngine()

    val isLoaded: Boolean get() = engine.isLoaded

    suspend fun loadModel(context: Context, modelPath: String, config: ModelConfig): Boolean {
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
            true
        } catch (e: Exception) {
            false
        }
    }

    suspend fun generate(prompt: String, config: GenerateConfig = GenerateConfig()): String {
        if (!isLoaded) return "[오류: 모델 미로딩]"
        return try {
            // Update engine's internal config for this generation
            engine.generate(prompt, config.maxTokens)
        } catch (e: Exception) {
            "[오류: 생성 실패 - ${e.message}]"
        }
    }

    fun stop() = engine.stop()

    fun release() = engine.release()

    fun getPerf(): PerfInfo {
        val p = engine.getPerf()
        return PerfInfo(
            ppTokPerSec = p.ppTokPerSec,
            tgTokPerSec = p.tgTokPerSec,
            nPromptTokens = p.nPromptTokens,
            nGeneratedTokens = p.nGeneratedTokens,
            loadTimeMs = p.loadTimeMs
        )
    }
}
