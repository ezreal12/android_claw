package com.example.npuagent.agent.tools

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import com.example.npuagent.sandbox.CommandRegistry
import com.example.npuagent.sandbox.CommandStatus
import com.example.npuagent.sandbox.SandboxManager
import org.json.JSONObject

/**
 * Checks the status and output of a background command started via shell_bg.
 * Returns whether the process is still running and the latest log output.
 */
class ShellCheckTool(
    private val sandbox: SandboxManager,
    private val registry: CommandRegistry
) : Tool {
    companion object { private const val TAG = "ShellCheckTool" }

    override val name = "shell_check"
    override val description = "백그라운드 작업 상태 확인"
    override val parametersSchema = """{"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val jobId = args.optString("id", "")
        Log.d(TAG, "execute() id=$jobId")
        if (jobId.isBlank()) return ToolResult(false, "작업 ID가 비어있습니다")

        val entry = registry.get(jobId)
            ?: return ToolResult(false, "알 수 없는 작업 ID: $jobId")

        val session = sandbox.getCurrentSession()
            ?: return ToolResult(false, "샌드박스 세션이 없습니다.")

        return try {
            // Check if process is still alive
            val isRunning = if (entry.pid > 0) {
                val psResult = session.executeCommand(
                    "kill -0 ${entry.pid} 2>/dev/null && echo RUNNING || echo DONE",
                    timeoutMs = 3000
                )
                psResult.output.trim().contains("RUNNING")
            } else {
                false
            }

            // Get latest log output
            val logOutput = if (entry.logFile.isNotBlank()) {
                val tailResult = session.executeCommand(
                    "tail -c 2000 ${entry.logFile} 2>/dev/null",
                    timeoutMs = 3000
                )
                tailResult.output.trim()
            } else {
                entry.lastOutput
            }

            // Update status if completed
            if (!isRunning && entry.status == CommandStatus.BACKGROUNDED) {
                registry.updateStatus(jobId, CommandStatus.COMPLETED)
            }

            val statusText = if (isRunning) "실행 중" else "완료"
            Log.i(TAG, "Job $jobId: $statusText")

            ToolResult(true, buildString {
                appendLine("[$statusText] 작업: $jobId")
                appendLine("명령: ${entry.command.take(200)}")
                if (entry.pid > 0) appendLine("PID: ${entry.pid}")
                appendLine("---")
                append(logOutput.takeLast(2000))
            })
        } catch (e: Exception) {
            Log.e(TAG, "Check error: ${e.message}", e)
            ToolResult(false, "상태 확인 오류: ${e.message}")
        }
    }
}
