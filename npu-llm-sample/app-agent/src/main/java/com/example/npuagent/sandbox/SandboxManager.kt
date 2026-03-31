package com.example.npuagent.sandbox

import android.content.Context
import android.system.Os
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
        private const val PROOT_ASSET_PATH = "sandbox/proot"
        private const val PROOT_FILE_MODE = 493 // 0755 octal
    }

    /**
     * Extract proot binary from APK assets to filesDir/bin/proot.
     * Follows the same pattern as NpuInitializer.extractHtpLibraries().
     * Skips extraction if the file already exists.
     */
    private fun extractProot() {
        val prootFile = File(binDir, "proot")
        if (prootFile.exists()) {
            Log.d(TAG, "proot already extracted: ${prootFile.absolutePath}")
            return
        }

        try {
            context.assets.open(PROOT_ASSET_PATH).use { input ->
                prootFile.outputStream().use { output -> input.copyTo(output) }
            }
            prootFile.setReadable(true, false)
            prootFile.setExecutable(true, false)
            prootFile.setWritable(true, true)
            try { Os.chmod(prootFile.absolutePath, PROOT_FILE_MODE) } catch (_: Exception) {}
            Log.i(TAG, "Extracted proot binary: ${prootFile.absolutePath} (${prootFile.length()} bytes)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract proot binary: ${e.message}", e)
        }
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
        extractProot()
        Log.i(TAG, "Creating session (rootfs=${isRootfsInstalled()})")
        val cmd: String
        val args: Array<String>
        val workDir: String
        val envVars: Array<String>

        if (isRootfsInstalled()) {
            // proot with Ubuntu rootfs
            cmd = "${binDir.absolutePath}/proot"
            args = arrayOf(
                "-r", rootfsDir.absolutePath,   // rootfs path
                "-0",                            // simulate root (UID 0)
                "-b", "/dev",                    // bind /dev
                "-b", "/proc",                   // bind /proc
                "-b", "/sys",                    // bind /sys
                "-w", "/root",                   // working directory inside rootfs
                "--link2symlink",                // handle symlinks properly
                "--kill-on-exit",                // clean up child processes
                "/bin/bash", "--login"           // command to execute inside rootfs
            )
            workDir = filesDir.absolutePath
            envVars = arrayOf(
                "HOME=/root",
                "TERM=xterm-256color",
                "LANG=en_US.UTF-8",
                "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "PROOT_TMP_DIR=${filesDir.absolutePath}/tmp"
            )
        } else {
            // Fallback: plain Android shell
            cmd = "/system/bin/sh"
            args = arrayOf("-l")  // login shell
            workDir = filesDir.absolutePath
            envVars = arrayOf(
                "HOME=${filesDir.absolutePath}",
                "TERM=xterm-256color",
                "TMPDIR=${filesDir.absolutePath}/tmp"
            )
        }

        File(filesDir, "tmp").mkdirs()

        val fd = PtyNative.nativeCreateSubprocess(cmd, args, workDir, envVars, rows, cols)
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
