package com.example.npuagent.sandbox

import com.example.npullmengine.AppLogger as Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.reflect.Field

class PtySession(
    private val fd: Int,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "PtySession"
    }

    private val _output = MutableSharedFlow<String>(replay = 100, extraBufferCapacity = 1000)
    val outputFlow: SharedFlow<String> = _output

    private val outputBuffer = StringBuilder()
    private var readJob: Job? = null
    private var isClosed = false

    // Convert int fd to FileDescriptor via reflection
    private fun fdToFileDescriptor(fd: Int): FileDescriptor {
        val fileDescriptor = FileDescriptor()
        val field: Field = FileDescriptor::class.java.getDeclaredField("descriptor")
        field.isAccessible = true
        field.setInt(fileDescriptor, fd)
        return field.let { fileDescriptor }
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
                        _output.emit("\n[셸 프로세스 종료]\n")
                        break
                    }
                    val text = String(buffer, 0, bytesRead)
                    outputBuffer.append(text)
                    _output.emit(text)
                }
            } catch (e: Exception) {
                if (!isClosed) {
                    Log.e(TAG, "PTY read error", e)
                    _output.emit("\n[PTY 읽기 오류: ${e.message}]\n")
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
                _output.emit("\n[PTY 쓰기 오류: ${e.message}]\n")
            }
        }
    }

    suspend fun executeCommand(command: String, timeoutMs: Long = 30000): String {
        Log.d(TAG, "Executing: ${command.take(100)}")
        val startTime = System.currentTimeMillis()
        val marker = "___CMD_DONE_${System.currentTimeMillis()}___"
        val fullCommand = "$command; echo $marker\n"

        val collected = StringBuilder()
        val job = scope.launch {
            outputFlow.collect { text ->
                collected.append(text)
                if (collected.contains(marker)) {
                    cancel()
                }
            }
        }

        write(fullCommand)

        try {
            withTimeout(timeoutMs) { job.join() }
        } catch (e: TimeoutCancellationException) {
            job.cancel()
        }

        // Remove the marker and command echo from output
        val result = collected.toString()
        val markerIdx = result.indexOf(marker)
        val elapsed = System.currentTimeMillis() - startTime
        Log.d(TAG, "Command completed in ${elapsed}ms")
        return if (markerIdx >= 0) {
            result.substring(0, markerIdx).trim()
        } else {
            result.trim()
        }
    }

    fun resize(rows: Int, cols: Int) {
        PtyNative.nativeResizeWindow(fd, rows, cols)
    }

    fun getFullOutput(): String = outputBuffer.toString()

    fun close() {
        Log.d(TAG, "PTY session closed")
        isClosed = true
        readJob?.cancel()
        try { inputStream.close() } catch (_: Exception) {}
        try { outputStream.close() } catch (_: Exception) {}
        PtyNative.nativeClose(fd)
    }
}
