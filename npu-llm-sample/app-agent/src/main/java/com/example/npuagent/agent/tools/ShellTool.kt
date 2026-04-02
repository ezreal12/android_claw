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
            val rawOutput = session.executeCommand(command, timeoutMs = 30000)
            val duration = System.currentTimeMillis() - startTime
            Log.i(TAG, "Command completed in ${duration}ms, rawOutput=${rawOutput.length} chars")

            val filtered = filterShellOutput(rawOutput)
            if (filtered.length != rawOutput.length) {
                val removed = rawOutput.length - filtered.length
                val noiseLines = rawOutput.lines().filter { isNoiseLine(it) }
                Log.i(TAG, "Noise filtered: removed $removed chars (${noiseLines.size} lines)")
                for (line in noiseLines.take(3)) {
                    Log.d(TAG, "  noise: ${line.take(100)}")
                }
            }
            Log.d(TAG, "Clean output (${filtered.length} chars): ${filtered.take(200)}")

            ToolResult(true, filtered.take(4000))
        } catch (e: Exception) {
            val duration = System.currentTimeMillis() - startTime
            Log.e(TAG, "Command failed after ${duration}ms: ${e.message}", e)
            ToolResult(false, "명령 실행 실패: ${e.message}")
        }
    }

    private fun filterShellOutput(output: String): String {
        return output.lines()
            .filterNot { isNoiseLine(it) }
            .joinToString("\n")
            .trim()
    }

    private fun isNoiseLine(line: String): Boolean {
        val t = line.trim()
        return t.startsWith("groups: cannot find name for group ID") ||
               (t.startsWith("groups:") && t.contains("cannot find")) ||
               t == "groups" ||
               t.startsWith("WARNING:") && t.contains("proot") ||
               t.startsWith("proot warning:") ||
               t.startsWith("proot info:")
    }
}
