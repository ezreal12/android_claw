package com.example.qwenagent.tools

import com.example.qwenagent.agent.Tool
import com.example.qwenagent.agent.ToolResult
import com.example.qwenagent.sandbox.CommandStatus
import com.example.qwenagent.sandbox.SandboxManager
import org.json.JSONObject

/**
 * 파일 정보 조회 도구.
 * 파일 또는 디렉토리의 메타데이터(타입, 크기, 권한, 수정일, 줄 수)를 반환한다.
 *
 * 출력 형식:
 *   파일: type=file size=2468 lines=87 perm=-rw-r--r-- modified=2026-04-07T10:00:00
 *   디렉토리: type=dir entries=12 perm=drwxr-xr-x modified=2026-04-07T09:55:00
 */
class FileInfoTool(private val sandbox: SandboxManager) : Tool {

    override val name: String = "file_info"

    override val description: String =
        "Get metadata (size, permissions, type, modification date) of a specific known file or directory. " +
        "Use ONLY when you need metadata about a file you already know exists. " +
        "Do NOT use for listing directory contents or exploring files - use 'shell' with ls instead."

    override val parametersSchema: String = """
        {
          "type": "object",
          "properties": {
            "path": {
              "type": "string",
              "description": "Absolute path of the file or directory to inspect"
            }
          },
          "required": ["path"]
        }
    """.trimIndent()

    companion object {
        private const val TIMEOUT_MS = 15_000L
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

        return try {
            // 파일/디렉토리 존재 여부 확인
            val checkResult = session.executeCommand(
                "test -e '$path' && echo EXISTS || echo NOTFOUND",
                timeoutMs = TIMEOUT_MS
            )
            if (checkResult.output.contains("NOTFOUND")) {
                return ToolResult(
                    success = false,
                    output = "ERROR: No such file: $path",
                    rawLength = 0
                )
            }

            // stat + ls -la로 정보 수집 (한 명령으로 합침)
            // 디렉토리인지 파일인지 판별
            val infoCommand = buildInfoCommand(path)
            val infoResult = session.executeCommand(infoCommand, timeoutMs = TIMEOUT_MS)

            if (infoResult.status != CommandStatus.COMPLETED) {
                return ToolResult(
                    success = false,
                    output = "ERROR: 파일 정보 조회 실패: $path",
                    rawLength = 0
                )
            }

            val output = parseInfoOutput(infoResult.output, path)
            ToolResult(
                success = true,
                output = output,
                rawLength = output.length
            )
        } catch (e: Exception) {
            ToolResult(
                success = false,
                output = "ERROR: 파일 정보 조회 실패 - ${e.message}",
                rawLength = 0
            )
        }
    }

    /**
     * 파일/디렉토리 정보를 수집하는 셸 명령 생성.
     * 출력 형식: TYPE|SIZE|PERM|MTIME|EXTRA
     *   TYPE: file 또는 dir
     *   SIZE: 바이트 크기
     *   PERM: 권한 문자열
     *   MTIME: 수정 시간
     *   EXTRA: 줄 수(파일) 또는 엔트리 수(디렉토리)
     */
    private fun buildInfoCommand(path: String): String {
        val d = '$'  // shell variable prefix (escape Kotlin string template)
        return """
            if [ -d '$path' ]; then
                PERM=${d}(ls -ld '$path' | awk '{print ${d}1}')
                MTIME=${d}(stat -c '%y' '$path' 2>/dev/null | cut -d'.' -f1 | tr ' ' 'T' || date -r '$path' '+%Y-%m-%dT%H:%M:%S' 2>/dev/null || echo 'unknown')
                ENTRIES=${d}(ls -1A '$path' 2>/dev/null | wc -l)
                echo "type=dir entries=${d}ENTRIES perm=${d}PERM modified=${d}MTIME"
            else
                SIZE=${d}(stat -c '%s' '$path' 2>/dev/null || wc -c < '$path')
                PERM=${d}(ls -l '$path' | awk '{print ${d}1}')
                MTIME=${d}(stat -c '%y' '$path' 2>/dev/null | cut -d'.' -f1 | tr ' ' 'T' || date -r '$path' '+%Y-%m-%dT%H:%M:%S' 2>/dev/null || echo 'unknown')
                LINES=${d}(wc -l < '$path' 2>/dev/null || echo '0')
                echo "type=file size=${d}SIZE lines=${d}LINES perm=${d}PERM modified=${d}MTIME"
            fi
        """.trimIndent().replace('\n', ' ')
    }

    /**
     * 셸 출력에서 정보를 파싱하여 정규화된 형식으로 반환한다.
     * 셸 명령이 이미 올바른 형식을 출력하므로, 기본적으로 trim만 수행한다.
     */
    private fun parseInfoOutput(rawOutput: String, path: String): String {
        val trimmed = rawOutput.trim()
        // 셸 명령이 이미 올바른 형식을 생성하므로 그대로 반환
        return if (trimmed.startsWith("type=")) {
            trimmed
        } else {
            // 예상치 못한 출력이면 raw 출력 반환
            "path=$path $trimmed"
        }
    }
}
