package com.example.qwenagent.agent

import org.json.JSONObject

// ─── 데이터 모델 ─────────────────────────────────────────────────

/**
 * 계획의 개별 스텝.
 * PLAN_GRAMMAR 출력에서 파싱된 결과.
 */
data class Step(
    val step: Int,
    val task: String
)

/**
 * 도구 호출 요청. GBNF Grammar의 tool-json에서 파싱된 결과.
 */
data class ToolCall(
    val name: String,
    val arguments: JSONObject
)

/**
 * 도구 실행 결과. output은 잘라내기(truncation)가 적용된 최종 출력.
 */
data class ToolResult(
    val success: Boolean,
    val output: String,
    val rawLength: Int
)

/**
 * 스텝 실행 결과. 요약과 성공 여부를 포함한다.
 */
data class StepResult(
    val summary: String,
    val success: Boolean
)

// ─── 에이전트 이벤트 (UI 전달용) ──────────────────────────────────

/**
 * UI에 진행 상황을 전달하기 위한 sealed class.
 * Flow<AgentEvent>로 스트리밍하여 실시간 UI 업데이트에 사용한다.
 */
sealed class AgentEvent {
    /** 계획이 생성됨 */
    data class PlanGenerated(val steps: List<Step>) : AgentEvent()

    /** 스텝 실행 시작 */
    data class StepStarted(val index: Int, val task: String) : AgentEvent()

    /** 도구 호출 발생 */
    data class ToolCalled(val name: String, val args: String) : AgentEvent()

    /** 도구 실행 결과 수신 */
    data class ToolResultReceived(val output: String) : AgentEvent()

    /** 스텝 완료 */
    data class StepCompleted(val index: Int, val summary: String) : AgentEvent()

    /** 스트리밍 토큰 생성 */
    data class TokenGenerated(val token: String) : AgentEvent()

    /** 최종 응답 */
    data class FinalResponse(val message: String) : AgentEvent()

    /** 에러 발생 */
    data class Error(val message: String) : AgentEvent()
}

// ─── 도구 인터페이스 ──────────────────────────────────────────────

/**
 * 모든 도구가 구현해야 하는 인터페이스.
 *
 * 새 도구 추가 시 체크리스트:
 * 1. 이 인터페이스를 구현하는 클래스 작성
 * 2. ACTION_GRAMMAR의 tool-name 규칙에 리터럴 추가
 * 3. ToolRouter에 등록
 * 4. 시스템 프롬프트의 도구 정의 블록에 추가
 */
interface Tool {
    /** 도구 이름. ACTION_GRAMMAR의 tool-name 리터럴과 정확히 일치해야 함 */
    val name: String

    /** 시스템 프롬프트에 포함될 도구 설명 */
    val description: String

    /** JSON Schema 형태의 파라미터 설명 (시스템 프롬프트에 포함) */
    val parametersSchema: String

    /** 도구 실행. arguments는 GBNF에 의해 유효한 JSON이 보장됨 */
    suspend fun execute(arguments: JSONObject): ToolResult
}
