package com.example.npuagent.agent

import com.example.npullmengine.AppLogger as Log
import org.json.JSONObject

object ToolCallParser {
    private const val TAG = "ToolCallParser"
    private val TOOL_CALL_REGEX = Regex("""<tool_call>\s*(\{.*?\})\s*</tool_call>""", RegexOption.DOT_MATCHES_ALL)
    private const val NO_ACTION = "NO_ACTION"

    /**
     * Parse LLM output to extract tool call or text response.
     * Returns Pair(textResponse, toolCall) - one will be null.
     */
    fun parse(llmOutput: String): Pair<String?, ToolCall?> {
        Log.d(TAG, "Parsing LLM output (${llmOutput.length} chars)")
        if (isNoAction(llmOutput)) return Pair(null, null)

        val match = TOOL_CALL_REGEX.find(llmOutput)
        if (match != null) {
            return try {
                val json = JSONObject(match.groupValues[1])
                val name = json.getString("name")
                val arguments = json.optJSONObject("arguments") ?: JSONObject()
                Log.d(TAG, "Tool call found: $name")
                Pair(null, ToolCall(name, arguments))
            } catch (e: Exception) {
                // JSON 파싱 실패 - 텍스트로 처리
                Log.e(TAG, "JSON parse error: ${e.message}", e)
                Pair(llmOutput, null)
            }
        }

        // 도구 호출 없음 - 순수 텍스트 응답
        val text = llmOutput.trim()
        Log.d(TAG, "Text response (${text.length} chars)")
        return Pair(text, null)
    }

    fun isNoAction(output: String): Boolean {
        val result = output.trim().uppercase().contains(NO_ACTION)
        Log.d(TAG, "isNoAction check: ${output.trim().take(20)}... result=$result")
        return result
    }

    /**
     * Build error feedback for LLM when tool call parsing fails.
     */
    fun buildParseErrorFeedback(rawOutput: String, error: String): String {
        return "[시스템] 도구 호출 파싱 실패: $error\n" +
               "올바른 형식: <tool_call>{\"name\":\"도구이름\",\"arguments\":{...}}</tool_call>\n" +
               "다시 시도하거나, 텍스트로 응답하세요."
    }
}
