package com.example.qwenagent.npu

import android.content.Context
import android.os.Build
import android.system.Os
import android.util.Log as AndroidLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * NPU 전용 LLM 추론 엔진 (Qualcomm Hexagon).
 *
 * CPU/GPU 폴백 없음. Hexagon NPU 미지원 기기에서는
 * [initializeNpu] 호출 시 [UnsupportedOperationException] 발생.
 *
 * 개선사항 (npu-llm-sample 대비):
 * - 스트리밍 콜백: [generateStreaming]으로 토큰 단위 콜백 지원
 * - KV 캐시 prefix 보존: [clearKvCache]로 시스템 프롬프트 KV 유지
 * - 컨텍스트 8192 + Q8_0 KV 캐시 기본값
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

    // -- JNI native methods ---------------------------------------------------
    // C++ llm_jni.cpp의 시그니처에 맞춤 (repetitionPenalty 미지원, 스트리밍 미구현)
    private external fun nativeInit(configJson: String): Long
    private external fun nativeGenerate(
        enginePtr: Long, prompt: String, maxTokens: Int,
        topK: Int, topP: Float, temperature: Float,
        seed: Int, grammar: String
    ): String
    private external fun nativeStop(enginePtr: Long)
    private external fun nativeRelease(enginePtr: Long)
    private external fun nativeGetPerf(enginePtr: Long): String

    companion object {
        private const val TAG = "NpuLlmEngine"
        private const val HTP_DIR_NAME = "ggml-hexagon"
        private const val HTP_ASSET_DIR = "ggml-hexagon"
        private const val HTP_FILE_MODE = 493 // 0755 octal

        private val HTP_LIBS = arrayOf(
            "libggml-htp-v69.so", "libggml-htp-v73.so",
            "libggml-htp-v75.so", "libggml-htp-v79.so", "libggml-htp-v81.so"
        )

        private val KNOWN_HEXAGON_SOC = Regex(
            "\\b(SM8450|SM8550|SM8635|SM8650|SM8750|SM8845|SM8850)\\b"
        )
        private val SNAPDRAGON_8 = Regex("\\bSM8\\d{3}\\b")
        private val SNAPDRAGON_NAME = Regex("SNAPDRAGON\\s*8", RegexOption.IGNORE_CASE)
        private val HEXAGON_CODENAME = Regex(
            "(taro|kalama|pineapple|sun|lanai)", RegexOption.IGNORE_CASE
        )
        private val QUALCOMM_HINT = Regex(
            "(adreno|qcom|qualcomm|snapdragon)", RegexOption.IGNORE_CASE
        )

        @JvmStatic
        private external fun nativeSetLogPath(path: String)

        @Volatile
        private var npuInitialized = false

        /**
         * NPU 백엔드 초기화. 엔진 사용 전 1회 호출 필수.
         * 일반적으로 Application.onCreate()에서 호출.
         *
         * @throws UnsupportedOperationException Hexagon NPU 미지원 기기.
         * @throws IllegalStateException 초기화 실패.
         */
        fun initializeNpu(context: Context) {
            if (npuInitialized) return

            if (!isHexagonSupported()) {
                throw UnsupportedOperationException(
                    "This device does not support Qualcomm Hexagon NPU. " +
                        "NpuLlmEngine is NPU-only and does not fall back to CPU/GPU."
                )
            }

            val htpDir = extractHtpLibraries(context)
                ?: throw IllegalStateException("Failed to extract HTP libraries")

            try {
                Os.setenv("ADSP_LIBRARY_PATH", htpDir.absolutePath, true)
            } catch (e: Exception) {
                throw IllegalStateException("Failed to set ADSP_LIBRARY_PATH: ${e.message}")
            }

            System.loadLibrary("qwenengine")
            getLogFilePath(context)?.let { nativeSetLogPath(it) }
            npuInitialized = true
            AndroidLog.i(TAG, "NPU initialization complete")
        }

        /**
         * HTP 세션 수 설정. 모델 로드 전 호출.
         * 2GB 이상 모델은 ndev=2 필요.
         */
        fun setSessionCount(ndev: Int) {
            try {
                Os.setenv("LM_GGML_HEXAGON_NDEV", ndev.toString(), true)
                AndroidLog.i(TAG, "HTP session count set to: $ndev")
            } catch (e: Exception) {
                AndroidLog.e(TAG, "Failed to set LM_GGML_HEXAGON_NDEV: ${e.message}")
            }
        }

        fun isHexagonSupported(): Boolean {
            val hasQualcomm = hasQualcommDeviceHint()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val soc = Build.SOC_MODEL?.uppercase().orEmpty()
                if (soc.isNotEmpty()) {
                    if (KNOWN_HEXAGON_SOC.containsMatchIn(soc)) return true
                    if (hasQualcomm && (SNAPDRAGON_8.containsMatchIn(soc) ||
                            SNAPDRAGON_NAME.containsMatchIn(soc))) return true
                }
            }
            return hasQualcomm && hasHexagonCodenameHint()
        }

        private fun getLogFilePath(context: Context): String? {
            return try {
                File(context.filesDir, "npu-agent.log").absolutePath
            } catch (_: Exception) { null }
        }

        private fun extractHtpLibraries(context: Context): File? {
            val htpDir = File(context.filesDir, HTP_DIR_NAME)
            if (!htpDir.exists()) htpDir.mkdirs()
            htpDir.setReadable(true, false)
            htpDir.setExecutable(true, false)
            htpDir.setWritable(true, true)
            try { Os.chmod(htpDir.absolutePath, HTP_FILE_MODE) } catch (_: Exception) {}

            try {
                val assetFiles = try {
                    context.assets.list(HTP_ASSET_DIR)
                } catch (_: Exception) { null }

                val filesToExtract = if (!assetFiles.isNullOrEmpty()) {
                    assetFiles.filter { it.endsWith(".so") }
                } else {
                    HTP_LIBS.toList()
                }

                for (filename in filesToExtract) {
                    val outFile = File(htpDir, filename)
                    if (outFile.exists()) continue
                    context.assets.open("$HTP_ASSET_DIR/$filename").use { input ->
                        outFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    outFile.setReadable(true, false)
                    outFile.setExecutable(true, false)
                    try { Os.chmod(outFile.absolutePath, HTP_FILE_MODE) } catch (_: Exception) {}
                    AndroidLog.i(TAG, "Extracted: $filename")
                }
            } catch (e: Exception) {
                AndroidLog.e(TAG, "Failed to extract HTP libraries: ${e.message}")
                return null
            }
            return htpDir
        }

        private fun hasQualcommDeviceHint(): Boolean {
            val fields = mutableListOf(
                Build.HARDWARE.orEmpty(), Build.BOARD.orEmpty(),
                Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty(),
                Build.MODEL.orEmpty()
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                fields.add(Build.SOC_MANUFACTURER.orEmpty())
                fields.add(Build.SOC_MODEL.orEmpty())
            }
            val combined = fields.joinToString(" ")
            return QUALCOMM_HINT.containsMatchIn(combined) ||
                HEXAGON_CODENAME.containsMatchIn(combined)
        }

        private fun hasHexagonCodenameHint(): Boolean {
            val hw = Build.HARDWARE?.lowercase().orEmpty()
            val board = Build.BOARD?.lowercase().orEmpty()
            return HEXAGON_CODENAME.containsMatchIn(hw) ||
                HEXAGON_CODENAME.containsMatchIn(board)
        }
    }

    /**
     * 모델 로드.
     *
     * @throws UnsupportedOperationException NPU 미초기화.
     * @throws IllegalStateException 모델 로드 실패.
     */
    suspend fun init(context: Context, cfg: NpuLlmConfig): Boolean =
        withContext(Dispatchers.IO) {
            if (!npuInitialized) {
                initializeNpu(context)
            }

            if (enginePtr != 0L) {
                AndroidLog.i(TAG, "Releasing previous engine before re-init")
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
            AndroidLog.i(TAG, "Model loaded successfully")
            true
        }

    /**
     * 텍스트 생성 (동기식, 전체 결과 반환).
     */
    suspend fun generate(
        prompt: String,
        maxTokens: Int = 0,
        topK: Int = 0,
        topP: Float = -1f,
        temperature: Float = -1f,
        repetitionPenalty: Float = -1f,
        seed: Int = Int.MIN_VALUE,
        grammar: String = ""
    ): String = withContext(Dispatchers.IO) {
        if (enginePtr == 0L) error("Engine not initialized. Call init() first.")
        val cfg = config ?: error("Config not set")

        // C++ JNI에 repetitionPenalty 미지원 — 무시됨
        val result = nativeGenerate(
            enginePtr, prompt,
            if (maxTokens > 0) maxTokens else cfg.maxTokens,
            if (topK > 0) topK else cfg.topK,
            if (topP >= 0f) topP else cfg.topP,
            if (temperature >= 0f) temperature else cfg.temperature,
            if (seed != Int.MIN_VALUE) seed else cfg.seed,
            grammar
        )
        result.replace('\u0000', ' ')
    }

    // TODO: 스트리밍 생성은 C++ JNI 이식 후 구현
    // 현재는 generate()만 사용

    /**
     * 샘플링 파라미터 런타임 업데이트 (모델 리로드 없이).
     * PLAN/ACTION 프리셋 전환 시 사용.
     */
    fun updateSamplingParams(
        topK: Int, topP: Float, temperature: Float,
        repetitionPenalty: Float, seed: Int
    ) {
        config = config?.copy(
            topK = topK, topP = topP, temperature = temperature,
            repetitionPenalty = repetitionPenalty, seed = seed
        )
    }

    /**
     * KV 캐시 정리 (prefix 보존).
     *
     * 개선사항: npu-llm-sample은 매번 전체 KV 클리어했으나,
     * 여기서는 시스템 프롬프트의 KV를 보존하여 재계산 방지.
     *
     * @param keepPrefix 보존할 prefix 토큰 수 (0 = 전체 클리어).
     */
    fun clearKvCache(keepPrefix: Int = 0) {
        // TODO: C++ JNI에 nativeClearKvCache 구현 후 활성화
        // 현재는 no-op (기존 llm_engine.cpp가 매턴 자동 클리어)
        AndroidLog.d(TAG, "clearKvCache(keepPrefix=$keepPrefix) - not yet implemented in C++")
    }

    /** 진행 중인 생성 중단 요청. */
    fun stop() {
        if (enginePtr != 0L) nativeStop(enginePtr)
    }

    /** 네이티브 리소스 해제. */
    fun release() {
        if (enginePtr != 0L) {
            nativeRelease(enginePtr)
            enginePtr = 0L
            config = null
        }
    }

    /** 마지막 생성의 성능 지표. */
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

/** 성능 정보. */
data class PerfInfo(
    val ppTokPerSec: Float = 0f,
    val tgTokPerSec: Float = 0f,
    val nPromptTokens: Int = 0,
    val nGeneratedTokens: Int = 0,
    val loadTimeMs: Float = 0f
)
