package com.example.npuagent.agent.tools

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import com.example.npuagent.memory.MemoryManager
import org.json.JSONObject

class MemoryReadTool(private val memory: MemoryManager) : Tool {
    companion object { private const val TAG = "MemoryReadTool" }

    override val name = "memory_read"
    override val description = "현재 메모리(정체성, 사용자 프로필, 할 일 목록)를 읽습니다."
    override val parametersSchema = """{"type": "object", "properties": {"section": {"type": "string", "description": "읽을 섹션: identity, user_profile, task_queue, recent_episodes"}}, "required": ["section"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val section = args.optString("section", "")
        Log.d(TAG, "execute() section=$section")
        return when (section) {
            "identity" -> {
                val result = memory.core.getIdentity()
                Log.i(TAG, "Read identity (${result.length} chars)")
                ToolResult(true, result)
            }
            "user_profile" -> {
                val result = memory.core.getUserProfile()
                Log.i(TAG, "Read user_profile (${result.length} chars)")
                ToolResult(true, result)
            }
            "task_queue" -> {
                val tasks = memory.core.getTaskQueue()
                val result = tasks.joinToString("\n") {
                    "[${it.status}] ${it.title} - ${it.description}"
                }
                Log.i(TAG, "Read task_queue (${tasks.size} tasks)")
                ToolResult(true, result)
            }
            "recent_episodes" -> {
                val result = memory.episodic.toRecentContextBlock()
                Log.i(TAG, "Read recent_episodes (${result.length} chars)")
                ToolResult(true, result)
            }
            else -> {
                Log.e(TAG, "Unknown section: $section")
                ToolResult(false, "알 수 없는 섹션. 사용 가능: identity, user_profile, task_queue, recent_episodes")
            }
        }
    }
}

class MemoryUpdateTool(private val memory: MemoryManager) : Tool {
    companion object { private const val TAG = "MemoryUpdateTool" }

    override val name = "memory_update"
    override val description = "메모리를 업데이트합니다 (정체성 또는 사용자 프로필)."
    override val parametersSchema = """{"type": "object", "properties": {"section": {"type": "string", "description": "업데이트할 섹션: identity, user_profile"}, "content": {"type": "string", "description": "새 내용"}}, "required": ["section", "content"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val section = args.optString("section", "")
        val content = args.optString("content", "")
        Log.d(TAG, "execute() section=$section, contentSize=${content.length}")
        if (content.isBlank()) return ToolResult(false, "내용이 비어있습니다")
        return when (section) {
            "identity" -> {
                memory.core.updateIdentity(content)
                Log.i(TAG, "Identity updated (${content.length} chars)")
                ToolResult(true, "정체성 업데이트 완료")
            }
            "user_profile" -> {
                memory.core.updateUserProfile(content)
                Log.i(TAG, "User profile updated (${content.length} chars)")
                ToolResult(true, "사용자 프로필 업데이트 완료")
            }
            else -> {
                Log.e(TAG, "Unknown section: $section")
                ToolResult(false, "알 수 없는 섹션. 사용 가능: identity, user_profile")
            }
        }
    }
}
