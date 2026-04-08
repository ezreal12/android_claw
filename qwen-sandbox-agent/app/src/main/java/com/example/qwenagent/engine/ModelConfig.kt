package com.example.qwenagent.engine

import org.json.JSONObject

/**
 * 모델 로딩 설정.
 *
 * Qwen3-4B Q4_0 기본 설정 적용:
 * - contextSize: 8192 (기존 4096에서 확장)
 * - kvCacheType: "q8_0" (50% 메모리 절감)
 * - ndev: 2 (HTP 세션 수, Qwen3-4B ~2.5GB 모델용)
 */
data class ModelConfig(
    /** 컨텍스트 크기 (KV 캐시 토큰 수). */
    val contextSize: Int = 8192,
    /** 프롬프트 처리 배치 크기. */
    val batchSize: Int = 512,
    /** NPU 오프로드 레이어 수. 99 = 전체. */
    val nGpuLayers: Int = 99,
    /**
     * KV 캐시 양자화 타입.
     * - "f16": 기본 정밀도
     * - "q8_0": 50% 메모리 절감 (기본값)
     * - "q4_0": 75% 절감
     */
    val kvCacheType: String = "q8_0",
    /** HTP 세션 수. 2GB 이상 모델은 2 필요. */
    val ndev: Int = 2,
    /** CPU 디코드 스레드 수. */
    val nThreads: Int = 4,
    /** Flash Attention 활성화. */
    val flashAttn: Boolean = true,
) {
    fun toJson(): String = JSONObject().apply {
        put("context_size", contextSize)
        put("batch_size", batchSize)
        put("n_gpu_layers", nGpuLayers)
        put("kv_cache_type", kvCacheType)
        put("ndev", ndev)
        put("n_threads", nThreads)
        put("flash_attn", flashAttn)
    }.toString()
}
