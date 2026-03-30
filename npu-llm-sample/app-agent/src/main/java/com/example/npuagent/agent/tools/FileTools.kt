package com.example.npuagent.agent.tools

import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import org.json.JSONObject
import java.io.File

class FileReadTool(private val baseDir: File) : Tool {
    override val name = "file_read"
    override val description = "파일 내용을 읽습니다."
    override val parametersSchema = """{"path":{"type":"string","description":"읽을 파일 경로"}}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val path = args.optString("path", "")
        if (path.isBlank()) return ToolResult(false, "경로가 비어있습니다")
        val file = File(baseDir, path)
        return if (file.exists() && file.isFile) {
            ToolResult(true, file.readText().take(8000))
        } else {
            ToolResult(false, "파일을 찾을 수 없습니다: $path")
        }
    }
}

class FileWriteTool(private val baseDir: File) : Tool {
    override val name = "file_write"
    override val description = "파일에 내용을 작성합니다."
    override val parametersSchema = """{"path":{"type":"string","description":"파일 경로"},"content":{"type":"string","description":"작성할 내용"}}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val path = args.optString("path", "")
        val content = args.optString("content", "")
        if (path.isBlank()) return ToolResult(false, "경로가 비어있습니다")
        return try {
            val file = File(baseDir, path)
            file.parentFile?.mkdirs()
            file.writeText(content)
            ToolResult(true, "파일 작성 완료: $path (${content.length} bytes)")
        } catch (e: Exception) {
            ToolResult(false, "파일 작성 실패: ${e.message}")
        }
    }
}
