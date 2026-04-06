package com.example.npuagent.agent.tools

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import com.example.npuagent.sandbox.CommandRegistry
import com.example.npuagent.sandbox.CommandStatus
import com.example.npuagent.sandbox.SandboxManager
import org.json.JSONObject

class ShellTool(
    private val sandbox: SandboxManager,
    private val registry: CommandRegistry
) : Tool {
    companion object {
        private const val TAG = "ShellTool"
        private const val DEFAULT_TIMEOUT_MS = 30_000L
        private const val NETWORK_TIMEOUT_MS = 120_000L
        private const val PACKAGE_TIMEOUT_MS = 180_000L
        private const val BUILD_TIMEOUT_MS = 120_000L
        private const val MAX_OUTPUT_CHARS = 4000
    }

    override val name = "shell"
    override val description = "셸 명령 실행 (장시간 작업은 shell_bg 사용)"
    override val parametersSchema = """{"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val command = args.optString("command", "")
        Log.d(TAG, "execute() command=${command.take(200)}")
        if (command.isBlank()) return ToolResult(false, "명령이 비어있습니다")

        val session = sandbox.getCurrentSession()
        if (session == null) {
            Log.e(TAG, "No sandbox session available")
            return ToolResult(false, "샌드박스 세션이 없습니다. 먼저 샌드박스를 시작하세요.")
        }

        val timeoutMs = estimateTimeout(command)
        val startTime = System.currentTimeMillis()

        return try {
            val result = session.executeCommand(command, timeoutMs = timeoutMs)
            val duration = System.currentTimeMillis() - startTime
            Log.i(TAG, "Command [${result.commandId}] ${result.status} in ${duration}ms, output=${result.output.length} chars")
            Log.i(TAG, "Command [${result.commandId}] output content: ${result.output.take(500)}")

            when (result.status) {
                CommandStatus.COMPLETED -> {
                    val filtered = filterShellOutput(result.output)
                    if (filtered.length != result.output.length) {
                        val removed = result.output.length - filtered.length
                        Log.i(TAG, "Noise filtered: removed $removed chars")
                    }
                    ToolResult(true, filtered.take(MAX_OUTPUT_CHARS))
                }

                CommandStatus.TIMED_OUT -> {
                    // Register in CommandRegistry so LLM can reference it
                    registry.register(result.commandId, command, result)

                    val msg = buildString {
                        appendLine("[TIMEOUT: ${timeoutMs / 1000}초 초과] 명령이 중단되었습니다.")
                        appendLine("작업 ID: ${result.commandId}")
                        if (result.output.isNotBlank()) {
                            appendLine("부분 출력:")
                            appendLine(filterShellOutput(result.output).takeLast(1500))
                        }
                        appendLine()
                        appendLine("TIP: 장시간 작업은 shell_bg 도구를 사용하세요.")
                        appendLine("예시: shell_bg(command=\"${command.take(100)}\")")
                    }
                    ToolResult(false, msg, timedOut = true)
                }

                CommandStatus.FAILED -> {
                    ToolResult(false, "명령 실행 실패: ${result.output.take(MAX_OUTPUT_CHARS)}")
                }

                else -> {
                    ToolResult(false, "예상치 못한 상태: ${result.status}\n${result.output.take(MAX_OUTPUT_CHARS)}")
                }
            }
        } catch (e: Exception) {
            val duration = System.currentTimeMillis() - startTime
            Log.e(TAG, "Command failed after ${duration}ms: ${e.message}", e)
            ToolResult(false, "명령 실행 실패: ${e.message}")
        }
    }

    /**
     * Estimate appropriate timeout based on command pattern.
     * Known long-running patterns get extended timeouts.
     */
    private fun estimateTimeout(command: String): Long {
        val cmd = command.trim().lowercase()
        return when {
            // Network downloads
            cmd.startsWith("wget ") || cmd.startsWith("curl ") && (cmd.contains(" -o") || cmd.contains(" -O")) -> NETWORK_TIMEOUT_MS
            // Package management
            cmd.startsWith("apt ") || cmd.startsWith("apt-get ") ||
            cmd.startsWith("pip install") || cmd.startsWith("pip3 install") ||
            cmd.startsWith("npm install") || cmd.startsWith("yarn add") ||
            cmd.startsWith("dpkg ") -> PACKAGE_TIMEOUT_MS
            // Build / compilation
            cmd.startsWith("make") || cmd.startsWith("cmake") ||
            cmd.startsWith("gcc ") || cmd.startsWith("g++ ") ||
            cmd.startsWith("cargo build") || cmd.startsWith("gradle") ||
            cmd.startsWith("mvn ") -> BUILD_TIMEOUT_MS
            // Archive / extract
            cmd.contains("tar ") || cmd.contains("unzip ") ||
            cmd.contains("gunzip") || cmd.contains("xz ") -> BUILD_TIMEOUT_MS
            // Git operations (clone can be slow)
            cmd.startsWith("git clone") -> NETWORK_TIMEOUT_MS
            // Default
            else -> DEFAULT_TIMEOUT_MS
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
               t.startsWith("proot info:") ||
               t == "^C"  // Ctrl+C echo after timeout cleanup
    }
}
