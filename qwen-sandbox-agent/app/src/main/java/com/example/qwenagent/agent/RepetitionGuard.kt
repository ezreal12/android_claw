package com.example.qwenagent.agent

import com.example.qwenagent.util.AppLog as Log

/**
 * Phase 3 최종 응답의 반복 패턴 감지 및 절단.
 *
 * Layer 1 (C++ sampler의 repetitionPenalty)이 1차 방어이고,
 * 이 클래스가 2차 방어(안전망) 역할을 한다.
 *
 * 2단계 감지:
 * 1. 문장 단위: 동일 문장 3회 이상 반복 시 최초 반복 전까지 유지
 * 2. N-gram 슬라이딩 윈도우: 10단어 구간 3회 이상 반복 시 절단
 */
object RepetitionGuard {

    private const val TAG = "RepetitionGuard"

    /** 문장 반복 감지 임계값 */
    private const val SENTENCE_REPEAT_THRESHOLD = 3

    /** N-gram 반복 감지 임계값 */
    private const val NGRAM_REPEAT_THRESHOLD = 3

    /** N-gram 윈도우 크기 (단어 수) */
    private const val NGRAM_WINDOW_SIZE = 10

    /** 감지 최소 텍스트 길이 */
    private const val MIN_TEXT_LENGTH = 50

    /**
     * 생성된 텍스트에서 반복 패턴을 감지하고 절단한다.
     *
     * @param text LLM이 생성한 원본 텍스트
     * @param stepSummaries 폴백 응답에 사용할 스텝 요약 목록
     * @return 반복이 감지되면 절단된 텍스트, 아니면 원본 반환
     */
    fun sanitize(text: String, stepSummaries: List<String>): String {
        if (text.length < MIN_TEXT_LENGTH) return text

        // 감지 1: 문장 단위 반복
        detectSentenceRepetition(text)?.let { firstRepeatIdx ->
            Log.w(TAG, "문장 반복 감지: index=$firstRepeatIdx")
            val sentences = splitSentences(text)
            val unique = sentences.take(firstRepeatIdx)
            val truncated = unique.joinToString(". ").trimEnd('.') + "."
            return buildFallbackResponse(truncated, stepSummaries)
        }

        // 감지 2: N-gram 슬라이딩 윈도우 반복
        detectNgramRepetition(text)?.let { maxRepeat ->
            Log.w(TAG, "N-gram 반복 감지: max=$maxRepeat")
            val halfLength = text.length / 2
            val truncated = text.take(halfLength).substringBeforeLast(' ')
            return buildFallbackResponse(truncated, stepSummaries)
        }

        return text
    }

    private fun splitSentences(text: String): List<String> =
        text.split(Regex("[.!?。！？\\n]+"))
            .map { it.trim() }
            .filter { it.length > 5 }

    /**
     * 문장 단위 반복을 감지한다.
     * @return 최초 반복이 시작된 문장 인덱스, 없으면 null
     */
    private fun detectSentenceRepetition(text: String): Int? {
        val sentences = splitSentences(text)
        if (sentences.size < SENTENCE_REPEAT_THRESHOLD) return null

        val seen = mutableMapOf<String, Int>()
        for ((idx, sentence) in sentences.withIndex()) {
            val normalized = sentence.lowercase().trim()
            val count = (seen[normalized] ?: 0) + 1
            seen[normalized] = count
            if (count >= SENTENCE_REPEAT_THRESHOLD) return idx
        }
        return null
    }

    /**
     * N-gram 슬라이딩 윈도우 반복을 감지한다.
     * @return 최대 반복 횟수 (임계값 이상일 때만), 없으면 null
     */
    private fun detectNgramRepetition(text: String): Int? {
        val words = text.split(Regex("\\s+"))
        if (words.size < NGRAM_WINDOW_SIZE * 2) return null

        val ngrams = mutableMapOf<String, Int>()
        for (i in 0..words.size - NGRAM_WINDOW_SIZE) {
            val ngram = words.subList(i, i + NGRAM_WINDOW_SIZE).joinToString(" ")
            ngrams[ngram] = (ngrams[ngram] ?: 0) + 1
        }
        val maxRepeat = ngrams.values.maxOrNull() ?: 0
        return if (maxRepeat >= NGRAM_REPEAT_THRESHOLD) maxRepeat else null
    }

    /**
     * 반복 감지 시 폴백 응답을 구성한다.
     */
    private fun buildFallbackResponse(
        partialText: String,
        stepSummaries: List<String>
    ): String {
        val summaryPart = stepSummaries.joinToString("\n") { "- $it" }
        return if (partialText.isNotBlank() && partialText.length > 20) {
            "$partialText\n\n$summaryPart"
        } else {
            "Task completed.\n\n$summaryPart"
        }
    }
}
