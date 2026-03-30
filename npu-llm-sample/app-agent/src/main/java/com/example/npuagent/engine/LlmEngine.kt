package com.example.npuagent.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class LlmEngine {
    private var enginePtr: Long = 0L

    // JNI native methods
    private external fun nativeLoadModel(modelPath: String, modelConfigJson: String): Long
    private external fun nativeGenerate(enginePtr: Long, prompt: String, generateConfigJson: String): String
    private external fun nativeStop(enginePtr: Long)
    private external fun nativeRelease(enginePtr: Long)
    private external fun nativeGetPerf(enginePtr: Long): String

    val isLoaded: Boolean get() = enginePtr != 0L

    suspend fun loadModel(modelPath: String, config: ModelConfig): Boolean =
        withContext(Dispatchers.IO) {
            if (enginePtr != 0L) {
                release()
            }
            enginePtr = nativeLoadModel(modelPath, config.toJson())
            enginePtr != 0L
        }

    suspend fun generate(prompt: String, config: GenerateConfig = GenerateConfig()): String =
        withContext(Dispatchers.IO) {
            if (enginePtr == 0L) return@withContext "[오류: 모델 미로딩]"
            try {
                val result = nativeGenerate(enginePtr, prompt, config.toJson())
                result.replace('\u0000', ' ')
            } catch (e: Exception) {
                "[오류: 생성 실패 - ${e.message}]"
            }
        }

    fun stop() {
        if (enginePtr != 0L) nativeStop(enginePtr)
    }

    fun release() {
        if (enginePtr != 0L) {
            nativeRelease(enginePtr)
            enginePtr = 0L
        }
    }

    fun getPerf(): PerfInfo {
        if (enginePtr == 0L) return PerfInfo()
        val json = nativeGetPerf(enginePtr)
        return PerfInfo.fromJson(json)
    }

    companion object {
        init {
            System.loadLibrary("npuagent")
        }
    }
}
