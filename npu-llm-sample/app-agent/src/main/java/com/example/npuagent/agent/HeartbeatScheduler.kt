package com.example.npuagent.agent

import com.example.npullmengine.AppLogger as Log
import kotlinx.coroutines.*

class HeartbeatScheduler(private val scope: CoroutineScope) {
    companion object { private const val TAG = "HeartbeatScheduler" }

    private var job: Job? = null
    var intervalMs: Long = 180_000L  // 3분 기본값

    fun start(intervalMs: Long = this.intervalMs) {
        this.intervalMs = intervalMs
        Log.i(TAG, "Heartbeat started: interval=${intervalMs}ms")
        stop()
        job = scope.launch {
            while (isActive) {
                delay(intervalMs)
                Log.d(TAG, "Heartbeat tick")
                EventBus.emit(AgentEvent.Heartbeat)
            }
        }
    }

    fun stop() {
        Log.i(TAG, "Heartbeat stopped")
        job?.cancel()
        job = null
    }

    val isRunning: Boolean get() = job?.isActive == true
}
