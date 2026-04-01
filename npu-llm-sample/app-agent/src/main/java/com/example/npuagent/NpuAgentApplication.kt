package com.example.npuagent

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.example.npullmengine.AppLogger as Log
import com.example.npullmengine.AppLogger
import com.example.npullmengine.NpuInitializer

class NpuAgentApplication : Application() {
    companion object {
        private const val TAG = "NpuAgentApp"
    }

    override fun onCreate() {
        super.onCreate()

        // 앱 로그 파일 초기화
        AppLogger.init(this)

        // NPU 사전 초기화 (HTP 라이브러리 추출 + 환경변수 설정)
        initializeNpu()

        // 배터리 최적화 면제 요청
        requestBatteryOptimizationExemption()
    }

    /**
     * NPU 백엔드 사전 초기화.
     * 이 앱은 NPU 전용이며 CPU/GPU 폴백을 지원하지 않는다.
     * Hexagon NPU가 지원되지 않으면 에이전트 시작 시 실패한다.
     */
    private fun initializeNpu() {
        if (!NpuInitializer.isHexagonSupported()) {
            Log.e(TAG, "이 기기는 Hexagon NPU를 지원하지 않습니다. 에이전트 시작 불가.")
            return
        }

        if (NpuInitializer.initialize(this)) {
            Log.i(TAG, "NPU 사전 초기화 완료")
        } else {
            Log.e(TAG, "NPU HTP 라이브러리 추출 실패. 에이전트 시작 시 재시도합니다.")
        }
    }

    private fun requestBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                    Log.i(TAG, "Requested battery optimization exemption")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to request battery exemption: ${e.message}")
                }
            } else {
                Log.i(TAG, "Already exempt from battery optimization")
            }
        }
    }
}
