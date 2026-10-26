package com.example.qwenagent.sandbox

import android.content.Context
import com.example.qwenagent.util.AppLog as Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Downloads and extracts an Ubuntu ARM64 rootfs tarball for use with proot.
 * Handles download, tar extraction, and hard-link to symlink conversion.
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

    // -- Download ----------------------------------------------------------------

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
            setRequestProperty("User-Agent", "qwen-sandbox-agent/1.0")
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

    // -- Extraction --------------------------------------------------------------

    /**
     * Extract tar.gz using pure Java (GZIPInputStream + manual tar parsing).
     * Android's toybox tar doesn't support --no-hard-links, and Ubuntu rootfs
     * contains hard links that fail on Android app data directories.
     * This implementation converts hard links to symlinks automatically.
     */
    private fun extractTarball(tarball: File, destDir: File) {
        if (!destDir.exists()) destDir.mkdirs()
        Log.i(TAG, "Extracting ${tarball.name} -> ${destDir.absolutePath}")

        var fileCount = 0
        var linkCount = 0
        GZIPInputStream(tarball.inputStream()).use { gzip ->
            val buf = ByteArray(512)
            while (true) {
                // Read 512-byte tar header
                val headerRead = readFully(gzip, buf)
                if (headerRead < 512) break
                // Check for end-of-archive (two zero blocks)
                if (buf.all { it == 0.toByte() }) break

                val name = readTarString(buf, 0, 100)
                val sizeOctal = readTarString(buf, 124, 12)
                val typeFlag = buf[156].toInt().toChar()
                val linkName = readTarString(buf, 157, 100)
                // USTAR prefix for long names
                val prefix = readTarString(buf, 345, 155)
                val fullName = if (prefix.isNotEmpty()) "$prefix/$name" else name

                val size = try {
                    sizeOctal.trim().toLong(8)
                } catch (_: Exception) {
                    0L
                }

                val outFile = File(destDir, fullName)

                when (typeFlag) {
                    '0', '\u0000' -> {
                        // Regular file
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            var remaining = size
                            val dataBuf = ByteArray(8192)
                            while (remaining > 0) {
                                val toRead = minOf(remaining.toInt(), dataBuf.size)
                                val n = gzip.read(dataBuf, 0, toRead)
                                if (n <= 0) break
                                fos.write(dataBuf, 0, n)
                                remaining -= n
                            }
                        }
                        // Skip padding to 512-byte boundary
                        val padding = (512 - (size % 512).toInt()) % 512
                        if (padding > 0) gzip.skip(padding.toLong())
                        // Set executable if needed
                        val modeOctal = readTarString(buf, 100, 8)
                        val mode = try {
                            modeOctal.trim().toInt(8)
                        } catch (_: Exception) {
                            0
                        }
                        if (mode and 0x49 != 0) outFile.setExecutable(true, false)
                        outFile.setReadable(true, false)
                        fileCount++
                    }
                    '5' -> {
                        // Directory
                        outFile.mkdirs()
                    }
                    '1' -> {
                        // Hard link -> convert to symlink (Android doesn't support hard links in app dir)
                        outFile.parentFile?.mkdirs()
                        val target = File(destDir, linkName)
                        try {
                            val targetRelative = outFile.parentFile?.toPath()?.relativize(target.toPath())
                            if (targetRelative != null) {
                                java.nio.file.Files.createSymbolicLink(outFile.toPath(), targetRelative)
                            }
                        } catch (_: Exception) {
                            // Fallback: copy the target file
                            if (target.exists()) target.copyTo(outFile, overwrite = true)
                        }
                        linkCount++
                    }
                    '2' -> {
                        // Symbolic link
                        outFile.parentFile?.mkdirs()
                        try {
                            java.nio.file.Files.createSymbolicLink(
                                outFile.toPath(),
                                java.nio.file.Paths.get(linkName)
                            )
                        } catch (_: Exception) {
                            Log.d(TAG, "Symlink failed: $fullName -> $linkName")
                        }
                        linkCount++
                    }
                    else -> {
                        // Skip other types (block/char devices, etc.)
                        if (size > 0) {
                            val skip = size + ((512 - (size % 512).toInt()) % 512)
                            gzip.skip(skip)
                        }
                    }
                }
            }
        }
        Log.i(TAG, "Extraction complete: $fileCount files, $linkCount links")
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var offset = 0
        while (offset < buf.size) {
            val n = input.read(buf, offset, buf.size - offset)
            if (n <= 0) break
            offset += n
        }
        return offset
    }

    private fun readTarString(buf: ByteArray, offset: Int, length: Int): String {
        var end = offset + length
        for (i in offset until offset + length) {
            if (buf[i] == 0.toByte()) { end = i; break }
        }
        return String(buf, offset, end - offset).trim()
    }
}
