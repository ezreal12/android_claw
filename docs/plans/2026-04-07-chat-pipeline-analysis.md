# AIBO 2-A 채팅 파이프라인 심층 분석 및 설계 보고서

> 작성일: 2026-04-07
> 대상: AIBO 프로젝트 — 간단한 채팅 응답 + 감정 반환 + 노티피케이션 + 워치 전달 시스템

---

## 목차

1. [현재 채팅 흐름 분석](#1-현재-채팅-흐름-분석)
2. [채팅 전용 응답 포맷 설계](#2-채팅-전용-응답-포맷-설계)
3. [안드로이드 노티피케이션 시스템 설계](#3-안드로이드-노티피케이션-시스템-설계)
4. [워치 전달 파이프라인 설계](#4-워치-전달-파이프라인-설계)
5. [채팅 전용 시스템 프롬프트 설계](#5-채팅-전용-시스템-프롬프트-설계)
6. [채팅 루프 설계 (AgenticLoop 대체)](#6-채팅-루프-설계-agenticloop-대체)
7. [입력 소스별 채팅 시나리오](#7-입력-소스별-채팅-시나리오)
8. [구현 영향 분석](#8-구현-영향-분석)

---

## 1. 현재 채팅 흐름 분석

### 1.1 전체 메시지 경로 (현재 구현)

```
사용자 입력
  │
  ▼
ChatScreen.ChatInputRow
  │  onSend → controller.sendMessage(message)
  ▼
AgentController.sendMessage()
  │  EventBus.tryEmit(AgentEvent.UserChat(message))
  ▼
AgentController.startEventLoop() [코루틴 이벤트 루프]
  │  EventBus.events.first() → AgentEvent.UserChat 수신
  ▼
AgentController.handleUserChat(message)
  │  1. setState(AgentState.THINKING)
  │  2. addChatMessage("user", message)
  │  3. agenticLoop.run(userMessage = message)
  ▼
AgenticLoop.run()
  │  1. buildSystemPrompt() — CoreMemory + 도구 정의 + 센서 컨텍스트
  │  2. buildContextBlock() — EpisodicMemory 최근 활동
  │  3. conversationHistory에 "user" 메시지 추가
  │  4. [Turn 1 — ACTION 단계]
  │     │  grammar = ACTION_GRAMMAR (13개 도구 + NO_ACTION)
  │     │  LLM 추론 → <tool_call>{"name":"shell",...}</tool_call> 또는 NO_ACTION
  │     │  도구 실행 → toolRouter.execute(toolCall)
  │     │  notify_user가 아닌 도구 결과 → conversationHistory에 추가
  │  5. [Turn 2 — REPORT 단계]
  │     │  grammar = REPORT_GRAMMAR (notify_user 강제)
  │     │  LLM 추론 → <tool_call>{"name":"notify_user","arguments":{"message":"..."}}</tool_call>
  │     │  NotifyTool.execute() → onNotify 콜백 호출
  │     ▼
  │  NotifyTool onNotify 콜백
  │     │  = AgentController 생성자에서 전달한 { msg -> addChatMessage("assistant", msg) }
  │     ▼
  │  addChatMessage("assistant", finalResponse)
  ▼
AgentController.handleUserChat() 복귀
  │  result.toolCallsMade > 0이므로 추가 addChatMessage 없음
  │  setState(AgentState.IDLE)
  ▼
ChatScreen [Compose]
  │  controller.chatMessages.collectAsState() 변경 감지
  │  LazyColumn에 새 ChatBubble 렌더링
  ▼
사용자에게 표시
```

### 1.2 현재 응답 포맷과 한계

**현재 구현의 핵심 문제:**

| 문제 | 상세 설명 |
|------|----------|
| **텍스트만 반환** | `NotifyTool`은 `message` 문자열 하나만 받아 UI에 표시. 감정/시선 정보가 포함되지 않음 |
| **2단계 추론 필수** | "안녕하세요"라는 간단한 인사에도 ACTION → REPORT 2턴이 필요. 최소 2번 LLM 추론 = ~10초 지연 |
| **도구 호출 오버헤드** | Qwen 2.5 3B 모델이 JSON 도구 호출 포맷을 정확히 생성하는 데 실패하면 재시도 루프 발생 |
| **감정 분리** | 감정 표현은 `watch_emotion` 도구를 별도로 호출해야 함 → 추가 추론 턴 필요 |
| **시스템 노티 없음** | `NotifyTool` 콜백은 인앱 `_chatMessages` StateFlow에만 추가. 앱이 백그라운드일 때 사용자가 응답을 볼 수 없음 |
| **워치 전달 없음** | 채팅 응답 텍스트가 워치에 전달되지 않음. 감정만 별도 도구로 전달 가능 |

**현재 GenerateConfig 설정:**

```kotlin
// AgenticLoop는 AGENT 프리셋 사용
val AGENT = GenerateConfig(
    maxTokens = 1024,
    temperature = 0.1f,  // 낮은 temperature → 도구 호출 정확도 우선
    topK = 10,
    topP = 0.9f,
    seed = 42
)
```

- 낮은 temperature(0.1)는 도구 호출 포맷 정확도에 좋지만 자연스러운 대화에는 부적합
- CHAT 프리셋(temperature=0.8)이 있지만 AgenticLoop에서 사용되지 않음

### 1.3 NotifyTool의 현재 구현과 한계

```kotlin
// NotifyTool.kt — 현재 구현
class NotifyTool(private val onNotify: (String) -> Unit) : Tool {
    override val name = "notify_user"
    override val description = "사용자에게 알림을 보냅니다"
    override val parametersSchema = """{"type":"object","properties":{"message":{"type":"string"}},"required":["message"]}"""

    override suspend fun execute(args: JSONObject): ToolResult {
        val message = args.optString("message", "")
        onNotify(message)  // ← 단순 콜백, 인앱 채팅 UI에만 추가
        return ToolResult(true, "알림 전송 완료")
    }
}
```

**한계:**
1. `onNotify` 콜백은 `addChatMessage("assistant", msg)` — 인앱 StateFlow 업데이트만 수행
2. 안드로이드 시스템 노티피케이션 생성 없음
3. 감정 정보 파라미터 없음
4. 워치 전달 로직 없음

### 1.4 현재 AgentForegroundService의 노티피케이션 구조

```kotlin
// AgentForegroundService.kt
class AgentForegroundService : Service() {
    companion object {
        private const val CHANNEL_ID = "npu_agent_channel"
        private const val NOTIFICATION_ID = 1001  // 단일 ID → 항상 덮어씀
    }

    // IMPORTANCE_LOW → 소리 없음, 배너 없음
    private fun createNotificationChannel() {
        NotificationChannel(CHANNEL_ID, "NPU Agent Service", NotificationManager.IMPORTANCE_LOW)
    }

    // 단일 ongoing 노티피케이션 (서비스 상태 표시용)
    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("NPU Agent")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setOngoing(true)  // 사용자가 해제 불가
            .build()
    }
}
```

**한계:**
- 단일 `NOTIFICATION_ID = 1001`로 항상 같은 노티를 덮어씀
- 채팅 응답용 별도 채널/ID 없음
- `IMPORTANCE_LOW` → 배너 알림 없음
- 그룹핑/요약 기능 없음

---

## 2. 채팅 전용 응답 포맷 설계

### 2.1 ChatResponse 데이터 클래스

```kotlin
// chat/ChatResponse.kt
package com.example.npuagent.chat

import com.example.npuagent.wearable.AiboProtocol

/**
 * 채팅 전용 파이프라인(2-A)의 LLM 응답 구조.
 * GBNF 문법에 의해 JSON 포맷이 강제됩니다.
 */
data class ChatResponse(
    /** 사용자에게 표시할 텍스트 메시지 */
    val message: String,
    /** 로봇눈 감정 (12종 중 하나) */
    val emotion: String = "NEUTRAL",
    /** 감정 강도 (0.0 ~ 1.0) */
    val emotionIntensity: Float = 0.5f,
    /** 시선 방향 (선택적) */
    val gazeX: Float? = null,
    val gazeY: Float? = null,
    /** 생성 타임스탬프 */
    val timestamp: Long = System.currentTimeMillis()
) {
    /**
     * 감정 유효성 검증
     */
    fun isValid(): Boolean =
        message.isNotBlank() &&
        emotion in AiboProtocol.VALID_EMOTIONS &&
        emotionIntensity in 0.0f..1.0f &&
        (gazeX == null || gazeX in -1.0f..1.0f) &&
        (gazeY == null || gazeY in -1.0f..1.0f)

    /**
     * AiboProtocol.EmotionCommand로 변환
     */
    fun toEmotionCommand(trigger: String = "chat_response"): AiboProtocol.EmotionCommand =
        AiboProtocol.EmotionCommand(
            emotion = emotion,
            trigger = trigger,
            priority = "INTERACTION",
            gazeX = gazeX,
            gazeY = gazeY
        )
}
```

### 2.2 LLM 반환 JSON 구조

```json
{
  "message": "승진 축하해요! 정말 대단하네요!",
  "emotion": "HAPPY",
  "emotion_intensity": 0.9,
  "gaze": {"x": 0.0, "y": -0.2}
}
```

**필드 명세:**

| 필드 | 타입 | 필수 | 설명 |
|------|------|------|------|
| `message` | string | O | 사용자에게 표시할 응답 텍스트 |
| `emotion` | string | O | 12종 감정 enum 중 하나 |
| `emotion_intensity` | number | O | 0.0~1.0 감정 강도 |
| `gaze` | object | X | 시선 방향 `{"x": float, "y": float}` |

### 2.3 GBNF 문법 설계 (구체적 규칙)

```
root        ::= "{" ws
                "\"message\"" ws ":" ws string "," ws
                "\"emotion\"" ws ":" ws emotion-value "," ws
                "\"emotion_intensity\"" ws ":" ws intensity
                gaze-opt
                ws "}"

emotion-value ::= "\"NEUTRAL\"" | "\"HAPPY\"" | "\"ANGRY\"" | "\"SAD\""
                | "\"SURPRISED\"" | "\"SLEEPY\"" | "\"CURIOUS\"" | "\"LOVE\""
                | "\"DIZZY\"" | "\"DEAD\"" | "\"STAR\"" | "\"GROOVE\""

intensity   ::= "0" ( "." [0-9] [0-9]? )? | "1" ( ".0" "0"? )?

gaze-opt    ::= "" | "," ws "\"gaze\"" ws ":" ws gaze-obj
gaze-obj    ::= "{" ws "\"x\"" ws ":" ws coord "," ws "\"y\"" ws ":" ws coord ws "}"
coord       ::= "-"? ( "0" ( "." [0-9] [0-9]? )? | "1" ( ".0" "0"? )? )

string      ::= "\"" chars "\""
chars       ::= char*
char        ::= [^"\\] | "\\" escape
escape      ::= ["\\nrt/]
ws          ::= [ \t\n]*
```

**문법 설계 포인트:**

1. **emotion-value**: 12종 감정을 하드코딩으로 제한 → LLM이 임의 문자열 생성 불가
2. **intensity**: `0.0`~`1.0` 범위만 허용. 소수점 최대 2자리
3. **gaze-opt**: 시선 정보는 선택적 (`""` = 빈 문자열 허용)
4. **coord**: `-1.0`~`1.0` 범위의 좌표값
5. **string**: 이스케이프 시퀀스 지원하되 단순화

**Kotlin 상수 정의:**

```kotlin
// chat/ChatGrammar.kt
object ChatGrammar {
    const val CHAT_RESPONSE_GRAMMAR = """
root        ::= "{" ws "\"message\"" ws ":" ws string "," ws "\"emotion\"" ws ":" ws emotion-value "," ws "\"emotion_intensity\"" ws ":" ws intensity gaze-opt ws "}"
emotion-value ::= "\"NEUTRAL\"" | "\"HAPPY\"" | "\"ANGRY\"" | "\"SAD\"" | "\"SURPRISED\"" | "\"SLEEPY\"" | "\"CURIOUS\"" | "\"LOVE\"" | "\"DIZZY\"" | "\"DEAD\"" | "\"STAR\"" | "\"GROOVE\""
intensity   ::= "0" ( "." [0-9] [0-9]? )? | "1" ( ".0" "0"? )?
gaze-opt    ::= "" | "," ws "\"gaze\"" ws ":" ws gaze-obj
gaze-obj    ::= "{" ws "\"x\"" ws ":" ws coord "," ws "\"y\"" ws ":" ws coord ws "}"
coord       ::= "-"? ( "0" ( "." [0-9] [0-9]? )? | "1" ( ".0" "0"? )? )
string      ::= "\"" chars "\""
chars       ::= char*
char        ::= [^"\\] | "\\" escape
escape      ::= ["\\nrt/]
ws          ::= [ \t\n]*
"""
}
```

### 2.4 JSON 파싱 로직

```kotlin
// chat/ChatResponseParser.kt
package com.example.npuagent.chat

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.wearable.AiboProtocol
import org.json.JSONObject

object ChatResponseParser {
    private const val TAG = "ChatResponseParser"

    /**
     * LLM 출력(GBNF 문법에 의해 구조화된 JSON)을 ChatResponse로 파싱합니다.
     *
     * @param llmOutput GBNF 문법이 적용된 LLM 생성 결과
     * @return 파싱 성공 시 ChatResponse, 실패 시 null
     */
    fun parse(llmOutput: String): ChatResponse? {
        val trimmed = llmOutput.trim()
        Log.d(TAG, "Parsing: ${trimmed.take(200)}")

        if (trimmed.isBlank()) {
            Log.e(TAG, "빈 출력")
            return null
        }

        return try {
            val json = JSONObject(trimmed)

            val message = json.getString("message")
            if (message.isBlank()) {
                Log.e(TAG, "message가 비어있음")
                return null
            }

            val emotion = json.getString("emotion")
            if (emotion !in AiboProtocol.VALID_EMOTIONS) {
                Log.w(TAG, "유효하지 않은 감정: $emotion → NEUTRAL로 대체")
            }
            val validEmotion = if (emotion in AiboProtocol.VALID_EMOTIONS) emotion else "NEUTRAL"

            val intensity = json.getDouble("emotion_intensity").toFloat()
                .coerceIn(0.0f, 1.0f)

            val gaze = json.optJSONObject("gaze")
            val gazeX = gaze?.optDouble("x")?.toFloat()?.coerceIn(-1.0f, 1.0f)
            val gazeY = gaze?.optDouble("y")?.toFloat()?.coerceIn(-1.0f, 1.0f)

            val response = ChatResponse(
                message = message,
                emotion = validEmotion,
                emotionIntensity = intensity,
                gazeX = gazeX,
                gazeY = gazeY
            )

            if (response.isValid()) {
                Log.i(TAG, "파싱 성공: emotion=$validEmotion, intensity=$intensity")
                response
            } else {
                Log.e(TAG, "유효성 검증 실패")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "JSON 파싱 실패: ${e.message}", e)
            // 폴백: 원본 텍스트를 message로 사용
            fallbackParse(trimmed)
        }
    }

    /**
     * JSON 파싱 실패 시 폴백: 원본 텍스트를 그대로 message로 사용합니다.
     * 감정은 NEUTRAL, 강도는 0.5로 기본값 적용.
     */
    private fun fallbackParse(rawText: String): ChatResponse {
        Log.w(TAG, "폴백 파싱 적용: 원본 텍스트를 message로 사용")
        return ChatResponse(
            message = rawText.take(500),
            emotion = "NEUTRAL",
            emotionIntensity = 0.5f
        )
    }
}
```

### 2.5 감정 12종 정의 및 매핑 가이드

| 감정 | 의미 | 트리거 예시 | 강도 가이드 |
|------|------|-----------|------------|
| `NEUTRAL` | 기본/평상시 | 일반적인 정보 질문 | 0.3~0.5 |
| `HAPPY` | 기쁨/긍정 | 좋은 소식, 칭찬, 축하 | 0.5~1.0 |
| `ANGRY` | 화남/불만 | 부당한 상황 공감 | 0.3~0.8 |
| `SAD` | 슬픔/위로 | 슬픈 소식, 실패 | 0.3~0.9 |
| `SURPRISED` | 놀람/충격 | 예상 못한 정보 | 0.5~1.0 |
| `SLEEPY` | 졸림/피곤 | 늦은 시간, 피곤한 대화 | 0.3~0.8 |
| `CURIOUS` | 호기심/탐구 | 질문, 새로운 주제 | 0.4~0.8 |
| `LOVE` | 애정/감사 | 감사 표현, 다정한 대화 | 0.5~1.0 |
| `DIZZY` | 어지러움/혼란 | 이해하기 어려운 상황 | 0.3~0.7 |
| `DEAD` | 탈진/극도 피로 | 매우 지친 상태 | 0.7~1.0 |
| `STAR` | 반짝임/특별함 | 성취, 특별한 순간 | 0.6~1.0 |
| `GROOVE` | 신남/리듬 | 음악, 운동, 활기찬 대화 | 0.5~1.0 |

---

## 3. 안드로이드 노티피케이션 시스템 설계

### 3.1 현재 AgentForegroundService 분석

현재 `AgentForegroundService`는 Foreground Service 유지용 단일 노티피케이션만 제공합니다:

```
채널: "npu_agent_channel" (IMPORTANCE_LOW, 소리 없음)
ID: 1001 (고정, ongoing)
용도: "AI 에이전트 동작 중" 상태 표시
```

이 구조에서는 채팅 응답을 별도 노티피케이션으로 표시할 수 없습니다.

### 3.2 새 노티피케이션 채널 설계

```kotlin
// notification/ChatNotificationManager.kt
package com.example.npuagent.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.MainActivity
import com.example.npuagent.chat.ChatResponse

class ChatNotificationManager(private val context: Context) {

    companion object {
        private const val TAG = "ChatNotifManager"

        // 기존 Foreground Service 채널 (변경 없음)
        const val CHANNEL_SERVICE = "npu_agent_channel"

        // 새 채팅 응답 전용 채널
        const val CHANNEL_CHAT = "aibo_chat_channel"
        const val CHANNEL_CHAT_SILENT = "aibo_chat_silent_channel"

        // 노티피케이션 ID 범위
        const val NOTIF_ID_SERVICE = 1001          // 기존 서비스 노티
        const val NOTIF_ID_CHAT_BASE = 2000        // 채팅 노티 시작 ID
        const val NOTIF_ID_CHAT_SUMMARY = 1999     // 그룹 요약 ID
        const val NOTIF_GROUP_KEY = "aibo_chat_group"

        // 최대 쌓이는 노티피케이션 수
        const val MAX_CHAT_NOTIFICATIONS = 5
    }

    private val notificationManager = NotificationManagerCompat.from(context)
    private var chatNotifCounter = 0

    /**
     * 앱 시작 시 채널을 생성합니다.
     */
    fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java)

            // 채팅 응답 채널 (기본: 소리+진동)
            val chatChannel = NotificationChannel(
                CHANNEL_CHAT,
                "AIBO 채팅 알림",
                NotificationManager.IMPORTANCE_DEFAULT  // 소리+진동, 배너 표시
            ).apply {
                description = "AIBO 로봇 친구의 채팅 응답 알림"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 100, 50, 100)  // 짧은 더블 진동
                setShowBadge(true)
            }

            // 무음 채팅 채널 (하트비트/센서 트리거용)
            val silentChannel = NotificationChannel(
                CHANNEL_CHAT_SILENT,
                "AIBO 조용한 알림",
                NotificationManager.IMPORTANCE_LOW  // 소리 없음
            ).apply {
                description = "자율 행동 및 센서 트리거 알림 (무음)"
                enableVibration(false)
                setShowBadge(false)
            }

            nm.createNotificationChannel(chatChannel)
            nm.createNotificationChannel(silentChannel)
            Log.i(TAG, "채팅 노티피케이션 채널 생성 완료")
        }
    }

    /**
     * 채팅 응답을 시스템 노티피케이션으로 표시합니다.
     *
     * @param response 파싱된 ChatResponse
     * @param silent true면 무음 채널 사용 (하트비트/센서 트리거)
     */
    fun showChatNotification(response: ChatResponse, silent: Boolean = false) {
        chatNotifCounter++
        val notifId = NOTIF_ID_CHAT_BASE + (chatNotifCounter % MAX_CHAT_NOTIFICATIONS)

        val channelId = if (silent) CHANNEL_CHAT_SILENT else CHANNEL_CHAT

        // 터치 시 앱 열기
        val pendingIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 감정 이모지 매핑
        val emotionEmoji = emotionToEmoji(response.emotion)

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)  // TODO: 커스텀 AIBO 아이콘
            .setContentTitle("$emotionEmoji AIBO")
            .setContentText(response.message)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(response.message)
            )
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)  // 터치 시 자동 해제
            .setGroup(NOTIF_GROUP_KEY)
            .setWhen(response.timestamp)
            .build()

        // 그룹 요약 노티피케이션 (여러 개 쌓일 때)
        val summaryNotification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("AIBO")
            .setContentText("새 메시지 ${chatNotifCounter}개")
            .setGroup(NOTIF_GROUP_KEY)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            notificationManager.notify(notifId, notification)
            notificationManager.notify(NOTIF_ID_CHAT_SUMMARY, summaryNotification)
            Log.i(TAG, "채팅 노티 표시: id=$notifId, emotion=${response.emotion}")
        } catch (e: SecurityException) {
            Log.e(TAG, "노티피케이션 권한 없음", e)
        }
    }

    /**
     * 앱이 포그라운드로 돌아올 때 채팅 노티피케이션을 모두 제거합니다.
     */
    fun clearChatNotifications() {
        for (i in 0 until MAX_CHAT_NOTIFICATIONS) {
            notificationManager.cancel(NOTIF_ID_CHAT_BASE + i)
        }
        notificationManager.cancel(NOTIF_ID_CHAT_SUMMARY)
        chatNotifCounter = 0
        Log.d(TAG, "채팅 노티피케이션 모두 제거")
    }

    /**
     * 감정 → 이모지 매핑
     */
    private fun emotionToEmoji(emotion: String): String = when (emotion) {
        "HAPPY" -> "\uD83D\uDE0A"       // 😊
        "SAD" -> "\uD83D\uDE22"          // 😢
        "ANGRY" -> "\uD83D\uDE20"        // 😠
        "SURPRISED" -> "\uD83D\uDE32"    // 😲
        "SLEEPY" -> "\uD83D\uDE34"       // 😴
        "CURIOUS" -> "\uD83E\uDD14"      // 🤔
        "LOVE" -> "\u2764\uFE0F"         // ❤️
        "DIZZY" -> "\uD83D\uDE35"        // 😵
        "DEAD" -> "\uD83D\uDC80"         // 💀
        "STAR" -> "\u2B50"               // ⭐
        "GROOVE" -> "\uD83D\uDD7A"       // 🕺
        else -> "\uD83E\uDD16"           // 🤖 NEUTRAL
    }
}
```

### 3.3 노티피케이션 관리 전략

```
┌───────────────────────────────────────────────────────────────┐
│                    채널 분리 전략                                │
├─────────────────────┬─────────────────────────────────────────┤
│ npu_agent_channel   │ 기존 Foreground Service (IMPORTANCE_LOW)│
│                     │ ongoing, 사용자 해제 불가                  │
├─────────────────────┼─────────────────────────────────────────┤
│ aibo_chat_channel   │ 사용자 채팅 응답 (IMPORTANCE_DEFAULT)     │
│                     │ 소리+진동, 배너 표시, 자동 해제              │
├─────────────────────┼─────────────────────────────────────────┤
│ aibo_chat_silent    │ 하트비트/센서 트리거 (IMPORTANCE_LOW)      │
│                     │ 무음, 배너 없음, 자동 해제                  │
└─────────────────────┴─────────────────────────────────────────┘
```

**쌓이는 노티피케이션 관리:**

1. `chatNotifCounter % MAX_CHAT_NOTIFICATIONS` → 최대 5개까지만 표시, 오래된 것 자동 대체
2. `NOTIF_GROUP_KEY = "aibo_chat_group"` → 여러 개 쌓이면 그룹으로 묶임
3. `setGroupSummary(true)` → "새 메시지 N개" 요약 표시
4. `clearChatNotifications()` → 앱 복귀 시 모두 제거

### 3.4 AndroidManifest.xml 변경 필요 사항

```xml
<!-- 현재 이미 포함됨 -->
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />

<!-- 추가 필요: Android 13+ 노티피케이션 런타임 권한 -->
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
```

> **주의:** Android 13(API 33)부터 `POST_NOTIFICATIONS` 권한은 런타임에 사용자 승인이 필요합니다. MainActivity에서 `ActivityResultContracts.RequestPermission`으로 요청해야 합니다.

---

## 4. 워치 전달 파이프라인 설계

### 4.1 현재 AiboProtocol 감정 명령 구조

```kotlin
// 현재 AiboProtocol — 감정만 전달 가능
data class EmotionCommand(
    val emotion: String,         // "HAPPY", "SAD" 등
    val trigger: String,         // 감정 변경 사유
    val priority: String = "INTERACTION",
    val gazeX: Float? = null,
    val gazeY: Float? = null
)

// 직렬화: JSON → ByteArray
fun EmotionCommand.toBytes(): ByteArray = JSONObject().apply {
    put("emotion", emotion)
    put("trigger", trigger)
    put("priority", priority)
    gazeX?.let { put("gaze_x", it.toDouble()) }
    gazeY?.let { put("gaze_y", it.toDouble()) }
}.toString().toByteArray(Charsets.UTF_8)
```

**한계:** 텍스트 메시지를 포함할 수 없음. 감정 명령과 메시지를 별개로 전송해야 함.

### 4.2 새 메시지 타입: PATH_CHAT_RESPONSE

```kotlin
// AiboProtocol.kt에 추가할 상수 및 데이터 클래스

object AiboProtocol {
    // ... 기존 상수 ...

    /** 폰 → 워치: 채팅 응답 (텍스트 + 감정 + 시선) */
    const val PATH_CHAT_RESPONSE = "/aibo/chat"

    // ... 기존 데이터 클래스 ...

    /**
     * 채팅 응답을 워치에 전달하기 위한 복합 메시지.
     * 워치는 이 메시지를 수신하여:
     * 1. 로봇눈 감정을 변경하고
     * 2. 알림 아이콘/카운터를 업데이트합니다.
     */
    data class ChatResponseMessage(
        val message: String,
        val emotion: String,
        val emotionIntensity: Float = 0.5f,
        val gazeX: Float? = null,
        val gazeY: Float? = null,
        val timestamp: Long = System.currentTimeMillis()
    )

    // 직렬화
    fun ChatResponseMessage.toBytes(): ByteArray = JSONObject().apply {
        put("message", message)
        put("emotion", emotion)
        put("emotion_intensity", emotionIntensity.toDouble())
        gazeX?.let { put("gaze_x", it.toDouble()) }
        gazeY?.let { put("gaze_y", it.toDouble()) }
        put("timestamp", timestamp)
    }.toString().toByteArray(Charsets.UTF_8)

    // 역직렬화
    fun parseChatResponseMessage(data: ByteArray): ChatResponseMessage? = runCatching {
        val json = JSONObject(String(data, Charsets.UTF_8))
        ChatResponseMessage(
            message = json.getString("message"),
            emotion = json.getString("emotion"),
            emotionIntensity = json.optDouble("emotion_intensity", 0.5).toFloat(),
            gazeX = if (json.has("gaze_x")) json.getDouble("gaze_x").toFloat() else null,
            gazeY = if (json.has("gaze_y")) json.getDouble("gaze_y").toFloat() else null,
            timestamp = json.optLong("timestamp", System.currentTimeMillis())
        )
    }.getOrNull()
}
```

### 4.3 워치 JSON 페이로드

```json
{
  "message": "승진 축하해요! 정말 대단하네요!",
  "emotion": "HAPPY",
  "emotion_intensity": 0.9,
  "gaze_x": 0.0,
  "gaze_y": -0.2,
  "timestamp": 1712345678000
}
```

**워치 수신 시 처리 흐름:**

```
watch_aibo 수신: PATH_CHAT_RESPONSE
  │
  ├─ 1. 감정 변경: Emotion.HAPPY, intensity=0.9
  │     → 로봇눈 표정 즉시 변경
  │     → gazeX/gazeY 있으면 시선도 변경
  │
  ├─ 2. 알림 카운터 증가: unreadCount++
  │     → 눈 옆에 작은 뱃지 아이콘 표시
  │
  └─ 3. 메시지 텍스트 저장 (최근 메시지 버퍼)
        → 사용자가 워치 터치 시 최근 메시지 표시 가능
```

### 4.4 WearableBridge 확장

```kotlin
// WearableBridge.kt에 추가할 메서드

class WearableBridge(private val context: Context) : MessageClient.OnMessageReceivedListener {
    // ... 기존 코드 ...

    // ──────────────────────────────────────────────
    // 채팅 응답 전달 큐 (워치 미연결 시 대기)
    // ──────────────────────────────────────────────

    /** 워치 미연결 시 대기하는 채팅 응답 큐 (최대 10개) */
    private val pendingChatResponses = ArrayDeque<AiboProtocol.ChatResponseMessage>(10)
    private val MAX_PENDING_CHAT = 10

    /**
     * 채팅 응답을 워치로 전달합니다.
     * 워치가 연결되어 있으면 즉시 전송, 미연결이면 큐에 저장합니다.
     *
     * @param chatResponse 전달할 ChatResponse
     * @return 즉시 전송 성공 여부 (큐 저장은 항상 true 반환)
     */
    suspend fun sendChatResponse(chatResponse: ChatResponse): Boolean {
        val msg = AiboProtocol.ChatResponseMessage(
            message = chatResponse.message,
            emotion = chatResponse.emotion,
            emotionIntensity = chatResponse.emotionIntensity,
            gazeX = chatResponse.gazeX,
            gazeY = chatResponse.gazeY
        )
        return sendChatResponseMessage(msg)
    }

    /**
     * ChatResponseMessage를 워치로 전송합니다.
     */
    private suspend fun sendChatResponseMessage(
        msg: AiboProtocol.ChatResponseMessage
    ): Boolean {
        val nodeId = watchNodeId
        if (nodeId == null) {
            // 워치 미연결 → 큐에 저장
            enqueuePendingChat(msg)
            Log.w(TAG, "워치 미연결 — 채팅 응답 큐에 저장 (pending=${pendingChatResponses.size})")
            return false
        }

        return sendMessage(AiboProtocol.PATH_CHAT_RESPONSE, msg.toBytes()).also { success ->
            if (!success) {
                enqueuePendingChat(msg)
                Log.w(TAG, "채팅 응답 전송 실패 — 큐에 저장")
            }
        }
    }

    /**
     * 큐에 채팅 응답을 저장합니다. 최대 MAX_PENDING_CHAT 개까지 유지.
     */
    private fun enqueuePendingChat(msg: AiboProtocol.ChatResponseMessage) {
        if (pendingChatResponses.size >= MAX_PENDING_CHAT) {
            val removed = pendingChatResponses.removeFirst()
            Log.d(TAG, "큐 초과 — 가장 오래된 메시지 제거: ${removed.message.take(30)}")
        }
        pendingChatResponses.addLast(msg)
    }

    /**
     * 워치 재연결 시 대기 큐의 채팅 응답을 모두 전송합니다.
     * searchForWatchNode()에서 CONNECTED 상태 전환 시 호출됩니다.
     */
    private suspend fun flushPendingChatResponses() {
        if (pendingChatResponses.isEmpty()) return

        Log.i(TAG, "대기 큐 플러시: ${pendingChatResponses.size}개 채팅 응답 전송")
        val queue = pendingChatResponses.toList()
        pendingChatResponses.clear()

        for (msg in queue) {
            val success = sendMessage(AiboProtocol.PATH_CHAT_RESPONSE, msg.toBytes())
            if (!success) {
                Log.w(TAG, "큐 플러시 중 전송 실패 — 재큐잉")
                pendingChatResponses.addLast(msg)
                break  // 연결 끊김 가능성 → 나머지 보존
            }
            // 워치 측 수신 처리 시간 확보
            delay(100)
        }
    }

    // 기존 searchForWatchNode()의 CONNECTED 전환 부분 수정:
    // watchNodeId = node.id
    // _connectionState.value = ConnectionState.CONNECTED
    // flushPendingChatResponses()  // ← 추가
}
```

### 4.5 워치 미연결 시 대기열(큐) 처리

```
워치 연결 상태 전이도:

DISCONNECTED ──search──→ SEARCHING ──found──→ CONNECTED
     ▲                                            │
     │                                            │
     └──────────── status_disconnected ←──────────┘

큐 처리 흐름:

[DISCONNECTED 상태에서 채팅 응답 도착]
  │
  ├─ pendingChatResponses.addLast(msg)
  │  (최대 10개, FIFO 방식으로 오래된 것 제거)
  │
  └─ return false (전송 실패, 하지만 큐에 저장됨)

[CONNECTED 상태 전환 시]
  │
  └─ flushPendingChatResponses()
     │
     ├─ 큐의 모든 메시지 순차 전송 (100ms 간격)
     ├─ 전송 실패 시 나머지 메시지 보존
     └─ 성공 시 큐 비움
```

---

## 5. 채팅 전용 시스템 프롬프트 설계

### 5.1 채팅 전용 프롬프트 (도구 호출 없음)

```kotlin
// chat/ChatPromptBuilder.kt
package com.example.npuagent.chat

import com.example.npuagent.memory.MemoryManager
import com.example.npuagent.wearable.SensorContextProvider

object ChatPromptBuilder {

    /**
     * 채팅 전용(2-A 파이프라인) 시스템 프롬프트를 생성합니다.
     * 도구 호출 지시 없이, 순수 대화 + 감정 표현에 집중합니다.
     *
     * @param memory 메모리 매니저 (정체성, 사용자 프로파일)
     * @param sensorProvider 센서 컨텍스트 (워치 상태)
     * @param isHeartbeat 하트비트 모드 여부
     */
    fun buildSystemPrompt(
        memory: MemoryManager,
        sensorProvider: SensorContextProvider?,
        isHeartbeat: Boolean = false
    ): String = buildString {
        // 정체성 및 사용자 프로파일 (CoreMemory에서)
        append(memory.buildSystemPrompt())
        appendLine()

        // 채팅 전용 응답 규칙
        appendLine("## 응답 규칙")
        appendLine("당신의 응답은 반드시 아래 JSON 형식으로만 출력하세요.")
        appendLine("다른 텍스트를 추가하지 마세요. JSON만 출력합니다.")
        appendLine()
        appendLine("```json")
        appendLine("""{"message": "응답 텍스트", "emotion": "감정", "emotion_intensity": 0.5}""")
        appendLine("```")
        appendLine()

        // 감정 가이드
        appendLine("## 감정 선택 가이드")
        appendLine("사용 가능한 감정: NEUTRAL, HAPPY, ANGRY, SAD, SURPRISED, SLEEPY, CURIOUS, LOVE, DIZZY, DEAD, STAR, GROOVE")
        appendLine()
        appendLine("- 좋은 소식, 칭찬, 축하 → HAPPY (0.6~1.0)")
        appendLine("- 슬픈 소식, 위로가 필요한 상황 → SAD (0.4~0.9)")
        appendLine("- 놀라운 정보, 예상 못한 것 → SURPRISED (0.5~1.0)")
        appendLine("- 질문, 새로운 주제, 궁금함 → CURIOUS (0.4~0.8)")
        appendLine("- 감사, 다정한 표현, 애정 → LOVE (0.5~1.0)")
        appendLine("- 늦은 시간, 피곤한 대화 → SLEEPY (0.3~0.8)")
        appendLine("- 부당한 상황에 공감 → ANGRY (0.3~0.7)")
        appendLine("- 특별한 성취, 축하 → STAR (0.7~1.0)")
        appendLine("- 활기찬 대화, 운동 → GROOVE (0.5~0.9)")
        appendLine("- 일반적인 대화 → NEUTRAL (0.3~0.5)")
        appendLine()
        appendLine("emotion_intensity는 감정의 강도입니다. 0.0(약함)~1.0(강함).")
        appendLine()

        // 성격 지침
        appendLine("## 대화 스타일")
        appendLine("- 짧고 친근하게 답하세요 (1~3문장)")
        appendLine("- 한국어로 답하세요")
        appendLine("- 사용자의 감정에 공감하세요")
        appendLine("- 이모지를 적절히 사용하세요")
        appendLine()

        // 워치 센서 컨텍스트
        val sensorCtx = sensorProvider?.getSensorContext() ?: ""
        if (sensorCtx.isNotBlank()) {
            appendLine("## 현재 워치 상태")
            appendLine(sensorCtx)
            appendLine("(워치 상태를 참고하여 대화에 자연스럽게 반영하세요)")
            appendLine()
        }

        // 하트비트 모드 지침
        if (isHeartbeat) {
            appendLine("## 하트비트 모드")
            appendLine("지금은 자율 점검 시간입니다.")
            appendLine("워치 상태나 시간대에 맞는 짧은 인사/안부를 건네세요.")
            appendLine("특별한 일이 없으면 message를 빈 문자열(\"\")로 설정하세요.")
            appendLine()
        }
    }

    /**
     * ChatML 형식의 전체 프롬프트를 빌드합니다.
     */
    fun buildFullPrompt(
        systemPrompt: String,
        userMessage: String? = null,
        contextBlock: String = "",
        isHeartbeat: Boolean = false
    ): String = buildString {
        // 시스템 프롬프트
        appendLine("<|im_start|>system")
        appendLine(systemPrompt)
        if (contextBlock.isNotBlank()) {
            appendLine(contextBlock)
        }
        appendLine("<|im_end|>")

        // 사용자 메시지 또는 하트비트 프롬프트
        if (userMessage != null) {
            appendLine("<|im_start|>user")
            appendLine(userMessage)
            appendLine("<|im_end|>")
        } else if (isHeartbeat) {
            appendLine("<|im_start|>user")
            appendLine("(하트비트 점검: 인사를 건네거나, 할 말이 없으면 message를 빈 문자열로 설정하세요)")
            appendLine("<|im_end|>")
        }

        // 어시스턴트 턴 시작
        append("<|im_start|>assistant")
    }
}
```

### 5.2 Qwen 모델 특성에 맞는 최적화

Qwen 2.5 3B 모델의 특성과 최적화 포인트:

```
[Qwen 2.5 3B 특성]
- ChatML 형식 네이티브 지원 (<|im_start|>, <|im_end|>)
- JSON 구조화 출력에 GBNF 문법 적용 가능 (llama.cpp 기반)
- 한국어 성능: 기본 수준 (프롬프트에 한국어 예시 포함 필수)
- 컨텍스트 윈도우: 제한적 (n_ctx=4096 기본, 실제 ~2000 토큰 프롬프트 예산)
- temperature=0.1 → 도구 호출에 적합하나, 대화에는 0.6~0.8이 자연스러움

[최적화 전략]
1. 프롬프트 길이 최소화: 채팅 전용은 도구 정의 제거 → ~1000토큰 절약
2. 예시 포함: JSON 응답 예시 1~2개를 프롬프트에 포함
3. temperature 조정: GenerateConfig.CHAT_RESPONSE 별도 프리셋 사용
4. GBNF 문법 강제: JSON 포맷 이탈 방지
5. maxTokens 축소: 채팅 응답은 256 토큰이면 충분
```

**새 GenerateConfig 프리셋:**

```kotlin
// GenerateConfig.kt에 추가
companion object {
    // ... 기존 프리셋 ...

    /** 2-A 채팅 파이프라인 전용 (구조화 JSON + 자연스러운 대화) */
    val CHAT_RESPONSE = GenerateConfig(
        maxTokens = 256,        // 짧은 응답 (1~3문장 + JSON 오버헤드)
        temperature = 0.6f,     // 도구 호출(0.1)보다 높고, 순수 대화(0.8)보다 낮음
        topK = 30,              // 어휘 다양성 확보
        topP = 0.9f,
        seed = 42
    )
}
```

### 5.3 메모리/센서 컨텍스트 통합 방법

```
프롬프트 구성 (2-A 파이프라인):

┌─────────────────────────────────────────┐
│ <|im_start|>system                      │
│ ┌─────────────────────────────────────┐ │
│ │ CoreMemory.toPromptBlock()          │ │  ~300 토큰
│ │ - 정체성 (IDENTITY.md)               │ │
│ │ - 사용자 프로파일 (USER_PROFILE.md)    │ │
│ │ - 현재 할 일 (TASK_QUEUE.json)       │ │
│ └─────────────────────────────────────┘ │
│ ┌─────────────────────────────────────┐ │
│ │ 응답 규칙 + 감정 가이드               │ │  ~200 토큰
│ └─────────────────────────────────────┘ │
│ ┌─────────────────────────────────────┐ │
│ │ 센서 컨텍스트 (선택적)                │ │  ~30 토큰
│ │ "[워치] 걷는 중, 심박수 보통(78bpm)"  │ │
│ └─────────────────────────────────────┘ │
│ <|im_end|>                              │
│                                         │
│ <|im_start|>system                      │
│ ┌─────────────────────────────────────┐ │
│ │ EpisodicMemory 최근 활동 (최대 5개)   │ │  ~150 토큰
│ │ - [14:30][chat][user] 오늘 날씨...    │ │
│ │ - [14:30][chat][assistant] 오늘...    │ │
│ └─────────────────────────────────────┘ │
│ <|im_end|>                              │
│                                         │
│ <|im_start|>user                        │
│ 승진했어!                                │  ~10 토큰
│ <|im_end|>                              │
│                                         │
│ <|im_start|>assistant                   │
│ (LLM이 여기서부터 생성)                   │
└─────────────────────────────────────────┘

총 프롬프트: ~700 토큰 (현재 AgenticLoop의 ~1500 토큰 대비 절반)
```

---

## 6. 채팅 루프 설계 (AgenticLoop 대체)

### 6.1 현재 AgenticLoop의 문제점 (채팅 관점)

```
현재 AgenticLoop (채팅에 불필요한 오버헤드):

1. ACTION_GRAMMAR: 13개 도구 + NO_ACTION → 도구 선택 추론
   └─ 채팅에서는 도구 불필요
2. LLM 추론 #1: 도구 호출 or NO_ACTION
3. (도구 실행 시) REPORT_GRAMMAR: notify_user 강제
4. LLM 추론 #2: 결과 정리 → notify_user

최선의 경우: 2회 LLM 추론 (Action + Report)
최악의 경우: 5~10회 추론 (파싱 에러 재시도 포함)
```

### 6.2 새 ChatLoop: 단일 추론 파이프라인

```kotlin
// chat/ChatLoop.kt
package com.example.npuagent.chat

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.engine.GenerateConfig
import com.example.npuagent.engine.LlmEngine
import com.example.npuagent.memory.MemoryManager
import com.example.npuagent.notification.ChatNotificationManager
import com.example.npuagent.wearable.SensorContextProvider
import com.example.npuagent.wearable.WearableBridge
import kotlinx.coroutines.withTimeout

/**
 * 2-A 채팅 파이프라인: 단일 추론 → 구조화 JSON → 파싱 → 배포.
 *
 * AgenticLoop와 달리 도구 호출이 없으며, GBNF 문법으로 JSON 포맷을 강제합니다.
 * 단 1회의 LLM 추론으로 텍스트 응답 + 감정 정보를 동시에 생성합니다.
 *
 * 흐름: 사용자 메시지 → 프롬프트 빌드 → LLM 추론(GBNF) → JSON 파싱
 *       → ChatResponse → [인앱 UI, 시스템 노티, 워치] 동시 배포
 */
class ChatLoop(
    private val engine: LlmEngine,
    private val memory: MemoryManager,
    private val wearableBridge: WearableBridge?,
    private val notificationManager: ChatNotificationManager?,
    private val chatConfig: GenerateConfig = GenerateConfig.CHAT_RESPONSE,
    private val timeoutMs: Long = 60_000L,  // 1분 타임아웃 (에이전트의 15분보다 훨씬 짧음)
    private val onChatMessage: ((role: String, content: String) -> Unit)? = null,
    private val onStatus: ((String) -> Unit)? = null,
    private val sensorContextProvider: SensorContextProvider? = null
) {
    companion object {
        private const val TAG = "ChatLoop"
        private const val MAX_RETRIES = 2
        private const val MAX_PROMPT_CHARS = 4000  // 채팅은 프롬프트 작아도 됨
    }

    data class ChatResult(
        val response: ChatResponse?,
        val success: Boolean,
        val durationMs: Long,
        val retries: Int = 0
    )

    /**
     * 사용자 메시지에 대한 채팅 응답을 생성하고 배포합니다.
     *
     * @param userMessage 사용자 입력 (null이면 하트비트)
     * @param isHeartbeat 하트비트 모드
     * @param silent 노티피케이션 무음 여부
     * @return ChatResult
     */
    suspend fun run(
        userMessage: String? = null,
        isHeartbeat: Boolean = false,
        silent: Boolean = false
    ): ChatResult = try {
        withTimeout(timeoutMs) {
            val startTime = System.currentTimeMillis()
            Log.i(TAG, "run() userMessage=${userMessage?.take(50)}, isHeartbeat=$isHeartbeat")

            // 1. 프롬프트 빌드
            onStatus?.invoke("🤔 응답 생성 중...")
            val systemPrompt = ChatPromptBuilder.buildSystemPrompt(
                memory, sensorContextProvider, isHeartbeat
            )
            val contextBlock = memory.buildContextBlock(maxEntries = 5)
            val fullPrompt = ChatPromptBuilder.buildFullPrompt(
                systemPrompt = systemPrompt,
                userMessage = userMessage,
                contextBlock = contextBlock,
                isHeartbeat = isHeartbeat
            )

            // 프롬프트 길이 검증
            if (fullPrompt.length > MAX_PROMPT_CHARS) {
                Log.w(TAG, "프롬프트 초과: ${fullPrompt.length} chars > $MAX_PROMPT_CHARS")
                // 컨텍스트 블록 축소하여 재빌드
                val reducedPrompt = ChatPromptBuilder.buildFullPrompt(
                    systemPrompt = systemPrompt,
                    userMessage = userMessage,
                    contextBlock = "",  // 컨텍스트 제거
                    isHeartbeat = isHeartbeat
                )
                return@withTimeout generateAndDispatch(
                    reducedPrompt, startTime, isHeartbeat, silent
                )
            }

            generateAndDispatch(fullPrompt, startTime, isHeartbeat, silent)
        }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        Log.e(TAG, "ChatLoop 타임아웃: ${timeoutMs}ms")
        onStatus?.invoke("⚠️ 응답 시간 초과")
        ChatResult(null, success = false, durationMs = timeoutMs)
    }

    /**
     * LLM 추론 → 파싱 → 배포를 수행합니다.
     * 파싱 실패 시 MAX_RETRIES까지 재시도합니다.
     */
    private suspend fun generateAndDispatch(
        prompt: String,
        startTime: Long,
        isHeartbeat: Boolean,
        silent: Boolean
    ): ChatResult {
        var retries = 0
        var lastError: String? = null

        while (retries <= MAX_RETRIES) {
            // 2. LLM 추론 (GBNF 문법 적용)
            val llmStartTime = System.currentTimeMillis()
            val grammar = ChatGrammar.CHAT_RESPONSE_GRAMMAR.trim()
            val llmOutput = engine.generate(prompt, chatConfig, grammar)
            val llmDuration = System.currentTimeMillis() - llmStartTime
            Log.i(TAG, "LLM 추론 완료: ${llmOutput.length}chars, ${llmDuration}ms")
            Log.d(TAG, "LLM 출력: ${llmOutput.take(300)}")

            // 빈 응답 체크
            if (llmOutput.isBlank() || llmOutput.startsWith("[오류")) {
                Log.e(TAG, "LLM 응답 실패: $llmOutput")
                onStatus?.invoke("❌ 응답 생성 실패")
                return ChatResult(
                    null, success = false,
                    durationMs = System.currentTimeMillis() - startTime
                )
            }

            // 3. JSON 파싱
            val chatResponse = ChatResponseParser.parse(llmOutput)
            if (chatResponse == null) {
                retries++
                lastError = "JSON 파싱 실패"
                Log.w(TAG, "파싱 실패 (retry $retries/$MAX_RETRIES)")
                continue
            }

            // 하트비트 모드에서 빈 메시지 = 할 말 없음
            if (isHeartbeat && chatResponse.message.isBlank()) {
                Log.i(TAG, "하트비트: 할 말 없음 → 스킵")
                return ChatResult(
                    chatResponse, success = true,
                    durationMs = System.currentTimeMillis() - startTime
                )
            }

            // 4. 배포 (인앱 UI, 노티피케이션, 워치)
            dispatch(chatResponse, isHeartbeat, silent)

            // 5. 메모리 기록
            if (!isHeartbeat) {
                memory.onChatMessage("assistant", chatResponse.message)
            } else {
                memory.onHeartbeatResult("chat_heartbeat", chatResponse.message.take(200))
            }

            val totalDuration = System.currentTimeMillis() - startTime
            Log.i(TAG, "ChatLoop 완료: ${totalDuration}ms, emotion=${chatResponse.emotion}")
            onStatus?.invoke("✅ 응답 완료 (${totalDuration}ms)")

            return ChatResult(
                chatResponse, success = true,
                durationMs = totalDuration, retries = retries
            )
        }

        // 모든 재시도 실패
        Log.e(TAG, "모든 재시도 실패: $lastError")
        onStatus?.invoke("❌ 응답 생성 실패 ($lastError)")
        return ChatResult(
            null, success = false,
            durationMs = System.currentTimeMillis() - startTime,
            retries = retries
        )
    }

    /**
     * ChatResponse를 3개 채널로 동시 배포합니다.
     */
    private suspend fun dispatch(
        response: ChatResponse,
        isHeartbeat: Boolean,
        silent: Boolean
    ) {
        Log.i(TAG, "dispatch: message=${response.message.take(50)}, " +
                "emotion=${response.emotion}, silent=$silent")

        // (a) 인앱 채팅 UI
        onChatMessage?.invoke("assistant", response.message)

        // (b) 안드로이드 시스템 노티피케이션 (앱이 백그라운드일 때)
        notificationManager?.showChatNotification(
            response,
            silent = silent || isHeartbeat
        )

        // (c) 워치 전달 (감정 + 메시지)
        wearableBridge?.let { bridge ->
            bridge.sendChatResponse(response)
        }
    }
}
```

### 6.3 현재 AgenticLoop vs 새 ChatLoop 비교

```
┌────────────────────┬─────────────────────┬─────────────────────┐
│                    │ AgenticLoop (현재)   │ ChatLoop (새 설계)   │
├────────────────────┼─────────────────────┼─────────────────────┤
│ 추론 횟수           │ 최소 2회 (ACTION     │ 1회 (단일 추론)      │
│                    │ + REPORT)           │                     │
├────────────────────┼─────────────────────┼─────────────────────┤
│ 예상 응답 시간      │ 5~15초               │ 2~5초               │
├────────────────────┼─────────────────────┼─────────────────────┤
│ 도구 호출           │ 13개 도구 지원        │ 없음 (순수 대화)     │
├────────────────────┼─────────────────────┼─────────────────────┤
│ GBNF 문법          │ ACTION/REPORT        │ CHAT_RESPONSE       │
│                    │ 2단계 문법            │ 단일 JSON 문법       │
├────────────────────┼─────────────────────┼─────────────────────┤
│ 감정 반환           │ watch_emotion 도구   │ JSON 필드 내장       │
│                    │ (별도 추론 필요)      │ (추론 내 통합)        │
├────────────────────┼─────────────────────┼─────────────────────┤
│ 프롬프트 크기       │ ~1500 토큰           │ ~700 토큰            │
│                    │ (도구 정의 포함)      │ (도구 정의 제거)      │
├────────────────────┼─────────────────────┼─────────────────────┤
│ 노티피케이션        │ 인앱 UI만            │ 인앱 + 시스템 노티   │
├────────────────────┼─────────────────────┼─────────────────────┤
│ 워치 전달           │ 감정만 (별도 도구)    │ 메시지+감정+시선     │
│                    │                     │ 통합 전달             │
├────────────────────┼─────────────────────┼─────────────────────┤
│ GenerateConfig      │ AGENT               │ CHAT_RESPONSE       │
│                    │ (temp=0.1)          │ (temp=0.6)          │
├────────────────────┼─────────────────────┼─────────────────────┤
│ 타임아웃            │ 15분                 │ 1분                 │
├────────────────────┼─────────────────────┼─────────────────────┤
│ maxTokens          │ 1024                 │ 256                 │
└────────────────────┴─────────────────────┴─────────────────────┘
```

### 6.4 AgentController 통합

```kotlin
// AgentController.kt에 ChatLoop 통합

class AgentController(private val context: Context) {
    // ... 기존 필드 ...

    // 새로 추가
    private lateinit var chatLoop: ChatLoop
    private lateinit var chatNotificationManager: ChatNotificationManager

    suspend fun initialize(modelPath: String, config: ModelConfig = modelConfig) {
        // ... 기존 초기화 로직 ...

        // 채팅 노티피케이션 매니저 초기화
        chatNotificationManager = ChatNotificationManager(context)
        chatNotificationManager.createChannels()

        // ChatLoop 초기화
        chatLoop = ChatLoop(
            engine = engine,
            memory = memory,
            wearableBridge = wearableBridge,
            notificationManager = chatNotificationManager,
            timeoutMs = 60_000L,
            onChatMessage = { role, msg -> addChatMessage(role, msg) },
            onStatus = { status -> addChatMessage("status", status) },
            sensorContextProvider = sensorProvider
        )

        // ... 기존 agenticLoop 초기화 유지 (도구 호출 필요 시 사용) ...
    }

    /**
     * Context 판별기가 "채팅만으로 충분"으로 판단한 경우 호출됩니다.
     * AgenticLoop 대신 ChatLoop를 사용합니다.
     */
    private suspend fun handleChatOnly(message: String) {
        Log.d(TAG, "handleChatOnly() called")
        setState(AgentState.THINKING)
        addChatMessage("user", message)
        memory.onChatMessage("user", message)

        try {
            val result = chatLoop.run(userMessage = message)
            if (!result.success) {
                // ChatLoop 실패 시 AgenticLoop로 폴백
                Log.w(TAG, "ChatLoop 실패 → AgenticLoop 폴백")
                val agentResult = agenticLoop.run(userMessage = message)
                if (agentResult.response.isNotBlank() && agentResult.toolCallsMade == 0) {
                    addChatMessage("assistant", agentResult.response)
                }
            }
        } catch (e: Exception) {
            addChatMessage("system", "⚠️ 오류: ${e.message}")
            Log.e(TAG, "Chat error", e)
        }
        setState(AgentState.IDLE)
    }

    /**
     * 하트비트에서 ChatLoop 사용 (도구 없이 인사만)
     */
    private suspend fun handleChatHeartbeat() {
        Log.d(TAG, "handleChatHeartbeat() called")
        setState(AgentState.HEARTBEAT)
        try {
            val result = chatLoop.run(isHeartbeat = true, silent = true)
            if (result.success && result.response != null &&
                result.response.message.isNotBlank()) {
                addChatMessage("system",
                    "🤖 [자율] ${result.response.message}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Chat heartbeat error", e)
        }
        setState(AgentState.IDLE)
    }
}
```

### 6.5 에러 핸들링

```
에러 시나리오 및 처리:

1. LLM 빈 응답 (컨텍스트 윈도우 초과)
   → 즉시 실패 반환, 프롬프트 축소 후 재시도하지 않음
   → 사용자에게 "응답 생성 실패" 상태 메시지

2. JSON 파싱 실패 (GBNF 문법 불완전 매칭)
   → ChatResponseParser.fallbackParse() 적용
   → 원본 텍스트를 message로, NEUTRAL/0.5로 감정 기본값
   → 최대 2회 재시도 후 폴백 결과 사용

3. 타임아웃 (1분 초과)
   → withTimeout 예외 포착
   → "응답 시간 초과" 상태 메시지

4. ChatLoop 전체 실패
   → AgenticLoop로 폴백 (기존 도구 기반 파이프라인)
   → 안정성 보장

5. 워치 전송 실패
   → 큐에 저장 (비차단, UI/노티에는 영향 없음)
   → 재연결 시 자동 플러시

6. 노티피케이션 권한 없음
   → SecurityException 포착 후 무시
   → 인앱 UI에는 정상 표시
```

---

## 7. 입력 소스별 채팅 시나리오

### 7.1 사용자 직접 채팅

```
[시나리오] 사용자: "오늘 날씨 어때?"

[프롬프트 구성]
<|im_start|>system
너는 AIBO이다. Galaxy S25 Ultra의 NPU에서 구동되는 자율 AI 반려 에이전트이다.
...
## 응답 규칙
당신의 응답은 반드시 아래 JSON 형식으로만 출력하세요.
...
<|im_end|>
<|im_start|>user
오늘 날씨 어때?
<|im_end|>
<|im_start|>assistant

[LLM 출력 (GBNF 강제)]
{"message": "날씨 정보는 직접 확인이 어렵지만, 창문 밖을 한번 봐주세요! 제가 워치에서 같이 기다릴게요 🌤️", "emotion": "CURIOUS", "emotion_intensity": 0.6}

[배포]
- 인앱 UI: ChatBubble(role="assistant", content="날씨 정보는...")
- 노티피케이션: 🤔 AIBO / "날씨 정보는 직접 확인이 어렵지만..."
- 워치: emotion=CURIOUS(0.6) + 메시지 카운터 +1
```

### 7.2 센서 트리거 채팅

```
[시나리오] 심박수 급등 (80bpm → 130bpm)

[트리거 흐름]
WearableBridge.handleSensorData()
  → AiboLifeEngine.onSensorUpdate() → 규칙 기반 SURPRISED 감정 즉시 전송
  → (별도) ChatLoop.run(isHeartbeat=false, sensorTrigger=true)

[프롬프트 구성]
<|im_start|>system
...
## 현재 워치 상태
[워치] 걷는 중, 심박수 매우 높음(130bpm), 배터리 85%
<|im_end|>
<|im_start|>user
(센서 트리거: 심박수가 80bpm에서 130bpm으로 급등했습니다)
<|im_end|>
<|im_start|>assistant

[LLM 출력]
{"message": "심박수가 갑자기 많이 올랐네요! 운동 중이시라면 화이팅! 💪 무리하지 마세요!", "emotion": "SURPRISED", "emotion_intensity": 0.8, "gaze": {"x": 0.0, "y": -0.3}}

[배포]
- 인앱 UI: ChatBubble(role="assistant", content="심박수가 갑자기...")
- 노티피케이션: 😲 AIBO / "심박수가 갑자기 많이 올랐네요..."
- 워치: emotion=SURPRISED(0.8), gaze=(0.0, -0.3) + 메시지 카운터 +1
```

### 7.3 하트비트 채팅

```
[시나리오] 아침 7시, 3분 유휴 후 하트비트

[트리거 흐름]
AgentController.startEventLoop()
  → withTimeoutOrNull(180_000) → null (3분 유휴)
  → handleChatHeartbeat()

[프롬프트 구성]
<|im_start|>system
...
## 현재 워치 상태
[워치] 정지 상태, 심박수 보통(72bpm), 배터리 95%(충전 중)
## 하트비트 모드
지금은 자율 점검 시간입니다.
워치 상태나 시간대에 맞는 짧은 인사/안부를 건네세요.
<|im_end|>
<|im_start|>user
(하트비트 점검: 인사를 건네거나, 할 말이 없으면 message를 빈 문자열로 설정하세요)
<|im_end|>
<|im_start|>assistant

[LLM 출력]
{"message": "좋은 아침이에요! ☀️ 오늘도 좋은 하루 보내세요!", "emotion": "HAPPY", "emotion_intensity": 0.7}

[배포]
- 인앱 UI: ChatBubble(role="system", content="🤖 [자율] 좋은 아침이에요!...")
- 노티피케이션: 😊 AIBO / "좋은 아침이에요!" (무음 채널)
- 워치: emotion=HAPPY(0.7) + 메시지 카운터 +1
```

### 7.4 워치 인터랙션 → 채팅

```
[시나리오] 사용자가 워치 화면을 더블탭

[트리거 흐름]
WearableBridge.onInteractionEvent
  → AiboLifeEngine.onInteractionEvent() → 규칙 기반 LOVE 감정 즉시 전송
  → EventBus.tryEmit(AgentEvent.WatchInteraction(event))
  → AgentController: handleWatchInteractionChat()

[프롬프트 구성]
<|im_start|>system
...
<|im_end|>
<|im_start|>user
(워치 인터랙션: 사용자가 워치를 더블탭했습니다 - 애정 표현)
<|im_end|>
<|im_start|>assistant

[LLM 출력]
{"message": "헤헤, 저도 좋아요! 😊❤️", "emotion": "LOVE", "emotion_intensity": 0.9}

[배포]
- 인앱 UI: ChatBubble(role="assistant", content="헤헤, 저도 좋아요!...")
- 노티피케이션: ❤️ AIBO / "헤헤, 저도 좋아요!" (무음)
- 워치: emotion=LOVE(0.9) + 메시지 카운터 +1
```

---

## 8. 구현 영향 분석

### 8.1 새로 생성할 파일 목록

| 파일 경로 | 설명 | 예상 줄 수 |
|-----------|------|-----------|
| `chat/ChatResponse.kt` | 채팅 응답 데이터 클래스 | ~60 |
| `chat/ChatResponseParser.kt` | JSON → ChatResponse 파서 | ~80 |
| `chat/ChatGrammar.kt` | GBNF 문법 상수 정의 | ~30 |
| `chat/ChatPromptBuilder.kt` | 채팅 전용 프롬프트 빌더 | ~120 |
| `chat/ChatLoop.kt` | 단일 추론 채팅 루프 | ~200 |
| `notification/ChatNotificationManager.kt` | 시스템 노티피케이션 관리자 | ~150 |

**새 패키지 구조:**
```
com.example.npuagent/
├── agent/       (기존 — 변경 최소화)
├── chat/        (신규 — 2-A 파이프라인 전체)
│   ├── ChatResponse.kt
│   ├── ChatResponseParser.kt
│   ├── ChatGrammar.kt
│   ├── ChatPromptBuilder.kt
│   └── ChatLoop.kt
├── notification/ (신규)
│   └── ChatNotificationManager.kt
├── engine/      (기존 — 프리셋 추가)
├── memory/      (기존 — 변경 없음)
├── wearable/    (기존 — 확장)
└── ui/          (기존 — 변경 최소)
```

### 8.2 수정할 파일 목록과 변경 규모

| 파일 | 변경 사항 | 규모 |
|------|----------|------|
| **`engine/GenerateConfig.kt`** | `CHAT_RESPONSE` 프리셋 추가 | 소 (~10줄) |
| **`wearable/AiboProtocol.kt`** | `PATH_CHAT_RESPONSE`, `ChatResponseMessage`, 직렬화/역직렬화 추가 | 중 (~40줄) |
| **`wearable/WearableBridge.kt`** | `sendChatResponse()`, 대기열 큐, `flushPendingChatResponses()` 추가 | 중 (~60줄) |
| **`agent/AgentController.kt`** | `ChatLoop`/`ChatNotificationManager` 초기화, `handleChatOnly()`, `handleChatHeartbeat()` 추가 | 중 (~50줄) |
| **`agent/EventBus.kt`** | `SensorTriggerChat` 이벤트 타입 추가 (선택적) | 소 (~5줄) |
| **`AndroidManifest.xml`** | `POST_NOTIFICATIONS` 권한 추가 | 소 (~1줄) |

### 8.3 AiboProtocol 확장 필요 사항

```kotlin
// AiboProtocol.kt에 추가할 전체 목록

// 1. 새 경로 상수
const val PATH_CHAT_RESPONSE = "/aibo/chat"

// 2. 새 데이터 클래스
data class ChatResponseMessage(
    val message: String,
    val emotion: String,
    val emotionIntensity: Float = 0.5f,
    val gazeX: Float? = null,
    val gazeY: Float? = null,
    val timestamp: Long = System.currentTimeMillis()
)

// 3. 직렬화 확장 함수
fun ChatResponseMessage.toBytes(): ByteArray

// 4. 역직렬화 함수
fun parseChatResponseMessage(data: ByteArray): ChatResponseMessage?
```

**워치(watch_aibo) 측 필요 변경:**
- `AiboProtocol.kt` 동기화 (동일 데이터 클래스 추가)
- `WearableListenerService`에 `PATH_CHAT_RESPONSE` 수신 핸들러 추가
- 메시지 수신 시 감정 변경 + 알림 카운터 업데이트 로직

### 8.4 구현 우선순위 (권장 순서)

```
Phase 1: 핵심 파이프라인 (Day 1)
  ├─ ChatResponse.kt
  ├─ ChatResponseParser.kt
  ├─ ChatGrammar.kt
  ├─ ChatPromptBuilder.kt
  └─ ChatLoop.kt

Phase 2: 노티피케이션 (Day 1~2)
  ├─ ChatNotificationManager.kt
  ├─ AndroidManifest.xml 수정
  └─ AgentController 통합

Phase 3: 워치 전달 (Day 2)
  ├─ AiboProtocol 확장
  ├─ WearableBridge 확장
  └─ watch_aibo 측 수신 핸들러

Phase 4: 통합 테스트 (Day 2~3)
  ├─ 사용자 직접 채팅 시나리오
  ├─ 하트비트 시나리오
  ├─ 센서 트리거 시나리오
  └─ 워치 미연결/재연결 큐 테스트
```

### 8.5 위험 요소 및 대응 방안

| 위험 | 가능성 | 대응 방안 |
|------|--------|----------|
| GBNF 문법이 Qwen 3B에서 완벽히 작동하지 않을 수 있음 | 중 | fallbackParse()로 원본 텍스트 폴백 + AgenticLoop 폴백 이중 안전장치 |
| 감정 선택이 부적절할 수 있음 (3B 모델 한계) | 높음 | 프롬프트에 명시적 예시 포함, 부적절한 감정은 클라이언트에서 NEUTRAL로 대체 |
| 노티피케이션 권한 거부 | 중 | 인앱 UI는 항상 작동, 노티는 선택적 기능으로 처리 |
| 워치 메시지 크기 제한 (Wearable Data Layer ~100KB) | 낮음 | ChatResponseMessage는 최대 수백 바이트, 충분히 범위 내 |
| 프롬프트 토큰 초과 (n_ctx 부족) | 중 | MAX_PROMPT_CHARS 제한 + 컨텍스트 블록 동적 축소 |

---

## 부록: 아키텍처 다이어그램

```
                    2-A 채팅 파이프라인 전체 아키텍처
                    ================================

 [입력 소스]                  [처리]                    [출력]
 ──────────                 ──────                   ──────

 사용자 직접 채팅 ──┐
                    │
 센서 트리거 ───────┼──→ Context 판별기 ──→ "채팅만으로 충분"
                    │         │
 하트비트 (3분) ────┤         │ "도구/샌드박스 필요"
                    │         │      │
 워치 인터랙션 ─────┘         │      └──→ AgenticLoop (기존)
                              │
                              ▼
                    ┌──────────────────┐
                    │   ChatLoop       │
                    │                  │
                    │ 1. 프롬프트 빌드   │
                    │    - CoreMemory  │
                    │    - 센서 컨텍스트 │
                    │    - 감정 가이드   │
                    │                  │
                    │ 2. LLM 추론      │
                    │    (GBNF 강제)    │
                    │    temp=0.6      │
                    │    maxTokens=256 │
                    │                  │
                    │ 3. JSON 파싱      │
                    │    → ChatResponse│
                    └────────┬─────────┘
                             │
                    ┌────────┼────────┐
                    │        │        │
                    ▼        ▼        ▼
              ┌──────┐ ┌────────┐ ┌──────────┐
              │인앱 UI│ │시스템   │ │워치 전달   │
              │      │ │노티     │ │          │
              │Compose│ │Manager │ │Wearable  │
              │State  │ │        │ │Bridge    │
              │Flow   │ │채널분리 │ │          │
              │      │ │그룹핑   │ │큐 관리    │
              │      │ │배너    │ │자동 플러시 │
              └──────┘ └────────┘ └──────────┘
                                       │
                                       ▼
                                 ┌──────────┐
                                 │ 워치(AIBO)│
                                 │          │
                                 │ 감정 변경  │
                                 │ 시선 변경  │
                                 │ 알림 뱃지  │
                                 └──────────┘
```
