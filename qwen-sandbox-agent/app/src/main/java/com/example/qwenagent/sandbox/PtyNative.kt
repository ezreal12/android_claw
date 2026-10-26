package com.example.qwenagent.sandbox

import com.example.qwenagent.util.AppLog as Log

/**
 * PTY JNI native interface.
 * Bridges Kotlin to the C++ pty_jni.cpp native methods.
 */
object PtyNative {
    private const val TAG = "PtyNative"

    init {
        try {
            System.loadLibrary("qwenagent_pty")
            Log.i(TAG, "PTY library loaded")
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
}
