package com.example.qwenagent.sandbox

import com.example.qwenagent.util.AppLog as Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.onSubscription
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.reflect.Field
import java.util.UUID

/**
 * PTY (Pseudo-Terminal) session manager.
 * Executes shell commands via native PTY and collects output using marker-based
 * completion detection (proven pattern from npu-llm-sample).
 */
class PtySession(
    private val fd: Int,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "PtySession"
        /** Max output kept in memory for getFullOutput(). ~512KB cap. */
        private const val MAX_OUTPUT_BUFFER = 512_000
    }

    // replay=0 prevents previous command output contamination.
    // DROP_OLDEST prevents deadlock when buffer is full.
    // extraBufferCapacity=4000 for better throughput on large outputs.
    private val _output = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 4000,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val outputFlow: SharedFlow<String> = _output

    // Capped output buffer to prevent OOM
    private val outputBuffer = StringBuilder()
    private var readJob: Job? = null
    private var isClosed = false

    private fun fdToFileDescriptor(fd: Int): FileDescriptor {
        val fileDescriptor = FileDescriptor()
        val field: Field = FileDescriptor::class.java.getDeclaredField("descriptor")
        field.isAccessible = true
        field.setInt(fileDescriptor, fd)
        return fileDescriptor
    }

    private val fileDescriptor = fdToFileDescriptor(fd)
    private val inputStream = FileInputStream(fileDescriptor)
    private val outputStream = FileOutputStream(fileDescriptor)

    fun start() {
        Log.d(TAG, "PTY session started, fd=$fd")
        readJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(4096)
            try {
                while (isActive && !isClosed) {
                    val bytesRead = inputStream.read(buffer)
                    if (bytesRead <= 0) {
                        _output.emit("\n[Shell process exited]\n")
                        break
                    }
                    val text = String(buffer, 0, bytesRead)
                    Log.v(TAG, "PTY chunk (${bytesRead}B): ${text.take(200)}")

                    // Cap output buffer to prevent OOM
                    synchronized(outputBuffer) {
                        outputBuffer.append(text)
                        if (outputBuffer.length > MAX_OUTPUT_BUFFER) {
                            val excess = outputBuffer.length - MAX_OUTPUT_BUFFER / 2
                            outputBuffer.delete(0, excess)
                        }
                    }

                    _output.emit(text)
                }
            } catch (e: Exception) {
                if (!isClosed) {
                    Log.e(TAG, "PTY read error", e)
                    _output.emit("\n[PTY read error: ${e.message}]\n")
                }
            }
        }
    }

    suspend fun write(command: String) {
        Log.d(TAG, "Writing to PTY: ${command.take(100)}")
        withContext(Dispatchers.IO) {
            try {
                outputStream.write(command.toByteArray())
                outputStream.flush()
            } catch (e: Exception) {
                Log.e(TAG, "PTY write error", e)
                _output.emit("\n[PTY write error: ${e.message}]\n")
            }
        }
    }

    /**
     * Execute a command and wait for completion marker or timeout.
     *
     * Uses UUID-based marker for reliable completion detection.
     * onSubscription ensures collector is ready before command is sent.
     * Ctrl+C on timeout cleans up running process to prevent output pollution.
     */
    suspend fun executeCommand(command: String, timeoutMs: Long = 30000): CommandResult {
        val commandId = "cmd_${UUID.randomUUID().toString().take(8)}"
        val marker = "___DONE_${commandId}___"
        val startTime = System.currentTimeMillis()
        Log.d(TAG, "[$commandId] Executing: ${command.take(100)} (timeout=${timeoutMs}ms)")

        val collected = StringBuilder()
        val collectorReady = CompletableDeferred<Unit>()

        // Marker must appear on its own line (after \n), not in echoed command.
        // PTY echoes: "cmd; echo MARKER" -- contains marker in echo text!
        // Real marker from `echo` command appears on its own line after \n.
        val job = scope.launch {
            _output
                .onSubscription { collectorReady.complete(Unit) }
                .collect { text ->
                    collected.append(text)
                    // Check for marker on its own line (\n or \r\n before marker)
                    val s = collected.toString()
                    if (s.contains("\n$marker") || s.contains("\r$marker")) {
                        Log.d(TAG, "[$commandId] Marker detected on own line")
                        cancel()
                    }
                }
        }

        var status = CommandStatus.COMPLETED
        try {
            // Wait until collector is actually subscribed
            collectorReady.await()

            // Now safe to send command
            val fullCommand = "$command; echo $marker\n"
            write(fullCommand)

            withTimeout(timeoutMs) { job.join() }
        } catch (e: TimeoutCancellationException) {
            status = CommandStatus.TIMED_OUT
            Log.w(TAG, "[$commandId] Timed out after ${timeoutMs}ms")
            // Send Ctrl+C to interrupt the running process
            cleanupAfterTimeout()
        } catch (e: CancellationException) {
            status = CommandStatus.FAILED
            Log.w(TAG, "[$commandId] Cancelled externally")
            throw e // Re-throw to propagate coroutine cancellation
        } catch (e: Exception) {
            status = CommandStatus.FAILED
            Log.e(TAG, "[$commandId] Execution error: ${e.message}", e)
        } finally {
            // Collector cleanup guaranteed on ALL paths
            job.cancel()
        }

        val elapsed = System.currentTimeMillis() - startTime
        val result = collected.toString()

        // Find marker on its OWN LINE, not inside echoed command text.
        val newlineMarkerIdx = result.indexOf("\n$marker")
        val crMarkerIdx = result.indexOf("\r$marker")
        val markerIdx = when {
            newlineMarkerIdx >= 0 && crMarkerIdx >= 0 -> minOf(newlineMarkerIdx, crMarkerIdx)
            newlineMarkerIdx >= 0 -> newlineMarkerIdx
            crMarkerIdx >= 0 -> crMarkerIdx
            else -> result.indexOf(marker) // fallback for edge cases
        }

        Log.d(TAG, "[$commandId] Raw collected (${result.length} chars)")
        Log.d(TAG, "[$commandId] Marker index: $markerIdx")

        val output = if (markerIdx >= 0) {
            result.substring(0, markerIdx).trim()
        } else {
            result.trim()
        }

        // Remove command echo from output
        val cleanOutput = removeCommandEcho(output, command, marker)

        Log.d(TAG, "[$commandId] Done: status=$status, elapsed=${elapsed}ms, " +
            "output=${cleanOutput.length} chars")
        return CommandResult(
            commandId = commandId,
            status = status,
            output = cleanOutput,
            isPartial = status != CommandStatus.COMPLETED,
            elapsedMs = elapsed
        )
    }

    /**
     * Send Ctrl+C (ETX, 0x03) to interrupt the current foreground process.
     * Wait briefly for the shell to recover before returning.
     */
    private suspend fun cleanupAfterTimeout() {
        try {
            withContext(Dispatchers.IO) {
                outputStream.write(3) // Ctrl+C = ETX
                outputStream.flush()
            }
            // Wait for shell to handle SIGINT and show prompt
            delay(500)
            Log.d(TAG, "Ctrl+C sent, waited 500ms for cleanup")
        } catch (e: Exception) {
            Log.w(TAG, "Cleanup after timeout failed: ${e.message}")
        }
    }

    /**
     * Remove the echoed command, marker, and terminal escape sequences
     * from collected output. PTY echoes typed characters, so the first
     * line(s) often contain the command itself.
     */
    private fun removeCommandEcho(output: String, command: String, marker: String): String {
        val lines = output.lines().toMutableList()

        // Remove lines that contain the marker pattern (partial match)
        lines.removeAll { it.contains("___DONE_") || it.contains(marker) }

        // Remove leading lines that match the command echo
        val cmdWords = command.trim().take(40)
        while (lines.isNotEmpty() && lines[0].trim().startsWith(cmdWords.take(20))) {
            lines.removeAt(0)
        }

        // Strip VT/ANSI escape sequences and \r from remaining lines
        return lines.joinToString("\n") { stripAnsiAndCr(it) }.trim()
    }

    /** Remove ANSI/VT escape sequences and carriage returns from a line */
    private fun stripAnsiAndCr(line: String): String {
        return line
            .replace(Regex("""\x1b\[[^a-zA-Z]*[a-zA-Z]"""), "")  // CSI sequences: ESC[...X
            .replace(Regex("""\x1b\][^\x07]*\x07"""), "")          // OSC sequences: ESC]...BEL
            .replace(Regex("""\x1b\][^\x1b]*\x1b\\"""), "")        // OSC sequences: ESC]...ST
            .replace("\r", "")
    }

    fun resize(rows: Int, cols: Int) {
        PtyNative.nativeResizeWindow(fd, rows, cols)
    }

    fun getFullOutput(): String {
        synchronized(outputBuffer) {
            return outputBuffer.toString()
        }
    }

    fun close() {
        Log.d(TAG, "PTY session closed")
        isClosed = true
        readJob?.cancel()
        try { inputStream.close() } catch (_: Exception) {}
        try { outputStream.close() } catch (_: Exception) {}
        PtyNative.nativeClose(fd)
    }
}
