package com.example.npuagent.agent.tools

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import com.example.npuagent.sandbox.CommandRegistry
import com.example.npuagent.sandbox.CommandStatus
import com.example.npuagent.sandbox.SandboxManager
import org.json.JSONObject

/**
 * Kills a running background command by PID.
 * Sends SIGTERM first, then SIGKILL if process persists.
 */
class ShellKillTool(
    private val sandbox: SandboxManager,
    private val registry: CommandRegistry
) : Tool {
    companion object { private const val TAG = "ShellKillTool" }

    override val name = "shell_kill"
    override val description = "백그라운드 작업 중지"
    override val parametersSchema = """{"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val jobId = args.optString("id", "")
        Log.d(TAG, "execute() id=$jobId")
        if (jobId.isBlank()) return ToolResult(false, "작업 ID가 비어있습니다")

        val entry = registry.get(jobId)
            ?: return ToolResult(false, "알 수 없는 작업 ID: $jobId")

        if (entry.pid <= 0) {
            return ToolResult(false, "이 작업의 PID를 알 수 없습니다.")
        }

        val session = sandbox.getCurrentSession()
            ?: return ToolResult(false, "샌드박스 세션이 없습니다.")

        return try {
            // SIGTERM first (graceful)
            val killResult = session.executeCommand(
                "kill ${entry.pid} 2>&1; sleep 1; kill -0 ${entry.pid} 2>/dev/null && kill -9 ${entry.pid} 2>&1 || echo 'Process terminated'",
                timeoutMs = 5000
            )

            registry.updateStatus(jobId, CommandStatus.KILLED)
            Log.i(TAG, "Job $jobId (PID ${entry.pid}) killed")

            ToolResult(true, buildString {
                appendLine("작업 $jobId (PID ${entry.pid})가 중지되었습니다.")
                if (killResult.output.isNotBlank()) {
                    appendLine(killResult.output.take(500))
                }
            })
        } catch (e: Exception) {
            Log.e(TAG, "Kill error: ${e.message}", e)
            ToolResult(false, "작업 중지 오류: ${e.message}")
        }
    }
}
