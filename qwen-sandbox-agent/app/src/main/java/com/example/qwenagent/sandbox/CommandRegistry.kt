package com.example.qwenagent.sandbox

import com.example.qwenagent.util.AppLog as Log
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks command lifecycle for backgrounded and timed-out commands.
 * Allows the LLM to check status and kill processes via shell_check / shell_kill.
 */
class CommandRegistry {
    companion object {
        private const val TAG = "CommandRegistry"
        private const val MAX_ENTRIES = 50
        private const val MAX_AGE_MS = 3600_000L // 1 hour
    }

    data class CommandEntry(
        val id: String,
        val command: String,
        val pid: Int = -1,
        val logFile: String = "",
        var status: CommandStatus = CommandStatus.RUNNING,
        val startTime: Long = System.currentTimeMillis(),
        val lastOutput: String = ""
    )

    private val entries = ConcurrentHashMap<String, CommandEntry>()

    /** Register a timed-out foreground command. */
    fun register(id: String, command: String, result: CommandResult) {
        cleanup()
        entries[id] = CommandEntry(
            id = id,
            command = command,
            status = CommandStatus.TIMED_OUT,
            lastOutput = result.output.takeLast(2000)
        )
        Log.i(TAG, "Registered timed-out command: $id (${command.take(80)})")
    }

    /** Register a background command with PID and log file. */
    fun registerBackground(id: String, command: String, pid: Int, logFile: String) {
        cleanup()
        entries[id] = CommandEntry(
            id = id,
            command = command,
            pid = pid,
            logFile = logFile,
            status = CommandStatus.BACKGROUNDED
        )
        Log.i(TAG, "Registered background command: $id, pid=$pid, log=$logFile")
    }

    fun get(id: String): CommandEntry? = entries[id]

    fun updateStatus(id: String, status: CommandStatus) {
        entries[id]?.let {
            it.status = status
            Log.d(TAG, "Updated $id status -> $status")
        }
    }

    fun listActive(): List<CommandEntry> {
        return entries.values.filter {
            it.status == CommandStatus.RUNNING || it.status == CommandStatus.BACKGROUNDED
        }
    }

    /** Remove entries older than MAX_AGE_MS or when exceeding MAX_ENTRIES. */
    fun cleanup() {
        val now = System.currentTimeMillis()
        entries.entries.removeIf { now - it.value.startTime > MAX_AGE_MS }
        // If still too many, remove oldest completed entries
        if (entries.size > MAX_ENTRIES) {
            entries.entries
                .filter {
                    it.value.status != CommandStatus.RUNNING &&
                        it.value.status != CommandStatus.BACKGROUNDED
                }
                .sortedBy { it.value.startTime }
                .take(entries.size - MAX_ENTRIES)
                .forEach { entries.remove(it.key) }
        }
    }
}
