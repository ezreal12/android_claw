# qwen-sandbox-agent x watch_aibo 연동 스펙 문서

> 작성일: 2026-04-08
> 대상: qwen-sandbox-agent (Galaxy S25 Ultra) + watch_aibo (TicWatch Pro 5 Enduro)
> 상태: 초안

---

## 목차

1. [프로젝트 개요](#1-프로젝트-개요)
2. [현재 아키텍처 요약](#2-현재-아키텍처-요약)
3. [연동 요구사항](#3-연동-요구사항)
4. [A. 에이전트 상태 → 워치 감정 연동](#4-a-에이전트-상태--워치-감정-연동)
5. [B. 워치 센서 → 에이전트 컨텍스트 연동](#5-b-워치-센서--에이전트-컨텍스트-연동)
6. [통신 아키텍처](#6-통신-아키텍처)
7. [메시지 프로토콜](#7-메시지-프로토콜)
8. [GBNF Grammar 확장](#8-gbnf-grammar-확장)
9. [워치 UI 확장](#9-워치-ui-확장)
10. [토큰 예산 배분](#10-토큰-예산-배분)
11. [배터리 및 성능 고려사항](#11-배터리-및-성능-고려사항)

---

## 1. 프로젝트 개요

### 1.1 목표

Galaxy S25 Ultra의 NPU에서 구동되는 Qwen3-4B LLM 에이전트(qwen-sandbox-agent)와
TicWatch Pro 5의 로봇 눈 워치페이스(watch_aibo)를 Wearable Data Layer API로 연동하여:

1. **에이전트 상태를 워치 감정으로 실시간 표현** (A 방향)
2. **워치 센서 데이터를 에이전트 컨텍스트에 주입** (B 방향)
3. **작업 완료 시 워치에 알림 전달** (진동 + 감정 변화 + 메시지)

### 1.2 핵심 데이터 흐름

```
┌─────────────────────────────────────────────────────────────────┐
│                    Galaxy S25 Ultra (Phone)                      │
│                                                                 │
│  ┌──────────────────────────────────────────────────────────┐   │
│  │                   qwen-sandbox-agent                     │   │
│  │                                                          │   │
│  │  ┌──────────────┐  ┌──────────────┐  ┌──────────────┐   │   │
│  │  │PlanExecute   │  │ToolRouter    │  │ContextManager│   │   │
│  │  │Loop          │  │              │  │              │   │   │
│  │  │ Phase 0-3    │  │ shell        │  │ 8192 tok     │   │   │
│  │  │              │  │ file_read    │  │ Obs. Masking │   │   │
│  │  │ AgentEvent   │──▶ file_write   │  │              │   │   │
│  │  │ 발행         │  │ file_info    │  │ [Sensor]     │   │   │
│  │  └──────┬───────┘  │ grep         │  │ 컨텍스트 주입│   │   │
│  │         │          │ ★watch_notify│  └──────▲───────┘   │   │
│  │         │          └──────┬───────┘         │           │   │
│  │  ┌──────▼─────────────────▼─────────────────┼───────┐   │   │
│  │  │              MainViewModel                       │   │   │
│  │  │  - AgentEvent 수신 → 감정 매핑                     │   │   │
│  │  │  - FinalResponse → 작업완료 알림 전송              │   │   │
│  │  │  - 센서 데이터 수신 → ContextManager 주입           │   │   │
│  │  └──────────────────┬───────────────────────────────┘   │   │
│  └─────────────────────┼───────────────────────────────────┘   │
│                        │                                       │
│  ┌─────────────────────▼───────────────────────────────────┐   │
│  │             WatchConnectionManager                      │   │
│  │  - MessageClient 초기화 + 연결 관리                       │   │
│  │  - 감정/알림 명령 전송 (Phone → Watch)                    │   │
│  │  - 센서 데이터 수신 (Watch → Phone)                       │   │
│  └─────────────────────┬───────────────────────────────────┘   │
└────────────────────────┼───────────────────────────────────────┘
                         │ Wearable Data Layer (BT/Wi-Fi)
┌────────────────────────▼───────────────────────────────────────┐
│               TicWatch Pro 5 Enduro (Watch)                     │
│                                                                 │
│  ┌──────────────────────────────────────────────────────────┐   │
│  │                     watch_aibo                           │   │
│  │                                                          │   │
│  │  ┌──────────────┐  ┌──────────────┐  ┌──────────────┐   │   │
│  │  │PhoneMessage  │  │EmotionEngine │  │Notification  │   │   │
│  │  │Listener      │──▶ setEmotion() │  │Manager       │   │   │
│  │  │(WDL 수신)    │  │ INTERACTION  │  │ 배지 + 진동  │   │   │
│  │  └──────────────┘  └──────┬───────┘  └──────────────┘   │   │
│  │                           │                              │   │
│  │  ┌──────────────┐  ┌─────▼────────┐  ┌──────────────┐   │   │
│  │  │SensorData    │  │Expression    │  │EyeRenderer   │   │   │
│  │  │Sender        │  │Compositor    │──▶(Canvas)      │   │   │
│  │  │(WDL 전송)    │  └──────────────┘  └──────────────┘   │   │
│  │  └──────────────┘                                        │   │
│  └──────────────────────────────────────────────────────────┘   │
└─────────────────────────────────────────────────────────────────┘
```

---

## 2. 현재 아키텍처 요약

### 2.1 qwen-sandbox-agent (Phone)

| 컴포넌트 | 파일 | 역할 |
|----------|------|------|
| PlanExecuteLoop | `agent/PlanExecuteLoop.kt` | Plan-then-Execute 3단계 에이전트 루프 |
| ContextManager | `agent/ContextManager.kt` | 8192 토큰 예산 관리, Observation Masking |
| ToolRouter | `agent/ToolRouter.kt` | 5개 도구 라우팅 (shell/file_read/file_write/file_info/grep) |
| PromptBuilder | `agent/PromptBuilder.kt` | ChatML + GBNF Grammar 관리 |
| ToolCallParser | `agent/ToolCallParser.kt` | `<tool_call>` / `<step_done>` 파싱 |
| LlmEngine | `engine/LlmEngine.kt` | llama.cpp + ggml-hexagon NPU 추론 |
| MainViewModel | `ui/MainViewModel.kt` | 도구 등록, 에이전트 실행, UI 상태 관리 |

**핵심 특성**:
- 모델: Qwen3-4B Q4_0 (~2.5GB)
- 컨텍스트: 8192 tokens, KV cache Q8_0
- 도구 호출: GBNF Grammar 기반 제약 디코딩 (파싱 성공률 ~99%)
- 프롬프트: 영어 전용 (LLM 성능 최적화)
- 에러 복구: App-level Auto-Recovery
- step_done: 4-Layer Defense

### 2.2 watch_aibo (Watch)

| 컴포넌트 | 파일 | 역할 |
|----------|------|------|
| EmotionEngine | `engine/EmotionEngine.kt` | 12 감정, 우선순위 기반 전환, 부드러운 보간 |
| BehaviorController | `behavior/BehaviorController.kt` | 시간대 성격, 센서 오버라이드 |
| SensorHandler | `input/SensorHandler.kt` | 가속도/심박/걸음 센서 |
| TouchHandler | `input/TouchHandler.kt` | 탭/롱프레스/더블탭/쓰다듬기 |
| EyeRenderer | `renderer/EyeRenderer.kt` | Canvas 기반 렌더링 |
| RobotEyeScreen | `ui/RobotEyeScreen.kt` | 통합 Composable (664줄) |

**핵심 특성**:
- 12가지 감정 (NEUTRAL, HAPPY, ANGRY, SAD, SURPRISED, SLEEPY, CURIOUS, LOVE, DIZZY, DEAD, STAR, GROOVE)
- 우선순위: BASE < BEHAVIOR < INTERACTION
- 자동 복귀: 감정별 autoRevertMs 설정
- 이미 `compose-navigation` 의존성 포함 (미사용 상태)

---

## 3. 연동 요구사항

### 3.1 기능 요구사항

| ID | 요구사항 | 방향 | 우선순위 |
|----|---------|------|---------|
| FR-01 | 에이전트 Phase 진행 상태를 워치 감정으로 표현 | Phone → Watch | P0 |
| FR-02 | 작업 완료 시 워치에 감정 변화 + 진동 발생 | Phone → Watch | P0 |
| FR-03 | 작업 완료 메시지를 워치 알림으로 표시 | Phone → Watch | P0 |
| FR-04 | LLM이 watch_notify 도구로 워치에 직접 알림 전송 | Phone → Watch | P1 |
| FR-05 | 워치 알림 배지 탭 → 메시지 리스트 확인 | Watch | P1 |
| FR-06 | 워치 센서(심박/걸음/배터리) → 에이전트 컨텍스트 주입 | Watch → Phone | P1 |
| FR-07 | 워치 연결 상태를 Phone UI에 표시 | 양방향 | P2 |
| FR-08 | 에러 발생 시 워치에 경고 감정 표현 | Phone → Watch | P2 |

### 3.1.1 중요 기술 제약 (2026-04-09 검증)

> **Wearable Data Layer는 BT 필수**: WiFi만으로는 MessageClient 메시지가 전달되지 않음.
> - `NodeClient.connectedNodes`는 WiFi로 노드 감지 가능 (거짓 양성 주의)
> - `MessageClient.sendMessage()`는 WiFi에서 에러 없이 반환되지만 실제 전달 안 됨
> - `applicationId` + 서명 인증서 일치해도 WiFi-only에서는 무음 실패
> - **Phone applicationId를 `com.watchaibo`로 통일 완료** (서명: `6aa3be65` 일치)
> - 연결 감지: `connectedNodes` 대신 **BT 상태 + 실제 메시지 수신 기반**으로 구현 필요

### 3.2 비기능 요구사항

| ID | 요구사항 | 기준 |
|----|---------|------|
| NFR-01 | 감정 명령 전달 지연 | < 500ms (BT 전송 + 처리) |
| NFR-02 | 워치 배터리 추가 소모 | 대화 중 +15% 이하, 유휴 +3% 이하 |
| NFR-03 | Phone 토큰 예산 영향 | 센서 컨텍스트 100 토큰 이하 |
| NFR-04 | BT 끊김 후 자동 재연결 | 30초 이내 |
| NFR-05 | 메시지 크기 | emotion_command < 200바이트 |

---

## 4. A. 에이전트 상태 → 워치 감정 연동

### 4.1 AgentEvent → Emotion 매핑 (자동, 앱 레벨)

PlanExecuteLoop가 발행하는 `AgentEvent`를 MainViewModel에서 수신하여
**앱 레벨에서 자동으로** 워치 감정 명령을 전송한다.
LLM 도구 호출과 무관하게 동작하므로 추가 토큰 소모 없음.

```
AgentEvent                          → Watch Emotion    → 트리거 설명
─────────────────────────────────────────────────────────────────────
PlanGenerated(steps)                → CURIOUS           "Planning: N steps"
StepStarted(index, task)            → CURIOUS           "Working on step N"
ToolCalled("shell", args)           → (변경 없음)        조용히 작업 중
ToolResultReceived(output:성공)     → (변경 없음)        결과 수신
ToolResultReceived(output:에러)     → SAD               "Tool error encountered"
StepCompleted(index, summary)       → HAPPY             "Step N completed"
FinalResponse(message:성공)         → STAR + 진동 + 알림 "Task completed!"
FinalResponse(message:실패)         → SAD + 진동 + 알림  "Task failed"
Error(message)                      → ANGRY             "Agent error"
```

**매핑 규칙**:
1. 감정 변경은 최소 1초 간격으로 제한 (과도한 BT 전송 방지)
2. 도구 호출 중에는 감정을 변경하지 않음 (깜빡이는 느낌 방지)
3. StepCompleted는 마지막 스텝이 아닌 경우에만 HAPPY (마지막 스텝은 FinalResponse에서 처리)
4. 에러 감정(SAD/ANGRY)은 autoRevert를 사용하여 5초 후 자동 복귀

### 4.2 작업 완료 알림 상세 흐름

```
PlanExecuteLoop Phase 3 완료
    │
    ▼
MainViewModel.handleAgentEvent(FinalResponse(message))
    │
    ├── 1) UI에 assistant 메시지 추가 (기존)
    │
    ├── 2) 성공/실패 판별
    │      (에러 키워드 "error", "failed", "unable" 포함 여부)
    │
    ├── 3) WatchConnectionManager.sendTaskCompletion(
    │         emotion = STAR / SAD,
    │         message = response.take(200),  // 워치 표시용 요약
    │         vibrate = true
    │      )
    │
    ▼
Watch PhoneMessageListener 수신
    │
    ├── 4) EmotionEngine.setEmotion(STAR, "Task completed", INTERACTION)
    │
    ├── 5) Vibrator.vibrate(VibrationEffect.createOneShot(300, 200))
    │
    └── 6) NotificationRepository.addMessage(
              emotion = STAR,
              text = message,
              timestamp = now
           )
           → 알림 배지 카운트 증가
           → 배지 바운스 애니메이션
```

### 4.3 watch_notify 도구 (LLM 직접 호출, P1)

에이전트가 자율적으로 워치에 메시지를 보낼 수 있는 도구.
Phase 2 스텝 실행 중에 LLM이 직접 호출한다.

```
도구 이름: watch_notify
설명: Send a notification message to the user's smartwatch.
      The watch will show the message and change its robot eye expression.
      Use when you want to inform the user about important results or findings.

파라미터:
  - message (string, required): Short notification message (max 200 chars)
  - emotion (string, optional): HAPPY|SAD|SURPRISED|CURIOUS|STAR
    default: HAPPY

GBNF에서의 위치:
  tool-name ::= "shell" | "file_read" | "file_write" | "file_info" | "grep" | "watch_notify"
```

**설계 결정 — watch_emotion이 아닌 watch_notify를 선택한 이유**:

기존 npu-llm-sample 설계에서는 `watch_emotion` (감정만 변경)과 `watch_gaze` (시선 변경) 도구를
별도로 설계했으나, qwen-sandbox-agent에서는 다음 이유로 **단일 watch_notify 도구**를 채택:

1. **토큰 절약**: 도구가 적을수록 시스템 프롬프트가 짧아짐 (3B vs 4B 모델이지만 여전히 중요)
2. **감정 자동 매핑이 이미 존재**: FR-01에서 AgentEvent → Emotion 자동 매핑이 수행됨.
   LLM이 별도로 감정을 선택할 필요 없이, 메시지 내용에서 키워드 분류로 보조 가능
3. **실패 영향 최소화**: watch_emotion이 잘못된 감정을 보내도 UX 영향은 적지만,
   도구 호출 1회 = 추가 LLM 턴 소모이므로 비용 대비 효과가 낮음
4. **알림이 핵심 가치**: 사용자에게 가장 중요한 것은 "작업 완료됨"이라는 알림이지,
   LLM이 선택한 특정 감정이 아님

watch_notify는 **메시지 전달**에 집중하고, **감정은 앱 레벨 자동 매핑 + 키워드 보조**로 처리.

### 4.4 감정 키워드 분류기 (앱 레벨 보조)

watch_notify 도구에 emotion 파라미터가 없거나 기본값일 때,
메시지 텍스트에서 감정을 자동 추출한다.

```kotlin
object EmotionClassifier {
    private val keywords = mapOf(
        "HAPPY" to listOf("success", "completed", "done", "found", "created", "installed"),
        "SAD" to listOf("error", "failed", "not found", "unable", "denied", "missing"),
        "SURPRISED" to listOf("unexpected", "warning", "changed", "different", "new"),
        "CURIOUS" to listOf("searching", "checking", "looking", "analyzing", "reading"),
        "STAR" to listOf("finished", "all done", "task complete", "ready")
    )

    fun classify(text: String): String {
        val lower = text.lowercase()
        return keywords.maxByOrNull { (_, kws) ->
            kws.count { lower.contains(it) }
        }?.takeIf { (_, kws) -> kws.any { lower.contains(it) } }?.key
            ?: "HAPPY"  // 기본값
    }
}
```

---

## 5. B. 워치 센서 → 에이전트 컨텍스트 연동

### 5.1 센서 데이터 수집 및 전송

watch_aibo에는 이미 `SensorHandler`와 `BehaviorController`가
심박/걸음/가속도/손목 올림을 처리하고 있다.
이 데이터를 주기적으로 Phone에 전송한다.

| 센서 | 전송 빈도 | 조건 |
|------|----------|------|
| 심박수 (BPM) | 10초 | 값 변경 시 (±5 BPM) |
| 걷기 상태 | 상태 변경 시 | boolean 변경 이벤트 |
| 배터리 잔량 | 60초 | 항상 |
| 손목 올림 | 즉시 | 이벤트 발생 시 |
| 현재 감정 | 상태 변경 시 | 워치 자체 감정 변경 시 |

### 5.2 센서 컨텍스트 → 에이전트 프롬프트 주입

수신된 센서 데이터를 PlanExecuteLoop의 **Phase 0 Environment Prefetch** 결과에 병합한다.

**현재 Phase 0 출력**:
```
=== PWD ===
/root
=== FILES ===
total 4
drwxr-xr-x 2 root root 4096 Apr  8 12:00 .
=== USER ===
root
```

**연동 후 Phase 0 출력**:
```
=== PWD ===
/root
=== FILES ===
total 4
drwxr-xr-x 2 root root 4096 Apr  8 12:00 .
=== USER ===
root
=== WATCH SENSORS ===
Heart rate: 78 bpm (normal)
Activity: walking
Watch battery: 65%
```

**구현 방식**: PlanExecuteLoop.fetchEnvironmentContext()를 확장하여,
WatchConnectionManager.getLatestSensorSummary()를 환경 정보에 append.

### 5.3 계획 프롬프트에서의 센서 활용

PLAN_SYSTEM_PROMPT의 `[Environment]` 섹션에 센서 데이터가 포함되면,
Qwen3-4B가 사용자의 현재 상태를 인식한 계획을 생성할 수 있다.

**시나리오 예시**:

사용자: "remind me to drink water"
```
[Environment]
=== WATCH SENSORS ===
Heart rate: 112 bpm (elevated)
Activity: walking
```

LLM 계획:
```json
[{"step":1,"task":"Note that the user is currently exercising with elevated heart rate"},
 {"step":2,"task":"Create a reminder file for drinking water after exercise"}]
```

### 5.4 센서 컨텍스트 토큰 예산

ContextManager의 토큰 예산에 센서 데이터를 배분한다.

```
현재 예산 배분 (8192 tokens):
  SYSTEM_BUDGET    = 800   (시스템 프롬프트 + 도구 정의)
  PLAN_BUDGET      = 200   (계획 JSON)
  SUMMARY_BUDGET   = 400   (이전 스텝 요약)
  CURRENT_BUDGET   = 2800  (현재 대화 히스토리)
  GENERATE_BUDGET  = 2000  (생성용)
  SAFETY_MARGIN    = 1992  (안전 여유)

변경: SYSTEM_BUDGET에서 ~50 토큰을 센서용으로 할당
  → 센서 요약: "Heart rate: 78 bpm, walking, battery 65%" ≈ 20 토큰
  → 충분히 SYSTEM_BUDGET(800) 내에 수용 가능
  → 별도 예산 항목 추가 불필요
```

---

## 6. 통신 아키텍처

### 6.1 통신 방식: Wearable Data Layer API (MessageClient)

npu-llm-sample에서의 분석 결론을 그대로 채택한다.

| 항목 | 값 |
|------|-----|
| API | Google Play Services Wearable MessageClient |
| 메시지 한도 | 100KB / 메시지 |
| 지연 시간 | 50~200ms |
| 자동 재연결 | Google Play Services 관리 |
| 의존성 | `com.google.android.gms:play-services-wearable:18.2.0` |

### 6.2 Phone 측 컴포넌트

```
WatchConnectionManager (새 파일)
├── MessageClient 초기화 및 연결 관리
├── sendEmotionCommand(emotion: String, trigger: String)
├── sendNotification(message: String, emotion: String, vibrate: Boolean)
├── sendTaskCompletion(emotion: String, message: String, vibrate: Boolean)
├── getLatestSensorSummary(): String  // 최근 센서 데이터 영어 요약
├── isConnected: StateFlow<Boolean>
└── latestSensorData: SensorSnapshot?

PhoneMessageReceiver (새 파일, WearableListenerService 구현 없이)
├── Wearable.MessageClient.addListener() 방식으로 수신
├── sensor_data 메시지 → latestSensorData 업데이트
└── interaction_event 메시지 → (Phase 2 이후)
```

### 6.3 Watch 측 컴포넌트

```
PhoneMessageListener (새 파일, WearableListenerService)
├── onMessageReceived(event: MessageEvent)
├── emotion_command → EmotionEngine.setEmotion()
├── notification → NotificationRepository.add() + Vibrator
└── task_completion → Emotion + Vibration + Notification

SensorDataSender (새 파일)
├── 주기적 센서 데이터 수집 (SensorHandler에서)
├── JSON 직렬화
└── MessageClient.sendMessage() → Phone

NotificationRepository (새 파일)
├── messages: StateFlow<List<WatchMessage>>
├── unreadCount: StateFlow<Int>
├── addMessage(text, emotion, timestamp)
├── markAsRead(id)
└── clearAll()
```

---

## 7. 메시지 프로토콜

### 7.1 메시지 경로

| 경로 | 방향 | 설명 |
|------|------|------|
| `/qwen-agent/emotion` | Phone → Watch | 감정 변경 명령 |
| `/qwen-agent/notification` | Phone → Watch | 알림 메시지 (감정 + 진동 + 텍스트) |
| `/qwen-agent/sensor` | Watch → Phone | 센서 데이터 |
| `/qwen-agent/status` | 양방향 | 연결 상태 동기화 |

### 7.2 감정 명령 (Phone → Watch)

```json
{
  "type": "emotion",
  "emotion": "HAPPY",
  "trigger": "Step 2 completed",
  "priority": "INTERACTION"
}
```

크기: ~100 바이트

### 7.3 알림/작업완료 메시지 (Phone → Watch)

```json
{
  "type": "notification",
  "emotion": "STAR",
  "message": "Task completed: Listed 15 files in /root directory",
  "vibrate": true,
  "vibration_ms": 300
}
```

크기: ~180 바이트

### 7.4 센서 데이터 (Watch → Phone)

```json
{
  "type": "sensor",
  "heart_rate": 78,
  "is_walking": true,
  "battery": 65,
  "current_emotion": "NEUTRAL",
  "timestamp": 1712567890000
}
```

크기: ~120 바이트

### 7.5 상태 동기화 (양방향)

```json
{
  "type": "status",
  "app_version": "1.0.0",
  "agent_state": "idle",
  "battery": 85
}
```

---

## 8. GBNF Grammar 확장

### 8.1 ACTION_GRAMMAR tool-name 규칙 변경

**현재**:
```
tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep"
```

**변경 후** (watch_notify 도구 추가):
```
tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep" | "watch_notify"
```

이 한 줄 변경만으로 GBNF가 watch_notify 도구 호출을 허용한다.
arguments 부분은 기존 `arguments` 규칙이 자유 JSON을 허용하므로 추가 변경 불필요.

### 8.2 PLAN_GRAMMAR 변경

변경 없음. 계획 단계에서는 도구 이름을 포함하지 않는 goal-based 방식이므로.

### 8.3 시스템 프롬프트 도구 정의 추가

ToolRouter.getToolDefinitions()가 자동으로 등록된 도구의 정의를 생성하므로,
WatchNotifyTool을 등록하면 자동으로 시스템 프롬프트에 포함된다.

```json
{"type":"function","function":{"name":"watch_notify","description":"Send a notification to the user's smartwatch with robot eye expression change and vibration. Use for important results or task completion alerts.","parameters":{"type":"object","properties":{"message":{"type":"string","description":"Short notification message (max 200 chars)"},"emotion":{"type":"string","description":"Robot eye emotion: HAPPY, SAD, SURPRISED, CURIOUS, STAR. Default: HAPPY"}},"required":["message"]}}}
```

---

## 9. 워치 UI 확장

### 9.1 알림 배지 (RobotEyeScreen 오버레이)

로봇 눈 화면 상단 중앙에 알림 배지를 표시한다.

```
         ╭────────────────────────╮
       ╱          🔔 3            ╲        ← 알림 배지 (unread > 0일 때만)
     ╱                             ╲
    │    ┌──────┐    ┌──────┐     │
    │    │ 왼눈 │    │ 오눈 │     │
    │    │      │    │      │     │
    │    └──────┘    └──────┘     │
    │                              │
     ╲                            ╱
       ╲                        ╱
         ╰────────────────────────╯
```

- 배지 크기: 30dp x 24dp
- 아이콘: 16dp Material Icons bell
- 카운터: 12sp, Bold, 눈 글로우 색상과 동일
- 글로우 펄스: 3초 주기 (alpha 0.4~0.8)
- 새 메시지 도착 시: 바운스 애니메이션 (scale 1.0 → 1.3 → 1.0)
- 배지 탭 → 메시지 리스트 화면으로 이동

### 9.2 Navigation 도입

`SwipeDismissableNavHost`를 도입하여 3개 화면을 관리한다.

```
"robot_eye" (시작)  ──탭──▶  "messages" (리스트)  ──탭──▶  "detail/{id}" (상세)
                     ◀──스와이프──              ◀──스와이프──
```

### 9.3 메시지 리스트 화면

```
┌────────────────────────────────┐
│  ╭────────────────────────╮   │
│  │ ⭐ Task completed:...  │   │  ← 감정 이모지 + 미리보기 (1줄)
│  │              2분 전    │   │
│  ╰────────────────────────╯   │
│  ╭────────────────────────╮   │
│  │ 😢 Error: file not...  │   │  ← 안읽음 = Bold
│  │             15분 전    │   │
│  ╰────────────────────────╯   │
└────────────────────────────────┘
```

### 9.4 진동 패턴

| 이벤트 | 진동 패턴 | 강도 |
|--------|----------|------|
| 작업 완료 (성공) | 300ms 1회 | 200/255 |
| 작업 완료 (실패) | 150ms x 2회 (간격 100ms) | 150/255 |
| 일반 알림 | 200ms 1회 | 100/255 |
| 에러 경고 | 100ms x 3회 (간격 80ms) | 255/255 |

---

## 10. 토큰 예산 배분

### 10.1 watch_notify 도구 추가로 인한 시스템 프롬프트 증가

| 항목 | 토큰 수 (추정) |
|------|-------------|
| 기존 5개 도구 시스템 프롬프트 | ~455 |
| watch_notify 도구 정의 추가 | ~60 |
| 센서 컨텍스트 (Phase 0 환경 정보) | ~20 |
| **총 증가** | **~80 토큰** |

SYSTEM_BUDGET(800) 내에서 충분히 수용 가능.

### 10.2 watch_notify 도구 호출 토큰 소모

LLM이 watch_notify를 호출할 경우:
```
<tool_call>{"name":"watch_notify","arguments":{"message":"Found 15 files"}}</tool_call>
```
약 25~35 토큰. GENERATE_BUDGET(2000) 내에서 문제 없음.

---

## 11. 배터리 및 성능 고려사항

### 11.1 Phone 측 (Galaxy S25 Ultra)

- WatchConnectionManager는 Google Play Services가 연결을 관리하므로 추가 배터리 소모 미미
- 감정 명령 전송은 이벤트 기반 (대화 시에만)
- 센서 데이터 수신은 watch가 결정한 주기에 따름 (추가 CPU 사용 없음)
- LlmEngine은 기존과 동일 (watch 연동으로 인한 추론 추가 없음)

### 11.2 Watch 측 (TicWatch Pro 5)

| 모드 | 센서 전송 | BT 활동 | 추가 배터리 소모 |
|------|----------|---------|----------------|
| 대화 중 | 5초 주기 | 즉시 전송 | +15%/시간 |
| 유휴 | 30초 주기 | 배치 | +3%/시간 |
| 절전 (배터리 <20%) | 중단 | 중단 | +0% |
| 앰비언트 (화면 꺼짐) | 중단 | 수신만 | +1%/시간 |

### 11.3 지연 시간 분석

```
에이전트 작업 완료 → 워치 표정 변화 전체 파이프라인:

1. PlanExecuteLoop FinalResponse 생성   : ~0ms   (이미 완료)
2. MainViewModel 이벤트 처리            : ~5ms
3. WatchConnectionManager JSON 직렬화   : ~1ms
4. Wearable Data Layer BT 전송          : ~50-200ms
5. PhoneMessageListener 파싱            : ~2ms
6. EmotionEngine 전환 시작              : ~1ms
7. 감정 보간 (시각적 전환)              : 150-800ms

총 지연: ~210-1010ms (BT 상태에 따라)
체감 지연: ~200ms 이내 (전환 보간은 시각적 효과이므로 지연으로 체감되지 않음)
```

---

## 부록 A: 감정 매핑 상세 참조

| watch_aibo 감정 | 글로우 색상 | 전환In (ms) | 자동복귀 (ms) | 용도 |
|----------------|-----------|-----------|-------------|------|
| NEUTRAL | 소프트 스카이블루 | 400 | - | 유휴 상태 |
| HAPPY | 파스텔 그린 | 300 | 4000 | 스텝 완료, 성공 |
| SAD | 파스텔 블루 | 500 | 6000 | 에러, 실패 |
| ANGRY | 소프트 코랄 레드 | 200 | 5000 | 심각한 에러 |
| SURPRISED | 소프트 레몬 옐로우 | 150 | 2000 | 예상치 못한 결과 |
| CURIOUS | 민트 | 300 | 3000 | 계획 생성, 분석 중 |
| LOVE | 베이비 핑크 | 350 | 3500 | (미사용, 확장용) |
| SLEEPY | 피치 오렌지 | 600 | - | (미사용, 워치 자체) |
| STAR | 소프트 골드 | 250 | 3000 | 작업 완료 축하 |
| GROOVE | 시안 | 800 | - | (미사용, 음악 모드) |

## 부록 B: 파일 변경 목록 요약

### Phone (qwen-sandbox-agent) 새 파일

| 파일 | 역할 |
|------|------|
| `watch/WatchConnectionManager.kt` | Wearable Data Layer 연결 관리 |
| `watch/WatchProtocol.kt` | 메시지 타입, JSON 직렬화/역직렬화 |
| `watch/EmotionClassifier.kt` | 키워드 기반 감정 분류기 |
| `tools/WatchNotifyTool.kt` | watch_notify 도구 구현 |

### Phone (qwen-sandbox-agent) 수정 파일

| 파일 | 변경 내용 |
|------|----------|
| `app/build.gradle.kts` | play-services-wearable 의존성 추가 |
| `agent/PromptBuilder.kt` | ACTION_GRAMMAR tool-name에 "watch_notify" 추가 |
| `agent/PlanExecuteLoop.kt` | Phase 0에 센서 컨텍스트 병합 |
| `ui/MainViewModel.kt` | WatchNotifyTool 등록, AgentEvent→감정 매핑, 센서 주입 |
| `AndroidManifest.xml` | Wearable 관련 메타데이터 추가 |

### Watch (watch_aibo) 새 파일

| 파일 | 역할 |
|------|------|
| `phone/PhoneMessageListener.kt` | WearableListenerService, 메시지 수신 |
| `phone/SensorDataSender.kt` | 주기적 센서 데이터 전송 |
| `phone/WatchProtocol.kt` | 공유 프로토콜 (Phone과 동일) |
| `notification/NotificationRepository.kt` | 알림 메시지 저장소 |
| `notification/WatchMessage.kt` | 알림 메시지 데이터 클래스 |
| `ui/WatchAiboNavigation.kt` | SwipeDismissableNavHost 네비게이션 |
| `ui/NotificationBadge.kt` | 알림 배지 Composable |
| `ui/MessageListScreen.kt` | 메시지 리스트 화면 |
| `ui/MessageDetailScreen.kt` | 메시지 상세 화면 |

### Watch (watch_aibo) 수정 파일

| 파일 | 변경 내용 |
|------|----------|
| `app/build.gradle.kts` | play-services-wearable 의존성 추가 |
| `MainActivity.kt` | Navigation 도입 (RobotEyeScreen → WatchAiboNavigation) |
| `ui/RobotEyeScreen.kt` | 알림 배지 오버레이 추가, onNotificationTap 콜백 |
| `AndroidManifest.xml` | PhoneMessageListener 서비스 등록 |
