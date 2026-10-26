package com.example.qwenagent.util

import android.content.Context
import android.util.Log as AndroidLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 앱 내부 파일 로거.
 *
 * - 모든 로그를 `Android/data/com.watchaibo/files/logs/agent-XX.log` 에 기록한다.
 * - 최대 300MB(10MB 청크 * 30개) 보관. 초과 시 가장 오래된 청크부터 삭제된다.
 * - logcat 에도 동시에 기록한다(기존 동작 유지).
 * - 기존 `android.util.Log` 호출부를 그대로 두기 위해,
 *   각 파일에서 `import com.example.qwenagent.util.AppLog as Log` 로 교체하면 된다.
 *
 * 파일 한 줄 형식:
 * `2026-10-26 21:32:10.123 D/PlanExecuteLoop: 메시지`
 */
object AppLog {

    private const val TAG = "AppLog"

    @Volatile
    private var ring: LogRing? = null

    @Volatile
    var logDir: File? = null
        private set

    private val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val io: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AppLog-io").apply { isDaemon = true }
    }

    /** Application.onCreate 에서 1회 호출한다. */
    fun init(context: Context) {
        if (ring != null) return

        val dir = context.getExternalFilesDir("logs") ?: File(context.filesDir, "logs")
        if (!dir.exists()) dir.mkdirs()
        logDir = dir

        val created = LogRing(
            dir = dir,
            chunkBytes = LogRing.DEFAULT_CHUNK_BYTES,
            maxChunks = LogRing.DEFAULT_MAX_CHUNKS
        )
        ring = created
        i(TAG, "파일 로깅 시작: ${dir.absolutePath} (최대 ${LogRing.DEFAULT_MAX_TOTAL_BYTES / 1024 / 1024}MB, 청크 ${LogRing.DEFAULT_CHUNK_BYTES / 1024 / 1024}MB x ${LogRing.DEFAULT_MAX_CHUNKS})")
    }

    /** 현재 기록 중인 파일. */
    fun currentFile(): File? = ring?.currentFile()

    fun v(tag: String, msg: String) {
        AndroidLog.v(tag, msg)
        write('V', tag, msg, null)
    }

    fun d(tag: String, msg: String) {
        AndroidLog.d(tag, msg)
        write('D', tag, msg, null)
    }

    fun i(tag: String, msg: String) {
        AndroidLog.i(tag, msg)
        write('I', tag, msg, null)
    }

    fun w(tag: String, msg: String) {
        AndroidLog.w(tag, msg)
        write('W', tag, msg, null)
    }

    fun w(tag: String, msg: String, tr: Throwable) {
        AndroidLog.w(tag, msg, tr)
        write('W', tag, msg, tr)
    }

    fun e(tag: String, msg: String) {
        AndroidLog.e(tag, msg)
        write('E', tag, msg, null)
    }

    fun e(tag: String, msg: String, tr: Throwable) {
        AndroidLog.e(tag, msg, tr)
        write('E', tag, msg, tr)
    }

    private fun write(level: Char, tag: String, msg: String, tr: Throwable?) {
        val target = ring ?: return
        val stamp = synchronized(formatter) { formatter.format(Date()) }

        val line = buildString {
            append(stamp)
            append(' ')
            append(level)
            append('/')
            append(tag)
            append(": ")
            append(msg)
            if (tr != null) {
                append('\n')
                append(AndroidLog.getStackTraceString(tr))
            }
            append('\n')
        }

        io.execute {
            try {
                target.append(line)
            } catch (_: Exception) {
                // 파일 기록 실패가 앱 동작을 막지 않게 한다.
            }
        }
    }
}
