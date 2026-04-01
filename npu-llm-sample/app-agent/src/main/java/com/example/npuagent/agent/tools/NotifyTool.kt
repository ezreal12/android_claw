package com.example.npuagent.agent.tools

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import org.json.JSONObject

class NotifyTool(private val onNotify: (String) -> Unit) : Tool {
    companion object { private const val TAG = "NotifyTool" }

    override val name = "notify_user"
    override val description = "사용자에게 알림을 보냅니다 (하트비트 중 중요한 발견이 있을 때)."
    override val parametersSchema = """{"type": "object", "properties": {"message": {"type": "string", "description": "알림 내용"}}, "required": ["message"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val message = args.optString("message", "")
        Log.d(TAG, "execute() message=${message.take(100)}")
        if (message.isBlank()) return ToolResult(false, "메시지가 비어있습니다")
        return try {
            onNotify(message)
            Log.i(TAG, "Notification sent: ${message.take(50)}")
            ToolResult(true, "알림 전송 완료")
        } catch (e: Exception) {
            Log.e(TAG, "Notification failed", e)
            ToolResult(false, "알림 전송 실패: ${e.message}")
        }
    }
}
