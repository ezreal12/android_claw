package com.example.qwenagent.sandbox

/**
 * Command lifecycle states.
 *
 * RUNNING     -> command is currently executing in PTY
 * COMPLETED   -> marker detected, command finished normally
 * TIMED_OUT   -> timeout exceeded, process was interrupted (Ctrl+C)
 * FAILED      -> PTY error or session closed during execution
 * KILLED      -> explicitly killed by user/system via shell_kill
 * BACKGROUNDED -> running in background via shell_bg (nohup &)
 */
enum class CommandStatus {
    RUNNING,
    COMPLETED,
    TIMED_OUT,
    FAILED,
    KILLED,
    BACKGROUNDED
}

/**
 * Result of a command execution, replacing the raw String return.
 * Carries lifecycle status so callers can distinguish timeout from completion.
 */
data class CommandResult(
    val commandId: String,
    val status: CommandStatus,
    val output: String,
    val isPartial: Boolean,
    val elapsedMs: Long
)
