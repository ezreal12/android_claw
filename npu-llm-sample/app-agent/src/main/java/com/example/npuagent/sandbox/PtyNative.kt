package com.example.npuagent.sandbox

import com.example.npullmengine.AppLogger as Log

object PtyNative {
    private const val TAG = "PtyNative"

    init {
        try {
            System.loadLibrary("npuagent_pty")
            Log.i(TAG, "PTY library loaded")
            Log.getLogFilePath()?.let { nativeSetLogPath(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load PTY library", e)
        }
    }

    external fun nativeCreateSubprocess(
        cmd: String, args: Array<String>?, workDir: String, envVars: Array<String>?,
        rows: Int, cols: Int
    ): Int

    external fun nativeResizeWindow(fd: Int, rows: Int, cols: Int)
    external fun nativeClose(fd: Int)
    external fun nativeWaitFor(pid: Int): Int
    external fun nativeSetLogPath(path: String)
}
