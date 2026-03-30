package com.example.npullm

import android.content.Context
import android.os.Build
import android.system.Os
import android.util.Log
import java.io.File

/**
 * Initialises the Qualcomm Hexagon NPU backend.
 *
 * Must be called **before** `System.loadLibrary("npullm")` so that the
 * `ADSP_LIBRARY_PATH` environment variable is already in place when the
 * native library's static initialisers run.
 *
 * Typical call-site: [NpuLlmApplication.onCreate].
 */
object NpuInitializer {

    private const val TAG = "NpuInitializer"
    private const val HTP_DIR_NAME = "ggml-hexagon"
    private const val HTP_ASSET_DIR = "ggml-hexagon"

    /** File-permission mode 0755 (rwxr-xr-x). */
    private const val HTP_FILE_MODE = 493 // 0755 octal

    /** HTP skel libraries that ship in assets/ggml-hexagon/. */
    private val HTP_LIBS = arrayOf(
        "libggml-htp-v69.so",
        "libggml-htp-v73.so",
        "libggml-htp-v75.so",
        "libggml-htp-v79.so",
        "libggml-htp-v81.so"
    )

    // -- SoC detection patterns (from cui-llama.rn RNLlama.java) ----------

    /** Known SoC models that definitively support Hexagon NPU. */
    private val KNOWN_HEXAGON_SOC_PATTERN =
        Regex("\\b(SM8450|SM8550|SM8635|SM8650|SM8750|SM8845|SM8850)\\b")

    /** Broader Snapdragon 8-series SoC pattern. */
    private val SNAPDRAGON_8_SERIES_SOC_PATTERN = Regex("\\bSM8\\d{3}\\b")

    /** Snapdragon 8-series marketing name pattern. */
    private val SNAPDRAGON_8_SERIES_NAME_PATTERN =
        Regex("SNAPDRAGON\\s*8", RegexOption.IGNORE_CASE)

    /** Qualcomm platform codenames used in Build.HARDWARE / Build.BOARD. */
    private val HEXAGON_CODENAME_PATTERN =
        Regex("(taro|kalama|pineapple|sun|lanai)", RegexOption.IGNORE_CASE)

    /** Keywords indicating a Qualcomm device. */
    private val QUALCOMM_HINT_PATTERN =
        Regex("(adreno|qcom|qualcomm|snapdragon)", RegexOption.IGNORE_CASE)

    @Volatile
    private var initialized = false

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /**
     * Extract HTP skel libraries and set the required environment variables.
     *
     * @return `true` if initialisation succeeded (or was already done).
     */
    fun initialize(context: Context): Boolean {
        if (initialized) return true

        // 1. Extract HTP skel .so files from assets
        val htpDir = extractHtpLibraries(context)
        if (htpDir == null) {
            Log.e(TAG, "Failed to extract HTP libraries; Hexagon backend disabled")
            return false
        }

        // 2. Set process-level environment variables
        try {
            Os.setenv("ADSP_LIBRARY_PATH", htpDir.absolutePath, true)
            Os.setenv("LM_GGML_HEXAGON_NDEV", "16", true)
            Log.i(TAG, "ADSP_LIBRARY_PATH set to: ${htpDir.absolutePath}")
            Log.i(TAG, "LM_GGML_HEXAGON_NDEV set to: 16")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set environment variables: ${e.message}")
            return false
        }

        initialized = true
        Log.i(TAG, "NPU initialisation complete")
        return true
    }

    /**
     * Detect whether the current device has a Qualcomm Hexagon NPU.
     *
     * Detection is layered (matches RNLlama.java behaviour):
     * 1. API 31+ → check [Build.SOC_MODEL] against known patterns.
     * 2. Fall back to Qualcomm device hints + codename heuristics.
     */
    fun isHexagonSupported(): Boolean {
        val hasQualcommHint = hasQualcommDeviceHint()

        // API 31+ exposes SOC_MODEL directly
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val socModel = Build.SOC_MODEL?.uppercase().orEmpty()
            if (socModel.isNotEmpty()) {
                // Definite match on known SoC list
                if (KNOWN_HEXAGON_SOC_PATTERN.containsMatchIn(socModel)) return true
                // Broader SM8xxx match when Qualcomm hint is present
                if (hasQualcommHint &&
                    (SNAPDRAGON_8_SERIES_SOC_PATTERN.containsMatchIn(socModel) ||
                        SNAPDRAGON_8_SERIES_NAME_PATTERN.containsMatchIn(socModel))
                ) return true
            }
        }

        // Fallback: Qualcomm hint + codename in HARDWARE/BOARD
        return hasQualcommHint && hasHexagonCodenameHint()
    }

    // ------------------------------------------------------------------
    // HTP library extraction
    // ------------------------------------------------------------------

    /**
     * Extract all HTP skel `.so` files from `assets/ggml-hexagon/` into the
     * app's private files directory.
     *
     * @return The directory containing the extracted libraries, or `null` on failure.
     */
    private fun extractHtpLibraries(context: Context): File? {
        val htpDir = File(context.filesDir, HTP_DIR_NAME)
        if (!htpDir.exists()) {
            htpDir.mkdirs()
        }
        // Ensure directory permissions (0755)
        htpDir.setReadable(true, false)
        htpDir.setExecutable(true, false)
        htpDir.setWritable(true, true)
        try {
            Os.chmod(htpDir.absolutePath, HTP_FILE_MODE)
        } catch (e: Exception) {
            Log.w(TAG, "chmod on HTP dir failed: ${e.message}")
        }

        try {
            // Try to list from assets first; fall back to known list
            val assetFiles = try {
                context.assets.list(HTP_ASSET_DIR)
            } catch (_: Exception) {
                null
            }

            val filesToExtract = if (!assetFiles.isNullOrEmpty()) {
                assetFiles.filter { it.endsWith(".so") }
            } else {
                HTP_LIBS.toList()
            }

            for (filename in filesToExtract) {
                val outFile = File(htpDir, filename)
                if (outFile.exists()) {
                    Log.d(TAG, "Already extracted: $filename")
                    continue
                }

                context.assets.open("$HTP_ASSET_DIR/$filename").use { input ->
                    outFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                // Set file permissions (rwxr-xr-x)
                outFile.setReadable(true, false)
                outFile.setExecutable(true, false)
                try {
                    Os.chmod(outFile.absolutePath, HTP_FILE_MODE)
                } catch (e: Exception) {
                    Log.w(TAG, "chmod failed for $filename: ${e.message}")
                }
                Log.i(TAG, "Extracted: $filename")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to extract HTP libraries: ${e.message}")
            return null
        }

        return htpDir
    }

    // ------------------------------------------------------------------
    // SoC / hardware detection helpers
    // ------------------------------------------------------------------

    /**
     * Check multiple [Build] fields for evidence of a Qualcomm chipset.
     */
    private fun hasQualcommDeviceHint(): Boolean {
        val fields = mutableListOf(
            Build.HARDWARE.orEmpty(),
            Build.BOARD.orEmpty(),
            Build.MANUFACTURER.orEmpty(),
            Build.BRAND.orEmpty(),
            Build.MODEL.orEmpty()
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            fields.add(Build.SOC_MANUFACTURER.orEmpty())
            fields.add(Build.SOC_MODEL.orEmpty())
        }

        val combined = fields.joinToString(" ")
        if (QUALCOMM_HINT_PATTERN.containsMatchIn(combined)) return true
        if (HEXAGON_CODENAME_PATTERN.containsMatchIn(combined)) return true

        return false
    }

    /**
     * Check [Build.HARDWARE] and [Build.BOARD] for known Hexagon codenames
     * (taro, kalama, pineapple, sun, lanai).
     */
    private fun hasHexagonCodenameHint(): Boolean {
        val hw = Build.HARDWARE?.lowercase().orEmpty()
        val board = Build.BOARD?.lowercase().orEmpty()
        return HEXAGON_CODENAME_PATTERN.containsMatchIn(hw) ||
            HEXAGON_CODENAME_PATTERN.containsMatchIn(board)
    }
}
