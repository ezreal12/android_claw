# qwen-sandbox-agent x watch_aibo 연동 구현 플랜

> 작성일: 2026-04-08
> 참조: `docs/spec-watch-integration.md`
> 상태: 초안

---

## Phase 개요

```
Phase 1 (P0 요구사항): BT 연결 + 자동 감정 매핑 + 작업완료 알림
  → "폰에서 채팅 → 워치 눈이 반응 + 작업 완료 시 진동/알림" 달성
  → 예상 기간: 2주

Phase 2 (P1 요구사항): watch_notify 도구 + 워치 알림 UI + 센서 연동
  → "LLM이 직접 워치에 알림 + 워치에서 메시지 확인 + 센서 컨텍스트" 달성
  → 예상 기간: 2주

Phase 3 (P2 요구사항): 연결 상태 UI + 에러 알림 + 최적화
  → 안정성, UX 완성도, 배터리 최적화
  → 예상 기간: 1주
```

---

## Phase 1: BT 연결 + 자동 감정 매핑 + 작업완료 알림

### 목표

스마트폰에서 에이전트를 사용하면 워치 로봇 눈이 실시간으로 반응하고,
작업 완료 시 워치에 진동 + 감정 변화 + 알림 메시지가 전달된다.

**검증 기준**:
- 폰에서 "list files" 입력 → 워치가 CURIOUS → HAPPY → STAR 순으로 변화
- 작업 완료 시 워치에 300ms 진동 발생
- 작업 완료 메시지가 워치에 알림으로 저장됨

---

### Task 1.1: Wearable Data Layer 의존성 추가

**Files:**
- Modify: `qwen-sandbox-agent/app/build.gradle.kts`
- Modify: `watch_aibo/app/build.gradle.kts`

**Phone (qwen-sandbox-agent)**:

```kotlin
// app/build.gradle.kts dependencies 블록에 추가
implementation("com.google.android.gms:play-services-wearable:18.2.0")
```

**Watch (watch_aibo)**:

```kotlin
// app/build.gradle.kts dependencies 블록에 추가
implementation("com.google.android.gms:play-services-wearable:18.2.0")
```

**검증**: 양쪽 프로젝트 빌드 성공 확인

---

### Task 1.2: 공유 프로토콜 정의 (Phone 측)

**Files:**
- Create: `qwen-sandbox-agent/app/src/main/java/com/example/qwenagent/watch/WatchProtocol.kt`

```kotlin
package com.example.qwenagent.watch

import org.json.JSONObject

/**
 * Phone ↔ Watch 메시지 프로토콜 정의.
 * Watch 측에도 동일한 클래스를 복사하여 사용한다.
 */
object WatchProtocol {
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

    /** 감정 명령 메시지 생성 (Phone → Watch) */
    fun buildEmotionCommand(emotion: String, trigger: String): ByteArray {
        val json = JSONObject().apply {
            put("type", "emotion")
            put("emotion", emotion.takeIf { it in VALID_EMOTIONS } ?: "NEUTRAL")
            put("trigger", trigger.take(100))
            put("priority", "INTERACTION")
        }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    /** 알림 메시지 생성 (Phone → Watch) */
    fun buildNotification(
        message: String,
        emotion: String = "HAPPY",
        vibrate: Boolean = true,
        vibrationMs: Long = 300
    ): ByteArray {
        val json = JSONObject().apply {
            put("type", "notification")
            put("emotion", emotion.takeIf { it in VALID_EMOTIONS } ?: "HAPPY")
            put("message", message.take(200))
            put("vibrate", vibrate)
            put("vibration_ms", vibrationMs)
        }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    /** 센서 데이터 파싱 (Watch → Phone) */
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
            )
        } catch (e: Exception) { null }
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
```

---

### Task 1.3: WatchConnectionManager 구현 (Phone)

**Files:**
- Create: `qwen-sandbox-agent/app/src/main/java/com/example/qwenagent/watch/WatchConnectionManager.kt`

```kotlin
package com.example.qwenagent.watch

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.tasks.await

/**
 * Wearable Data Layer API를 통한 워치 연결 관리.
 *
 * 주요 기능:
 * - 감정 명령 전송 (AgentEvent → 워치 감정)
 * - 알림/작업완료 메시지 전송
 * - 센서 데이터 수신
 * - 연결 상태 관리
 */
class WatchConnectionManager(private val context: Context) {

    companion object {
        private const val TAG = "WatchConnMgr"
        private const val MIN_EMOTION_INTERVAL_MS = 1000L // 감정 변경 최소 간격
    }

    private val messageClient: MessageClient by lazy {
        Wearable.getMessageClient(context)
    }

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected

    var latestSensorData: SensorSnapshot? = null
        private set

    private var lastEmotionSentMs = 0L
    private var lastEmotionSent = ""

    /** MessageClient 리스너 등록 */
    fun initialize() {
        messageClient.addListener { event ->
            handleMessage(event)
        }
        Log.i(TAG, "WatchConnectionManager initialized")
        checkConnection()
    }

    /** 연결 상태 확인 */
    private fun checkConnection() {
        try {
            val nodeClient = Wearable.getNodeClient(context)
            nodeClient.connectedNodes.addOnSuccessListener { nodes ->
                val connected = nodes.isNotEmpty()
                _isConnected.value = connected
                Log.i(TAG, "Watch connection: $connected (${nodes.size} nodes)")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Connection check failed", e)
            _isConnected.value = false
        }
    }

    /** 감정 명령 전송 (throttled) */
    suspend fun sendEmotion(emotion: String, trigger: String) {
        val now = System.currentTimeMillis()

        // 동일 감정 반복 전송 방지
        if (emotion == lastEmotionSent && now - lastEmotionSentMs < MIN_EMOTION_INTERVAL_MS) {
            Log.d(TAG, "Emotion throttled: $emotion (${now - lastEmotionSentMs}ms ago)")
            return
        }

        sendToWatch(
            WatchProtocol.PATH_EMOTION,
            WatchProtocol.buildEmotionCommand(emotion, trigger)
        )

        lastEmotionSent = emotion
        lastEmotionSentMs = now
        Log.i(TAG, "Emotion sent: $emotion ($trigger)")
    }

    /** 작업 완료 알림 전송 */
    suspend fun sendTaskCompletion(emotion: String, message: String, vibrate: Boolean = true) {
        sendToWatch(
            WatchProtocol.PATH_NOTIFICATION,
            WatchProtocol.buildNotification(
                message = message,
                emotion = emotion,
                vibrate = vibrate,
                vibrationMs = if (emotion == "STAR" || emotion == "HAPPY") 300 else 150
            )
        )
        Log.i(TAG, "Task completion sent: $emotion - ${message.take(50)}...")
    }

    /** 워치 센서 요약 (LLM 프롬프트용) */
    fun getLatestSensorSummary(): String {
        return latestSensorData?.toEnglishSummary() ?: ""
    }

    /** 리소스 해제 */
    fun release() {
        Log.i(TAG, "WatchConnectionManager released")
    }

    // --- 내부 ---

    private fun handleMessage(event: MessageEvent) {
        when (event.path) {
            WatchProtocol.PATH_SENSOR -> {
                val snapshot = WatchProtocol.parseSensorData(event.data)
                if (snapshot != null) {
                    latestSensorData = snapshot
                    Log.d(TAG, "Sensor data received: HR=${snapshot.heartRate}, " +
                            "walking=${snapshot.isWalking}, battery=${snapshot.battery}")
                }
            }
            WatchProtocol.PATH_STATUS -> {
                _isConnected.value = true
                Log.d(TAG, "Status sync received")
            }
        }
    }

    private suspend fun sendToWatch(path: String, data: ByteArray) {
        try {
            val nodes = Wearable.getNodeClient(context).connectedNodes.await()
            if (nodes.isEmpty()) {
                Log.w(TAG, "No connected watch nodes")
                _isConnected.value = false
                return
            }
            for (node in nodes) {
                messageClient.sendMessage(node.id, path, data).await()
            }
            _isConnected.value = true
        } catch (e: Exception) {
            Log.e(TAG, "Send failed: ${e.message}")
            _isConnected.value = false
        }
    }
}
```

---

### Task 1.4: AgentEvent → 감정 매핑 로직 (Phone)

**Files:**
- Create: `qwen-sandbox-agent/app/src/main/java/com/example/qwenagent/watch/AgentEmotionMapper.kt`

```kotlin
package com.example.qwenagent.watch

import com.example.qwenagent.agent.AgentEvent

/**
 * AgentEvent를 워치 감정으로 매핑하는 유틸리티.
 *
 * 반환값: Pair<감정, 트리거> 또는 null (감정 변경 불필요 시)
 */
object AgentEmotionMapper {

    fun map(event: AgentEvent): Pair<String, String>? {
        return when (event) {
            is AgentEvent.PlanGenerated ->
                "CURIOUS" to "Planning: ${event.steps.size} steps"

            is AgentEvent.StepStarted ->
                "CURIOUS" to "Working on step ${event.index + 1}"

            is AgentEvent.StepCompleted ->
                "HAPPY" to "Step ${event.index + 1} completed"

            is AgentEvent.ToolResultReceived -> {
                if (isErrorOutput(event.output)) {
                    "SAD" to "Tool error encountered"
                } else {
                    null // 성공적인 도구 결과 = 감정 변경 불필요
                }
            }

            is AgentEvent.FinalResponse -> {
                if (isErrorOutput(event.message)) {
                    "SAD" to "Task failed"
                } else {
                    "STAR" to "Task completed!"
                }
            }

            is AgentEvent.Error ->
                "ANGRY" to "Agent error"

            else -> null // ToolCalled, TokenGenerated 등은 무시
        }
    }

    /** 작업 완료 시 알림 전송이 필요한지 판별 */
    fun shouldNotify(event: AgentEvent): Boolean {
        return event is AgentEvent.FinalResponse || event is AgentEvent.Error
    }

    private fun isErrorOutput(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("error") || lower.contains("failed") ||
               lower.contains("unable") || lower.contains("not found") ||
               lower.contains("denied") || lower.contains("exception")
    }
}
```

---

### Task 1.5: MainViewModel에 워치 연동 통합 (Phone)

**Files:**
- Modify: `qwen-sandbox-agent/app/src/main/java/com/example/qwenagent/ui/MainViewModel.kt`

**변경 사항**:

1. WatchConnectionManager 인스턴스 추가
2. initializeAgent()에서 WatchConnectionManager.initialize() 호출
3. handleAgentEvent()에서 AgentEmotionMapper 호출 → 감정 전송
4. FinalResponse/Error 이벤트 시 작업완료 알림 전송

```kotlin
// 추가할 프로퍼티
private lateinit var watchConnection: WatchConnectionManager

// initializeAgent()에 추가
watchConnection = WatchConnectionManager(context)
watchConnection.initialize()

// handleAgentEvent()에 추가 (기존 UI 업데이트 코드 뒤에)
viewModelScope.launch {
    val emotionPair = AgentEmotionMapper.map(event)
    if (emotionPair != null) {
        watchConnection.sendEmotion(emotionPair.first, emotionPair.second)
    }

    if (AgentEmotionMapper.shouldNotify(event)) {
        val message = when (event) {
            is AgentEvent.FinalResponse -> event.message.take(200)
            is AgentEvent.Error -> "Error: ${event.message}".take(200)
            else -> return@launch
        }
        val emotion = if (event is AgentEvent.FinalResponse &&
            !AgentEmotionMapper.isErrorOutput(event.message)) "STAR" else "SAD"
        watchConnection.sendTaskCompletion(emotion, message)
    }
}
```

---

### Task 1.6: PhoneMessageListener 구현 (Watch)

**Files:**
- Create: `watch_aibo/app/src/main/java/com/watchaibo/phone/PhoneMessageListener.kt`
- Create: `watch_aibo/app/src/main/java/com/watchaibo/phone/WatchProtocol.kt` (Phone 측과 동일)
- Modify: `watch_aibo/app/src/main/AndroidManifest.xml`

PhoneMessageListener는 WearableListenerService를 구현하여
Phone에서 보낸 감정 명령과 알림 메시지를 수신한다.

수신된 emotion_command → EmotionEngine.setEmotion(INTERACTION 우선순위)
수신된 notification → EmotionEngine + Vibrator + NotificationRepository

**AndroidManifest.xml 추가**:
```xml
<service
    android:name=".phone.PhoneMessageListener"
    android:exported="true">
    <intent-filter>
        <action android:name="com.google.android.gms.wearable.MESSAGE_RECEIVED" />
        <data android:scheme="wear" android:host="*"
              android:pathPrefix="/qwen-agent/" />
    </intent-filter>
</service>
```

**EmotionEngine 접근 문제 해결**:
현재 EmotionEngine은 RobotEyeScreen Composable 내에서 로컬로 생성됨.
WearableListenerService에서 접근하려면 **싱글턴 홀더 패턴** 필요.

```kotlin
// 새 파일: engine/EmotionEngineHolder.kt
object EmotionEngineHolder {
    var engine: EmotionEngine? = null
}
```

RobotEyeScreen에서 EmotionEngine 생성 시 EmotionEngineHolder.engine에 등록.
PhoneMessageListener에서 EmotionEngineHolder.engine?.setEmotion() 호출.

---

### Task 1.7: NotificationRepository 기본 구현 (Watch)

**Files:**
- Create: `watch_aibo/app/src/main/java/com/watchaibo/notification/WatchMessage.kt`
- Create: `watch_aibo/app/src/main/java/com/watchaibo/notification/NotificationRepository.kt`

```kotlin
data class WatchMessage(
    val id: String = UUID.randomUUID().toString(),
    val emotion: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isRead: Boolean = false
)
```

NotificationRepository는 인메모리 리스트로 메시지를 관리하며,
StateFlow<List<WatchMessage>>와 StateFlow<Int> (unreadCount)를 노출한다.
최대 50개 메시지 보관, 초과 시 오래된 것부터 삭제.

---

### Task 1.8: 빌드 + E2E 테스트

**Phone 빌드**:
```bash
cd /home/siusiu/sandbox3/qwen-sandbox-agent
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

**Watch 빌드**:
```bash
cd /home/siusiu/sandbox3/watch_aibo
./gradlew assembleDebug
adb -s <watch-ip> install -r app/build/outputs/apk/debug/app-debug.apk
```

**E2E 검증 시나리오**:

1. Phone에서 앱 실행 → 모델 로드 → "list files" 입력
2. 워치에서 관찰:
   - Phase 1: CURIOUS 감정 (계획 생성 중)
   - Phase 2: 스텝 완료 시 HAPPY
   - Phase 3: STAR 감정 + 진동 발생
3. 워치 알림 메시지 저장 확인 (로그로)
4. BT 끊김 → 재연결 테스트

---

## Phase 2: watch_notify 도구 + 워치 알림 UI + 센서 연동

### 목표

LLM이 직접 워치에 알림을 보낼 수 있고,
워치에서 알림 배지 탭 → 메시지 리스트 확인이 가능하며,
워치 센서 데이터가 에이전트 컨텍스트에 주입된다.

---

### Task 2.1: WatchNotifyTool 구현 (Phone)

**Files:**
- Create: `qwen-sandbox-agent/app/src/main/java/com/example/qwenagent/tools/WatchNotifyTool.kt`

```kotlin
package com.example.qwenagent.tools

import com.example.qwenagent.agent.Tool
import com.example.qwenagent.agent.ToolResult
import com.example.qwenagent.watch.WatchConnectionManager
import com.example.qwenagent.watch.EmotionClassifier
import org.json.JSONObject

/**
 * 사용자의 스마트워치에 알림을 보내는 도구.
 * 워치의 로봇 눈 표정이 변하고, 진동이 발생하며,
 * 알림 메시지가 워치에 저장된다.
 */
class WatchNotifyTool(
    private val watchConnection: WatchConnectionManager
) : Tool {

    override val name = "watch_notify"

    override val description = "Send a notification to the user's smartwatch. " +
        "The watch robot eye will change expression and vibrate. " +
        "Use when you want to alert the user about important results, " +
        "task completion, or findings they should know about."

    override val parametersSchema = """{"type":"object","properties":{"message":{"type":"string","description":"Short notification message (max 200 chars)"},"emotion":{"type":"string","description":"Optional emotion: HAPPY, SAD, SURPRISED, CURIOUS, STAR"}},"required":["message"]}"""

    override suspend fun execute(arguments: JSONObject): ToolResult {
        val message = arguments.optString("message", "")
        if (message.isBlank()) {
            return ToolResult(success = false, output = "[error] Message is empty", rawLength = 0)
        }

        val emotion = arguments.optString("emotion", "").uppercase()
            .takeIf { it in setOf("HAPPY", "SAD", "SURPRISED", "CURIOUS", "STAR") }
            ?: EmotionClassifier.classify(message)

        return try {
            watchConnection.sendTaskCompletion(
                emotion = emotion,
                message = message.take(200),
                vibrate = true
            )
            ToolResult(
                success = true,
                output = "Notification sent to watch: [$emotion] ${message.take(50)}",
                rawLength = message.length
            )
        } catch (e: Exception) {
            ToolResult(
                success = false,
                output = "[error] Failed to send notification: ${e.message}",
                rawLength = 0
            )
        }
    }
}
```

---

### Task 2.2: GBNF Grammar 확장 (Phone)

**Files:**
- Modify: `qwen-sandbox-agent/app/src/main/java/com/example/qwenagent/agent/PromptBuilder.kt`

**변경**: ACTION_GRAMMAR의 tool-name 규칙에 "watch_notify" 추가

```
// Before:
tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep"

// After:
tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep" | "watch_notify"
```

---

### Task 2.3: MainViewModel에 WatchNotifyTool 등록 (Phone)

**Files:**
- Modify: `qwen-sandbox-agent/app/src/main/java/com/example/qwenagent/ui/MainViewModel.kt`

```kotlin
// initializeAgent()의 도구 등록 부분에 추가:
toolRouter.registerTool(WatchNotifyTool(watchConnection))
```

---

### Task 2.4: EmotionClassifier 구현 (Phone)

**Files:**
- Create: `qwen-sandbox-agent/app/src/main/java/com/example/qwenagent/watch/EmotionClassifier.kt`

키워드 기반 감정 분류기.
watch_notify 도구에서 emotion 파라미터가 없을 때 메시지에서 자동 추출.

---

### Task 2.5: 센서 컨텍스트 주입 - Phase 0 확장 (Phone)

**Files:**
- Modify: `qwen-sandbox-agent/app/src/main/java/com/example/qwenagent/agent/PlanExecuteLoop.kt`

**변경**: fetchEnvironmentContext()에 워치 센서 데이터 append

```kotlin
private suspend fun fetchEnvironmentContext(): String {
    // 기존 셸 환경 정보 수집
    val envOutput = try {
        val result = toolRouter.execute(
            name = "shell",
            arguments = JSONObject().put("command",
                "echo '=== PWD ===' && pwd && echo '=== FILES ===' && ls -la && echo '=== USER ===' && whoami"
            )
        )
        if (result.success) result.output
        else "Working directory: unknown"
    } catch (e: Exception) {
        "Working directory: unknown"
    }

    // 워치 센서 데이터 추가
    val sensorSummary = watchConnection?.getLatestSensorSummary() ?: ""
    return if (sensorSummary.isNotEmpty()) {
        "$envOutput\n=== WATCH SENSORS ===\n$sensorSummary"
    } else {
        envOutput
    }
}
```

**PlanExecuteLoop에 watchConnection 참조 추가**:
생성자에 `watchConnection: WatchConnectionManager? = null` 파라미터 추가.
MainViewModel에서 PlanExecuteLoop 생성 시 watchConnection 전달.

---

### Task 2.6: SensorDataSender 구현 (Watch)

**Files:**
- Create: `watch_aibo/app/src/main/java/com/watchaibo/phone/SensorDataSender.kt`

watch_aibo의 SensorHandler에서 수집되는 센서 데이터를
WatchProtocol.buildSensorData()로 직렬화하여
MessageClient.sendMessage()로 Phone에 전송.

전송 주기: 대화 중 5초, 유휴 30초.
변경이 없으면 전송하지 않음 (delta 기반).

---

### Task 2.7: 워치 Navigation 도입

**Files:**
- Create: `watch_aibo/app/src/main/java/com/watchaibo/ui/WatchAiboNavigation.kt`
- Modify: `watch_aibo/app/src/main/java/com/watchaibo/MainActivity.kt`

SwipeDismissableNavHost 도입:
- "robot_eye" → 기존 RobotEyeScreen + 알림 배지
- "messages" → MessageListScreen
- "detail/{id}" → MessageDetailScreen

---

### Task 2.8: 알림 배지 UI (Watch)

**Files:**
- Create: `watch_aibo/app/src/main/java/com/watchaibo/ui/NotificationBadge.kt`
- Modify: `watch_aibo/app/src/main/java/com/watchaibo/ui/RobotEyeScreen.kt`

상단 중앙에 알림 배지 오버레이 추가.
unreadCount > 0일 때만 표시.
배지 탭 → navigate("messages").
바운스 + 글로우 펄스 애니메이션.

---

### Task 2.9: 메시지 리스트/상세 화면 (Watch)

**Files:**
- Create: `watch_aibo/app/src/main/java/com/watchaibo/ui/MessageListScreen.kt`
- Create: `watch_aibo/app/src/main/java/com/watchaibo/ui/MessageDetailScreen.kt`

ScalingLazyColumn 기반 메시지 리스트.
감정 이모지 + 텍스트 미리보기 + 시간.
안읽음 = Bold.
탭 → 상세 화면 → 전체 메시지 표시 + 읽음 처리.
좌 스와이프 → 이전 화면 복귀.

---

### Task 2.10: Phase 2 E2E 테스트

**테스트 시나리오**:

1. Phone에서 "find all python files and count them" 입력
2. LLM이 작업 수행 중 watch_notify 호출 확인
3. 워치에 알림 도착 → 배지 카운트 증가 → 바운스 애니메이션
4. 배지 탭 → 메시지 리스트 → 탭 → 상세 확인
5. 좌 스와이프로 로봇 눈 화면 복귀
6. 센서 데이터 전송 확인 (logcat에서 "Sensor data received" 확인)
7. Phase 0 환경 정보에 WATCH SENSORS 섹션 포함 확인

---

## Phase 3: 연결 상태 UI + 에러 알림 + 최적화

### Task 3.1: 연결 상태 표시 (Phone)

MainViewModel에서 watchConnection.isConnected를 관찰하여
ChatScreen에 연결 상태 아이콘 표시.

### Task 3.2: 에러 알림 강화 (Phone)

에이전트 Error 이벤트 발생 시:
- 워치에 ANGRY 감정 + 짧은 진동 3회
- 에러 메시지 알림 전송

### Task 3.3: 배터리 최적화 (Watch)

- 워치 배터리 < 20% → 센서 전송 중단
- 앰비언트 모드 → 감정 수신만 유지, 센서 전송 중단
- 대화 중이 아닐 때 센서 전송 주기 30초로 확대

### Task 3.4: 알림 데이터 영속화 (Watch)

NotificationRepository를 SharedPreferences 기반으로 변경하여
앱 재시작 후에도 알림 메시지 유지.

### Task 3.5: 최종 통합 테스트

**전체 파이프라인 검증**:

1. Phone 앱 실행 → 모델 로드 → 워치 연결 확인 (아이콘)
2. "create a hello world script and save it" 입력
3. 워치 관찰:
   - CURIOUS (계획 중) → CURIOUS (스텝 시작) → HAPPY (스텝 완료)
   - STAR + 진동 (작업 완료)
   - 알림 배지 "1" 표시
4. 배지 탭 → 메시지 확인 → "Task completed: ..." 읽기
5. BT 끊김 → Phone에 연결 끊김 아이콘 → 재연결 → 상태 복구
6. 배터리 15%에서 센서 전송 중단 확인

---

## 병렬 실행 가능 분석

| Task | 의존성 | 병렬 가능 |
|------|--------|----------|
| 1.1 (의존성 추가) | 없음 | 독립 (Phone/Watch 동시) |
| 1.2 (프로토콜) | 없음 | 독립 |
| 1.3 (WatchConnMgr) | 1.1, 1.2 | 1.2 후 시작 |
| 1.4 (EmotionMapper) | 없음 | **1.2, 1.3과 병렬** |
| 1.5 (MainViewModel) | 1.3, 1.4 | 1.3+1.4 후 시작 |
| 1.6 (PhoneMessageListener) | 1.1, 1.2 | **1.3, 1.4와 병렬** (Watch 측) |
| 1.7 (NotificationRepo) | 없음 | **1.6과 병렬** |
| 1.8 (E2E 테스트) | 전체 | 순차 |

### 최적 병렬 실행 순서

```
Round 1: Task 1.1 (의존성, Phone+Watch 동시)
         Task 1.2 (프로토콜)
         Task 1.4 (EmotionMapper)

Round 2: Task 1.3 (WatchConnMgr)       ∥  Task 1.6 (PhoneMessageListener)
         Task 1.7 (NotificationRepo)

Round 3: Task 1.5 (MainViewModel 통합)

Round 4: Task 1.8 (E2E 테스트)
```

---

## 파일 변경 요약

### 새 파일 (Phone - qwen-sandbox-agent)

| 파일 | Phase | 역할 |
|------|-------|------|
| `watch/WatchProtocol.kt` | 1 | 메시지 프로토콜 |
| `watch/WatchConnectionManager.kt` | 1 | BT 연결 관리 |
| `watch/AgentEmotionMapper.kt` | 1 | AgentEvent → 감정 매핑 |
| `watch/EmotionClassifier.kt` | 2 | 키워드 감정 분류 |
| `tools/WatchNotifyTool.kt` | 2 | watch_notify 도구 |

### 수정 파일 (Phone - qwen-sandbox-agent)

| 파일 | Phase | 변경 |
|------|-------|------|
| `app/build.gradle.kts` | 1 | wearable 의존성 |
| `ui/MainViewModel.kt` | 1, 2 | 워치 연동 통합 |
| `agent/PromptBuilder.kt` | 2 | GBNF tool-name 추가 |
| `agent/PlanExecuteLoop.kt` | 2 | 센서 컨텍스트 주입 |
| `AndroidManifest.xml` | 1 | 메타데이터 |

### 새 파일 (Watch - watch_aibo)

| 파일 | Phase | 역할 |
|------|-------|------|
| `phone/PhoneMessageListener.kt` | 1 | WDL 메시지 수신 |
| `phone/WatchProtocol.kt` | 1 | 공유 프로토콜 |
| `phone/SensorDataSender.kt` | 2 | 센서 전송 |
| `notification/WatchMessage.kt` | 1 | 메시지 데이터 |
| `notification/NotificationRepository.kt` | 1 | 메시지 저장소 |
| `engine/EmotionEngineHolder.kt` | 1 | 싱글턴 접근 |
| `ui/WatchAiboNavigation.kt` | 2 | 네비게이션 |
| `ui/NotificationBadge.kt` | 2 | 알림 배지 |
| `ui/MessageListScreen.kt` | 2 | 메시지 리스트 |
| `ui/MessageDetailScreen.kt` | 2 | 메시지 상세 |

### 수정 파일 (Watch - watch_aibo)

| 파일 | Phase | 변경 |
|------|-------|------|
| `app/build.gradle.kts` | 1 | wearable 의존성 |
| `AndroidManifest.xml` | 1 | 서비스 등록 |
| `MainActivity.kt` | 2 | Navigation 도입 |
| `ui/RobotEyeScreen.kt` | 2 | 배지 오버레이 |
