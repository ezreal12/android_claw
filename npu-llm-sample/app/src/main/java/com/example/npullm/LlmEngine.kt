package com.example.npullm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Performance information returned by the native engine.
 */
data class PerfInfo(
    val ppTokPerSec: Float = 0f,
    val tgTokPerSec: Float = 0f,
    val nPromptTokens: Int = 0,
    val nGeneratedTokens: Int = 0,
    val loadTimeMs: Float = 0f
)

/**
 * Kotlin wrapper around the native LLM engine (JNI).
 *
 * Usage:
 * ```
 * val engine = LlmEngine()
 * engine.loadModel("/path/to/model.gguf", useNpu = true)
 * val result = engine.generate("Hello, ", maxTokens = 128)
 * engine.release()
 * ```
 */
class LlmEngine {

    /** Pointer to the native LlmEngine instance (0 means not loaded). */
    private var enginePtr: Long = 0L

    // ------------------------------------------------------------------
    // JNI native methods – signatures must match llm_jni.cpp
    // ------------------------------------------------------------------
    private external fun nativeLoadModel(modelPath: String, nGpuLayers: Int): Long
    private external fun nativeGenerate(enginePtr: Long, prompt: String, maxTokens: Int): String
    private external fun nativeStop(enginePtr: Long)
    private external fun nativeRelease(enginePtr: Long)
    private external fun nativeGetPerf(enginePtr: Long): String

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /** Whether a model is currently loaded. */
    val isLoaded: Boolean get() = enginePtr != 0L

    /**
     * Load a GGUF model from [modelPath].
     * Always uses NPU (nGpuLayers=99). CPU-only mode is not supported.
     *
     * @param modelPath Absolute path to the .gguf model file.
     * @return true if the model was loaded successfully.
     */
    suspend fun loadModel(modelPath: String): Boolean =
        withContext(Dispatchers.IO) {
            enginePtr = nativeLoadModel(modelPath, NPU_GPU_LAYERS)
            enginePtr != 0L
        }

    companion object {
        /** Always offload all layers to NPU. CPU fallback is not supported. */
        private const val NPU_GPU_LAYERS = 99

        init {
            System.loadLibrary("npullm")
        }
    }

    /**
     * Generate text from [prompt].
     *
     * This is a blocking call dispatched on [Dispatchers.IO].
     *
     * @param prompt    The input prompt.
     * @param maxTokens Maximum number of tokens to generate.
     * @return The generated text, or an error message.
     */
    suspend fun generate(prompt: String, maxTokens: Int = 256): String =
        withContext(Dispatchers.IO) {
            if (enginePtr == 0L) return@withContext "[오류: 모델 미로딩]"
            try {
                val result = nativeGenerate(enginePtr, prompt, maxTokens)
                // Replace null characters that could cause display issues
                result.replace('\u0000', ' ')
            } catch (e: Exception) {
                "[오류: 생성 실패 - ${e.message}]"
            }
        }

    /**
     * Request the native engine to stop ongoing generation.
     */
    fun stop() {
        if (enginePtr != 0L) nativeStop(enginePtr)
    }

    /**
     * Release all native resources. After this call [isLoaded] returns false.
     */
    fun release() {
        if (enginePtr != 0L) {
            nativeRelease(enginePtr)
            enginePtr = 0L
        }
    }

    /**
     * Retrieve the latest performance metrics from the native engine.
     *
     * JSON keys emitted by llm_jni.cpp:
     *   pp_tok_s, tg_tok_s, n_prompt_tokens, n_generated_tokens, load_time_ms
     */
    fun getPerf(): PerfInfo {
        if (enginePtr == 0L) return PerfInfo()
        val json = nativeGetPerf(enginePtr)
        return try {
            val obj = JSONObject(json)
            PerfInfo(
                ppTokPerSec = obj.optDouble("pp_tok_s", 0.0).toFloat(),
                tgTokPerSec = obj.optDouble("tg_tok_s", 0.0).toFloat(),
                nPromptTokens = obj.optInt("n_prompt_tokens", 0),
                nGeneratedTokens = obj.optInt("n_generated_tokens", 0),
                loadTimeMs = obj.optDouble("load_time_ms", 0.0).toFloat()
            )
        } catch (e: Exception) {
            PerfInfo()
        }
    }

}
