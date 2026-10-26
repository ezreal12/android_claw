package com.example.qwenagent.watch

import android.content.Context
import com.example.qwenagent.util.AppLog as Log
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.tasks.await

/**
 * Wearable Data Layer 연결 관리 클래스.
 *
 * Phone <-> Watch 간 MessageClient를 통한 메시지 송수신을 담당한다.
 * - Phone -> Watch: 감정 명령, 작업완료 알림, 일반 알림
 * - Watch -> Phone: 센서 데이터 수신
 */
class WatchConnectionManager(private val context: Context) {

    companion object {
        private const val TAG = "WatchConnMgr"
        private const val EMOTION_THROTTLE_MS = 1000L
    }

    // ── 연결 상태 ──────────────────────────────────────────────

    private val _isConnected = MutableStateFlow(false)

    /** Watch 연결 상태를 나타내는 StateFlow. */
    val isConnected: StateFlow<Boolean> get() = _isConnected

    // ── MessageClient ──────────────────────────────────────────

    private var messageClient: MessageClient? = null

    private val messageListener = MessageClient.OnMessageReceivedListener { event ->
        handleMessage(event)
    }

    // ── 센서 데이터 ────────────────────────────────────────────

    /** Watch에서 수신한 최신 센서 데이터 스냅샷. 수신 전에는 null. */
    var latestSensorData: SensorSnapshot? = null
        private set

    // ── 감정 throttle 상태 ─────────────────────────────────────

    private var lastEmotionSentTime: Long = 0L
    private var lastEmotionValue: String? = null

    // ═══════════════════════════════════════════════════════════
    //  초기화 / 해제
    // ═══════════════════════════════════════════════════════════

    /**
     * MessageClient 리스너를 등록하고 연결 상태를 확인한다.
     * Activity/Service의 onCreate 또는 onResume에서 호출한다.
     */
    fun initialize() {
        Log.i(TAG, "initialize() called")
        try {
            val client = Wearable.getMessageClient(context)
            client.addListener(messageListener)
            messageClient = client
            Log.i(TAG, "MessageClient listener registered")
            checkConnection()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize MessageClient", e)
            _isConnected.value = false
        }
    }

    /**
     * 리소스를 해제한다. 리스너를 제거하고 연결 상태를 false로 설정한다.
     * Activity/Service의 onDestroy 또는 onPause에서 호출한다.
     */
    fun release() {
        Log.i(TAG, "release() called")
        try {
            messageClient?.removeListener(messageListener)
            Log.i(TAG, "MessageClient listener removed")
        } catch (e: Exception) {
            Log.e(TAG, "Error removing MessageClient listener", e)
        }
        messageClient = null
        _isConnected.value = false
        Log.i(TAG, "Resources released, connection state set to false")
    }

    // ═══════════════════════════════════════════════════════════
    //  Phone -> Watch 전송
    // ═══════════════════════════════════════════════════════════

    /**
     * 감정 명령을 Watch로 전송한다.
     *
     * Throttled: 최소 [EMOTION_THROTTLE_MS]ms 간격을 유지하며,
     * 동일 감정이 연속으로 전송되는 것을 방지한다.
     *
     * @param emotion 감정 이름 (WatchProtocol.VALID_EMOTIONS 중 하나)
     * @param trigger 감정 변화의 트리거 설명
     */
    suspend fun sendEmotion(emotion: String, trigger: String) {
        Log.i(TAG, "sendEmotion() called: emotion=$emotion, trigger=$trigger")

        val now = System.currentTimeMillis()
        val elapsed = now - lastEmotionSentTime

        // 동일 감정 반복 방지
        if (emotion == lastEmotionValue) {
            Log.d(TAG, "sendEmotion() skipped: same emotion '$emotion' as last sent")
            return
        }

        // 최소 간격 throttle
        if (elapsed < EMOTION_THROTTLE_MS) {
            Log.d(TAG, "sendEmotion() throttled: ${elapsed}ms since last send (min: ${EMOTION_THROTTLE_MS}ms)")
            return
        }

        val data = WatchProtocol.buildEmotionCommand(emotion, trigger)
        sendToWatch(WatchProtocol.PATH_EMOTION, data)

        lastEmotionSentTime = System.currentTimeMillis()
        lastEmotionValue = emotion
        Log.i(TAG, "sendEmotion() completed: $emotion")
    }

    /**
     * 작업 완료 알림을 Watch로 전송한다.
     *
     * @param emotion 알림과 함께 표시할 감정
     * @param message 알림 메시지
     * @param vibrate 진동 여부 (기본: true)
     */
    suspend fun sendTaskCompletion(emotion: String, message: String, vibrate: Boolean = true) {
        Log.i(TAG, "sendTaskCompletion() called: emotion=$emotion, message=${message.take(50)}, vibrate=$vibrate")

        val data = WatchProtocol.buildNotification(
            message = message,
            emotion = emotion,
            vibrate = vibrate
        )
        sendToWatch(WatchProtocol.PATH_NOTIFICATION, data)
        Log.i(TAG, "sendTaskCompletion() completed")
    }

    /**
     * 일반 알림을 Watch로 전송한다.
     *
     * @param message 알림 메시지
     * @param emotion 알림과 함께 표시할 감정
     * @param vibrate 진동 여부
     */
    suspend fun sendNotification(message: String, emotion: String, vibrate: Boolean) {
        Log.i(TAG, "sendNotification() called: message=${message.take(50)}, emotion=$emotion, vibrate=$vibrate")

        val data = WatchProtocol.buildNotification(
            message = message,
            emotion = emotion,
            vibrate = vibrate
        )
        sendToWatch(WatchProtocol.PATH_NOTIFICATION, data)
        Log.i(TAG, "sendNotification() completed")
    }

    // ═══════════════════════════════════════════════════════════
    //  Watch -> Phone 수신 (센서 데이터)
    // ═══════════════════════════════════════════════════════════

    /**
     * LLM 프롬프트에 삽입할 센서 데이터 영어 요약을 반환한다.
     * 센서 데이터가 없으면 빈 문자열을 반환한다.
     *
     * @return 센서 요약 문자열 (예: "Heart rate: 72 bpm (normal), Activity: walking")
     */
    fun getLatestSensorSummary(): String {
        Log.d(TAG, "getLatestSensorSummary() called")
        val summary = latestSensorData?.toEnglishSummary() ?: ""
        Log.d(TAG, "getLatestSensorSummary() result: ${summary.ifEmpty { "(no data)" }}")
        return summary
    }

    // ═══════════════════════════════════════════════════════════
    //  내부 유틸
    // ═══════════════════════════════════════════════════════════

    /**
     * 연결된 Watch 노드에 메시지를 전송한다.
     * 연결된 노드가 없으면 로그를 남기고 조용히 반환한다.
     *
     * @param path 메시지 경로 (WatchProtocol.PATH_* 상수)
     * @param data 전송할 바이트 배열
     */
    private suspend fun sendToWatch(path: String, data: ByteArray) {
        Log.d(TAG, "sendToWatch() path=$path, dataSize=${data.size}")
        try {
            val nodeClient = Wearable.getNodeClient(context)
            val nodes = nodeClient.connectedNodes.await()

            if (nodes.isEmpty()) {
                Log.w(TAG, "sendToWatch() failed: no connected nodes")
                _isConnected.value = false
                return
            }

            for (node in nodes) {
                val client = messageClient ?: run {
                    Log.e(TAG, "sendToWatch() failed: messageClient is null")
                    return
                }
                client.sendMessage(node.id, path, data).await()
                Log.d(TAG, "sendToWatch() sent to node: ${node.displayName} (${node.id})")
            }

            _isConnected.value = true
        } catch (e: Exception) {
            Log.e(TAG, "sendToWatch() failed", e)
            _isConnected.value = false
        }
    }

    /**
     * 수신된 메시지를 경로에 따라 적절한 핸들러로 라우팅한다.
     *
     * @param event 수신된 MessageEvent
     */
    private fun handleMessage(event: MessageEvent) {
        Log.d(TAG, "handleMessage() path=${event.path}, sourceNode=${event.sourceNodeId}")

        when (event.path) {
            WatchProtocol.PATH_SENSOR -> {
                val sensorData = WatchProtocol.parseSensorData(event.data)
                if (sensorData != null) {
                    latestSensorData = sensorData
                    _isConnected.value = true
                    Log.i(
                        TAG,
                        "Sensor data received: HR=${sensorData.heartRate}, " +
                            "walking=${sensorData.isWalking}, " +
                            "battery=${sensorData.battery}, " +
                            "emotion=${sensorData.currentEmotion}"
                    )
                } else {
                    Log.w(TAG, "handleMessage() failed to parse sensor data")
                }
            }

            WatchProtocol.PATH_STATUS -> {
                Log.i(TAG, "Status message received from watch: ${String(event.data, Charsets.UTF_8)}")
                _isConnected.value = true
            }

            else -> {
                Log.d(TAG, "handleMessage() unhandled path: ${event.path}")
            }
        }
    }

    /**
     * NodeClient를 사용하여 Watch 연결 상태를 확인하고
     * [_isConnected]를 업데이트한다.
     */
    private fun checkConnection() {
        Log.d(TAG, "checkConnection() called")
        try {
            val nodeClient = Wearable.getNodeClient(context)
            nodeClient.connectedNodes.addOnSuccessListener { nodes ->
                val connected = nodes.isNotEmpty()
                _isConnected.value = connected
                if (connected) {
                    val nodeNames = nodes.joinToString { "${it.displayName}(${it.id})" }
                    Log.i(TAG, "checkConnection() connected nodes: $nodeNames")
                } else {
                    Log.i(TAG, "checkConnection() no connected nodes found")
                }
            }.addOnFailureListener { e ->
                Log.e(TAG, "checkConnection() failed", e)
                _isConnected.value = false
            }
        } catch (e: Exception) {
            Log.e(TAG, "checkConnection() error", e)
            _isConnected.value = false
        }
    }
}
