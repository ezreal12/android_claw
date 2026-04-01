package com.example.npuagent.engine

import android.content.Context
import com.example.npullmengine.AppLogger as Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object ModelDownloader {
    private const val TAG = "ModelDownloader"

    fun getModelDir(context: Context): File {
        val dir = File(context.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getModelFile(context: Context, model: ModelInfo): File {
        return File(getModelDir(context), model.fileName)
    }

    fun isDownloaded(context: Context, model: ModelInfo): Boolean {
        val file = getModelFile(context, model)
        return file.exists() && file.length() > 0
    }

    suspend fun download(
        context: Context,
        model: ModelInfo,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val file = getModelFile(context, model)
            if (file.exists() && file.length() > 0) {
                Log.i(TAG, "Model already downloaded: ${file.absolutePath}")
                return@withContext Result.success(file)
            }

            Log.i(TAG, "Downloading ${model.displayName} from ${model.downloadUrl}")
            val tempFile = File(file.parentFile, "${file.name}.tmp")

            val url = URL(model.downloadUrl)
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 30_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("User-Agent", "npu-llm-sample/1.0")

            if (conn.responseCode != HttpURLConnection.HTTP_OK &&
                conn.responseCode != HttpURLConnection.HTTP_MOVED_TEMP &&
                conn.responseCode != HttpURLConnection.HTTP_MOVED_PERM) {
                return@withContext Result.failure(
                    Exception("HTTP ${conn.responseCode}: ${conn.responseMessage}")
                )
            }

            val totalBytes = conn.contentLengthLong
            var downloadedBytes = 0L

            conn.inputStream.use { input ->
                tempFile.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        if (totalBytes > 0) {
                            onProgress(downloadedBytes.toFloat() / totalBytes)
                        }
                    }
                }
            }
            conn.disconnect()

            if (!tempFile.renameTo(file)) {
                tempFile.delete()
                return@withContext Result.failure(Exception("Failed to rename temp file"))
            }

            Log.i(TAG, "Download complete: ${file.absolutePath} (${file.length()} bytes)")
            Result.success(file)
        } catch (e: Exception) {
            Log.e(TAG, "Download failed: ${e.message}", e)
            Result.failure(e)
        }
    }

    fun deleteModel(context: Context, model: ModelInfo): Boolean {
        val file = getModelFile(context, model)
        return if (file.exists()) file.delete() else false
    }
}
