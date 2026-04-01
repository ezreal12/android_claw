package com.example.npuagent.agent

import com.example.npullmengine.AppLogger as Log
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
    private const val TAG = "EventBus"
    private val _events = MutableSharedFlow<AgentEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<AgentEvent> = _events

    suspend fun emit(event: AgentEvent) {
        Log.d(TAG, "Event emitted: ${event.javaClass.simpleName}")
        _events.emit(event)
    }

    fun tryEmit(event: AgentEvent): Boolean {
        val result = _events.tryEmit(event)
        Log.d(TAG, "Event tryEmit: ${event.javaClass.simpleName}, success=$result")
        return result
    }
}
