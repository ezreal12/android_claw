package com.example.npuagent.memory

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class AgentTask(
    val id: String = UUID.randomUUID().toString().take(8),
    val title: String,
    val status: String = "pending",  // pending, in_progress, done, failed
    val priority: Int = 0,           // 0=normal, 1=high, 2=urgent
    val createdAt: Long = System.currentTimeMillis(),
    val description: String = ""
)

class CoreMemory(private val baseDir: File) {
    private val coreDir = File(baseDir, "core").also { it.mkdirs() }
    private val identityFile = File(coreDir, "IDENTITY.md")
    private val userProfileFile = File(coreDir, "USER_PROFILE.md")
    private val taskQueueFile = File(coreDir, "TASK_QUEUE.json")

    init {
        if (!identityFile.exists()) {
            identityFile.writeText(DEFAULT_IDENTITY)
        }
        if (!userProfileFile.exists()) {
            userProfileFile.writeText(DEFAULT_USER_PROFILE)
        }
        if (!taskQueueFile.exists()) {
            taskQueueFile.writeText("[]")
        }
        Log.d(TAG, "CoreMemory initialized at ${baseDir.absolutePath}")
    }

    fun getIdentity(): String = identityFile.readText()
    fun getUserProfile(): String = userProfileFile.readText()

    fun updateIdentity(content: String) = identityFile.writeText(content)
    fun updateUserProfile(content: String) = userProfileFile.writeText(content)

    fun getTaskQueue(): List<AgentTask> {
        return try {
            val arr = JSONArray(taskQueueFile.readText())
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                AgentTask(
                    id = obj.getString("id"),
                    title = obj.getString("title"),
                    status = obj.optString("status", "pending"),
                    priority = obj.optInt("priority", 0),
                    createdAt = obj.optLong("createdAt", 0),
                    description = obj.optString("description", "")
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse task queue", e)
            emptyList()
        }
    }

    fun addTask(task: AgentTask) {
        val tasks = getTaskQueue().toMutableList()
        tasks.add(task)
        saveTaskQueue(tasks)
        Log.d(TAG, "Task added: ${task.id} - ${task.title}")
    }

    fun updateTask(taskId: String, status: String) {
        val tasks = getTaskQueue().map {
            if (it.id == taskId) it.copy(status = status) else it
        }
        saveTaskQueue(tasks)
    }

    fun completeTask(taskId: String) {
        Log.d(TAG, "Task completed: $taskId")
        updateTask(taskId, "done")
    }
    fun removeCompletedTasks() {
        val tasks = getTaskQueue().filter { it.status != "done" }
        saveTaskQueue(tasks)
    }

    private fun saveTaskQueue(tasks: List<AgentTask>) {
        val arr = JSONArray()
        tasks.forEach { t ->
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("title", t.title)
                put("status", t.status)
                put("priority", t.priority)
                put("createdAt", t.createdAt)
                put("description", t.description)
            })
        }
        taskQueueFile.writeText(arr.toString(2))
        Log.d(TAG, "Saved ${tasks.size} tasks")
    }

    fun toPromptBlock(): String = buildString {
        Log.d(TAG, "Building prompt block")
        appendLine("## 너의 정체성")
        appendLine(getIdentity())
        appendLine()
        appendLine("## 사용자 프로파일")
        appendLine(getUserProfile())
        appendLine()
        appendLine("## 현재 할 일")
        val tasks = getTaskQueue().filter { it.status != "done" }
        if (tasks.isEmpty()) {
            appendLine("할 일 없음")
        } else {
            tasks.sortedByDescending { it.priority }.forEach { t ->
                appendLine("- [${t.status}] ${t.title} (우선순위: ${t.priority})")
                if (t.description.isNotBlank()) appendLine("  ${t.description}")
            }
        }
    }

    companion object {
        private const val TAG = "CoreMemory"
        private val DEFAULT_IDENTITY = """
너는 NPU Agent이다. Galaxy S25 Ultra의 NPU에서 구동되는 자율 AI 에이전트이다.
너는 리눅스 샌드박스(Ubuntu)를 자유롭게 조작할 수 있다.
너는 사용자의 요청에 응답하고, 사용자가 없을 때도 할 일을 스스로 판단하고 행동한다.
도구를 사용하려면 <tool_call>JSON</tool_call> 형식으로 호출한다.
행동이 필요 없으면 NO_ACTION을 출력한다.
        """.trimIndent()

        private val DEFAULT_USER_PROFILE = """
아직 사용자 정보가 수집되지 않았습니다.
대화를 통해 사용자의 이름, 선호, 관심사 등을 학습하세요.
        """.trimIndent()
    }
}
