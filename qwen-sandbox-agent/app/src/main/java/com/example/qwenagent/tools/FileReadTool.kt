package com.example.qwenagent.tools

import com.example.qwenagent.agent.Tool
import com.example.qwenagent.agent.ToolResult
import com.example.qwenagent.sandbox.CommandStatus
import com.example.qwenagent.sandbox.SandboxManager
import org.json.JSONObject

/**
 * 파일 읽기 도구.
 * 샌드박스 내 파일의 내용을 읽어 줄 번호 접두사와 함께 반환한다.
 * 선택적으로 줄 범위(start_line, end_line)를 지정할 수 있다.
 *
 * 출력 제한: 최대 1500자 (머리만 잘라내기)
 */
class FileReadTool(private val sandbox: SandboxManager) : Tool {

    override val name: String = "file_read"

    override val description: String =
        "Read the contents of a specific file with line numbers. " +
        "Use ONLY when you need to read a known file's content. " +
        "Optionally specify a line range (start_line, end_line) to read a portion. " +
        "Do NOT use for listing directory contents - use 'shell' with ls instead."

    override val parametersSchema: String = """
        {
          "type": "object",
          "properties": {
            "path": {
              "type": "string",
              "description": "Absolute path of the file to read"
            },
            "start_line": {
              "type": "integer",
              "description": "Starting line number (1-based, optional)"
            },
            "end_line": {
              "type": "integer",
              "description": "Ending line number (inclusive, optional)"
            }
          },
          "required": ["path"]
        }
    """.trimIndent()

    companion object {
        private const val MAX_CHARS = 1500
        private const val TIMEOUT_MS = 30_000L
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        val path = arguments.optString("path", "")
        if (path.isBlank()) {
            return ToolResult(
                success = false,
                output = "ERROR: 'path' 인자가 비어 있습니다",
                rawLength = 0
            )
        }

        val session = sandbox.getCurrentSession()
            ?: return ToolResult(
                success = false,
                output = "ERROR: 샌드박스 세션이 없습니다",
                rawLength = 0
            )

        val startLine = arguments.optInt("start_line", 0)
        val endLine = arguments.optInt("end_line", 0)

        return try {
            // 먼저 파일 존재 여부 확인
            val checkResult = session.executeCommand(
                "test -f '$path' && echo EXISTS || echo NOTFOUND",
                timeoutMs = TIMEOUT_MS
            )
            if (checkResult.output.contains("NOTFOUND")) {
                return ToolResult(
                    success = false,
                    output = "ERROR: 파일을 찾을 수 없습니다: $path",
                    rawLength = 0
                )
            }

            // 총 줄 수 조회
            val wcResult = session.executeCommand(
                "wc -l < '$path'",
                timeoutMs = TIMEOUT_MS
            )
            val totalLines = wcResult.output.trim().toIntOrNull() ?: 0

            // sed로 파일 읽기 (줄 번호 포함)
            val command = buildReadCommand(path, startLine, endLine)
            val result = session.executeCommand(command, timeoutMs = TIMEOUT_MS)

            if (result.status != CommandStatus.COMPLETED) {
                return ToolResult(
                    success = false,
                    output = "ERROR: 파일 읽기 실패: $path",
                    rawLength = 0
                )
            }

            val output = result.output
            if (output.isBlank()) {
                return ToolResult(
                    success = true,
                    output = "(빈 파일)",
                    rawLength = 0
                )
            }

            // 줄 수 계산 (표시된 줄 수)
            val shownLines = output.lines().size

            // 머리만 잘라내기
            val (truncated, rawLen) = OutputTruncator.headOnly(
                output, MAX_CHARS, totalLines, shownLines
            )

            ToolResult(
                success = true,
                output = truncated,
                rawLength = rawLen
            )
        } catch (e: Exception) {
            ToolResult(
                success = false,
                output = "ERROR: 파일 읽기 실패 - ${e.message}",
                rawLength = 0
            )
        }
    }

    /**
     * 줄 번호를 포함하여 파일을 읽는 셸 명령을 생성한다.
     * cat -n으로 줄 번호를 추가하고, sed로 범위를 지정한다.
     */
    private fun buildReadCommand(path: String, startLine: Int, endLine: Int): String {
        return when {
            startLine > 0 && endLine > 0 -> {
                // 특정 범위 읽기: sed로 범위 추출 후 줄 번호 재생성
                "sed -n '${startLine},${endLine}p' '$path' | " +
                    "awk -v start=$startLine '{printf \"%4d | %s\\n\", NR + start - 1, \$0}'"
            }
            startLine > 0 -> {
                // 시작 줄부터 끝까지
                "sed -n '${startLine},\$p' '$path' | " +
                    "awk -v start=$startLine '{printf \"%4d | %s\\n\", NR + start - 1, \$0}'"
            }
            endLine > 0 -> {
                // 처음부터 특정 줄까지
                "sed -n '1,${endLine}p' '$path' | " +
                    "awk '{printf \"%4d | %s\\n\", NR, \$0}'"
            }
            else -> {
                // 전체 파일 읽기
                "cat -n '$path' | sed 's/^\\s*//' | " +
                    "awk -F'\\t' '{printf \"%4d | %s\\n\", \$1, \$2}'"
            }
        }
    }
}
