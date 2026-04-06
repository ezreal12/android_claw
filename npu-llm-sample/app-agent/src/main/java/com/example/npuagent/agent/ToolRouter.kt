package com.example.npuagent.agent

import com.example.npullmengine.AppLogger as Log
import org.json.JSONObject

class ToolRouter(private val tools: List<Tool>) {
    companion object { private const val TAG = "ToolRouter" }

    private val toolMap = tools.associateBy { it.name }

    fun getToolDefinitions(): String = buildString {
        appendLine("# Tools")
        appendLine("You may call one or more functions to assist with the user query.")
        appendLine()
        appendLine("You are provided with function signatures within <tools></tools> XML tags:")
        appendLine("<tools>")
        for (tool in tools) {
            appendLine("""{"type": "function", "function": {"name": "${tool.name}", "description": "${tool.description}", "parameters": ${tool.parametersSchema}}}""")
        }
        appendLine("</tools>")
        appendLine()
        appendLine("For each function call, return a json object with function name and arguments within <tool_call></tool_call> XML tags:")
        appendLine("<tool_call>")
        appendLine("""{"name": <function-name>, "arguments": <args-json-object>}""")
        appendLine("</tool_call>")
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
            Log.i(TAG, "Tool ${toolCall.name} result (${result.output.length} chars): ${result.output.take(300)}")
            result
        } catch (e: Exception) {
            val duration = System.currentTimeMillis() - startTime
            Log.e(TAG, "Tool execution error: ${toolCall.name} (after ${duration}ms)", e)
            ToolResult(false, "도구 실행 오류: ${e.message}")
        }
    }
}
