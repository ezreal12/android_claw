package com.example.npuagent.engine

import org.json.JSONObject

data class GenerateConfig(
    val maxTokens: Int = 256,
    val temperature: Float = 0.8f,
    val topK: Int = 40,
    val topP: Float = 0.9f,
    val seed: Int = 42
) {
    fun toJson(): String = JSONObject().apply {
        put("max_tokens", maxTokens)
        put("temperature", temperature.toDouble())
        put("top_k", topK)
        put("top_p", topP.toDouble())
        put("seed", seed)
    }.toString()

    companion object {
        /** 도구 호출용 (낮은 temperature, 정확한 출력) */
        val TOOL_CALLING = GenerateConfig(
            maxTokens = 512,
            temperature = 0.1f,
            topK = 10,
            topP = 0.9f,
            seed = 42
        )
        /** 에이전틱 루프 전용 (도구 호출 + 텍스트 응답 겸용) */
        val AGENT = GenerateConfig(
            maxTokens = 1024,
            temperature = 0.1f,
            topK = 10,
            topP = 0.9f,
            seed = 42
        )
        /** 자유 대화용 */
        val CHAT = GenerateConfig(
            maxTokens = 1024,
            temperature = 0.8f,
            topK = 40,
            topP = 0.9f,
            seed = 42
        )
    }
}
