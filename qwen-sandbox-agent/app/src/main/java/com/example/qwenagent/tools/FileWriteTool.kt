package com.example.qwenagent.tools

import com.example.qwenagent.agent.Tool
import com.example.qwenagent.agent.ToolResult
import com.example.qwenagent.sandbox.CommandStatus
import com.example.qwenagent.sandbox.SandboxManager
import org.json.JSONObject

/**
 * 파일 쓰기 도구.
 * 샌드박스 내 파일에 내용을 작성한다. 부모 디렉토리가 없으면 자동 생성한다.
 * content의 특수문자(작은따옴표, 큰따옴표, 백슬래시, 달러 기호 등) 이스케이프 처리.
 */
class FileWriteTool(private val sandbox: SandboxManager) : Tool {

    override val name: String = "file_write"

    override val description: String =
        "Create or overwrite a file with the given content. " +
        "Automatically creates parent directories if they don't exist. " +
        "Use ONLY when you need to write content to a specific file."

    override val parametersSchema: String = """
        {
          "type": "object",
          "properties": {
            "path": {
              "type": "string",
              "description": "Absolute path of the file to write"
            },
            "content": {
              "type": "string",
              "description": "Content to write to the file"
            }
          },
          "required": ["path", "content"]
        }
    """.trimIndent()

    companion object {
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

        val content = arguments.optString("content", "")

        val session = sandbox.getCurrentSession()
            ?: return ToolResult(
                success = false,
                output = "ERROR: 샌드박스 세션이 없습니다",
                rawLength = 0
            )

        return try {
            // 부모 디렉토리 생성
            val dirPath = path.substringBeforeLast('/')
            if (dirPath.isNotEmpty() && dirPath != path) {
                session.executeCommand("mkdir -p '$dirPath'", timeoutMs = TIMEOUT_MS)
            }

            // content를 base64로 인코딩하여 특수문자 문제를 완전히 회피
            val base64Content = android.util.Base64.encodeToString(
                content.toByteArray(Charsets.UTF_8),
                android.util.Base64.NO_WRAP
            )

            // base64 디코딩으로 파일 작성 (특수문자에 안전)
            val writeCommand = "echo '$base64Content' | base64 -d > '$path'"
            val writeResult = session.executeCommand(writeCommand, timeoutMs = TIMEOUT_MS)

            if (writeResult.status != CommandStatus.COMPLETED) {
                return ToolResult(
                    success = false,
                    output = "ERROR: 파일 쓰기 실패: $path",
                    rawLength = 0
                )
            }

            // 에러 확인 (Permission denied 등)
            if (writeResult.output.contains("Permission denied") ||
                writeResult.output.contains("No such file") ||
                writeResult.output.contains("Read-only")
            ) {
                return ToolResult(
                    success = false,
                    output = "ERROR: ${writeResult.output.trim()}",
                    rawLength = writeResult.output.length
                )
            }

            // 작성된 파일 크기 확인
            val sizeResult = session.executeCommand(
                "wc -c < '$path'",
                timeoutMs = TIMEOUT_MS
            )
            val bytesWritten = sizeResult.output.trim().toIntOrNull()
                ?: content.toByteArray(Charsets.UTF_8).size

            val output = "OK: $path ($bytesWritten bytes written)"
            ToolResult(
                success = true,
                output = output,
                rawLength = output.length
            )
        } catch (e: Exception) {
            ToolResult(
                success = false,
                output = "ERROR: 파일 쓰기 실패 - ${e.message}",
                rawLength = 0
            )
        }
    }
}
