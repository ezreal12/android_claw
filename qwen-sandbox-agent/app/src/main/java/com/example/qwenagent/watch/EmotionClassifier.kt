package com.example.qwenagent.watch

import com.example.qwenagent.util.AppLog as Log

/**
 * 텍스트에서 감정 키워드를 추출하여 워치 감정을 분류하는 유틸리티.
 *
 * watch_notify 도구에서 emotion 파라미터가 없거나 기본값일 때,
 * 메시지 텍스트의 키워드로 적절한 감정을 자동 선택한다.
 *
 * 모든 키워드는 영어 (Qwen에게 전달되는 프롬프트가 영어이므로).
 */
object EmotionClassifier {

    private const val TAG = "EmotionClassifier"

    private val keywords = mapOf(
        "STAR" to listOf("finished", "all done", "task complete", "all steps", "successfully"),
        "HAPPY" to listOf("success", "completed", "done", "found", "created", "installed",
            "saved", "written", "good", "great", "works", "ready", "passed"),
        "SAD" to listOf("error", "failed", "not found", "unable", "denied", "missing",
            "cannot", "couldn't", "impossible", "broken", "corrupt"),
        "SURPRISED" to listOf("unexpected", "warning", "changed", "different", "new",
            "strange", "unusual", "interesting"),
        "CURIOUS" to listOf("searching", "checking", "looking", "analyzing", "reading",
            "investigating", "scanning", "exploring")
    )

    /**
     * 텍스트에서 감정을 분류한다.
     *
     * @param text 분류할 텍스트 (LLM 출력 또는 도구 결과)
     * @return 감정 문자열 (STAR, HAPPY, SAD, SURPRISED, CURIOUS 중 하나).
     *         매칭되는 키워드가 없으면 "HAPPY" 기본값.
     */
    fun classify(text: String): String {
        val lower = text.lowercase()

        val scores = keywords.mapValues { (_, kws) ->
            kws.count { lower.contains(it) }
        }

        val best = scores.maxByOrNull { it.value }

        val result = if (best != null && best.value > 0) best.key else "HAPPY"

        Log.d(TAG, "Classified '${text.take(50)}...' → $result " +
            "(scores: ${scores.filter { it.value > 0 }})")

        return result
    }
}
