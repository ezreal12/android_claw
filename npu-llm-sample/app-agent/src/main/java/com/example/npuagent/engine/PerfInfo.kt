package com.example.npuagent.engine

import org.json.JSONObject

data class PerfInfo(
    val ppTokPerSec: Float = 0f,
    val tgTokPerSec: Float = 0f,
    val nPromptTokens: Int = 0,
    val nGeneratedTokens: Int = 0,
    val loadTimeMs: Float = 0f
) {
    companion object {
        fun fromJson(json: String): PerfInfo {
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
}
