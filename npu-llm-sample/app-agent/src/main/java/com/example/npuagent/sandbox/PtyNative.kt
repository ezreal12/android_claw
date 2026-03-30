package com.example.npuagent.sandbox

object PtyNative {
    init {
        System.loadLibrary("npuagent_pty")
    }

    external fun nativeCreateSubprocess(
        cmd: String, workDir: String, envVars: Array<String>?,
        rows: Int, cols: Int
    ): Int

    external fun nativeResizeWindow(fd: Int, rows: Int, cols: Int)
    external fun nativeClose(fd: Int)
    external fun nativeWaitFor(pid: Int): Int
}
