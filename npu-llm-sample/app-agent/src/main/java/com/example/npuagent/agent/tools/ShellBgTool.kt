package com.example.npuagent.agent.tools

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import com.example.npuagent.sandbox.CommandRegistry
import com.example.npuagent.sandbox.CommandStatus
import com.example.npuagent.sandbox.SandboxManager
import org.json.JSONObject
import java.util.UUID

/**
 * Executes long-running commands in background using nohup + &.
 * Output is redirected to a log file for later retrieval via shell_check.
 *
 * Use cases: wget large files, apt install, compilation, etc.
 */
class ShellBgTool(
    private val sandbox: SandboxManager,
    private val registry: CommandRegistry
) : Tool {
    companion object { private const val TAG = "ShellBgTool" }

    override val name = "shell_bg"
    override val description = "백그라운드 실행 (장시간 작업용)"
    override val parametersSchema = """{"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val command = args.optString("command", "")
        Log.d(TAG, "execute() command=${command.take(200)}")
        if (command.isBlank()) return ToolResult(false, "명령이 비어있습니다")

        val session = sandbox.getCurrentSession()
            ?: return ToolResult(false, "샌드박스 세션이 없습니다. 먼저 샌드박스를 시작하세요.")

        val jobId = "bg_${UUID.randomUUID().toString().take(8)}"
        val logFile = "/tmp/$jobId.log"
        val pidFile = "/tmp/$jobId.pid"

        // Wrap command: nohup + redirect output + background + save PID
        val escapedCmd = command.replace("'", "'\\''")
        val bgCommand = "nohup sh -c '$escapedCmd' > $logFile 2>&1 & echo \$! > $pidFile"

        return try {
            val bgResult = session.executeCommand(bgCommand, timeoutMs = 5000)
            if (bgResult.status != CommandStatus.COMPLETED) {
                Log.e(TAG, "Background launch failed: ${bgResult.output}")
                return ToolResult(false, "백그라운드 실행 실패: ${bgResult.output}")
            }

            // Read PID from file
            val pidResult = session.executeCommand("cat $pidFile 2>/dev/null", timeoutMs = 3000)
            val pid = pidResult.output.trim().toIntOrNull() ?: -1

            registry.registerBackground(jobId, command, pid, logFile)
            Log.i(TAG, "Background job started: $jobId, pid=$pid")

            ToolResult(true, buildString {
                appendLine("백그라운드 작업이 시작되었습니다.")
                appendLine("  작업 ID: $jobId")
                appendLine("  PID: $pid")
                appendLine("  로그: $logFile")
                appendLine()
                appendLine("상태 확인: shell_check(id=\"$jobId\")")
                appendLine("중지: shell_kill(id=\"$jobId\")")
            })
        } catch (e: Exception) {
            Log.e(TAG, "Background execution error: ${e.message}", e)
            ToolResult(false, "백그라운드 실행 오류: ${e.message}")
        }
    }
}
