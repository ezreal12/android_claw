package com.example.npullmengine

import android.content.Context
import com.example.npullmengine.AppLogger as Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * NPU-only LLM inference engine for Qualcomm Hexagon devices.
 *
 * This engine does NOT fall back to CPU or GPU. If the device does not support
 * Hexagon NPU, [init] will throw [UnsupportedOperationException].
 *
 * Usage:
 * ```
 * val engine = NpuLlmEngine()
 * engine.init(context, config)
 * val result = engine.generate("Hello")
 * engine.release()
 * ```
 */
class NpuLlmEngine {

    private var enginePtr: Long = 0L
    private var config: NpuLlmConfig? = null

    val isLoaded: Boolean get() = enginePtr != 0L

    // ── JNI native methods ───────────────────────────────
    private external fun nativeInit(configJson: String): Long
    private external fun nativeGenerate(
        enginePtr: Long, prompt: String, maxTokens: Int,
        topK: Int, topP: Float, temperature: Float, seed: Int,
        grammar: String
    ): String
    private external fun nativeStop(enginePtr: Long)
    private external fun nativeRelease(enginePtr: Long)
    private external fun nativeGetPerf(enginePtr: Long): String

    companion object {
        private const val TAG = "NpuLlmEngine"

        @JvmStatic
        private external fun nativeSetLogPath(path: String)

        @Volatile
        private var npuInitialized = false

        /**
         * Initialize NPU backend. Must be called once before any engine use.
         * Typically in Application.onCreate().
         *
         * @throws UnsupportedOperationException if device has no Hexagon NPU.
         */
        fun initializeNpu(context: Context) {
            if (npuInitialized) return

            if (!NpuInitializer.isHexagonSupported()) {
                throw UnsupportedOperationException(
                    "This device does not support Qualcomm Hexagon NPU. " +
                        "NpuLlmEngine is NPU-only and does not fall back to CPU/GPU."
                )
            }

            if (!NpuInitializer.initialize(context)) {
                throw IllegalStateException("Failed to initialize Hexagon NPU backend")
            }

            System.loadLibrary("npullmengine")
            Log.getLogFilePath()?.let { nativeSetLogPath(it) }
            npuInitialized = true
        }
    }

    /**
     * Load model with the given configuration.
     *
     * HTP sessions are created once per process (singleton). If a previous model
     * is loaded, it is released first. The same sessions are reused for the new model.
     *
     * @throws UnsupportedOperationException if NPU is not initialized.
     * @throws IllegalStateException if model loading fails.
     */
    suspend fun init(context: Context, cfg: NpuLlmConfig): Boolean =
        withContext(Dispatchers.IO) {
            if (!npuInitialized) {
                initializeNpu(context)
            }

            // Release previous engine if loaded (sessions persist and are reused)
            if (enginePtr != 0L) {
                Log.i(TAG, "Releasing previous engine before re-init")
                nativeRelease(enginePtr)
                enginePtr = 0L
            }

            cfg.validate()
            config = cfg

            enginePtr = nativeInit(cfg.toJson())
            if (enginePtr == 0L) {
                throw IllegalStateException(
                    "Failed to load model: ${cfg.modelPath}. " +
                        "Ensure the file exists and is a valid GGUF model."
                )
            }
            Log.i(TAG, "Model loaded successfully")
            true
        }

    /**
     * Generate text from prompt.
     *
     * @param prompt Input prompt text.
     * @param maxTokens Override max tokens (0 = use config default).
     * @return Generated text.
     */
    suspend fun generate(prompt: String, maxTokens: Int = 0, grammar: String = ""): String =
        withContext(Dispatchers.IO) {
            if (enginePtr == 0L) error("Engine not initialized. Call init() first.")
            val cfg = config ?: error("Config not set")
            val tokens = if (maxTokens > 0) maxTokens else cfg.maxTokens

            val result = nativeGenerate(
                enginePtr, prompt, tokens,
                cfg.topK, cfg.topP, cfg.temperature, cfg.seed,
                grammar
            )
            result.replace('\u0000', ' ')
        }

    /**
     * Update sampling parameters at runtime without reloading the model.
     * Used to switch between CHAT and TOOL_CALLING presets per-generation.
     */
    fun updateSamplingParams(topK: Int, topP: Float, temperature: Float, seed: Int) {
        config = config?.copy(topK = topK, topP = topP, temperature = temperature, seed = seed)
    }

    /** Request the engine to stop ongoing generation. */
    fun stop() {
        if (enginePtr != 0L) nativeStop(enginePtr)
    }

    /** Release all native resources. */
    fun release() {
        if (enginePtr != 0L) {
            nativeRelease(enginePtr)
            enginePtr = 0L
            config = null
        }
    }

    /** Get performance metrics from the last generation. */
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
        } catch (_: Exception) {
            PerfInfo()
        }
    }
}

/** Performance information from the native engine. */
data class PerfInfo(
    val ppTokPerSec: Float = 0f,
    val tgTokPerSec: Float = 0f,
    val nPromptTokens: Int = 0,
    val nGeneratedTokens: Int = 0,
    val loadTimeMs: Float = 0f
)
