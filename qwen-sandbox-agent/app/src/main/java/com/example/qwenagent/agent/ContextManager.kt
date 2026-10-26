package com.example.qwenagent.agent

import com.example.qwenagent.util.AppLog as Log

/**
 * 대화 턴 데이터.
 * assistant(도구 호출)과 user(도구 결과) 턴을 구분하여 관리한다.
 */
data class ConversationTurn(
    /** "assistant" 또는 "user" */
    val role: String,
    /** 메시지 내용 */
    val content: String,
    /** 도구 호출인지 (assistant 턴) */
    val isToolCall: Boolean = false,
    /** 도구 결과인지 (user 턴) */
    val isToolResponse: Boolean = false
)

/**
 * 8192 토큰 예산 내에서 프롬프트를 조립하는 컨텍스트 관리자.
 *
 * 핵심 기능:
 * - 토큰 예산 배분에 따른 프롬프트 조립
 * - Observation Masking (오래된 도구 결과를 생략하여 토큰 절약)
 * - 토큰 예산 초과 시 오래된 관찰 마스킹
 * - 적응형 실행 시 도구 결과 추가/잘라내기
 *
 * 토큰 예산 배분 (총 8192):
 *   SYSTEM_BUDGET   =  800  (시스템 프롬프트 + 도구 정의)
 *   PLAN_BUDGET     =  200  (현재 작업 계획)
 *   SUMMARY_BUDGET  =  400  (이전 스텝 요약들)
 *   CURRENT_BUDGET  = 2800  (현재 스텝 컨텍스트)
 *   GENERATE_BUDGET = 2000  (생성 영역)
 *   SAFETY_MARGIN   = 1992  (안전 마진)
 */
class ContextManager {

    companion object {
        private const val TAG = "ContextManager"

        // ── 토큰 예산 상수 ──────────────────────────────────────
        const val TOTAL_CONTEXT = 8192
        const val SYSTEM_BUDGET = 800
        const val PLAN_BUDGET = 200
        const val SUMMARY_BUDGET = 400
        const val CURRENT_BUDGET = 2800
        const val GENERATE_BUDGET = 2000
        const val SAFETY_MARGIN = 1992

        /** Observation Masking: 최근 N턴의 도구 결과를 유지 */
        private const val KEEP_RECENT_TURNS = 2

        /** 마스킹된 도구 결과 대체 텍스트 */
        private const val MASKED_OBSERVATION = "[previous tool output omitted]"

        /** 도구 결과 최대 문자 수 (머리+꼬리 잘라내기 적용) */
        private const val MAX_TOOL_RESULT_CHARS = 1500
    }

    // ── 공개 API ────────────────────────────────────────────────

    /**
     * 계획 추론용 프롬프트를 조립한다.
     *
     * ChatML 형식:
     *   <|im_start|>system
     *   {시스템 프롬프트}
     *   <|im_end|>
     *   <|im_start|>user
     *   {사용자 요청}
     *   <|im_end|>
     *   <|im_start|>assistant
     *
     * @param systemPrompt 계획 추론용 시스템 프롬프트
     * @param userMessage 사용자 요청 메시지
     * @return 조립된 ChatML 프롬프트
     */
    fun buildPlanPrompt(systemPrompt: String, userMessage: String): String {
        val prompt = buildString {
            append(PromptBuilder.wrapSystem(systemPrompt))
            append(PromptBuilder.wrapUser(userMessage))
            append(PromptBuilder.startAssistant())
        }

        val tokens = estimateTokens(prompt)
        Log.d(TAG, "buildPlanPrompt: 추정 토큰=$tokens")

        return prompt
    }

    /**
     * 스텝 실행용 프롬프트를 조립한다.
     * Observation Masking을 적용하여 토큰 예산 내에서 최대한의 컨텍스트를 유지한다.
     *
     * ChatML 형식:
     *   <|im_start|>system
     *   {시스템 프롬프트 + 도구 정의}
     *   <|im_end|>
     *   <|im_start|>user
     *   현재 계획:
     *   [{...}]
     *
     *   이전 스텝 결과:
     *   - 스텝 1: ...
     *
     *   현재 스텝: 스텝 N - {task}
     *   <|im_end|>
     *   [대화 히스토리 (Observation Masking 적용)]
     *   <|im_start|>assistant
     *
     * @param systemPrompt 실행용 시스템 프롬프트 (도구 정의 포함)
     * @param plan 전체 계획 스텝 목록
     * @param currentStepIndex 현재 실행 중인 스텝 인덱스 (0-based)
     * @param previousSummaries 이전 스텝들의 요약 목록
     * @param conversationHistory 현재 스텝 내 대화 히스토리 (도구 호출/결과)
     * @return 조립된 ChatML 프롬프트
     */
    fun buildExecutionPrompt(
        systemPrompt: String,
        plan: List<Step>,
        currentStepIndex: Int,
        previousSummaries: List<String>,
        conversationHistory: List<ConversationTurn>
    ): String {
        // 1. 시스템 프롬프트
        val systemBlock = PromptBuilder.wrapSystem(systemPrompt)
        val systemTokens = estimateTokens(systemBlock)

        // 2. 계획 + 이전 요약 + 현재 스텝 지시
        val userContent = buildExecutionUserContent(
            plan, currentStepIndex, previousSummaries
        )
        val userBlock = PromptBuilder.wrapUser(userContent)
        val userTokens = estimateTokens(userBlock)

        // 3. 남은 토큰 예산 계산
        val usedTokens = systemTokens + userTokens
        val availableForHistory = TOTAL_CONTEXT - usedTokens - GENERATE_BUDGET - SAFETY_MARGIN
        Log.d(TAG, buildString {
            append("buildExecutionPrompt: system=$systemTokens")
            append(", user=$userTokens")
            append(", availableForHistory=$availableForHistory")
        })

        // 4. Observation Masking 적용
        val historyBlock = buildMaskedHistory(conversationHistory, availableForHistory)

        // 5. 최종 프롬프트 조립
        val prompt = buildString {
            append(systemBlock)
            append(userBlock)
            append(historyBlock)
            append(PromptBuilder.startAssistant())
        }

        val totalTokens = estimateTokens(prompt)
        Log.d(TAG, "buildExecutionPrompt: 총 추정 토큰=$totalTokens")

        return prompt
    }

    /**
     * 적응형 실행 시 도구 결과를 프롬프트에 추가한다.
     * 토큰 예산 초과 시 도구 결과를 머리+꼬리 방식으로 잘라낸다.
     *
     * 추가되는 형식:
     *   <|im_start|>assistant
     *   {도구 호출 텍스트}
     *   <|im_end|>
     *   <|im_start|>user
     *   <tool_response>
     *   [도구 결과: {도구이름}]
     *   {도구 결과 (잘라내기 적용)}
     *   </tool_response>
     *   <|im_end|>
     *   <|im_start|>assistant
     *
     * @param currentPrompt 현재까지의 프롬프트
     * @param toolCallText LLM이 생성한 도구 호출 원문 (예: <tool_call>...</tool_call>)
     * @param toolResult 도구 실행 결과 문자열
     * @return 도구 결과가 추가된 새 프롬프트
     */
    fun appendToolResult(
        currentPrompt: String,
        toolCallText: String,
        toolResult: String
    ): String {
        // 현재 프롬프트에서 마지막 startAssistant() 제거
        val basePrompt = removeTrailingAssistantStart(currentPrompt)

        // 도구 결과 잘라내기
        val truncatedResult = truncateToolOutput(toolResult)

        // 도구 이름 추출 (로깅용)
        val toolName = extractToolName(toolCallText)

        // 토큰 예산 체크
        val newTurnBlock = buildString {
            append(PromptBuilder.wrapAssistant(toolCallText))
            append(PromptBuilder.wrapToolResponse(toolName, truncatedResult))
        }
        val newTurnTokens = estimateTokens(newTurnBlock)

        val totalTokens = estimateTokens(basePrompt) + newTurnTokens + GENERATE_BUDGET
        Log.d(TAG, buildString {
            append("appendToolResult: newTurn=$newTurnTokens")
            append(", total=$totalTokens")
            append(", tool=$toolName")
        })

        // 예산 초과 시 도구 결과를 더 공격적으로 잘라냄
        val finalResult = if (totalTokens > TOTAL_CONTEXT - SAFETY_MARGIN) {
            val overBudget = totalTokens - (TOTAL_CONTEXT - SAFETY_MARGIN)
            val charsToRemove = overBudget * 3 // 대략 3문자/토큰
            val maxChars = maxOf(200, truncatedResult.length - charsToRemove)
            Log.w(TAG, "appendToolResult: 예산 초과, 도구 결과를 $maxChars 자로 추가 잘라냄")
            truncateToolOutput(toolResult, maxChars)
        } else {
            truncatedResult
        }

        return buildString {
            append(basePrompt)
            append(PromptBuilder.wrapAssistant(toolCallText))
            append(PromptBuilder.wrapToolResponse(toolName, finalResult))
            append(PromptBuilder.startAssistant())
        }
    }

    // ── 토큰 추정 ───────────────────────────────────────────────

    /**
     * 텍스트의 토큰 수를 간이 추정한다.
     *
     * 토크나이저 직접 호출이 어려우므로 문자 비율 기반 추정:
     *   - 영어: 1 토큰 ~= 4 문자
     *   - 한국어: 1 토큰 ~= 2 문자
     *   - 혼합: 한국어 비율에 따라 동적 계산
     *
     * @param text 추정할 텍스트
     * @return 추정 토큰 수
     */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0

        val koreanCount = text.count { it.code in 0xAC00..0xD7AF }
        val koreanRatio = koreanCount.toFloat() / text.length.toFloat()
        // 영어 전용=4, 한국어 전용=2, 혼합=비율 보간
        val charsPerToken = 4f - (koreanRatio * 2f)
        return (text.length / charsPerToken).toInt()
    }

    // ── 내부: 실행 프롬프트 조립 헬퍼 ───────────────────────────

    /**
     * 실행 프롬프트의 user 메시지 내용을 조립한다.
     *
     * 형식:
     *   현재 계획:
     *   [{...}]
     *
     *   이전 스텝 결과:
     *   - 스텝 1: ...
     *
     *   현재 스텝: 스텝 N - {task}
     */
    private fun buildExecutionUserContent(
        plan: List<Step>,
        currentStepIndex: Int,
        previousSummaries: List<String>
    ): String {
        return buildString {
            // 계획 (토큰 절약을 위해 간결하게)
            append("Current plan:\n")
            val planJson = plan.joinToString(",") { step ->
                """{"step":${step.step},"task":"${step.task}"}"""
            }
            append("[$planJson]\n\n")

            // 이전 스텝 요약 (SUMMARY_BUDGET 이내로 잘라냄)
            append("Previous step results:\n")
            if (previousSummaries.isEmpty()) {
                append("(none)\n\n")
            } else {
                val summaryText = buildSummariesWithBudget(previousSummaries)
                append(summaryText)
                append("\n")
            }

            // 현재 스텝 지시
            val currentStep = plan.getOrNull(currentStepIndex)
            if (currentStep != null) {
                append("Current step: Step ${currentStep.step} - ${currentStep.task}")
            } else {
                Log.w(TAG, "buildExecutionUserContent: invalid step index $currentStepIndex")
                append("Current step: Step ${currentStepIndex + 1} - (unknown)")
            }
        }
    }

    /**
     * 이전 스텝 요약들을 SUMMARY_BUDGET 이내로 조립한다.
     * 예산 초과 시 오래된 요약부터 간략화한다.
     */
    private fun buildSummariesWithBudget(summaries: List<String>): String {
        val result = buildString {
            summaries.forEachIndexed { index, summary ->
                append("- Step ${index + 1}: $summary\n")
            }
        }

        val tokens = estimateTokens(result)
        if (tokens <= SUMMARY_BUDGET) return result

        // 예산 초과: 최근 2개만 상세, 나머지는 간략화
        Log.w(TAG, "buildSummariesWithBudget: $tokens 토큰 > 예산 $SUMMARY_BUDGET, 간략화")
        return buildString {
            summaries.forEachIndexed { index, summary ->
                if (index >= summaries.size - 2) {
                    // 최근 2개는 상세 유지
                    append("- Step ${index + 1}: $summary\n")
                } else {
                    // 오래된 것은 50자로 잘라냄
                    val brief = if (summary.length > 50) {
                        summary.take(50) + "..."
                    } else {
                        summary
                    }
                    append("- Step ${index + 1}: $brief\n")
                }
            }
        }
    }

    // ── 내부: Observation Masking ────────────────────────────────

    /**
     * 대화 히스토리에 Observation Masking을 적용하여 ChatML 블록을 생성한다.
     *
     * 마스킹 규칙:
     *   - 최근 KEEP_RECENT_TURNS개 턴 쌍(assistant+user): 도구 호출 + 도구 결과 모두 유지
     *   - 그 이전 턴 쌍: 도구 호출은 유지, 도구 결과는 MASKED_OBSERVATION으로 교체
     *
     * @param history 대화 히스토리
     * @param tokenBudget 히스토리에 사용 가능한 토큰 예산
     * @return ChatML 형식의 히스토리 블록
     */
    private fun buildMaskedHistory(
        history: List<ConversationTurn>,
        tokenBudget: Int
    ): String {
        if (history.isEmpty()) return ""

        // 턴 쌍(assistant tool_call + user tool_response)을 식별
        val turnPairs = identifyTurnPairs(history)

        // 최근 KEEP_RECENT_TURNS개 쌍은 상세 유지, 나머지는 마스킹
        val maskedTurns = applyObservationMasking(history, turnPairs)

        // ChatML 블록 생성 (토큰 예산 이내)
        return buildHistoryBlock(maskedTurns, tokenBudget)
    }

    /**
     * 도구 호출-응답 턴 쌍의 인덱스를 식별한다.
     *
     * @return 각 쌍의 (assistant 인덱스, user 인덱스) 목록
     */
    private fun identifyTurnPairs(
        history: List<ConversationTurn>
    ): List<Pair<Int, Int>> {
        val pairs = mutableListOf<Pair<Int, Int>>()
        var i = 0
        while (i < history.size) {
            val turn = history[i]
            if (turn.role == "assistant" && turn.isToolCall) {
                // 다음 턴이 도구 응답인지 확인
                val nextIdx = i + 1
                if (nextIdx < history.size &&
                    history[nextIdx].role == "user" &&
                    history[nextIdx].isToolResponse
                ) {
                    pairs.add(Pair(i, nextIdx))
                    i += 2
                    continue
                }
            }
            i++
        }
        return pairs
    }

    /**
     * Observation Masking을 적용한 턴 목록을 반환한다.
     *
     * 최근 KEEP_RECENT_TURNS개 쌍의 도구 결과는 유지하고,
     * 그 이전 쌍의 도구 결과는 마스킹한다.
     */
    private fun applyObservationMasking(
        history: List<ConversationTurn>,
        turnPairs: List<Pair<Int, Int>>
    ): List<ConversationTurn> {
        // 마스킹 대상 인덱스 결정
        val maskTargetIndices = mutableSetOf<Int>()
        if (turnPairs.size > KEEP_RECENT_TURNS) {
            val pairsToMask = turnPairs.subList(0, turnPairs.size - KEEP_RECENT_TURNS)
            for ((_, userIdx) in pairsToMask) {
                maskTargetIndices.add(userIdx)
            }
        }

        Log.d(TAG, buildString {
            append("applyObservationMasking: ")
            append("총 ${turnPairs.size}쌍, ")
            append("마스킹 ${maskTargetIndices.size}개")
        })

        // 마스킹 적용
        return history.mapIndexed { index, turn ->
            if (index in maskTargetIndices) {
                turn.copy(
                    content = "<tool_response>\n$MASKED_OBSERVATION\n</tool_response>"
                )
            } else {
                turn
            }
        }
    }

    /**
     * 마스킹된 턴 목록을 ChatML 블록으로 변환한다.
     * 토큰 예산 초과 시 가장 오래된 턴부터 제거한다.
     */
    private fun buildHistoryBlock(
        turns: List<ConversationTurn>,
        tokenBudget: Int
    ): String {
        if (turns.isEmpty()) return ""

        // 전체 히스토리 조립 시도
        val fullBlock = turns.joinToString("") { turn ->
            when (turn.role) {
                "assistant" -> PromptBuilder.wrapAssistant(turn.content)
                "user" -> PromptBuilder.wrapUser(turn.content)
                else -> ""
            }
        }

        val fullTokens = estimateTokens(fullBlock)
        if (fullTokens <= tokenBudget) return fullBlock

        // 예산 초과: 오래된 턴부터 제거
        Log.w(TAG, "buildHistoryBlock: $fullTokens > 예산 $tokenBudget, 오래된 턴 제거")
        return trimHistoryToFit(turns, tokenBudget)
    }

    /**
     * 오래된 턴부터 제거하여 토큰 예산에 맞춘다.
     * 최소한 마지막 턴 쌍(최근 1개)은 반드시 유지한다.
     */
    private fun trimHistoryToFit(
        turns: List<ConversationTurn>,
        tokenBudget: Int
    ): String {
        // 뒤에서부터 하나씩 추가하며 예산 확인
        val result = mutableListOf<ConversationTurn>()
        var currentTokens = 0

        for (i in turns.indices.reversed()) {
            val turn = turns[i]
            val turnText = when (turn.role) {
                "assistant" -> PromptBuilder.wrapAssistant(turn.content)
                "user" -> PromptBuilder.wrapUser(turn.content)
                else -> ""
            }
            val turnTokens = estimateTokens(turnText)

            if (currentTokens + turnTokens > tokenBudget && result.isNotEmpty()) {
                Log.d(TAG, "trimHistoryToFit: 인덱스 $i 이전 턴 제거 (토큰 초과)")
                break
            }

            result.add(0, turn) // 앞에 추가하여 순서 유지
            currentTokens += turnTokens
        }

        return result.joinToString("") { turn ->
            when (turn.role) {
                "assistant" -> PromptBuilder.wrapAssistant(turn.content)
                "user" -> PromptBuilder.wrapUser(turn.content)
                else -> ""
            }
        }
    }

    // ── 내부: 도구 결과 잘라내기 ────────────────────────────────

    /**
     * 도구 결과를 머리+꼬리 방식으로 잘라낸다.
     *
     * @param output 원본 도구 결과
     * @param maxChars 최대 문자 수 (기본값: MAX_TOOL_RESULT_CHARS)
     * @return 잘라낸 결과
     */
    fun truncateToolOutput(output: String, maxChars: Int = MAX_TOOL_RESULT_CHARS): String {
        if (output.length <= maxChars) return output

        val headSize = maxChars / 3          // 앞부분 1/3
        val tailSize = maxChars - headSize   // 뒷부분 2/3
        val omitted = output.length - maxChars

        return buildString {
            append(output.take(headSize))
            append("\n...[${omitted} chars omitted]...\n")
            append(output.takeLast(tailSize))
        }
    }

    // ── 내부: 유틸리티 ──────────────────────────────────────────

    /**
     * 프롬프트 끝의 startAssistant() 부분을 제거한다.
     * appendToolResult에서 기존 프롬프트에 턴을 추가할 때 사용.
     */
    private fun removeTrailingAssistantStart(prompt: String): String {
        val marker = PromptBuilder.startAssistant()
        return if (prompt.endsWith(marker)) {
            prompt.dropLast(marker.length)
        } else {
            prompt
        }
    }

    /**
     * 도구 호출 텍스트에서 도구 이름을 추출한다 (로깅용).
     */
    private fun extractToolName(toolCallText: String): String {
        val nameRegex = Regex(""""name"\s*:\s*"(\w+)"""")
        return nameRegex.find(toolCallText)?.groupValues?.get(1) ?: "unknown"
    }
}
