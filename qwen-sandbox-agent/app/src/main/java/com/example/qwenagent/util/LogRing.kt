package com.example.qwenagent.util

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.Writer

/**
 * 크기 상한 링 파일 로거 (Android 의존성 없음 — JVM 단위 테스트 가능).
 *
 * 동작:
 * - [dir] 아래에 `agent-00.log` ~ `agent-(maxChunks-1).log` 청크를 순환하며 기록한다.
 * - 현재 청크가 [chunkBytes]를 넘으면 다음 인덱스로 회전하고 그 파일을 덮어쓴다.
 *   인덱스가 순환하므로 덮어쓰이는 파일은 항상 "가장 오래된" 청크다.
 * - 최대 보관량 = [chunkBytes] * [maxChunks]. (기본 10MB * 30 = 300MB)
 */
class LogRing(
    private val dir: File,
    private val chunkBytes: Long = DEFAULT_CHUNK_BYTES,
    private val maxChunks: Int = DEFAULT_MAX_CHUNKS
) {

    companion object {
        const val DEFAULT_CHUNK_BYTES: Long = 10L * 1024 * 1024
        const val DEFAULT_MAX_CHUNKS: Int = 30

        /** 기본 최대 보관량 (300MB) */
        const val DEFAULT_MAX_TOTAL_BYTES: Long = DEFAULT_CHUNK_BYTES * DEFAULT_MAX_CHUNKS

        const val FILE_PREFIX: String = "agent-"
    }

    private val lock = Any()
    private var index = -1
    private var writer: Writer? = null
    private var size = 0L
    private var opened = false

    /** 한 줄을 기록한다. 필요 시 청크를 회전한다. */
    fun append(line: String) {
        synchronized(lock) {
            if (!opened) openLocked()
            val bytes = line.toByteArray(Charsets.UTF_8).size
            if (size > 0 && size + bytes > chunkBytes) rotateLocked()
            val w = writer ?: return
            w.write(line)
            w.flush()
            size += bytes
        }
    }

    /** 현재 기록 중인 청크 파일. */
    fun currentFile(): File {
        synchronized(lock) {
            if (!opened) openLocked()
            return chunkFile(index)
        }
    }

    /** 보관 중인 전체 바이트 수 (상한 검증용). */
    fun totalBytes(): Long = synchronized(lock) {
        listChunks().sumOf { it.length() }
    }

    /** 열린 핸들을 닫는다. */
    fun close() {
        synchronized(lock) {
            closeLocked()
            opened = false
        }
    }

    private fun chunkFile(i: Int): File = File(dir, String.format("%s%02d.log", FILE_PREFIX, i))

    private fun listChunks(): List<File> =
        dir.listFiles { f -> f.isFile && f.name.startsWith(FILE_PREFIX) }?.toList() ?: emptyList()

    private fun openLocked() {
        opened = true
        if (!dir.exists()) dir.mkdirs()

        val existing = (0 until maxChunks).map { chunkFile(it) }.filter { it.exists() }
        if (existing.isEmpty()) {
            index = 0
            openChunkLocked(append = false)
            return
        }

        // 가장 최근에 수정된 청크를 이어 쓴다.
        val newest = existing.maxByOrNull { it.lastModified() } ?: existing.first()
        index = chunkIndex(newest)
        if (newest.length() >= chunkBytes) {
            rotateLocked()
        } else {
            openChunkLocked(append = true)
        }
    }

    private fun chunkIndex(file: File): Int {
        val digits = file.name.removePrefix(FILE_PREFIX).removeSuffix(".log")
        return digits.toIntOrNull()?.takeIf { it in 0 until maxChunks } ?: 0
    }

    private fun rotateLocked() {
        closeLocked()
        index = if (index < 0) 0 else (index + 1) % maxChunks
        // append=false 로 열면 기존 내용이 잘린다 = 가장 오래된 청크 제거.
        openChunkLocked(append = false)
    }

    private fun openChunkLocked(append: Boolean) {
        val file = chunkFile(index)
        writer = OutputStreamWriter(FileOutputStream(file, append), Charsets.UTF_8)
        size = if (append) file.length() else 0L
    }

    private fun closeLocked() {
        try {
            writer?.flush()
            writer?.close()
        } catch (_: Exception) {
            // 종료 중 실패는 무시한다.
        }
        writer = null
    }
}
