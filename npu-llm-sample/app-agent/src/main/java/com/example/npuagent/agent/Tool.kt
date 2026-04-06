package com.example.npuagent.agent

import org.json.JSONObject

data class ToolCall(val name: String, val arguments: JSONObject)
data class ToolResult(
    val success: Boolean,
    val output: String,
    val timedOut: Boolean = false
)

interface Tool {
    val name: String
    val description: String
    val parametersSchema: String  // JSON Schema 문자열
    suspend fun execute(args: JSONObject): ToolResult
}
