package com.example.qwenagent.engine

import org.json.JSONObject

/**
 * 텍스트 생성 파라미터.
 *
 * Qwen3 모델 권장 설정 적용:
 * - temperature: 0.7 (기존 0.1~0.8에서 Qwen3 권장값)
 * - topK: 20 (기존 10~40에서 Qwen3 권장값)
 * - topP: 0.8 (Qwen3 권장)
 * - repetitionPenalty: 1.05 (Qwen3 권장, 신규 추가)
 * - seed: -1 (랜덤, 기존 42 고정에서 변경)
 */
data class GenerateConfig(
    /** 최대 생성 토큰 수. */
    val maxTokens: Int = 512,
    /** 샘플링 온도. */
    val temperature: Float = 0.7f,
    /** Top-K 샘플링. */
    val topK: Int = 20,
    /** Top-P (nucleus) 샘플링. */
    val topP: Float = 0.8f,
    /** 반복 패널티 (Qwen3 권장). */
    val repetitionPenalty: Float = 1.05f,
    /** 랜덤 시드. -1 = 랜덤. */
    val seed: Int = -1,
) {
    fun toJson(): String = JSONObject().apply {
        put("max_tokens", maxTokens)
        put("temperature", temperature.toDouble())
        put("top_k", topK)
        put("top_p", topP.toDouble())
        put("repetition_penalty", repetitionPenalty.toDouble())
        put("seed", seed)
    }.toString()

    companion object {
        /** 계획 수립용 (중간 temperature, 안정적 출력). */
        val PLAN = GenerateConfig(
            maxTokens = 512,
            temperature = 0.7f,
            topK = 20,
            topP = 0.8f,
            repetitionPenalty = 1.05f,
            seed = -1
        )

        /** 도구 호출/액션 실행용 (정확한 구조화 출력). */
        val ACTION = GenerateConfig(
            maxTokens = 768,
            temperature = 0.7f,
            topK = 20,
            topP = 0.8f,
            repetitionPenalty = 1.05f,
            seed = -1
        )

        /** 자유 대화용 (높은 다양성). */
        val CHAT = GenerateConfig(
            maxTokens = 1024,
            temperature = 0.8f,
            topK = 30,
            topP = 0.9f,
            repetitionPenalty = 1.05f,
            seed = -1
        )
    }
}
