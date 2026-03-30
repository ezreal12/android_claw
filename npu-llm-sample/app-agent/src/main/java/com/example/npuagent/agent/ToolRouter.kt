package com.example.npuagent.agent

import org.json.JSONObject

class ToolRouter(private val tools: List<Tool>) {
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
        val tool = toolMap[toolCall.name]
            ?: return ToolResult(false, "알 수 없는 도구: ${toolCall.name}")
        return try {
            tool.execute(toolCall.arguments)
        } catch (e: Exception) {
            ToolResult(false, "도구 실행 오류: ${e.message}")
        }
    }
}
