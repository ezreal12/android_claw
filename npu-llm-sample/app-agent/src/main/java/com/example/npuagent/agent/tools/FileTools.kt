package com.example.npuagent.agent.tools

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import org.json.JSONObject
import java.io.File

class FileReadTool(private val baseDir: File) : Tool {
    companion object { private const val TAG = "FileReadTool" }

    override val name = "file_read"
    override val description = "파일 내용을 읽습니다."
    override val parametersSchema = """{"type": "object", "properties": {"path": {"type": "string", "description": "읽을 파일 경로"}}, "required": ["path"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val path = args.optString("path", "")
        Log.d(TAG, "execute() path=$path")
        if (path.isBlank()) return ToolResult(false, "경로가 비어있습니다")
        val file = File(baseDir, path)
        return if (file.exists() && file.isFile) {
            val content = file.readText().take(8000)
            Log.i(TAG, "File read success: $path (${file.length()} bytes, returned ${content.length} chars)")
            ToolResult(true, content)
        } else {
            Log.e(TAG, "File not found: $path (resolved: ${file.absolutePath})")
            ToolResult(false, "파일을 찾을 수 없습니다: $path")
        }
    }
}

class FileWriteTool(private val baseDir: File) : Tool {
    companion object { private const val TAG = "FileWriteTool" }

    override val name = "file_write"
    override val description = "파일에 내용을 작성합니다."
    override val parametersSchema = """{"type": "object", "properties": {"path": {"type": "string", "description": "파일 경로"}, "content": {"type": "string", "description": "작성할 내용"}}, "required": ["path", "content"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val path = args.optString("path", "")
        val content = args.optString("content", "")
        Log.d(TAG, "execute() path=$path, contentSize=${content.length}")
        if (path.isBlank()) return ToolResult(false, "경로가 비어있습니다")
        return try {
            val file = File(baseDir, path)
            file.parentFile?.mkdirs()
            file.writeText(content)
            Log.i(TAG, "File write success: $path (${content.length} bytes)")
            ToolResult(true, "파일 작성 완료: $path (${content.length} bytes)")
        } catch (e: Exception) {
            Log.e(TAG, "File write failed: $path", e)
            ToolResult(false, "파일 작성 실패: ${e.message}")
        }
    }
}
