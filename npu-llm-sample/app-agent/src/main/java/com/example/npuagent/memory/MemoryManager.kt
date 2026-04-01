package com.example.npuagent.memory

import android.content.Context
import com.example.npullmengine.AppLogger as Log
import java.io.File

class MemoryManager(context: Context) {
    private val memoryDir = File(context.filesDir, "agent-memory").also { it.mkdirs() }

    val core = CoreMemory(memoryDir)
    val episodic = EpisodicMemory(context)
    val procedural = ProceduralMemory(memoryDir)

    companion object {
        private const val TAG = "MemoryManager"
    }

    init {
        Log.d(TAG, "MemoryManager initialized")
    }

    fun buildSystemPrompt(): String = buildString {
        append(core.toPromptBlock())
    }.also { result ->
        Log.d(TAG, "System prompt built (${result.length} chars)")
    }

    fun buildContextBlock(maxEntries: Int = 10): String = buildString {
        // 최근 하트비트 요약
        val heartbeats = episodic.getRecentHeartbeatSummaries(3)
        if (heartbeats.isNotEmpty()) {
            appendLine()
            appendLine("## 최근 하트비트 요약")
            heartbeats.forEach { appendLine("- $it") }
        }
        // 최근 활동
        append(episodic.toRecentContextBlock(maxEntries))
    }

    fun onChatMessage(role: String, content: String) {
        Log.d(TAG, "Chat: [$role] ${content.take(50)}")
        episodic.addEpisode("chat", role, content)
    }

    fun onHeartbeatResult(action: String, result: String) {
        Log.d(TAG, "Heartbeat result: $action")
        episodic.addEpisode("heartbeat", "system", "$action: $result",
            metadata = """{"action":"$action"}""")
    }

    fun onToolResult(toolName: String, result: String) {
        Log.d(TAG, "Tool result: $toolName (${result.take(50)})")
        episodic.addEpisode("tool_result", "tool", result,
            metadata = """{"tool":"$toolName"}""")
    }

    fun onAction(description: String) {
        episodic.addEpisode("action", "assistant", description)
    }
}
