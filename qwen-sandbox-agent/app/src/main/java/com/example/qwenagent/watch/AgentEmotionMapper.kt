package com.example.qwenagent.watch

import com.example.qwenagent.util.AppLog as Log
import com.example.qwenagent.agent.AgentEvent

/**
 * AgentEvent를 워치 감정으로 매핑하는 유틸리티.
 *
 * PlanExecuteLoop가 발행하는 AgentEvent를 수신하여,
 * 각 이벤트에 적합한 워치 감정(emotion)과 트리거 설명을 반환한다.
 * null 반환 = 감정 변경 불필요.
 *
 * 매핑 규칙:
 * - PlanGenerated -> CURIOUS (계획 수립 중)
 * - StepStarted -> CURIOUS (작업 시작)
 * - StepCompleted -> HAPPY (스텝 완료)
 * - ToolResultReceived (에러) -> SAD
 * - FinalResponse (성공) -> STAR
 * - FinalResponse (실패) -> SAD
 * - Error -> ANGRY
 * - ToolCalled, TokenGenerated -> null (변경 불필요)
 */
object AgentEmotionMapper {

    private const val TAG = "AgentEmotionMapper"

    /**
     * AgentEvent를 워치 감정으로 매핑한다.
     *
     * @param event PlanExecuteLoop에서 발행된 이벤트
     * @return Pair(감정이름, 트리거설명) 또는 null (변경 불필요)
     */
    fun map(event: AgentEvent): Pair<String, String>? {
        val result = when (event) {
            is AgentEvent.PlanGenerated ->
                "CURIOUS" to "Planning: ${event.steps.size} steps"

            is AgentEvent.StepStarted ->
                "CURIOUS" to "Working on step ${event.index + 1}"

            is AgentEvent.StepCompleted ->
                "HAPPY" to "Step ${event.index + 1} completed"

            is AgentEvent.ToolResultReceived -> {
                if (isErrorOutput(event.output)) {
                    "SAD" to "Tool error encountered"
                } else {
                    null
                }
            }

            is AgentEvent.FinalResponse -> {
                if (isErrorOutput(event.message)) {
                    "SAD" to "Task failed"
                } else {
                    "STAR" to "Task completed!"
                }
            }

            is AgentEvent.Error ->
                "ANGRY" to "Agent error"

            // ToolCalled, TokenGenerated 등은 감정 변경 불필요
            else -> null
        }

        if (result != null) {
            Log.d(TAG, "Mapped ${event::class.simpleName} -> ${result.first} (${result.second})")
        }

        return result
    }

    /**
     * 작업 완료 시 워치에 알림 전송이 필요한지 판별한다.
     * FinalResponse 또는 Error 이벤트일 때만 true.
     */
    fun shouldNotify(event: AgentEvent): Boolean {
        return event is AgentEvent.FinalResponse || event is AgentEvent.Error
    }

    /**
     * 텍스트에 에러 키워드가 포함되어 있는지 확인한다.
     */
    fun isErrorOutput(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("error") ||
               lower.contains("failed") ||
               lower.contains("unable") ||
               lower.contains("not found") ||
               lower.contains("does not exist") ||
               lower.contains("no such file") ||
               lower.contains("denied") ||
               lower.contains("exception") ||
               lower.contains("permission denied") ||
               lower.contains("command not found")
    }
}
