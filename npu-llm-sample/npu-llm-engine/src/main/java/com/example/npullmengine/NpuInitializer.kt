package com.example.npullmengine

import android.content.Context
import android.os.Build
import android.system.Os
import com.example.npullmengine.AppLogger as Log
import java.io.File

/**
 * Initialises the Qualcomm Hexagon NPU backend.
 *
 * Must be called **before** `System.loadLibrary("npullmengine")` so that the
 * `ADSP_LIBRARY_PATH` environment variable is already in place when the
 * native library's static initialisers run.
 */
object NpuInitializer {

    private const val TAG = "NpuInitializer"
    private const val HTP_DIR_NAME = "ggml-hexagon"
    private const val HTP_ASSET_DIR = "ggml-hexagon"
    private const val HTP_FILE_MODE = 493 // 0755 octal

    private val HTP_LIBS = arrayOf(
        "libggml-htp-v69.so", "libggml-htp-v73.so",
        "libggml-htp-v75.so", "libggml-htp-v79.so", "libggml-htp-v81.so"
    )

    private val KNOWN_HEXAGON_SOC_PATTERN =
        Regex("\\b(SM8450|SM8550|SM8635|SM8650|SM8750|SM8845|SM8850)\\b")
    private val SNAPDRAGON_8_SERIES_SOC_PATTERN = Regex("\\bSM8\\d{3}\\b")
    private val SNAPDRAGON_8_SERIES_NAME_PATTERN =
        Regex("SNAPDRAGON\\s*8", RegexOption.IGNORE_CASE)
    private val HEXAGON_CODENAME_PATTERN =
        Regex("(taro|kalama|pineapple|sun|lanai)", RegexOption.IGNORE_CASE)
    private val QUALCOMM_HINT_PATTERN =
        Regex("(adreno|qcom|qualcomm|snapdragon)", RegexOption.IGNORE_CASE)

    @Volatile
    private var initialized = false

    fun initialize(context: Context): Boolean {
        if (initialized) return true

        val htpDir = extractHtpLibraries(context)
        if (htpDir == null) {
            Log.e(TAG, "Failed to extract HTP libraries; Hexagon backend disabled")
            return false
        }

        try {
            Os.setenv("ADSP_LIBRARY_PATH", htpDir.absolutePath, true)
            Log.i(TAG, "ADSP_LIBRARY_PATH set to: ${htpDir.absolutePath}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set environment variables: ${e.message}")
            return false
        }

        initialized = true
        Log.i(TAG, "NPU initialisation complete")
        return true
    }

    fun setSessionCount(ndev: Int) {
        try {
            Os.setenv("LM_GGML_HEXAGON_NDEV", ndev.toString(), true)
            Log.i(TAG, "HTP session count set to: $ndev")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set LM_GGML_HEXAGON_NDEV: ${e.message}")
        }
    }

    fun isHexagonSupported(): Boolean {
        val hasQualcommHint = hasQualcommDeviceHint()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val socModel = Build.SOC_MODEL?.uppercase().orEmpty()
            if (socModel.isNotEmpty()) {
                if (KNOWN_HEXAGON_SOC_PATTERN.containsMatchIn(socModel)) return true
                if (hasQualcommHint &&
                    (SNAPDRAGON_8_SERIES_SOC_PATTERN.containsMatchIn(socModel) ||
                        SNAPDRAGON_8_SERIES_NAME_PATTERN.containsMatchIn(socModel))
                ) return true
            }
        }

        return hasQualcommHint && hasHexagonCodenameHint()
    }

    private fun extractHtpLibraries(context: Context): File? {
        val htpDir = File(context.filesDir, HTP_DIR_NAME)
        if (!htpDir.exists()) htpDir.mkdirs()
        htpDir.setReadable(true, false)
        htpDir.setExecutable(true, false)
        htpDir.setWritable(true, true)
        try { Os.chmod(htpDir.absolutePath, HTP_FILE_MODE) } catch (_: Exception) {}

        try {
            val assetFiles = try {
                context.assets.list(HTP_ASSET_DIR)
            } catch (_: Exception) { null }

            val filesToExtract = if (!assetFiles.isNullOrEmpty()) {
                assetFiles.filter { it.endsWith(".so") }
            } else {
                HTP_LIBS.toList()
            }

            for (filename in filesToExtract) {
                val outFile = File(htpDir, filename)
                if (outFile.exists()) continue

                context.assets.open("$HTP_ASSET_DIR/$filename").use { input ->
                    outFile.outputStream().use { output -> input.copyTo(output) }
                }
                outFile.setReadable(true, false)
                outFile.setExecutable(true, false)
                try { Os.chmod(outFile.absolutePath, HTP_FILE_MODE) } catch (_: Exception) {}
                Log.i(TAG, "Extracted: $filename")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract HTP libraries: ${e.message}")
            return null
        }

        return htpDir
    }

    private fun hasQualcommDeviceHint(): Boolean {
        val fields = mutableListOf(
            Build.HARDWARE.orEmpty(), Build.BOARD.orEmpty(),
            Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty(), Build.MODEL.orEmpty()
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            fields.add(Build.SOC_MANUFACTURER.orEmpty())
            fields.add(Build.SOC_MODEL.orEmpty())
        }
        val combined = fields.joinToString(" ")
        return QUALCOMM_HINT_PATTERN.containsMatchIn(combined) ||
            HEXAGON_CODENAME_PATTERN.containsMatchIn(combined)
    }

    private fun hasHexagonCodenameHint(): Boolean {
        val hw = Build.HARDWARE?.lowercase().orEmpty()
        val board = Build.BOARD?.lowercase().orEmpty()
        return HEXAGON_CODENAME_PATTERN.containsMatchIn(hw) ||
            HEXAGON_CODENAME_PATTERN.containsMatchIn(board)
    }
}
