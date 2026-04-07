# NPU Agent (app-agent) 심층 분석 보고서

> 분석 일자: 2026-04-06  
> 프로젝트 경로: `/home/siusiu/sandbox3/npu-llm-sample/app-agent`  
> 패키지: `com.example.npuagent`

---

## 목차

1. [프로젝트 개요](#1-프로젝트-개요)
2. [전체 아키텍처](#2-전체-아키텍처)
3. [에이전트 시스템 분석](#3-에이전트-시스템-분석)
4. [도구(Tool) 시스템](#4-도구tool-시스템)
5. [LLM 엔진 분석](#5-llm-엔진-분석)
6. [메모리 시스템](#6-메모리-시스템)
7. [샌드박스 시스템](#7-샌드박스-시스템)
8. [이벤트 시스템](#8-이벤트-시스템)
9. [서비스 아키텍처](#9-서비스-아키텍처)
10. [UI 계층](#10-ui-계층)
11. [외부 연동 가능성 분석 (watch_aibo 블루투스 연동)](#11-외부-연동-가능성-분석)
12. [시스템 프롬프트/도구 정의 분석](#12-시스템-프롬프트도구-정의-분석)

---

## 1. 프로젝트 개요

### 1.1 앱 목적

Galaxy S25 Ultra의 Qualcomm Hexagon NPU 위에서 GGUF 포맷의 소형 LLM(3B~6B 파라미터)을 구동하여, 스마트폰 로컬에서 완전 자율 AI 에이전트를 실행하는 안드로이드 앱이다. 클라우드 의존 없이 온디바이스 추론을 수행하며, proot 기반 Ubuntu 샌드박스를 통해 셸 명령 실행, 파일 조작, 백그라운드 작업 관리까지 가능한 "AI 비서" 역할을 한다.

### 1.2 타겟 디바이스

- **주요 타겟**: Samsung Galaxy S25 Ultra (Snapdragon 8 Elite, Hexagon NPU)
- **NPU 백엔드**: Qualcomm Hexagon DSP (libcdsprpc.so 기반 FastRPC)
- **아키텍처**: ARM64 (arm64-v8a) 전용

### 1.3 빌드 설정

```kotlin
// build.gradle.kts 핵심 설정
android {
    namespace = "com.example.npuagent"
    compileSdk = 35
    defaultConfig {
        minSdk = 28
        targetSdk = 35
        ndk { abiFilters += "arm64-v8a" }  // ARM64 전용
    }
    buildFeatures { compose = true }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            arguments += listOf("-DANDROID_STL=c++_shared", "-DANDROID_ARM_NEON=TRUE")
        }
    }
    packaging {
        jniLibs { useLegacyPackaging = true }  // proot용 네이티브 라이브러리 추출
    }
}
```

### 1.4 주요 의존성

| 의존성 | 역할 |
|-------|------|
| `project(":npu-llm-engine")` | NPU LLM 추론 엔진 (NpuLlmEngine, NpuLlmConfig) |
| `androidx.compose.*` + `material3` | Jetpack Compose 기반 UI |
| `navigation-compose` | 화면 네비게이션 (Chat/Terminal/Settings) |
| `lifecycle-viewmodel-compose` | ViewModel + Compose 통합 |
| `kotlinx-coroutines-android` | 코루틴 기반 비동기 처리 |
| CMake (C++ 17) | PTY 네이티브 라이브러리 (npuagent_pty) |

### 1.5 앱 권한 (AndroidManifest.xml)

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
<uses-permission android:name="android.permission.WAKE_LOCK" />
<uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />
<uses-native-library android:name="libcdsprpc.so" android:required="false" />
```

---

## 2. 전체 아키텍처

### 2.1 패키지/모듈 구조

```
com.example.npuagent/
├── MainActivity.kt                 # Compose Activity 진입점
├── NpuAgentApplication.kt          # Application - NPU 초기화, 배터리 최적화
│
├── agent/                          # 에이전트 코어 시스템
│   ├── AgentController.kt          # 에이전트 생명주기 + 이벤트 루프
│   ├── AgenticLoop.kt              # LLM 추론 루프 (도구 호출 + 응답)
│   ├── EventBus.kt                 # 글로벌 이벤트 버스 (SharedFlow)
│   ├── Tool.kt                     # 도구 인터페이스 + 데이터 클래스
│   ├── ToolCallParser.kt           # LLM 출력 → 도구 호출 파싱
│   ├── ToolRouter.kt               # 도구 라우팅 + 실행
│   └── tools/                      # 개별 도구 구현
│       ├── ShellTool.kt            # 셸 명령 실행 (동기)
│       ├── ShellBgTool.kt          # 백그라운드 셸 실행
│       ├── ShellCheckTool.kt       # 백그라운드 작업 상태 확인
│       ├── ShellKillTool.kt        # 백그라운드 작업 중지
│       ├── FileTools.kt            # 파일 읽기/쓰기
│       ├── MemoryTools.kt          # 메모리 읽기/수정
│       ├── TaskTools.kt            # 할 일 추가/완료
│       └── NotifyTool.kt           # 사용자 알림
│
├── engine/                         # LLM 추론 엔진 래퍼
│   ├── LlmEngine.kt               # NpuLlmEngine 래핑
│   ├── ModelConfig.kt              # 모델 파라미터 (n_ctx, n_batch 등)
│   ├── GenerateConfig.kt           # 생성 파라미터 (temperature, top_k 등)
│   ├── AgentModelRegistry.kt       # 지원 모델 레지스트리
│   ├── ModelDownloader.kt          # HuggingFace 모델 다운로더
│   └── PerfInfo.kt                 # 성능 메트릭
│
├── memory/                         # 3층 메모리 시스템
│   ├── MemoryManager.kt            # 메모리 통합 관리
│   ├── CoreMemory.kt               # 핵심 메모리 (정체성, 사용자 프로필, 할 일)
│   ├── EpisodicMemory.kt           # 에피소드 메모리 (SQLite)
│   └── ProceduralMemory.kt         # 절차 메모리 (학습된 절차)
│
├── sandbox/                        # 리눅스 샌드박스
│   ├── SandboxManager.kt           # 샌드박스 세션 관리
│   ├── PtySession.kt               # PTY 세션 (명령 실행 + 출력 수집)
│   ├── PtyNative.kt                # JNI 네이티브 인터페이스
│   ├── RootfsInstaller.kt          # Ubuntu rootfs 다운로드/설치
│   ├── CommandResult.kt            # 명령 결과 데이터 + 상태 머신
│   └── CommandRegistry.kt          # 명령 수명 주기 추적
│
├── service/
│   └── AgentForegroundService.kt   # 포그라운드 서비스 + WakeLock
│
└── ui/                             # Jetpack Compose UI
    ├── MainScreen.kt               # 3탭 네비게이션
    ├── MainViewModel.kt            # 에이전트 초기화/해제 + 상태 관리
    ├── ChatScreen.kt               # 채팅 UI
    ├── TerminalScreen.kt           # 터미널 에뮬레이터
    ├── SettingsScreen.kt           # 설정 UI
    └── SettingsViewModel.kt        # 설정 상태 + SharedPreferences
```

### 2.2 의존성 그래프 (레이어별)

```
┌─────────────────────────────────────────────────┐
│                     UI Layer                     │
│  MainScreen ─── ChatScreen / TerminalScreen      │
│       │              │             │              │
│  MainViewModel    SettingsViewModel              │
└──────────┬──────────────────────────────────────┘
           │
           ▼
┌─────────────────────────────────────────────────┐
│               Agent Layer (Core)                 │
│                                                  │
│  AgentController ────── AgenticLoop              │
│       │                     │                    │
│       ├── EventBus          ├── ToolRouter       │
│       │                     │      └── Tool[]    │
│       │                     └── ToolCallParser   │
└───┬───┴──────────────┬──────────────────────────┘
    │                  │
    ▼                  ▼
┌──────────┐  ┌───────────────┐  ┌────────────────┐
│  Engine  │  │    Memory     │  │    Sandbox     │
│          │  │               │  │                │
│ LlmEngine│  │ MemoryManager │  │ SandboxManager │
│ ModelCfg │  │ CoreMemory    │  │ PtySession     │
│ GenCfg   │  │ EpisodicMem   │  │ PtyNative(JNI) │
│ Registry │  │ ProceduralMem │  │ RootfsInstaller│
│ Downldr  │  │               │  │ CommandRegistry│
└──────────┘  └───────────────┘  └────────────────┘
    │
    ▼
┌──────────────────────┐
│  npu-llm-engine      │
│  (NpuLlmEngine)      │
│  Hexagon NPU Backend │
└──────────────────────┘
```

### 2.3 데이터 흐름 (사용자 메시지 → 응답)

```
1. 사용자가 ChatScreen에서 메시지 입력
2. controller.sendMessage(message) 호출
3. EventBus.tryEmit(AgentEvent.UserChat(message))
4. AgentController.startEventLoop()이 이벤트 수신
5. handleUserChat(message) → agenticLoop.run(userMessage)
6. AgenticLoop:
   a. buildSystemPrompt() - 시스템 프롬프트 생성
   b. buildContextBlock() - 메모리 컨텍스트 주입
   c. buildPrompt() - ChatML 포맷 프롬프트 조립
   d. engine.generate(prompt, config, grammar) - NPU 추론
   e. ToolCallParser.parse(llmOutput) - 출력 파싱
   f. toolRouter.execute(toolCall) - 도구 실행
   g. [도구 결과를 conversation에 추가 → 다음 턴 반복]
   h. notify_user 도구 호출 시 루프 종료
7. 결과가 chatMessages StateFlow에 추가
8. ChatScreen이 recompose되어 UI 업데이트
```

---

## 3. 에이전트 시스템 분석

### 3.1 AgentController - 에이전트 오케스트레이터

`AgentController`는 전체 에이전트의 생명주기를 관리하는 핵심 클래스다.

**상태 머신 (AgentState)**:

```
IDLE ──→ LOADING (모델 로딩 중)
  │         │
  │         ▼
  │      THINKING (사용자 메시지 처리)
  │         │
  │         ▼
  │      ACTING (셸 출력 처리)
  │         │
  │         ▼
  │      HEARTBEAT (자율 점검)
  │         │
  │         ▼
  │      ← IDLE (완료)
  │
  └──→ STOPPED (에이전트 정지)
```

**이벤트 루프 패턴**:

```kotlin
private fun startEventLoop() {
    eventLoopJob = scope.launch {
        while (isActive) {
            val event = withTimeoutOrNull(HEARTBEAT_INTERVAL_MS) {  // 3분
                EventBus.events.first()
            }
            when (event) {
                is AgentEvent.UserChat -> handleUserChat(event.message)
                is AgentEvent.ShellOutput -> handleShellOutput(event.output)
                is AgentEvent.Stop -> { stop(); break }
                null -> handleHeartbeat()  // 3분 유휴 = 하트비트
            }
        }
    }
}
```

핵심 설계 포인트:
- **순차 실행 보장**: 이벤트 루프는 단일 코루틴에서 실행되므로 mutex가 불필요하다. 하트비트가 사용자 메시지와 겹칠 수 없다.
- **하트비트 자율 행동**: 3분간 이벤트가 없으면 `handleHeartbeat()`을 호출하여 LLM이 자율적으로 할 일을 점검하고 행동한다.
- **도구 등록**: 초기화 시 11개의 도구를 인스턴스화하여 `ToolRouter`에 등록한다.

**초기화 흐름**:

```kotlin
suspend fun initialize(modelPath, config) {
    1. engine.loadModel()          // NPU에 모델 로딩
    2. sandbox.createSession()     // PTY 세션 생성 (proot + Ubuntu)
    3. 11개 도구 인스턴스화
    4. ToolRouter 구성
    5. AgenticLoop 생성 (engine + toolRouter + memory)
    6. startEventLoop()            // 이벤트 루프 시작
}
```

### 3.2 AgenticLoop - 추론 루프 심층 분석

`AgenticLoop`은 LLM과 도구 사이의 다중 턴 추론 루프를 구현한다.

**핵심 제한값**:

| 상수 | 값 | 의미 |
|------|---|------|
| `MAX_TURNS` | 5 | 최대 추론 턴 수 |
| `MAX_TOOL_CALLS` | 10 | 최대 도구 호출 수 |
| `MAX_TOOL_OUTPUT_CHARS` | 2000 | 도구 출력 최대 길이 (초과 시 양끝 보존 절단) |
| `MAX_PROMPT_CHARS` | 6000 | 프롬프트 최대 문자 수 (~2000 토큰) |
| `timeoutMs` | 모델별 설정 | 전체 루프 타임아웃 (3B=15분, 6B=30분) |

**2단계 문법 제약 시스템 (Grammar-Constrained Generation)**:

```
Phase 1 (ACTION): 첫 번째 도구 호출 전
  → 액션 도구만 허용 (shell, file_read 등) + NO_ACTION
  → notify_user는 제외

Phase 2 (REPORT): 도구 실행 후
  → notify_user만 허용 (사용자에게 결과 보고 강제)
```

이 2단계 설계는 LLM이 반드시 (1) 먼저 도구를 사용하여 행동하고, (2) 그 결과를 사용자에게 보고하도록 강제한다. GBNF 문법을 사용하여 출력 형식을 구조적으로 제한한다.

```
// ACTION 문법 (Phase 1)
root        ::= tool-call | no-action
tool-call   ::= "<tool_call>\n" tool-json "\n</tool_call>"
no-action   ::= "NO_ACTION"
tool-json   ::= "{\"name\": \"" action-name "\", \"arguments\": " arguments "}"
action-name ::= "shell" | "shell_bg" | ... | "task_complete"

// REPORT 문법 (Phase 2)
root        ::= "<tool_call>\n" tool-json "\n</tool_call>"
tool-json   ::= "{\"name\": \"notify_user\", \"arguments\": " arguments "}"
```

**추론 루프 플로우차트**:

```
                    ┌─ START ─┐
                    │         │
                    ▼         │
            ┌──────────────┐  │
            │ Build Prompt │  │
            │ (ChatML)     │  │
            └──────┬───────┘  │
                   │          │
                   ▼          │
            ┌──────────────┐  │
            │ LLM Generate │  │
            │ (NPU 추론)   │  │
            └──────┬───────┘  │
                   │          │
                   ▼          │
            ┌──────────────┐  │
            │ Parse Output │  │
            └──┬───┬───┬───┘  │
               │   │   │      │
     NO_ACTION │   │   │ parse error
        ┌──────┘   │   └──────┐
        │          │          │
        ▼          ▼          ▼
     [종료]   ┌─────────┐  [재시도 or 종료]
              │ Execute  │
              │ Tool     │
              └────┬─────┘
                   │
            ┌──────┴──────┐
            │             │
       notify_user?    다른 도구
            │             │
            ▼             ▼
         [종료]     [결과를 history에 추가]
                          │
                          └──→ [다음 턴] ──→ (반복)
```

**프롬프트 빌드 방식 (ChatML)**:

```
<|im_start|>system
{시스템 프롬프트: 정체성 + 사용자 프로필 + 할 일 + 도구 정의}
<|im_end|>
<|im_start|>system
{메모리 컨텍스트: 최근 하트비트 + 최근 활동}
<|im_end|>
<|im_start|>user
{사용자 메시지}
<|im_end|>
<|im_start|>assistant
{이전 LLM 응답 (도구 호출)}
<|im_end|>
<|im_start|>user
<tool_response>
{도구 실행 결과}
</tool_response>
<|im_end|>
<|im_start|>assistant
```

**슬라이딩 윈도우**: `MAX_PROMPT_CHARS`(6000자)를 초과하면 오래된 대화부터 잘라낸다. 최신 대화를 우선 보존한다.

---

## 4. 도구(Tool) 시스템

### 4.1 Tool 인터페이스

```kotlin
interface Tool {
    val name: String                          // 도구 식별자
    val description: String                   // LLM에게 보이는 설명
    val parametersSchema: String              // JSON Schema 문자열
    suspend fun execute(args: JSONObject): ToolResult
}

data class ToolCall(val name: String, val arguments: JSONObject)
data class ToolResult(
    val success: Boolean,
    val output: String,
    val timedOut: Boolean = false
)
```

### 4.2 ToolCallParser - LLM 출력 파싱

`<tool_call>` XML 태그 내의 JSON을 정규식으로 추출한다:

```kotlin
private val TOOL_CALL_REGEX = Regex(
    """<tool_call>\s*(\{.*?\})\s*</tool_call>""",
    RegexOption.DOT_MATCHES_ALL
)
```

파싱 결과:
- `Pair(null, ToolCall)` - 도구 호출 발견
- `Pair(textResponse, null)` - 순수 텍스트 응답
- `Pair(null, null)` - NO_ACTION

파싱 실패 시 `buildParseErrorFeedback()`으로 LLM에게 올바른 형식을 안내하고 재시도를 유도한다.

### 4.3 ToolRouter - 도구 라우팅 및 실행

```kotlin
class ToolRouter(private val tools: List<Tool>) {
    private val toolMap = tools.associateBy { it.name }

    fun getToolDefinitions(): String   // <tools> XML로 도구 스키마 생성
    suspend fun execute(toolCall: ToolCall): ToolResult  // 이름으로 도구 찾아 실행
}
```

도구 정의를 LLM에게 제공하는 포맷:

```
<tools>
{"type": "function", "function": {"name": "shell", "description": "셸 명령 실행", "parameters": {...}}}
{"type": "function", "function": {"name": "file_read", ...}}
...
</tools>
```

### 4.4 개별 도구 상세

#### ShellTool (셸 명령 실행)

```kotlin
class ShellTool(sandbox: SandboxManager, registry: CommandRegistry)
```

- **기능**: 동기 셸 명령 실행
- **동적 타임아웃**: 명령 패턴 분석으로 타임아웃 자동 조정

| 명령 패턴 | 타임아웃 |
|----------|---------|
| `wget`, `curl -o` | 120초 |
| `apt install`, `pip install` | 180초 |
| `make`, `gcc`, `gradle` | 120초 |
| `tar`, `unzip` | 120초 |
| `git clone` | 120초 |
| 기본 | 30초 |

- **출력 필터링**: proot 노이즈, 그룹 경고 등을 자동 제거
- **타임아웃 처리**: 타임아웃 시 CommandRegistry에 등록하여 `shell_check`/`shell_kill`로 관리 가능
- **최대 출력**: 4000자

#### ShellBgTool (백그라운드 실행)

```kotlin
class ShellBgTool(sandbox: SandboxManager, registry: CommandRegistry)
```

- **기능**: `nohup sh -c '...' > /tmp/bg_xxx.log 2>&1 &` 패턴으로 백그라운드 실행
- **PID 추적**: `/tmp/bg_xxx.pid` 파일로 PID 저장
- **CommandRegistry 등록**: jobId, PID, logFile 트래킹
- **사용 사례**: 대용량 다운로드, 패키지 설치, 빌드 등 장시간 작업

#### ShellCheckTool (상태 확인)

- **프로세스 확인**: `kill -0 ${pid}` 로 프로세스 생존 확인
- **로그 조회**: `tail -c 2000 ${logFile}`로 최근 출력 확인
- **상태 자동 업데이트**: 프로세스 종료 감지 시 BACKGROUNDED → COMPLETED

#### ShellKillTool (작업 중지)

- **단계적 종료**: SIGTERM → 1초 대기 → SIGKILL (프로세스가 살아있으면)
- **레지스트리 갱신**: KILLED 상태로 업데이트

#### FileReadTool / FileWriteTool

- **기준 디렉토리**: `context.filesDir` (앱 내부 저장소)
- **읽기 제한**: 최대 8000자
- **쓰기**: 부모 디렉토리 자동 생성 (`mkdirs()`)

#### MemoryReadTool / MemoryUpdateTool

- **읽기 섹션**: `identity`, `user_profile`, `task_queue`, `recent_episodes`
- **수정 섹션**: `identity`, `user_profile`
- LLM이 자신의 정체성과 사용자 프로필을 스스로 업데이트할 수 있음

#### TaskAddTool / TaskCompleteTool

- **task_add**: 할 일 추가 (title, description, priority[0~2])
- **task_complete**: 작업 ID로 완료 표시
- LLM이 자율적으로 작업 계획을 수립하고 관리

#### NotifyTool (사용자 알림)

```kotlin
class NotifyTool(private val onNotify: (String) -> Unit)
```

- **핵심 역할**: LLM이 사용자에게 최종 응답을 전달하는 유일한 통로
- **콜백**: `addChatMessage("assistant", msg)`를 통해 채팅 UI에 메시지 추가
- AgenticLoop에서 `notify_user` 호출 시 즉시 루프를 종료

---

## 5. LLM 엔진 분석

### 5.1 LlmEngine - NPU 추론 래퍼

```kotlin
class LlmEngine {
    private val engine = NpuLlmEngine()  // 네이티브 엔진

    suspend fun loadModel(context, modelPath, config): Boolean
    suspend fun generate(prompt, config, grammar): String
    fun updateSamplingParams(config: GenerateConfig)
    fun getPerf(): PerfInfo
    fun stop() / fun release()
}
```

`NpuLlmEngine`은 `npu-llm-engine` 모듈의 네이티브 래퍼다. 내부적으로 llama.cpp의 Hexagon NPU 백엔드(ggml-hexagon)를 사용한다.

**모델 로딩 흐름**:

```
LlmEngine.loadModel()
  → NpuLlmConfig(modelPath, contextSize, batchSize, ...)
  → NpuLlmEngine.init(context, config)
  → ggml-hexagon 초기화
  → HTP 세션 생성 (ndev개)
  → 모델 가중치를 NPU로 로드
```

**추론 흐름**:

```
LlmEngine.generate(prompt, config, grammar)
  → updateSamplingParams(config)   // 생성 파라미터 적용
  → engine.generate(prompt, maxTokens, grammar)  // NPU 추론
  → GBNF 문법 기반 구조화 출력
```

### 5.2 ModelConfig - 모델 파라미터

```kotlin
data class ModelConfig(
    val nGpuLayers: Int = 99,       // NPU 오프로드 레이어 수 (99 = 전부)
    val nCtx: Int = 4096,           // 컨텍스트 윈도우 크기
    val nThreads: Int = 4,          // CPU 스레드 수
    val nBatch: Int = 512,          // 배치 크기
    val flashAttn: Boolean = true,  // 플래시 어텐션 활성화
    val kvCacheType: String = "q8_0" // KV 캐시 양자화 ("f16", "q8_0", "q4_0")
)
```

### 5.3 GenerateConfig - 생성 프리셋

| 프리셋 | maxTokens | temperature | topK | 용도 |
|-------|-----------|-------------|------|------|
| `TOOL_CALLING` | 512 | 0.1 | 10 | 도구 호출 전용 (정확한 JSON 출력) |
| `AGENT` | 1024 | 0.1 | 10 | 에이전틱 루프 (도구 + 텍스트) |
| `CHAT` | 1024 | 0.8 | 40 | 자유 대화 (Settings UI용) |

에이전틱 루프에서는 항상 `AGENT` 프리셋을 사용한다 (낮은 temperature로 결정론적 도구 호출).

### 5.4 AgentModelRegistry - 지원 모델

| 모델 | 크기 | 양자화 | 파일 크기 | n_ctx | ndev | 타임아웃 | 특징 |
|------|------|--------|----------|-------|------|---------|------|
| **Qwen2.5 3B** (기본) | 3B | Q4_0 | 1.8GB | 4096 | 1 | 15분 | 한국어 최우수, 속도/품질 균형 |
| **Phi-4 Mini 3.8B** | 3.8B | Q4_K_M | 2.3GB | 4096 | 2 | 15분 | 추론/수학 최강, 영어 중심 |
| **Yi-1.5 6B** | 6B | Q4_K_M | 3.5GB | 2048 | 2 | 30분 | 최고 품질, 메모리 제한 |

`ndev`는 Hexagon NPU의 HTP 세션 수를 나타낸다. 모델 가중치 ~2GB당 1개의 세션이 필요하다.

### 5.5 ModelDownloader - 모델 다운로드

- **저장 경로**: `${context.filesDir}/models/`
- **다운로드 방식**: HttpURLConnection + 8KB 버퍼 스트리밍
- **임시 파일**: `.tmp` 확장자 → 완료 후 rename
- **진행률 콜백**: `onProgress: (Float) -> Unit`

### 5.6 PerfInfo - 성능 메트릭

```kotlin
data class PerfInfo(
    val ppTokPerSec: Float,       // Prompt Processing 속도 (tok/s)
    val tgTokPerSec: Float,       // Text Generation 속도 (tok/s)
    val nPromptTokens: Int,       // 프롬프트 토큰 수
    val nGeneratedTokens: Int,    // 생성된 토큰 수
    val loadTimeMs: Float         // 모델 로딩 시간 (ms)
)
```

---

## 6. 메모리 시스템

### 6.1 전체 구조 - 3층 메모리 아키텍처

인지 과학의 메모리 모델에서 영감을 받은 3층 구조다:

```
┌────────────────────────────────────────────────┐
│                MemoryManager                    │
│   (메모리 통합 관리 + 프롬프트 빌드)            │
├────────────────┬───────────────┬───────────────┤
│   CoreMemory   │ EpisodicMemory│ ProceduralMem │
│   (핵심 기억)  │ (에피소드 기억)│ (절차 기억)   │
│                │               │               │
│ - 정체성       │ - SQLite DB   │ - JSON 파일   │
│ - 사용자 프로필│ - 대화 이력   │ - 학습된 절차  │
│ - 할 일 목록   │ - 도구 결과   │ - 성공/실패 횟수│
│                │ - 하트비트    │ - 신뢰도 점수  │
├────────────────┴───────────────┴───────────────┤
│         저장소: ${filesDir}/agent-memory/        │
└────────────────────────────────────────────────┘
```

### 6.2 CoreMemory - 핵심 메모리

**저장 파일**:
- `core/IDENTITY.md` - 에이전트 정체성
- `core/USER_PROFILE.md` - 사용자 프로필
- `core/TASK_QUEUE.json` - 할 일 큐

**기본 정체성**:

```
너는 NPU Agent이다. Galaxy S25 Ultra의 NPU에서 구동되는 자율 AI 에이전트이다.
너는 리눅스 샌드박스(Ubuntu)를 자유롭게 조작할 수 있다.
너는 사용자의 요청에 응답하고, 사용자가 없을 때도 할 일을 스스로 판단하고 행동한다.
행동이 필요 없으면 NO_ACTION을 출력한다.
```

**할 일 관리 (AgentTask)**:

```kotlin
data class AgentTask(
    val id: String,            // UUID 앞 8자
    val title: String,
    val status: String,        // pending, in_progress, done, failed
    val priority: Int,         // 0=normal, 1=high, 2=urgent
    val createdAt: Long,
    val description: String
)
```

**프롬프트 블록 생성** (`toPromptBlock()`):

```
## 너의 정체성
{IDENTITY.md 내용}

## 사용자 프로파일
{USER_PROFILE.md 내용}

## 현재 할 일
- [pending] 작업 제목 (우선순위: 1)
  작업 상세 설명
```

### 6.3 EpisodicMemory - 에피소드 메모리 (SQLite)

```sql
CREATE TABLE episodes (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    timestamp INTEGER NOT NULL,
    type TEXT NOT NULL,        -- "chat", "heartbeat", "tool_result", "action"
    role TEXT NOT NULL,        -- "user", "assistant", "system", "tool"
    content TEXT NOT NULL,
    summary TEXT,
    metadata TEXT
);
CREATE INDEX idx_episodes_time ON episodes(timestamp);
CREATE INDEX idx_episodes_type ON episodes(type);
```

**제공 기능**:
- `addEpisode()` - 에피소드 기록
- `getRecentEpisodes(limit)` - 최근 N개 조회
- `getEpisodesByType(type, limit)` - 유형별 조회
- `searchByKeyword(keyword)` - 키워드 검색
- `pruneOldEpisodes(keepDays=30)` - 30일 이상 에피소드 정리

**컨텍스트 블록** (`toRecentContextBlock()`):

```
## 최근 활동
[14:32][chat][user] 홈 디렉토리가 어디야?
[14:32][tool_result][tool] /root
[14:32][chat][assistant] 홈 디렉토리는 /root입니다.
```

### 6.4 ProceduralMemory - 절차 메모리

학습된 절차를 JSON으로 저장한다:

```kotlin
data class Procedure(
    val name: String,
    val steps: List<String>,
    val successCount: Int,
    val failureCount: Int,
    val lastFailureReason: String?,
    val learnedFix: String?,
    val confidence: Float           // 0.0 ~ 1.0
)
```

- **신뢰도 계산**: `successCount / (successCount + failureCount)`
- **성공/실패 기록**: `recordSuccess()`, `recordFailure(reason)`
- **빈도 기반 조회**: `getFrequentProcedures(limit)`
- 현재 ProceduralMemory는 프롬프트에 직접 포함되지 않지만, 향후 절차 추천 등에 활용 가능

### 6.5 MemoryManager - 통합 관리

```kotlin
class MemoryManager(context: Context) {
    val core = CoreMemory(memoryDir)
    val episodic = EpisodicMemory(context)
    val procedural = ProceduralMemory(memoryDir)

    fun buildSystemPrompt(): String     // core.toPromptBlock()
    fun buildContextBlock(): String     // 하트비트 요약 + 최근 활동
    fun onChatMessage(role, content)    // 대화 기록
    fun onHeartbeatResult(action, result) // 하트비트 결과 기록
    fun onToolResult(toolName, result)  // 도구 결과 기록
}
```

---

## 7. 샌드박스 시스템

### 7.1 SandboxManager - 세션 관리

```kotlin
class SandboxManager(private val context: Context) {
    fun createSession(scope, rows=40, cols=120): PtySession
    fun getCurrentSession(): PtySession?
    fun closeSession()
    fun isRootfsInstalled(): Boolean
}
```

**세션 생성 분기**:

```
rootfs 설치됨?
├── Yes → proot + Ubuntu rootfs
│   cmd: /data/app/.../lib/arm64/libproot.so
│   args: -r ${rootfsDir} -0 -b /dev -b /proc -b /sys
│         -w /root --link2symlink --kill-on-exit
│         /bin/bash --login
│   env: HOME=/root, TERM=xterm-256color, PATH=...,
│        PROOT_LOADER=libproot_loader.so, LD_LIBRARY_PATH=...
│
└── No → Android 셸 폴백
    cmd: /system/bin/sh -l
    env: HOME=${filesDir}, TERM=xterm-256color
```

**proot 바이너리 위치**: 네이티브 라이브러리 디렉토리(`nativeLibraryDir`)에 `libproot.so`로 배포. Android linker가 `libtalloc.so`를 같은 네임스페이스에서 찾을 수 있도록 `useLegacyPackaging = true`를 설정한다.

### 7.2 PtySession - PTY 세션 및 명령 실행

PTY(Pseudo-Terminal)를 JNI로 생성하여 실제 터미널 환경을 제공한다.

**핵심 설계 결정 (주석에 명시된 FIX)**:

| FIX # | 문제 | 해결 |
|-------|------|------|
| #1 | 이전 명령 출력이 다음 명령에 오염 | `replay=0` (SharedFlow에 이전 값 캐시 없음) |
| #2 | 타임아웃을 성공으로 처리 | 명시적 `CommandStatus.TIMED_OUT` 반환 |
| #3 | 대량 출력 시 SharedFlow 버퍼 데드락 | `BufferOverflow.DROP_OLDEST` |
| #4 | 외부 취소 시 collector 미정리 | `try-finally`로 모든 경로에서 collector cancel |
| #5 | 명령 전송과 collector 구독 경쟁 | `onSubscription { collectorReady.complete() }` |
| #6 | 타임아웃 후 프로세스 미정리 | Ctrl+C (0x03) 전송 + 500ms 대기 |
| #7 | 대량 출력으로 OOM | outputBuffer 512KB 캡 |
| #8 | 타임스탬프 마커 충돌 | UUID 기반 마커 `___DONE_cmd_xxx___` |
| #9 | 이전 세션 리소스 누수 | 새 세션 생성 전 기존 세션 close |
| #10 | 에코된 명령에서 마커 오감지 | `\n` 뒤에 마커가 있는 경우만 인식 |
| #11 | 에코 텍스트의 마커와 실제 마커 혼동 | 줄바꿈 기반 마커 위치 탐색 |

**명령 실행 프로토콜**:

```
1. UUID 기반 commandId 생성 (cmd_xxxxxxxx)
2. 완료 마커 생성: ___DONE_cmd_xxxxxxxx___
3. SharedFlow collector를 먼저 구독 (onSubscription 동기화)
4. PTY에 "$command; echo $marker\n" 전송
5. collector에서 마커가 자기 줄(\n 뒤)에 나타나면 수집 중단
6. 타임아웃 시 Ctrl+C(0x03) 전송하여 프로세스 정리
7. 에코 제거 + ANSI 이스케이프 시퀀스 제거 후 반환
```

### 7.3 PtyNative - JNI 인터페이스

```kotlin
object PtyNative {
    external fun nativeCreateSubprocess(
        cmd: String, args: Array<String>?, workDir: String,
        envVars: Array<String>?, rows: Int, cols: Int
    ): Int  // fd 반환

    external fun nativeResizeWindow(fd: Int, rows: Int, cols: Int)
    external fun nativeClose(fd: Int)
    external fun nativeWaitFor(pid: Int): Int
    external fun nativeSetLogPath(path: String)
}
```

`libpuagent_pty.so` 네이티브 라이브러리를 로드하며, `forkpty()` 시스템 콜로 pseudo-terminal을 생성한다.

### 7.4 RootfsInstaller - Ubuntu rootfs 설치

- **소스**: Ubuntu 24.04.4 (Noble) ARM64 base rootfs
- **URL**: `https://cdimage.ubuntu.com/ubuntu-base/releases/noble/release/ubuntu-base-24.04.4-base-arm64.tar.gz`
- **설치 검증**: `bin/bash` 파일 존재 여부
- **순수 Java tar 파서**: Android toybox의 tar가 hard link를 지원하지 않으므로, GZIPInputStream + 수동 tar 헤더 파싱을 구현
- **Hard link 처리**: Android 앱 디렉토리에서 hard link가 불가하므로 symlink로 자동 변환
- **진행률**: 다운로드 0~0.9, 추출 0.9~1.0

### 7.5 CommandRegistry - 명령 수명 주기 관리

```kotlin
enum class CommandStatus {
    RUNNING,        // PTY에서 실행 중
    COMPLETED,      // 마커 감지, 정상 완료
    TIMED_OUT,      // 타임아웃 초과, Ctrl+C로 중단
    FAILED,         // PTY 오류 또는 세션 종료
    KILLED,         // shell_kill로 강제 종료
    BACKGROUNDED    // shell_bg로 백그라운드 실행 중
}
```

- **최대 엔트리**: 50개 (`MAX_ENTRIES`)
- **최대 수명**: 1시간 (`MAX_AGE_MS`)
- **자동 정리**: `cleanup()`으로 만료 엔트리 제거, 초과 시 오래된 완료 엔트리부터 삭제
- **ConcurrentHashMap**: 스레드 안전 보장

---

## 8. 이벤트 시스템

### 8.1 EventBus 구조

```kotlin
sealed class AgentEvent {
    data class UserChat(val message: String)          // 사용자 채팅
    data class ShellOutput(val output: String)         // 셸 비동기 출력
    data class ShellProcessExit(val exitCode: Int)     // 셸 프로세스 종료
    data class FileChanged(val path: String)           // 파일 변경 감지
    data class ScheduledTask(val taskId: String)       // 스케줄 태스크
    object Heartbeat                                   // 수동 하트비트
    object Stop                                        // 에이전트 정지
}

object EventBus {
    private val _events = MutableSharedFlow<AgentEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<AgentEvent> = _events

    suspend fun emit(event: AgentEvent)      // suspend 발행
    fun tryEmit(event: AgentEvent): Boolean  // 비suspend 발행
}
```

**설계 포인트**:
- **SharedFlow** 기반 (replay=0, buffer=64)
- `tryEmit()`으로 UI 스레드에서 논블로킹 이벤트 발행
- `events.first()`로 이벤트 루프에서 대기

**이벤트 흐름도**:

```
[ChatScreen]  ──sendMessage──→  [EventBus.tryEmit(UserChat)]
                                         │
                                         ▼
[AgentController.startEventLoop()]  ←── events.first()
         │
         ├── UserChat   → handleUserChat()  → AgenticLoop.run()
         ├── ShellOutput → handleShellOutput() → AgenticLoop.run()
         ├── Stop        → stop()
         └── null (3분)  → handleHeartbeat() → AgenticLoop.run()
```

**미래 확장 이벤트**: `FileChanged`, `ScheduledTask`, `ShellProcessExit`는 sealed class에 정의되어 있지만 현재 이벤트 루프에서 아직 핸들링되지 않는다. 향후 파일 감시, 스케줄링, 프로세스 관리 등의 기능 확장을 위한 준비다.

---

## 9. 서비스 아키텍처

### 9.1 AgentForegroundService

```kotlin
class AgentForegroundService : Service() {
    fun start(context: Context)   // startForegroundService() 호출
    fun stop(context: Context)    // stopService() 호출
}
```

**핵심 기능**:
- **포그라운드 서비스**: `FOREGROUND_SERVICE_SPECIAL_USE` 타입으로 백그라운드 실행 유지
- **WakeLock**: `PARTIAL_WAKE_LOCK`으로 CPU 활성 유지 (최대 10시간)
- **START_STICKY**: 시스템에 의해 종료되어도 자동 재시작
- **알림 채널**: `IMPORTANCE_LOW` (소리 없음)

**생명주기**:

```
앱 시작
  └── MainViewModel.initializeAgent()
       └── (현재 AgentForegroundService.start()는 별도 트리거 필요)

에이전트 동작 중:
  ├── WakeLock 보유 (CPU 활성)
  ├── 포그라운드 알림 표시 "AI 에이전트 동작 중"
  └── AgentController.startEventLoop() 실행 중

앱 종료:
  └── MainViewModel.onCleared() → agentController.release()
```

### 9.2 NpuAgentApplication - 앱 초기화

```kotlin
class NpuAgentApplication : Application() {
    override fun onCreate() {
        AppLogger.init(this)                    // 로그 파일 초기화
        initializeNpu()                         // Hexagon NPU 라이브러리 추출 + 환경변수
        requestBatteryOptimizationExemption()    // 배터리 최적화 면제 요청
    }
}
```

- **NPU 초기화**: `NpuInitializer.initialize()`로 HTP 라이브러리를 APK에서 추출하고 환경변수를 설정
- **Hexagon 지원 확인**: `NpuInitializer.isHexagonSupported()`로 디바이스 호환성 검사
- **HTP 세션 수 설정**: `NpuInitializer.setSessionCount(model.ndev)`로 모델 크기에 맞는 NPU 세션 수 설정

---

## 10. UI 계층

### 10.1 화면 구조

```
MainActivity
  └── MaterialTheme (darkColorScheme)
       └── MainScreen
            ├── NavigationBar (하단 탭)
            │   ├── Chat (Email 아이콘)
            │   ├── Terminal (Build 아이콘)
            │   └── Settings (Settings 아이콘)
            │
            └── NavHost
                ├── ChatScreen        ← AgentController
                ├── TerminalScreen    ← PtySession
                └── SettingsScreen    ← SettingsViewModel
```

### 10.2 ChatScreen

**구성 요소**:
1. **AgentStateBar** (상단): 에이전트 상태 표시 (색상 + 레이블 + 인디케이터 점)
2. **LazyColumn** (중앙): 메시지 목록 (자동 스크롤)
3. **ChatInputRow** (하단): 텍스트 입력 + 전송 버튼 + 중지 버튼

**메시지 역할별 UI**:

| 역할 | 표시 방식 |
|------|----------|
| `user` | 오른쪽 정렬, Primary 색상 버블 (16dp 라운드) |
| `assistant` | 왼쪽 정렬, SurfaceVariant 색상 버블 |
| `system` | 중앙 정렬, Tertiary 색상 소형 텍스트 |
| `status` | 중앙 정렬, Outline 색상 소형 텍스트 |

**에이전트 상태별 색상**:

| 상태 | 배경 | 인디케이터 |
|------|-----|-----------|
| IDLE | surfaceVariant | outline |
| LOADING | secondaryContainer | secondary |
| THINKING | primaryContainer | primary |
| ACTING | tertiaryContainer | tertiary |
| HEARTBEAT | secondaryContainer | secondary |
| STOPPED | errorContainer | error |

### 10.3 TerminalScreen

- **터미널 에뮬레이터**: 검은 배경(0x0D0D0D) + 녹색 텍스트(0x00FF41)
- **PtySession.outputFlow 직접 collect**: `collectAsState` 대신 `LaunchedEffect`에서 직접 Flow를 수집하여 빠른 출력도 누락 없이 표시
- **입력**: `$` 프롬프트 + TextField + 전송 버튼 / IME Send 액션
- **에러 표시**: `[PTY`로 시작하는 라인은 빨간색(0xFF6B6B)

### 10.4 SettingsScreen

**설정 항목**:

| 카테고리 | 항목 | UI 컨트롤 |
|---------|------|----------|
| 모델 선택 | 3개 모델 중 선택 | RadioButton Card |
| ModelConfig | n_ctx (2048/4096) | FilterChip |
| | n_threads (1~8) | Slider |
| | n_batch (128/256/512/1024) | FilterChip |
| | flash_attn | Switch |
| | kv_cache_type (f16/q8_0/q4_0) | FilterChip |
| GenerateConfig | max_tokens (64~4096) | Slider |
| | temperature (0~2) | Slider |
| | top_k (1~100) | Slider |
| | top_p (0~1) | Slider |
| | seed | TextField + 랜덤 버튼 |
| 제어 | 에이전트 시작/중지 | Button |

**설정 저장**: SharedPreferences ("agent_settings")에 영속 저장

### 10.5 MainViewModel - 초기화 흐름

```kotlin
fun initializeAgent(settingsViewModel) {
    1. 모델 파일 확인 → 없으면 다운로드 (진행률 표시)
    2. rootfs 확인 → 없으면 설치 (진행률 표시)
    3. NpuInitializer.setSessionCount(model.ndev)  // HTP 세션 수 설정
    4. agentController.initialize(modelPath, modelConfig)
    5. _isInitialized = true
}
```

---

## 11. 외부 연동 가능성 분석

### 11.1 watch_aibo 프로젝트 개요

`watch_aibo`는 TicWatch Pro 5 Enduro(Wear OS 4)에서 구동되는 로봇 눈 표현 앱이다. 핵심 구성:

| 컴포넌트 | 역할 |
|---------|------|
| `EmotionEngine` | 감정 상태 관리 + 보간 처리 |
| `Emotion` enum | 12가지 감정 (NEUTRAL, HAPPY, ANGRY, SAD, SURPRISED, SLEEPY, CURIOUS, LOVE, DIZZY, DEAD, STAR, GROOVE) |
| `BehaviorController` | 성격 모드 + 행동 파라미터 관리 |
| `EyeRenderer` | Canvas 기반 눈 렌더링 |
| `BlinkController` | 깜빡임 제어 |
| `GazeController` | 시선 제어 |

### 11.2 연동 아키텍처 설계 (제안)

```
┌──────────────────────┐       BLE/GATT        ┌──────────────────────┐
│  Galaxy S25 Ultra    │ ◄──────────────────────► │  TicWatch Pro 5      │
│  (NPU Agent)         │                         │  (watch_aibo)        │
│                      │                         │                      │
│  AgentController     │   EmotionCommand        │  BleCommandReceiver  │
│       │              │   (JSON over BLE)       │       │              │
│  AgenticLoop         │                         │  EmotionEngine       │
│       │              │   ← HeartRateData       │       │              │
│  EmotionTool  ───────┼──────────────────────── │  BehaviorController  │
│  (새 도구)           │   ← SensorData          │       │              │
│                      │                         │  EyeRenderer         │
└──────────────────────┘                         └──────────────────────┘
```

### 11.3 NPU Agent 측 확장 포인트

#### 확장 포인트 1: 새로운 Tool 추가 - EmotionTool

가장 자연스러운 연동 방식은 새로운 `Tool` 구현체를 추가하는 것이다:

```kotlin
// 제안: agent/tools/EmotionTool.kt
class EmotionTool(private val bleController: BleController) : Tool {
    override val name = "set_emotion"
    override val description = "워치 로봇눈의 감정을 변경합니다."
    override val parametersSchema = """
        {"type": "object", "properties": {
            "emotion": {"type": "string", "enum": [
                "NEUTRAL","HAPPY","ANGRY","SAD","SURPRISED",
                "SLEEPY","CURIOUS","LOVE","DIZZY","DEAD","STAR","GROOVE"
            ]},
            "duration_ms": {"type": "integer", "description": "감정 유지 시간(ms)"}
        }, "required": ["emotion"]}
    """

    override suspend fun execute(args: JSONObject): ToolResult {
        val emotion = args.getString("emotion")
        val duration = args.optInt("duration_ms", 3000)
        bleController.sendEmotionCommand(emotion, duration)
        return ToolResult(true, "감정 변경: $emotion (${duration}ms)")
    }
}
```

**AgentController에 등록하면 자동으로 동작한다**:

```kotlin
// AgentController.initialize() 내부
val tools = listOf(
    ShellTool(sandbox, commandRegistry),
    // ... 기존 도구들 ...
    EmotionTool(bleController)  // ← 추가하면 끝
)
toolRouter = ToolRouter(tools)
```

이렇게 하면 LLM이 대화 맥락에서 자율적으로 `set_emotion` 도구를 호출하여 워치의 로봇눈 표정을 제어할 수 있다.

#### 확장 포인트 2: AgenticLoop 문법 확장

현재 ACTION_GRAMMAR에 새 도구 이름을 추가해야 한다:

```kotlin
// AgenticLoop.kt의 ACTION_GRAMMAR에 추가
action-name ::= "shell" | ... | "task_complete" | "set_emotion"
```

#### 확장 포인트 3: EventBus를 통한 워치 → 폰 통신

EventBus에 이미 확장 준비된 이벤트 타입이 있다:

```kotlin
sealed class AgentEvent {
    // 기존 이벤트들...

    // 워치 연동용 추가 제안:
    data class WatchSensorData(val heartRate: Int, val steps: Int) : AgentEvent()
    data class WatchInteraction(val type: String) : AgentEvent()
}
```

워치에서 BLE로 전송된 심박수, 걸음 수 등의 데이터를 EventBus에 주입하면, AgentController의 이벤트 루프가 이를 처리할 수 있다.

#### 확장 포인트 4: 메모리 시스템 활용

CoreMemory의 사용자 프로필에 워치 센서 데이터를 누적할 수 있다:

```kotlin
// MemoryManager에 추가
fun onWatchSensorData(heartRate: Int, activity: String) {
    val info = "사용자 현재 상태: 심박수 ${heartRate}bpm, 활동: $activity"
    episodic.addEpisode("sensor", "system", info)
}
```

이 데이터가 프롬프트에 포함되면 LLM이 사용자의 현재 상태를 인지하고 적절한 감정 표현을 선택할 수 있다.

#### 확장 포인트 5: 하트비트를 통한 자율 감정 표현

현재 3분 간격 하트비트 메커니즘이 이미 존재한다. 하트비트 시 LLM이 워치 센서 데이터를 참고하여 자율적으로 감정을 변경할 수 있다:

```
하트비트 프롬프트에 추가:
"워치 센서: 심박수 110bpm (운동 중), 걸음 수 3500. 적절한 감정을 표현하세요."
→ LLM이 set_emotion("HAPPY") 호출
→ BLE로 워치에 전송
→ 로봇눈이 기쁨 표정으로 변경
```

### 11.4 watch_aibo 측 확장 포인트

#### BLE 서비스 추가 (watch_aibo에 구현 필요)

```kotlin
// watch_aibo에 추가할 BLE GATT Server
class EmotionBleService : Service() {
    companion object {
        val SERVICE_UUID = UUID.fromString("...")
        val EMOTION_CHAR_UUID = UUID.fromString("...")
    }

    // BLE Characteristic Write 수신 → EmotionEngine에 전달
    fun onEmotionReceived(emotion: String, durationMs: Int) {
        emotionEngine.setEmotion(
            Emotion.valueOf(emotion),
            EmotionPriority.INTERACTION  // 최고 우선순위
        )
    }
}
```

#### BehaviorController 확장

현재 `BehaviorController`는 시간대 기반 성격(CURIOUS_PUPPY, PRANKSTER, CALM_CAT, SLEEPY)과 센서 데이터로 행동 파라미터를 관리한다. LLM의 감정 명령을 `INTERACTION` 우선순위로 처리하면 LLM이 기본 행동을 오버라이드할 수 있다.

### 11.5 BLE 통신 프로토콜 제안

```json
// 폰 → 워치 (EmotionCommand)
{
    "type": "emotion",
    "emotion": "HAPPY",
    "duration_ms": 3000,
    "transition_ms": 300
}

// 워치 → 폰 (SensorReport)
{
    "type": "sensor",
    "heart_rate": 72,
    "steps": 1500,
    "battery": 85,
    "interaction": "double_tap"  // 사용자 인터랙션 이벤트
}
```

### 11.6 필요 권한 추가

```xml
<!-- AndroidManifest.xml에 추가 필요 -->
<uses-permission android:name="android.permission.BLUETOOTH" />
<uses-permission android:name="android.permission.BLUETOOTH_ADMIN" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
<uses-permission android:name="android.permission.BLUETOOTH_SCAN" />
```

### 11.7 연동 시 고려사항

1. **BLE 전력 효율**: 워치의 배터리 수명을 위해 BLE 통신 간격을 최적화해야 한다 (예: 센서 데이터는 30초~1분 간격)
2. **오프라인 동작**: BLE 연결이 끊어져도 양쪽 앱이 독립적으로 동작해야 한다
3. **watch_aibo의 Wi-Fi/BT 충돌**: 개발 시 ADB(Wi-Fi)와 BT를 동시에 사용할 수 없는 TicWatch의 제약이 있음
4. **감정 전환 부드러움**: `EmotionEngine`의 보간 시스템이 이미 존재하므로, BLE 명령은 목표 감정만 전달하면 워치가 부드러운 전환을 처리한다
5. **문법 크기 제약**: GBNF 문법에 도구를 추가하면 문법 크기가 증가하여 소형 LLM의 토큰 생성 속도에 영향을 줄 수 있다

---

## 12. 시스템 프롬프트/도구 정의 분석

### 12.1 시스템 프롬프트 구조

시스템 프롬프트는 `AgenticLoop.buildSystemPrompt()`에서 생성되며, 여러 계층으로 구성된다:

```
[Layer 1] CoreMemory.toPromptBlock()
  ├── "## 너의 정체성" + IDENTITY.md 내용
  ├── "## 사용자 프로파일" + USER_PROFILE.md 내용
  └── "## 현재 할 일" + 미완료 태스크 목록

[Layer 2] 필수 규칙
  ├── "모든 응답은 반드시 <tool_call> 형식의 도구 호출로 수행하세요."
  └── "사용자에게 말할 때는 notify_user 도구를 사용하세요."

[Layer 3] ToolRouter.getToolDefinitions()
  └── <tools> 태그 내 모든 도구의 JSON 스키마

[Layer 4] 사용 예시
  ├── "사용자: 홈 디렉토리가 어디야?"
  └── "어시스턴트: <tool_call>{\"name\":\"shell\",...}</tool_call>"

[Layer 5] (하트비트 모드일 때만)
  └── "메모리와 할 일을 점검하세요. 행동이 필요 없으면 NO_ACTION을 출력하세요."
```

### 12.2 컨텍스트 블록 (별도 system 메시지로 주입)

```
[최근 하트비트 요약]
- heartbeat_response: 할 일 없음

[최근 활동]
[14:32][chat][user] 파이썬 설치해줘
[14:33][tool_result][tool] ...
```

### 12.3 전체 도구 스키마

LLM에게 제공되는 도구 정의 전문:

```json
<tools>
{"type": "function", "function": {"name": "shell", "description": "셸 명령 실행 (장시간 작업은 shell_bg 사용)", "parameters": {"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}}}

{"type": "function", "function": {"name": "shell_bg", "description": "백그라운드 실행 (장시간 작업용)", "parameters": {"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}}}

{"type": "function", "function": {"name": "shell_check", "description": "백그라운드 작업 상태 확인", "parameters": {"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}}}

{"type": "function", "function": {"name": "shell_kill", "description": "백그라운드 작업 중지", "parameters": {"type":"object","properties":{"id":{"type":"string"}},"required":["id"]}}}

{"type": "function", "function": {"name": "file_read", "description": "파일 내용을 읽습니다.", "parameters": {"type": "object", "properties": {"path": {"type": "string", "description": "읽을 파일 경로"}}, "required": ["path"]}}}

{"type": "function", "function": {"name": "file_write", "description": "파일에 내용을 작성합니다.", "parameters": {"type": "object", "properties": {"path": {"type": "string", "description": "파일 경로"}, "content": {"type": "string", "description": "작성할 내용"}}, "required": ["path", "content"]}}}

{"type": "function", "function": {"name": "memory_read", "description": "현재 메모리(정체성, 사용자 프로필, 할 일 목록)를 읽습니다.", "parameters": {"type": "object", "properties": {"section": {"type": "string", "description": "읽을 섹션: identity, user_profile, task_queue, recent_episodes"}}, "required": ["section"]}}}

{"type": "function", "function": {"name": "memory_update", "description": "메모리를 업데이트합니다 (정체성 또는 사용자 프로필).", "parameters": {"type": "object", "properties": {"section": {"type": "string", "description": "업데이트할 섹션: identity, user_profile"}, "content": {"type": "string", "description": "새 내용"}}, "required": ["section", "content"]}}}

{"type": "function", "function": {"name": "task_add", "description": "할 일 목록에 새 작업을 추가합니다.", "parameters": {"type": "object", "properties": {"title": {"type": "string", "description": "작업 제목"}, "description": {"type": "string", "description": "상세 설명"}, "priority": {"type": "integer", "description": "우선순위 0=보통, 1=높음, 2=긴급"}}, "required": ["title"]}}}

{"type": "function", "function": {"name": "task_complete", "description": "할 일 목록의 작업을 완료로 표시합니다.", "parameters": {"type": "object", "properties": {"task_id": {"type": "string", "description": "완료할 작업 ID"}}, "required": ["task_id"]}}}

{"type": "function", "function": {"name": "notify_user", "description": "사용자에게 알림을 보냅니다 (하트비트 중 중요한 발견이 있을 때).", "parameters": {"type": "object", "properties": {"message": {"type": "string", "description": "알림 내용"}}, "required": ["message"]}}}
</tools>
```

### 12.4 도구 호출 예시 (LLM에게 제공)

```
사용자: 홈 디렉토리가 어디야?
어시스턴트:
<tool_call>
{"name": "shell", "arguments": {"command": "pwd"}}
</tool_call>
```

### 12.5 하트비트 프롬프트

```
하트비트 점검: 할 일 목록과 메모리를 확인하세요.
행동이 필요 없으면 NO_ACTION을 출력하세요.
```

### 12.6 프롬프트 설계의 핵심 원칙

1. **도구 사용 강제**: "모든 응답은 반드시 `<tool_call>` 형식의 도구 호출로 수행하세요" - LLM이 텍스트만 출력하는 것을 방지
2. **notify_user 강제**: 사용자에게 말할 때는 반드시 `notify_user` 도구를 사용하도록 강제 (Phase 2 문법으로도 구조적으로 보장)
3. **NO_ACTION 옵션**: 하트비트에서 불필요한 행동을 방지하기 위한 안전장치
4. **컨텍스트 예산 관리**: MAX_PROMPT_CHARS = 6000으로 n_ctx=2048에서도 동작하도록 보수적으로 설정
5. **연속 파싱 에러 허용**: 2회까지 재시도 후 포기 (소형 LLM의 불안정성 대응)
6. **도구 출력 절단**: MAX_TOOL_OUTPUT_CHARS = 2000으로 토큰 예산 보호 (양끝 보존 절단)

---

## 부록: 파일 경로 요약

| 파일 | 절대 경로 |
|------|----------|
| AgentController.kt | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/agent/AgentController.kt` |
| AgenticLoop.kt | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/agent/AgenticLoop.kt` |
| EventBus.kt | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/agent/EventBus.kt` |
| Tool.kt | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/agent/Tool.kt` |
| ToolCallParser.kt | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/agent/ToolCallParser.kt` |
| ToolRouter.kt | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/agent/ToolRouter.kt` |
| LlmEngine.kt | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/engine/LlmEngine.kt` |
| MemoryManager.kt | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/memory/MemoryManager.kt` |
| PtySession.kt | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/sandbox/PtySession.kt` |
| SandboxManager.kt | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/sandbox/SandboxManager.kt` |
| MainViewModel.kt | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/ui/MainViewModel.kt` |
| build.gradle.kts | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/build.gradle.kts` |
| AndroidManifest.xml | `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/AndroidManifest.xml` |
