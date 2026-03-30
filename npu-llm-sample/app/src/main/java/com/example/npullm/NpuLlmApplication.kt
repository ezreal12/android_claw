package com.example.npullm

import android.app.Application
import android.util.Log

/**
 * Application subclass that performs early NPU initialisation.
 *
 * Register in AndroidManifest.xml:
 * ```xml
 * <application
 *     android:name=".NpuLlmApplication"
 *     ... >
 * ```
 *
 * The HTP skel extraction and `ADSP_LIBRARY_PATH` setup **must** happen
 * before `System.loadLibrary("npullm")` is called (which occurs when
 * [LlmEngine]'s companion-object `init` block runs).
 */
class NpuLlmApplication : Application() {

    override fun onCreate() {
        super.onCreate()

        // 1. Detect Hexagon NPU support
        val supported = NpuInitializer.isHexagonSupported()
        Log.i(TAG, "Hexagon NPU supported: $supported")

        // 2. NPU 전용 앱 - NPU 미지원 시 경고 (앱은 시작하지만 추론 실패 예상)
        if (!supported) {
            Log.e(TAG, "WARNING: Hexagon NPU not supported on this device! " +
                       "This app requires NPU. Inference will fail.")
        }

        // 3. HTP skel 추출 및 환경변수 설정 (NPU 지원 여부와 무관하게 시도)
        val initialized = NpuInitializer.initialize(this)
        Log.i(TAG, "NPU initialized: $initialized")
    }

    companion object {
        private const val TAG = "NpuLlmApp"
    }
}
