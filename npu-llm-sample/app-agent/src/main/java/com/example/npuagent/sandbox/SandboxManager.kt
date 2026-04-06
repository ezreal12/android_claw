package com.example.npuagent.sandbox

import android.content.Context
import com.example.npullmengine.AppLogger as Log
import kotlinx.coroutines.CoroutineScope
import java.io.File

class SandboxManager(private val context: Context) {
    private val filesDir = context.filesDir
    private val rootfsDir = File(filesDir, "ubuntu-rootfs")
    private val binDir = File(filesDir, "bin").also { it.mkdirs() }
    private val nativeLibDir = context.applicationInfo.nativeLibraryDir

    private var currentSession: PtySession? = null

    companion object {
        private const val TAG = "SandboxManager"
    }

    /**
     * Get proot binary path. Both libproot.so and libtalloc.so are in jniLibs,
     * auto-installed to nativeLibraryDir by Android PackageManager.
     * This ensures the Android linker can find libtalloc.so (same namespace).
     * The proot binary has been patched: DT_NEEDED changed from libtalloc.so.2 → libtalloc.so.
     */
    private fun getProotPath(): String {
        val prootPath = "$nativeLibDir/libproot.so"
        Log.d(TAG, "proot path: $prootPath")
        return prootPath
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
        // Close previous session to prevent resource leaks (FIX #9)
        if (currentSession != null) {
            Log.w(TAG, "Closing existing session before creating new one")
            currentSession?.close()
            currentSession = null
        }
        Log.i(TAG, "Creating session (rootfs=${isRootfsInstalled()})")
        val cmd: String
        val args: Array<String>
        val workDir: String
        val envVars: Array<String>

        if (isRootfsInstalled()) {
            // proot with Ubuntu rootfs (from nativeLibraryDir for linker namespace access)
            cmd = getProotPath()
            args = arrayOf(
                "-r", rootfsDir.absolutePath,
                "-0",
                "-b", "/dev",
                "-b", "/proc",
                "-b", "/sys",
                "-w", "/root",
                "--link2symlink",
                "--kill-on-exit",
                "/bin/bash", "--login"
            )
            workDir = filesDir.absolutePath
            envVars = arrayOf(
                "HOME=/root",
                "TERM=xterm-256color",
                "LANG=en_US.UTF-8",
                "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "PROOT_TMP_DIR=${filesDir.absolutePath}/tmp",
                "PROOT_LOADER=$nativeLibDir/libproot_loader.so",
                "LD_LIBRARY_PATH=$nativeLibDir"
            )
        } else {
            // Fallback: plain Android shell
            cmd = "/system/bin/sh"
            args = arrayOf("-l")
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
