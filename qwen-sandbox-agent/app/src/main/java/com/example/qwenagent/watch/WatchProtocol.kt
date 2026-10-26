package com.example.qwenagent.watch

import com.example.qwenagent.util.AppLog as Log
import org.json.JSONObject

/**
 * Phone <-> Watch 메시지 프로토콜 정의.
 * Watch 측에도 동일한 프로토콜 클래스를 사용한다.
 */
object WatchProtocol {
    private const val TAG = "WatchProtocol"

    // 메시지 경로
    const val PATH_EMOTION = "/qwen-agent/emotion"
    const val PATH_NOTIFICATION = "/qwen-agent/notification"
    const val PATH_SENSOR = "/qwen-agent/sensor"
    const val PATH_STATUS = "/qwen-agent/status"

    // 유효한 감정 목록 (watch_aibo Emotion enum과 일치)
    val VALID_EMOTIONS = setOf(
        "NEUTRAL", "HAPPY", "ANGRY", "SAD", "SURPRISED",
        "SLEEPY", "CURIOUS", "LOVE", "DIZZY", "DEAD", "STAR", "GROOVE"
    )

    /** 감정 명령 메시지 생성 (Phone -> Watch) */
    fun buildEmotionCommand(emotion: String, trigger: String): ByteArray {
        val validEmotion = emotion.takeIf { it in VALID_EMOTIONS } ?: "NEUTRAL"
        val json = JSONObject().apply {
            put("type", "emotion")
            put("emotion", validEmotion)
            put("trigger", trigger.take(100))
            put("priority", "INTERACTION")
        }
        Log.d(TAG, "Built emotion command: $validEmotion ($trigger)")
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    /** 알림 메시지 생성 (Phone -> Watch) */
    fun buildNotification(
        message: String,
        emotion: String = "HAPPY",
        vibrate: Boolean = true,
        vibrationMs: Long = 300
    ): ByteArray {
        val validEmotion = emotion.takeIf { it in VALID_EMOTIONS } ?: "HAPPY"
        val json = JSONObject().apply {
            put("type", "notification")
            put("emotion", validEmotion)
            put("message", message.take(200))
            put("vibrate", vibrate)
            put("vibration_ms", vibrationMs)
        }
        Log.d(TAG, "Built notification: [$validEmotion] ${message.take(50)}")
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    /** 센서 데이터 파싱 (Watch -> Phone) */
    fun parseSensorData(data: ByteArray): SensorSnapshot? {
        return try {
            val json = JSONObject(String(data, Charsets.UTF_8))
            if (json.optString("type") != "sensor") return null
            SensorSnapshot(
                heartRate = json.optInt("heart_rate", 0),
                isWalking = json.optBoolean("is_walking", false),
                battery = json.optInt("battery", -1),
                currentEmotion = json.optString("current_emotion", "NEUTRAL"),
                timestamp = json.optLong("timestamp", System.currentTimeMillis())
            ).also {
                Log.d(TAG, "Parsed sensor: HR=${it.heartRate}, walking=${it.isWalking}, bat=${it.battery}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse sensor data", e)
            null
        }
    }

    /** 감정 명령 파싱 (Phone -> Watch에서 수신 시) */
    fun parseEmotionCommand(data: ByteArray): Pair<String, String>? {
        return try {
            val json = JSONObject(String(data, Charsets.UTF_8))
            if (json.optString("type") != "emotion") return null
            val emotion = json.optString("emotion", "NEUTRAL")
            val trigger = json.optString("trigger", "")
            emotion to trigger
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse emotion command", e)
            null
        }
    }

    /** 알림 메시지 파싱 (Phone -> Watch에서 수신 시) */
    fun parseNotification(data: ByteArray): NotificationPayload? {
        return try {
            val json = JSONObject(String(data, Charsets.UTF_8))
            if (json.optString("type") != "notification") return null
            NotificationPayload(
                emotion = json.optString("emotion", "HAPPY"),
                message = json.optString("message", ""),
                vibrate = json.optBoolean("vibrate", true),
                vibrationMs = json.optLong("vibration_ms", 300)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse notification", e)
            null
        }
    }
}

/** 워치 센서 데이터 스냅샷 */
data class SensorSnapshot(
    val heartRate: Int,
    val isWalking: Boolean,
    val battery: Int,
    val currentEmotion: String,
    val timestamp: Long
) {
    /** LLM 프롬프트용 영어 요약 (Phase 0 환경 정보에 삽입) */
    fun toEnglishSummary(): String {
        val parts = mutableListOf<String>()
        if (heartRate > 0) {
            val level = when {
                heartRate > 110 -> "elevated"
                heartRate > 80 -> "normal"
                else -> "resting"
            }
            parts.add("Heart rate: $heartRate bpm ($level)")
        }
        if (isWalking) parts.add("Activity: walking")
        if (battery in 0..100) parts.add("Watch battery: $battery%")
        return if (parts.isNotEmpty()) parts.joinToString(", ") else ""
    }
}

/** 알림 메시지 페이로드 */
data class NotificationPayload(
    val emotion: String,
    val message: String,
    val vibrate: Boolean,
    val vibrationMs: Long
)
