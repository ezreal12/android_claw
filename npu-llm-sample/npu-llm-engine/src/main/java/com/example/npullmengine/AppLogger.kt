package com.example.npullmengine

import android.content.Context
import android.util.Log as AndroidLog
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Application-level logger that writes to both logcat AND a dedicated log file.
 * Drop-in replacement for android.util.Log via: import ...AppLogger as Log
 *
 * Log file: {filesDir}/npu-agent.log (max 30MB, resets on overflow)
 */
object AppLogger {
    private const val MAX_SIZE = 30L * 1024 * 1024 // 30 MB
    private const val FILE_NAME = "npu-agent.log"

    @Volatile private var logFile: File? = null
    private var writer: PrintWriter? = null
    private val lock = Any()
    private val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    /** Call once from Application.onCreate(). */
    fun init(context: Context) {
        synchronized(lock) {
            logFile = File(context.filesDir, FILE_NAME)
            openWriter()
        }
    }

    /** Returns the log file path (for C++ native logging). Null if not initialized. */
    fun getLogFilePath(): String? = logFile?.absolutePath

    // ── Public API (matches android.util.Log signatures) ─────────

    fun v(tag: String, msg: String): Int {
        write("V", tag, msg); return AndroidLog.v(tag, msg)
    }
    fun d(tag: String, msg: String): Int {
        write("D", tag, msg); return AndroidLog.d(tag, msg)
    }
    fun i(tag: String, msg: String): Int {
        write("I", tag, msg); return AndroidLog.i(tag, msg)
    }
    fun w(tag: String, msg: String): Int {
        write("W", tag, msg); return AndroidLog.w(tag, msg)
    }
    fun e(tag: String, msg: String): Int {
        write("E", tag, msg); return AndroidLog.e(tag, msg)
    }

    fun v(tag: String, msg: String, tr: Throwable?): Int {
        tr?.let { write("V", tag, "$msg\n${getStackTraceString(it)}") } ?: write("V", tag, msg)
        return AndroidLog.v(tag, msg, tr)
    }
    fun d(tag: String, msg: String, tr: Throwable?): Int {
        tr?.let { write("D", tag, "$msg\n${getStackTraceString(it)}") } ?: write("D", tag, msg)
        return AndroidLog.d(tag, msg, tr)
    }
    fun i(tag: String, msg: String, tr: Throwable?): Int {
        tr?.let { write("I", tag, "$msg\n${getStackTraceString(it)}") } ?: write("I", tag, msg)
        return AndroidLog.i(tag, msg, tr)
    }
    fun w(tag: String, msg: String, tr: Throwable?): Int {
        tr?.let { write("W", tag, "$msg\n${getStackTraceString(it)}") } ?: write("W", tag, msg)
        return AndroidLog.w(tag, msg, tr)
    }
    fun e(tag: String, msg: String, tr: Throwable?): Int {
        tr?.let { write("E", tag, "$msg\n${getStackTraceString(it)}") } ?: write("E", tag, msg)
        return AndroidLog.e(tag, msg, tr)
    }

    fun getStackTraceString(tr: Throwable?): String = AndroidLog.getStackTraceString(tr)

    // ── Internal ─────────────────────────────────────────────────

    private fun openWriter() {
        val f = logFile ?: return
        try {
            writer = PrintWriter(FileWriter(f, true), true)
        } catch (_: Exception) { /* ignore */ }
    }

    private fun write(level: String, tag: String, msg: String) {
        synchronized(lock) {
            val f = logFile ?: return
            try {
                if (f.exists() && f.length() > MAX_SIZE) {
                    writer?.close()
                    writer = null
                    f.delete()
                    openWriter()
                }
                val w = writer ?: run { openWriter(); writer } ?: return
                w.println("${df.format(Date())} $level/$tag: $msg")
            } catch (_: Exception) {
                try { writer?.close() } catch (_: Exception) { /* ignore */ }
                writer = null
            }
        }
    }
}
