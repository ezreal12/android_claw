package com.example.npuagent.sandbox

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads and extracts an Ubuntu ARM64 rootfs tarball for use with proot.
 * Follows the same pattern as [com.example.npuagent.engine.ModelDownloader].
 */
object RootfsInstaller {
    private const val TAG = "RootfsInstaller"

    const val ROOTFS_URL =
        "https://cdimage.ubuntu.com/ubuntu-base/releases/noble/release/ubuntu-base-24.04.4-base-arm64.tar.gz"

    private const val TARBALL_NAME = "ubuntu-rootfs.tar.gz"
    private const val ROOTFS_DIR_NAME = "ubuntu-rootfs"
    private const val VALIDATION_PATH = "bin/bash"

    private fun getRootfsDir(context: Context): File =
        File(context.filesDir, ROOTFS_DIR_NAME)

    /** Returns true when the rootfs has been extracted and contains /bin/bash. */
    fun isInstalled(context: Context): Boolean {
        val marker = File(getRootfsDir(context), VALIDATION_PATH)
        return marker.exists()
    }

    /**
     * Download the Ubuntu rootfs tarball, extract it, then delete the tarball.
     *
     * @param onProgress optional callback receiving 0.0 .. 1.0 (download phase occupies 0-0.9,
     *                   extraction occupies 0.9-1.0).
     * @return the rootfs directory on success.
     */
    suspend fun install(
        context: Context,
        onProgress: ((Float) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        val rootfsDir = getRootfsDir(context)
        if (isInstalled(context)) {
            Log.i(TAG, "Rootfs already installed: ${rootfsDir.absolutePath}")
            onProgress?.invoke(1f)
            return@withContext Result.success(rootfsDir)
        }

        try {
            val tarball = downloadTarball(context, onProgress)
            extractTarball(tarball, rootfsDir)
            onProgress?.invoke(0.95f)

            tarball.delete()
            Log.i(TAG, "Deleted tarball: ${tarball.absolutePath}")

            if (!isInstalled(context)) {
                return@withContext Result.failure(
                    Exception("Extraction succeeded but $VALIDATION_PATH not found in rootfs")
                )
            }

            onProgress?.invoke(1f)
            Log.i(TAG, "Rootfs installed: ${rootfsDir.absolutePath}")
            Result.success(rootfsDir)
        } catch (e: Exception) {
            Log.e(TAG, "Install failed: ${e.message}", e)
            Result.failure(e)
        }
    }

    // ── Download ────────────────────────────────────────────────────────────

    private fun downloadTarball(
        context: Context,
        onProgress: ((Float) -> Unit)?
    ): File {
        val tarball = File(context.filesDir, TARBALL_NAME)
        val tempFile = File(context.filesDir, "$TARBALL_NAME.tmp")

        Log.i(TAG, "Downloading rootfs from $ROOTFS_URL")

        val conn = (URL(ROOTFS_URL).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 30_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "npu-llm-sample/1.0")
        }

        val code = conn.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            conn.disconnect()
            throw Exception("HTTP $code: ${conn.responseMessage}")
        }

        val totalBytes = conn.contentLengthLong
        var downloaded = 0L

        conn.inputStream.use { input ->
            tempFile.outputStream().use { output ->
                val buf = ByteArray(8192)
                var n: Int
                while (input.read(buf).also { n = it } != -1) {
                    output.write(buf, 0, n)
                    downloaded += n
                    if (totalBytes > 0) {
                        // Download progress mapped to 0.0 .. 0.9
                        onProgress?.invoke((downloaded.toFloat() / totalBytes) * 0.9f)
                    }
                }
            }
        }
        conn.disconnect()

        if (!tempFile.renameTo(tarball)) {
            tempFile.delete()
            throw Exception("Failed to rename temp file to $TARBALL_NAME")
        }

        Log.i(TAG, "Download complete: ${tarball.absolutePath} (${tarball.length()} bytes)")
        return tarball
    }

    // ── Extraction ──────────────────────────────────────────────────────────

    private fun extractTarball(tarball: File, destDir: File) {
        if (!destDir.exists()) destDir.mkdirs()

        Log.i(TAG, "Extracting ${tarball.name} -> ${destDir.absolutePath}")

        val process = ProcessBuilder("tar", "xzf", tarball.absolutePath, "-C", destDir.absolutePath)
            .redirectErrorStream(true)
            .start()

        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()

        if (exitCode != 0) {
            throw Exception("tar extraction failed (exit $exitCode): $output")
        }

        Log.i(TAG, "Extraction complete (exit 0)")
    }
}
