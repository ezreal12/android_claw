package com.example.npuagent.agent.tools

import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import com.example.npuagent.memory.MemoryManager
import org.json.JSONObject

class MemoryReadTool(private val memory: MemoryManager) : Tool {
    override val name = "memory_read"
    override val description = "현재 메모리(정체성, 사용자 프로필, 할 일 목록)를 읽습니다."
    override val parametersSchema = """{"section":{"type":"string","description":"읽을 섹션: identity, user_profile, task_queue, recent_episodes"}}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        return when (args.optString("section", "")) {
            "identity" -> ToolResult(true, memory.core.getIdentity())
            "user_profile" -> ToolResult(true, memory.core.getUserProfile())
            "task_queue" -> ToolResult(true, memory.core.getTaskQueue().joinToString("\n") {
                "[${it.status}] ${it.title} - ${it.description}"
            })
            "recent_episodes" -> ToolResult(true, memory.episodic.toRecentContextBlock())
            else -> ToolResult(false, "알 수 없는 섹션. 사용 가능: identity, user_profile, task_queue, recent_episodes")
        }
    }
}

class MemoryUpdateTool(private val memory: MemoryManager) : Tool {
    override val name = "memory_update"
    override val description = "메모리를 업데이트합니다 (정체성 또는 사용자 프로필)."
    override val parametersSchema = """{"section":{"type":"string","description":"업데이트할 섹션: identity, user_profile"},"content":{"type":"string","description":"새 내용"}}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val section = args.optString("section", "")
        val content = args.optString("content", "")
        if (content.isBlank()) return ToolResult(false, "내용이 비어있습니다")
        return when (section) {
            "identity" -> {
                memory.core.updateIdentity(content)
                ToolResult(true, "정체성 업데이트 완료")
            }
            "user_profile" -> {
                memory.core.updateUserProfile(content)
                ToolResult(true, "사용자 프로필 업데이트 완료")
            }
            else -> ToolResult(false, "알 수 없는 섹션. 사용 가능: identity, user_profile")
        }
    }
}
