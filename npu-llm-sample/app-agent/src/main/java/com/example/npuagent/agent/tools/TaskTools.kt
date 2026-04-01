package com.example.npuagent.agent.tools

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.agent.Tool
import com.example.npuagent.agent.ToolResult
import com.example.npuagent.memory.AgentTask
import com.example.npuagent.memory.MemoryManager
import org.json.JSONObject

class TaskAddTool(private val memory: MemoryManager) : Tool {
    companion object { private const val TAG = "TaskAddTool" }

    override val name = "task_add"
    override val description = "할 일 목록에 새 작업을 추가합니다."
    override val parametersSchema = """{"type": "object", "properties": {"title": {"type": "string", "description": "작업 제목"}, "description": {"type": "string", "description": "상세 설명"}, "priority": {"type": "integer", "description": "우선순위 0=보통, 1=높음, 2=긴급"}}, "required": ["title"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val title = args.optString("title", "")
        Log.d(TAG, "execute() title=$title")
        if (title.isBlank()) return ToolResult(false, "제목이 비어있습니다")
        val task = AgentTask(
            title = title,
            description = args.optString("description", ""),
            priority = args.optInt("priority", 0)
        )
        memory.core.addTask(task)
        Log.i(TAG, "Task added: [${task.id}] $title (priority=${task.priority})")
        return ToolResult(true, "작업 추가됨: [${task.id}] $title")
    }
}

class TaskCompleteTool(private val memory: MemoryManager) : Tool {
    companion object { private const val TAG = "TaskCompleteTool" }

    override val name = "task_complete"
    override val description = "할 일 목록의 작업을 완료로 표시합니다."
    override val parametersSchema = """{"type": "object", "properties": {"task_id": {"type": "string", "description": "완료할 작업 ID"}}, "required": ["task_id"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val taskId = args.optString("task_id", "")
        Log.d(TAG, "execute() taskId=$taskId")
        if (taskId.isBlank()) return ToolResult(false, "작업 ID가 비어있습니다")
        memory.core.completeTask(taskId)
        Log.i(TAG, "Task completed: $taskId")
        return ToolResult(true, "작업 완료: $taskId")
    }
}
