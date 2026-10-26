package com.example.qwenagent.engine

import android.content.Context
import com.example.qwenagent.util.AppLog as Log
import com.example.qwenagent.npu.NpuLlmConfig
import com.example.qwenagent.npu.NpuLlmEngine
import com.example.qwenagent.npu.PerfInfo as NpuPerfInfo

/**
 * NpuLlmEngine 래핑 클래스.
 *
 * ModelConfig/GenerateConfig를 NpuLlmConfig API로 변환하고,
 * 에이전트 레이어에 통합 인터페이스를 제공한다.
 *
 * 개선사항 (npu-llm-sample LlmEngine 대비):
 * - 스트리밍 콜백: [generate] 메서드에 onToken 파라미터 추가
 * - KV 캐시 prefix 보존: [clearKvCache] API 노출
 * - Grammar 전달: generate 시그니처에 grammar 파라미터 포함
 */
class LlmEngine {
    private val engine = NpuLlmEngine()

    companion object {
        private const val TAG = "LlmEngine"

        /** Paired <think>...</think> blocks (greedy across newlines) */
        private val THINK_BLOCK_REGEX = Regex("<think>[\\s\\S]*?</think>")

        /** Orphan </think> tag (when <think> was cut off by token limit) */
        private val ORPHAN_THINK_CLOSE_REGEX = Regex("</think>")

        /**
         * Qwen3 thinking 태그를 제거한다.
         *
         * 처리 패턴:
         * - `<think>any content</think>actual` → `actual`
         * - `</think>actual` → `actual`  (orphan closing tag)
         * - `text<think>thinking</think>more` → `textmore`
         *
         * @param output LLM 원본 출력
         * @return thinking 태그가 제거된 깨끗한 출력
         */
        fun stripThinkingTags(output: String): String {
            // 1) Remove paired <think>...</think> blocks
            var result = THINK_BLOCK_REGEX.replace(output, "")
            // 2) Remove orphan </think> tags
            result = ORPHAN_THINK_CLOSE_REGEX.replace(result, "")
            // 3) Trim leading/trailing whitespace
            return result.trim()
        }
    }

    val isLoaded: Boolean get() = engine.isLoaded

    /**
     * 모델 로드.
     *
     * @param context Android Context.
     * @param modelPath GGUF 모델 파일 절대 경로.
     * @param config 모델 로딩 설정.
     * @return 성공 여부.
     */
    suspend fun loadModel(
        context: Context,
        modelPath: String,
        config: ModelConfig = ModelConfig()
    ): Boolean {
        Log.i(TAG, "Loading model: $modelPath")

        // HTP 세션 수 설정 (모델 로드 전)
        NpuLlmEngine.setSessionCount(config.ndev)

        val npuConfig = NpuLlmConfig(
            modelPath = modelPath,
            contextSize = config.contextSize,
            batchSize = config.batchSize,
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
     * 샘플링 파라미터를 GenerateConfig 프리셋에 맞게 업데이트.
     * generate() 전에 호출하여 PLAN/ACTION 모드 전환.
     */
    fun updateSamplingParams(config: GenerateConfig) {
        engine.updateSamplingParams(
            config.topK, config.topP, config.temperature,
            config.repetitionPenalty, config.seed
        )
    }

    /**
     * 텍스트 생성.
     *
     * @param prompt 입력 프롬프트.
     * @param config 생성 설정 (기본값: GenerateConfig()).
     * @param grammar GBNF 문법 문자열 (빈 문자열이면 미적용).
     * @param onToken 스트리밍 토큰 콜백 (null이면 비-스트리밍).
     * @return 전체 생성 결과 문자열.
     */
    suspend fun generate(
        prompt: String,
        config: GenerateConfig = GenerateConfig(),
        grammar: String = "",
        onToken: ((String) -> Unit)? = null
    ): String {
        Log.d(TAG, buildString {
            append("Generate: maxTokens=${config.maxTokens}")
            append(", temp=${config.temperature}")
            append(", topK=${config.topK}")
            append(", topP=${config.topP}")
            append(", repPenalty=${config.repetitionPenalty}")
            append(", grammar=${if (grammar.isEmpty()) "none" else "active"}")
            append(", streaming=${onToken != null}")
        })
        Log.d(TAG, "[[PROMPT]] chars=${prompt.length}\n$prompt")

        if (!isLoaded) return "[error: model not loaded]"

        return try {
            // 생성 전 샘플링 파라미터 동기화
            updateSamplingParams(config)

            // 비-스트리밍 모드 (스트리밍은 C++ JNI 이식 후 활성화)
            // onToken 콜백은 현재 무시됨
            val result = engine.generate(
                prompt = prompt,
                maxTokens = config.maxTokens,
                topK = config.topK,
                topP = config.topP,
                temperature = config.temperature,
                repetitionPenalty = config.repetitionPenalty,
                seed = config.seed,
                grammar = grammar
            )

            val cleaned = stripThinkingTags(result)
            val perf = runCatching { getPerf() }.getOrNull()
            Log.d(TAG, "Generated ${result.length} chars (${result.length - cleaned.length} stripped)" +
                (perf?.let { ", pp=${it.ppTokPerSec} tok/s, tg=${it.tgTokPerSec} tok/s, ptok=${it.nPromptTokens}, gtok=${it.nGeneratedTokens}" } ?: ""))
            Log.d(TAG, "[[OUTPUT]] chars=${cleaned.length}\n$cleaned")
            cleaned
        } catch (e: Exception) {
            Log.e(TAG, "Generation failed", e)
            "[error: generation failed - ${e.message}]"
        }
    }

    /**
     * KV 캐시 정리 (prefix 보존).
     *
     * 시스템 프롬프트의 KV 캐시를 보존하여 매 턴마다
     * 시스템 프롬프트를 재계산하지 않도록 한다.
     *
     * @param keepPrefix 보존할 prefix 토큰 수.
     *   0이면 전체 클리어 (기존 동작).
     */
    fun clearKvCache(keepPrefix: Int = 0) {
        Log.d(TAG, "Clear KV cache, keepPrefix=$keepPrefix")
        engine.clearKvCache(keepPrefix)
    }

    /** 진행 중인 생성 중단. */
    fun stop() {
        Log.d(TAG, "Stop requested")
        engine.stop()
    }

    /** 엔진 리소스 해제. */
    fun release() {
        Log.d(TAG, "Engine released")
        engine.release()
    }

    /** 마지막 생성의 성능 지표. */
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

/** 성능 정보 (앱 레이어용). */
data class PerfInfo(
    val ppTokPerSec: Float = 0f,
    val tgTokPerSec: Float = 0f,
    val nPromptTokens: Int = 0,
    val nGeneratedTokens: Int = 0,
    val loadTimeMs: Float = 0f
)
