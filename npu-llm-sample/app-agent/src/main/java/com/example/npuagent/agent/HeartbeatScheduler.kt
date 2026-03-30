package com.example.npuagent.agent

import kotlinx.coroutines.*

class HeartbeatScheduler(private val scope: CoroutineScope) {
    private var job: Job? = null
    var intervalMs: Long = 180_000L  // 3분 기본값

    fun start(intervalMs: Long = this.intervalMs) {
        this.intervalMs = intervalMs
        stop()
        job = scope.launch {
            while (isActive) {
                delay(intervalMs)
                EventBus.emit(AgentEvent.Heartbeat)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    val isRunning: Boolean get() = job?.isActive == true
}
