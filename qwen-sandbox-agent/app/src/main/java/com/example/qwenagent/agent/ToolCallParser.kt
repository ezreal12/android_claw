package com.example.qwenagent.agent

import com.example.qwenagent.util.AppLog as Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * LLM 출력에서 3가지 형식을 파싱한다.
 *
 * - `<plan>[...]</plan>` → [PlanResult]
 * - `<tool_call>{...}</tool_call>` → [ToolCallResult]
 * - `<step_done>...</step_done>` → [StepDoneResult]
 *
 * GBNF Grammar가 형식을 강제하므로 대부분 성공하지만,
 * 엣지 케이스(모델 환각, 토큰 초과 등)에 대비한 방어적 파싱을 수행한다.
 */
object ToolCallParser {

    private const val TAG = "ToolCallParser"

    // ── 파싱 결과 sealed class ──────────────────────────────────

    sealed class ParseResult

    /** 계획 파싱 결과 */
    data class PlanResult(val steps: List<Step>) : ParseResult()

    /** 도구 호출 파싱 결과 */
    data class ToolCallResult(val name: String, val arguments: JSONObject) : ParseResult()

    /** 스텝 완료 파싱 결과 */
    data class StepDoneResult(val summary: String) : ParseResult()

    /** 파싱 실패 */
    data class ParseError(val rawOutput: String, val reason: String) : ParseResult()

    // ── 공개 API ────────────────────────────────────────────────

    /**
     * 계획 출력을 파싱한다.
     *
     * @param output LLM 생성 결과 (PLAN_GRAMMAR 적용됨)
     * @return PlanResult 또는 ParseError
     */
    fun parsePlan(output: String): ParseResult {
        val content = extractTagContent(output, "plan")
        if (content == null) {
            Log.w(TAG, "parsePlan: <plan> 태그를 찾을 수 없음")
            return ParseError(output, "<plan> 태그를 찾을 수 없습니다")
        }

        return try {
            val jsonArray = JSONArray(content.trim())
            val steps = mutableListOf<Step>()

            for (i in 0 until minOf(jsonArray.length(), MAX_STEPS)) {
                val obj = jsonArray.getJSONObject(i)
                steps.add(
                    Step(
                        step = obj.getInt("step"),
                        task = obj.getString("task")
                    )
                )
            }

            if (steps.isEmpty()) {
                Log.w(TAG, "parsePlan: 빈 스텝 목록")
                return ParseError(output, "스텝 목록이 비어 있습니다")
            }

            if (jsonArray.length() > MAX_STEPS) {
                Log.w(TAG, "parsePlan: 스텝 수 ${jsonArray.length()} → $MAX_STEPS 으로 잘라냄")
            }

            Log.d(TAG, "parsePlan: ${steps.size}개 스텝 파싱 완료")
            PlanResult(steps)
        } catch (e: JSONException) {
            Log.e(TAG, "parsePlan: JSON 파싱 실패", e)
            ParseError(output, "JSON 파싱 실패: ${e.message}")
        }
    }

    /**
     * 실행 출력을 파싱한다 (tool_call 또는 step_done).
     *
     * @param output LLM 생성 결과 (ACTION_GRAMMAR 적용됨)
     * @return ToolCallResult, StepDoneResult, 또는 ParseError
     */
    fun parseAction(output: String): ParseResult {
        // step_done 먼저 확인 (더 단순한 형식)
        val stepDoneContent = extractTagContent(output, "step_done")
        if (stepDoneContent != null) {
            val summary = stepDoneContent.trim()
            if (summary.isEmpty()) {
                Log.w(TAG, "parseAction: step_done 요약이 비어 있음")
                return ParseError(output, "step_done 요약이 비어 있습니다")
            }
            Log.d(TAG, "parseAction: step_done 파싱 완료")
            return StepDoneResult(summary)
        }

        // tool_call 확인
        val toolCallContent = extractTagContent(output, "tool_call")
        if (toolCallContent != null) {
            return parseToolCallJson(toolCallContent.trim(), output)
        }

        Log.w(TAG, "parseAction: 알 수 없는 출력 형식")
        return ParseError(output, "tool_call 또는 step_done 태그를 찾을 수 없습니다")
    }

    // ── 내부 헬퍼 ───────────────────────────────────────────────

    /**
     * XML 태그에서 내용을 추출한다.
     * non-greedy 정규식 대신 태그 매칭 방식을 사용하여
     * 중첩 중괄호 등의 엣지 케이스를 안전하게 처리한다.
     *
     * @param text 전체 텍스트
     * @param tagName 태그 이름 (예: "plan", "tool_call", "step_done")
     * @return 태그 내용 또는 null
     */
    private fun extractTagContent(text: String, tagName: String): String? {
        val openTag = "<$tagName>"
        val closeTag = "</$tagName>"

        val startIdx = text.indexOf(openTag)
        if (startIdx < 0) return null

        val contentStart = startIdx + openTag.length
        val endIdx = text.indexOf(closeTag, contentStart)
        if (endIdx < 0) {
            // 닫는 태그가 없는 경우 -- 토큰 초과로 잘렸을 수 있음
            Log.w(TAG, "extractTagContent: </$tagName> 닫는 태그 없음, 나머지 전체 사용")
            return text.substring(contentStart)
        }

        return text.substring(contentStart, endIdx)
    }

    /**
     * tool_call 내부의 JSON을 파싱하여 ToolCallResult를 반환한다.
     * 중첩 중괄호가 포함된 셸 명령 등을 안전하게 처리한다.
     */
    private fun parseToolCallJson(jsonStr: String, rawOutput: String): ParseResult {
        return try {
            val json = JSONObject(jsonStr)
            val name = json.getString("name")
            val arguments = json.getJSONObject("arguments")

            Log.d(TAG, "parseAction: tool_call 파싱 완료 (name=$name)")
            ToolCallResult(name = name, arguments = arguments)
        } catch (e: JSONException) {
            Log.e(TAG, "parseAction: tool_call JSON 파싱 실패", e)
            ParseError(rawOutput, "tool_call JSON 파싱 실패: ${e.message}")
        }
    }

    // ── 상수 ────────────────────────────────────────────────────

    private const val MAX_STEPS = 10
}
