package com.example.npuagent.agent.tools

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import com.example.npuagent.sandbox.SandboxManager
import org.json.JSONObject

class ShellTool(private val sandbox: SandboxManager) : Tool {
    companion object { private const val TAG = "ShellTool" }

    override val name = "shell"
    override val description = "리눅스 셸에서 명령을 실행합니다. sudo 사용 가능."
    override val parametersSchema = """{"type": "object", "properties": {"command": {"type": "string", "description": "실행할 셸 명령"}}, "required": ["command"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val command = args.optString("command", "")
        Log.d(TAG, "execute() command=${command.take(200)}")
        if (command.isBlank()) return ToolResult(false, "명령이 비어있습니다")

        val session = sandbox.getCurrentSession()
        if (session == null) {
            Log.e(TAG, "No sandbox session available")
            return ToolResult(false, "샌드박스 세션이 없습니다. 먼저 샌드박스를 시작하세요.")
        }

        val startTime = System.currentTimeMillis()
        return try {
            val output = session.executeCommand(command, timeoutMs = 30000)
            val duration = System.currentTimeMillis() - startTime
            Log.i(TAG, "Command completed in ${duration}ms, output=${output.length} chars")
            ToolResult(true, output.take(4000))  // 출력 길이 제한
        } catch (e: Exception) {
            val duration = System.currentTimeMillis() - startTime
            Log.e(TAG, "Command failed after ${duration}ms: ${e.message}", e)
            ToolResult(false, "명령 실행 실패: ${e.message}")
        }
    }
}
