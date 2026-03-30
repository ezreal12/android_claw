package com.example.npuagent.agent

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

sealed class AgentEvent {
    data class UserChat(val message: String) : AgentEvent()
    data class ShellOutput(val output: String) : AgentEvent()
    data class ShellProcessExit(val exitCode: Int) : AgentEvent()
    data class FileChanged(val path: String) : AgentEvent()
    data class ScheduledTask(val taskId: String) : AgentEvent()
    object Heartbeat : AgentEvent()
    object Stop : AgentEvent()
}

object EventBus {
    private val _events = MutableSharedFlow<AgentEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<AgentEvent> = _events

    suspend fun emit(event: AgentEvent) {
        _events.emit(event)
    }

    fun tryEmit(event: AgentEvent): Boolean {
        return _events.tryEmit(event)
    }
}
