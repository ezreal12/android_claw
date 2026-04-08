package com.example.qwenagent.npu

import org.json.JSONObject

/**
 * NPU LLM 엔진 설정.
 *
 * npu-llm-sample의 NpuLlmConfig 기반이며 다음 개선 적용:
 * - contextSize 기본값: 0(auto) → 8192 (Qwen3-4B 권장)
 * - kvCacheType 기본값: "q8_0" (50% 메모리 절감)
 * - repetitionPenalty 추가 (Qwen3 권장 1.05)
 */
data class NpuLlmConfig(
    // -- Model --------------------------------------------------------
    /** GGUF 모델 파일 절대 경로. */
    val modelPath: String,

    // -- Context / Memory ---------------------------------------------
    /** 컨텍스트 크기 (KV 캐시 토큰 수). 0 = 모델 파일 크기 기반 자동 감지. */
    val contextSize: Int = 8192,
    /** 프롬프트 처리 배치 크기. 0 = 자동. */
    val batchSize: Int = 512,
    /** CPU 디코드 스레드 수. */
    val nThreads: Int = 4,

    // -- NPU ----------------------------------------------------------
    /** NPU 오프로드 레이어 수. 99 = 전체. */
    val nGpuLayers: Int = NPU_ALL_LAYERS,

    // -- Generation ---------------------------------------------------
    /** 호출당 최대 생성 토큰 수 (per-call override 가능). */
    val maxTokens: Int = 512,
    /** Top-K 샘플링. */
    val topK: Int = 20,
    /** Top-P (nucleus) 샘플링. */
    val topP: Float = 0.8f,
    /** 샘플링 온도. */
    val temperature: Float = 0.7f,
    /** 반복 패널티 (Qwen3 권장). */
    val repetitionPenalty: Float = 1.05f,
    /** 랜덤 시드. -1 = 랜덤. */
    val seed: Int = -1,

    // -- Memory Optimization ------------------------------------------
    /** Flash Attention 활성화 (compute buffer 메모리 절감). */
    val flashAttention: Boolean = true,
    /**
     * KV 캐시 양자화 타입:
     * - "f16": 기본 정밀도
     * - "q8_0": 50% 메모리 절감 (기본값)
     * - "q4_0": 75% 절감, 품질 저하
     */
    val kvCacheType: String = KV_TYPE_Q8_0,
    /** 모델을 물리 RAM에 고정. 모바일에서는 false 권장. */
    val useMlock: Boolean = false,
) {
    companion object {
        const val NPU_ALL_LAYERS = 99

        const val KV_TYPE_F16 = "f16"
        const val KV_TYPE_Q8_0 = "q8_0"
        const val KV_TYPE_Q4_0 = "q4_0"
    }

    /** JNI 전달용 JSON 직렬화. */
    fun toJson(): String {
        val obj = JSONObject()
        obj.put("model_path", modelPath)
        obj.put("context_size", contextSize)
        obj.put("batch_size", batchSize)
        obj.put("n_threads", nThreads)
        obj.put("n_gpu_layers", nGpuLayers)
        obj.put("max_tokens", maxTokens)
        obj.put("top_k", topK)
        obj.put("top_p", topP.toDouble())
        obj.put("temperature", temperature.toDouble())
        obj.put("repetition_penalty", repetitionPenalty.toDouble())
        obj.put("seed", seed)
        obj.put("flash_attention", flashAttention)
        obj.put("kv_cache_type", kvCacheType)
        obj.put("use_mlock", useMlock)
        return obj.toString()
    }

    /** 설정값 유효성 검사. 잘못된 값이면 [IllegalArgumentException] 발생. */
    fun validate() {
        require(modelPath.isNotBlank()) { "modelPath must not be blank" }
        require(contextSize >= 0) { "contextSize must be >= 0 (0 = auto)" }
        require(batchSize >= 0) { "batchSize must be >= 0 (0 = auto)" }
        require(nThreads in 1..16) { "nThreads must be 1..16" }
        require(nGpuLayers in 1..99) { "nGpuLayers must be 1..99" }
        require(maxTokens in 1..8192) { "maxTokens must be 1..8192" }
        require(topK in 1..1000) { "topK must be 1..1000" }
        require(topP in 0f..1f) { "topP must be 0.0..1.0" }
        require(temperature in 0f..2f) { "temperature must be 0.0..2.0" }
        require(repetitionPenalty in 0.5f..2f) { "repetitionPenalty must be 0.5..2.0" }
        require(kvCacheType in listOf(KV_TYPE_F16, KV_TYPE_Q8_0, KV_TYPE_Q4_0)) {
            "kvCacheType must be one of: $KV_TYPE_F16, $KV_TYPE_Q8_0, $KV_TYPE_Q4_0"
        }
    }
}
