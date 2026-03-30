package com.example.npuagent.agent

import android.util.Log
import org.json.JSONObject

class ToolRouter(private val tools: List<Tool>) {
    companion object { private const val TAG = "ToolRouter" }

    private val toolMap = tools.associateBy { it.name }

    fun getToolDefinitions(): String = buildString {
        appendLine("## 사용 가능한 도구")
        appendLine("도구를 호출하려면 <tool_call>{\"name\":\"도구이름\",\"arguments\":{...}}</tool_call> 형식을 사용하세요.")
        appendLine()
        tools.forEach { tool ->
            appendLine("### ${tool.name}")
            appendLine(tool.description)
            appendLine("파라미터: ${tool.parametersSchema}")
            appendLine()
        }
    }

    suspend fun execute(toolCall: ToolCall): ToolResult {
        Log.d(TAG, "Executing tool: ${toolCall.name}, args=${toolCall.arguments}")
        val tool = toolMap[toolCall.name]
        if (tool == null) {
            Log.e(TAG, "Unknown tool: ${toolCall.name}")
            return ToolResult(false, "알 수 없는 도구: ${toolCall.name}")
        }
        val startTime = System.currentTimeMillis()
        return try {
            val result = tool.execute(toolCall.arguments)
            val duration = System.currentTimeMillis() - startTime
            Log.i(TAG, "Tool ${toolCall.name} completed in ${duration}ms, success=${result.success}")
            result
        } catch (e: Exception) {
            val duration = System.currentTimeMillis() - startTime
            Log.e(TAG, "Tool execution error: ${toolCall.name} (after ${duration}ms)", e)
            ToolResult(false, "도구 실행 오류: ${e.message}")
        }
    }
}
