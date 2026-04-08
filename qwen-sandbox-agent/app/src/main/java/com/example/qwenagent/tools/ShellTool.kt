package com.example.qwenagent.tools

import com.example.qwenagent.agent.Tool
import com.example.qwenagent.agent.ToolResult
import com.example.qwenagent.sandbox.SandboxManager
import org.json.JSONObject

/**
 * 셸 명령 실행 도구.
 * proot 샌드박스 내에서 bash 명령을 실행하고 결과를 반환한다.
 *
 * 출력 제한: 머리 500자 + 꼬리 1000자 (총 상한 1500자)
 * 타임아웃: 기본 60초
 */
class ShellTool(private val sandbox: SandboxManager) : Tool {

    override val name: String = "shell"

    override val description: String =
        "Execute a shell command in the sandbox. This is the most versatile tool. " +
        "Use for listing files (ls), navigating directories (cd), installing packages (apt/pip), " +
        "running scripts, checking processes, and any general-purpose command. " +
        "Supports pipes, redirections, and all standard shell features. " +
        "Prefer this tool for file/directory exploration over file_info or grep."

    override val parametersSchema: String = """
        {
          "type": "object",
          "properties": {
            "command": {
              "type": "string",
              "description": "Shell command to execute (e.g., ls -la, cat file.txt, python script.py)"
            }
          },
          "required": ["command"]
        }
    """.trimIndent()

    companion object {
        private const val HEAD_CHARS = 500
        private const val TAIL_CHARS = 1000
        private const val DEFAULT_TIMEOUT_MS = 60_000L
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        val command = arguments.optString("command", "")
        if (command.isBlank()) {
            return ToolResult(
                success = false,
                output = "ERROR: 'command' 인자가 비어 있습니다",
                rawLength = 0
            )
        }

        val session = sandbox.getCurrentSession()
            ?: return ToolResult(
                success = false,
                output = "ERROR: 샌드박스 세션이 없습니다",
                rawLength = 0
            )

        return try {
            val result = session.executeCommand(command, timeoutMs = DEFAULT_TIMEOUT_MS)
            val (truncated, rawLen) = OutputTruncator.truncate(
                result.output, HEAD_CHARS, TAIL_CHARS
            )
            val output = "[exit: ${exitCodeFromResult(result)}]\n$truncated"

            ToolResult(
                success = exitCodeFromResult(result) == 0,
                output = output,
                rawLength = rawLen
            )
        } catch (e: Exception) {
            ToolResult(
                success = false,
                output = "ERROR: 명령 실행 실패 - ${e.message}",
                rawLength = 0
            )
        }
    }

    /**
     * CommandResult에서 exit code를 추출한다.
     * 타임아웃이면 -1, 실패면 1, 정상이면 0으로 매핑한다.
     */
    private fun exitCodeFromResult(
        result: com.example.qwenagent.sandbox.CommandResult
    ): Int {
        return when (result.status) {
            com.example.qwenagent.sandbox.CommandStatus.COMPLETED -> {
                // 출력에서 exit code를 파싱하거나, 정상 완료로 간주
                parseExitCodeFromOutput(result.output)
            }
            com.example.qwenagent.sandbox.CommandStatus.TIMED_OUT -> -1
            else -> 1
        }
    }

    /**
     * 셸 명령의 exit code를 얻기 위해, executeCommand 실행 시
     * 별도로 "echo $?" 패턴을 사용할 수 없으므로
     * CommandStatus 기반으로 판단한다.
     *
     * COMPLETED 상태에서는 성공(0)으로 간주한다.
     * 실제 exit code가 필요한 경우 명령에 "cmd; echo EXIT_CODE:$?"를 포함하여
     * 출력에서 파싱하는 패턴을 사용할 수 있다.
     */
    private fun parseExitCodeFromOutput(@Suppress("UNUSED_PARAMETER") output: String): Int {
        // CommandResult의 status가 COMPLETED이면 정상 종료로 간주
        return 0
    }
}
