package com.example.qwenagent

import android.app.Application
import com.example.qwenagent.util.AppLog as Log

/**
 * Application 클래스.
 * 앱 전역 초기화를 수행한다.
 */
class QwenAgentApplication : Application() {

    companion object {
        private const val TAG = "QwenAgentApp"
    }

    override fun onCreate() {
        super.onCreate()
        com.example.qwenagent.util.AppLog.init(this)
        Log.i(TAG, "Qwen Agent Application 시작")

        // 전역 예외 핸들러 설정
        setupUncaughtExceptionHandler()
    }

    /**
     * 미처리 예외를 로깅하여 디버깅을 돕는다.
     */
    private fun setupUncaughtExceptionHandler() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e(TAG, "미처리 예외 발생 (thread: ${thread.name})", throwable)
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}
