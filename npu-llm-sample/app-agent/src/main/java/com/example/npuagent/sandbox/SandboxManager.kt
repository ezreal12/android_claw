package com.example.npuagent.sandbox

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import java.io.File

class SandboxManager(private val context: Context) {
    private val filesDir = context.filesDir
    private val rootfsDir = File(filesDir, "ubuntu-rootfs")
    private val binDir = File(filesDir, "bin").also { it.mkdirs() }

    private var currentSession: PtySession? = null

    companion object {
        private const val TAG = "SandboxManager"
    }

    fun isRootfsInstalled(): Boolean {
        return File(rootfsDir, "bin/bash").exists()
    }

    fun getRootfsPath(): String = rootfsDir.absolutePath

    /**
     * Create a new PTY session with proot + Ubuntu rootfs.
     * Falls back to plain shell if rootfs not installed.
     */
    fun createSession(scope: CoroutineScope, rows: Int = 40, cols: Int = 120): PtySession {
        Log.i(TAG, "Creating session (rootfs=${isRootfsInstalled()})")
        val cmd: String
        val workDir: String
        val envVars: Array<String>

        if (isRootfsInstalled()) {
            // proot with Ubuntu rootfs
            cmd = "${binDir.absolutePath}/proot"
            workDir = filesDir.absolutePath
            envVars = arrayOf(
                "HOME=/root",
                "TERM=xterm-256color",
                "LANG=en_US.UTF-8",
                "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "PROOT_TMP_DIR=${filesDir.absolutePath}/tmp"
            )
            // Note: proot args will be passed differently
            // For now, use a wrapper script approach
        } else {
            // Fallback: plain Android shell
            cmd = "/system/bin/sh"
            workDir = filesDir.absolutePath
            envVars = arrayOf(
                "HOME=${filesDir.absolutePath}",
                "TERM=xterm-256color",
                "TMPDIR=${filesDir.absolutePath}/tmp"
            )
        }

        File(filesDir, "tmp").mkdirs()

        val fd = PtyNative.nativeCreateSubprocess(cmd, workDir, envVars, rows, cols)
        if (fd < 0) {
            Log.e(TAG, "Failed to create subprocess")
            throw RuntimeException("Failed to create PTY subprocess")
        }

        Log.i(TAG, "Session created, fd=$fd")
        val session = PtySession(fd, scope)
        session.start()
        currentSession = session
        return session
    }

    fun getCurrentSession(): PtySession? = currentSession

    fun closeSession() {
        Log.d(TAG, "Session closed")
        currentSession?.close()
        currentSession = null
    }
}
