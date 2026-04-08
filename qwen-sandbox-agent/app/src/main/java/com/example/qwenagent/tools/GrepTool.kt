package com.example.qwenagent.tools

import com.example.qwenagent.agent.Tool
import com.example.qwenagent.agent.ToolResult
import com.example.qwenagent.sandbox.CommandStatus
import com.example.qwenagent.sandbox.SandboxManager
import org.json.JSONObject

/**
 * 텍스트 검색 도구.
 * 파일이나 디렉토리에서 정규표현식 패턴을 검색한다.
 *
 * 출력 제한: 최대 10줄 매칭, 초과 시 "[...총 N건 중 10건 표시]"
 * 매칭 없을 시: "패턴 '{pattern}'에 대한 매칭 결과 없음"
 */
class GrepTool(private val sandbox: SandboxManager) : Tool {

    override val name: String = "grep"

    override val description: String =
        "Search for text patterns in files using regular expressions. " +
        "Use ONLY when you need to find specific text/code patterns in known files or directories. " +
        "Do NOT use for listing files or general exploration - use 'shell' with ls/find instead."

    override val parametersSchema: String = """
        {
          "type": "object",
          "properties": {
            "pattern": {
              "type": "string",
              "description": "Regular expression pattern to search for"
            },
            "path": {
              "type": "string",
              "description": "Absolute path of file or directory to search in"
            }
          },
          "required": ["pattern", "path"]
        }
    """.trimIndent()

    companion object {
        private const val MAX_MATCH_LINES = 10
        private const val TIMEOUT_MS = 30_000L
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        val pattern = arguments.optString("pattern", "")
        val path = arguments.optString("path", "")

        if (pattern.isBlank()) {
            return ToolResult(
                success = false,
                output = "ERROR: 'pattern' 인자가 비어 있습니다",
                rawLength = 0
            )
        }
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

        return try {
            // pattern에서 셸 인젝션을 방지하기 위해 작은따옴표 이스케이프
            val safePattern = pattern.replace("'", "'\\''")

            // 디렉토리인 경우 -r 옵션 사용, 총 매칭 수도 함께 구함
            val grepCommand = buildGrepCommand(safePattern, path)
            val result = session.executeCommand(grepCommand, timeoutMs = TIMEOUT_MS)

            if (result.status != CommandStatus.COMPLETED && result.output.isBlank()) {
                return ToolResult(
                    success = true,
                    output = "패턴 '$pattern'에 대한 매칭 결과 없음",
                    rawLength = 0
                )
            }

            val output = result.output.trim()

            // grep이 매칭을 찾지 못한 경우 (exit code 1, 빈 출력)
            if (output.isBlank() || output == "0") {
                return ToolResult(
                    success = true,
                    output = "패턴 '$pattern'에 대한 매칭 결과 없음",
                    rawLength = 0
                )
            }

            // 출력 파싱: 마지막 줄은 총 매칭 수
            val lines = output.lines()
            val (matchLines, totalMatches) = extractMatchesAndCount(lines)

            if (matchLines.isEmpty()) {
                return ToolResult(
                    success = true,
                    output = "패턴 '$pattern'에 대한 매칭 결과 없음",
                    rawLength = 0
                )
            }

            // 줄 수 제한 잘라내기
            val (truncated, rawCount) = OutputTruncator.limitLines(
                matchLines, MAX_MATCH_LINES, totalMatches
            )

            ToolResult(
                success = true,
                output = truncated,
                rawLength = rawCount
            )
        } catch (e: Exception) {
            ToolResult(
                success = false,
                output = "ERROR: 검색 실패 - ${e.message}",
                rawLength = 0
            )
        }
    }

    /**
     * grep 명령 생성. -rn 옵션으로 재귀 검색 + 줄 번호 표시.
     * 매칭 결과와 총 매칭 수를 동시에 출력한다.
     *
     * 출력 형식:
     *   파일:줄번호:내용 (매칭 결과)
     *   TOTAL_MATCHES:N (마지막 줄, 총 매칭 수)
     *
     * 이전 버그: .replace('\n', ' ')로 결합 시 if/then/else/fi 사이에
     * 세미콜론이 없어 셸이 스크립트 본문을 그대로 출력했음.
     * 수정: 세미콜론으로 명시적으로 문장을 구분.
     */
    private fun buildGrepCommand(safePattern: String, path: String): String {
        val d = '$'  // shell variable prefix (escape Kotlin string template)
        return "MATCHES=${d}(grep -rn '$safePattern' '$path' 2>/dev/null); " +
            "if [ -z \"${d}MATCHES\" ]; then " +
            "echo \"0\"; " +
            "else " +
            "TOTAL=${d}(echo \"${d}MATCHES\" | wc -l); " +
            "echo \"${d}MATCHES\" | head -n ${MAX_MATCH_LINES + 5}; " +
            "echo \"TOTAL_MATCHES:${d}TOTAL\"; " +
            "fi"
    }

    /**
     * grep 출력에서 매칭 줄과 총 매칭 수를 분리한다.
     *
     * @return Pair(매칭 줄 리스트, 총 매칭 수)
     */
    private fun extractMatchesAndCount(lines: List<String>): Pair<List<String>, Int> {
        val matchLines = mutableListOf<String>()
        var totalMatches = 0

        for (line in lines) {
            when {
                line.startsWith("TOTAL_MATCHES:") -> {
                    totalMatches = line.substringAfter("TOTAL_MATCHES:").trim()
                        .toIntOrNull() ?: matchLines.size
                }
                line.isNotBlank() -> matchLines.add(line)
            }
        }

        // TOTAL_MATCHES 줄이 없으면 매칭 줄 수로 대체
        if (totalMatches == 0) {
            totalMatches = matchLines.size
        }

        return Pair(matchLines, totalMatches)
    }
}
