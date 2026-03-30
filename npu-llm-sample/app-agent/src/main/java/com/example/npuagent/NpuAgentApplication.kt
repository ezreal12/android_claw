package com.example.npuagent

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

class NpuAgentApplication : Application() {
    companion object {
        private const val TAG = "NpuAgentApp"
    }

    override fun onCreate() {
        super.onCreate()

        // NPU 초기화 시도
        try {
            initializeNpu()
        } catch (e: Exception) {
            Log.w(TAG, "NPU 초기화 실패 (CPU 모드로 동작 가능): ${e.message}")
        }

        // 배터리 최적화 면제 요청
        requestBatteryOptimizationExemption()
    }

    private fun initializeNpu() {
        // NpuInitializer가 있으면 초기화
        try {
            val clazz = Class.forName("com.example.npullmengine.NpuInitializer")
            val isSupported = clazz.getMethod("isHexagonSupported").invoke(null) as Boolean
            if (isSupported) {
                val initMethod = clazz.getMethod("initialize", android.content.Context::class.java)
                initMethod.invoke(null, this)
                Log.i(TAG, "NPU initialized successfully")
            } else {
                Log.w(TAG, "Hexagon NPU not supported on this device")
            }
        } catch (e: ClassNotFoundException) {
            Log.w(TAG, "NpuInitializer not found, NPU features disabled")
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
