package com.example.npuagent.agent.tools

import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import org.json.JSONObject

class NotifyTool(private val onNotify: (String) -> Unit) : Tool {
    override val name = "notify_user"
    override val description = "사용자에게 알림을 보냅니다 (하트비트 중 중요한 발견이 있을 때)."
    override val parametersSchema = """{"message":{"type":"string","description":"알림 내용"}}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val message = args.optString("message", "")
        if (message.isBlank()) return ToolResult(false, "메시지가 비어있습니다")
        onNotify(message)
        return ToolResult(true, "알림 전송 완료")
    }
}
