# NPU Agent (app-agent) 전체 아키텍처 & 모듈 구조 심층 분석

> 분석 기준: 2026-04-01 / `main` 브랜치 HEAD (`2e114e5`)
> 분석 대상: 프로젝트 루트 `/home/siusiu/sandbox3/npu-llm-sample`

---

## 1. 프로젝트 모듈 구조

### 1.1 Gradle 모듈 트리

```
npu-llm-sample (rootProject)
├── :app                 # 단순 챗봇 앱 (LLM 채팅 데모)
├── :app-agent           # AI 에이전트 앱 (본 분석의 주요 대상)
├── :npu-llm-engine      # NPU LLM 추론 엔진 라이브러리 (Android Library)
└── llama-cpp-src/       # 벤더 코드 (llama.cpp + ggml + Hexagon NPU 백엔드)
```

- `settings.gradle.kts`에서 `:app`, `:app-agent`, `:npu-llm-engine` 3개 모듈을 include
- `llama-cpp-src/`는 Gradle 모듈이 아닌 순수 C/C++ 소스 디렉토리 (CMake로 빌드)

### 1.2 모듈 역할 요약

| 모듈 | 유형 | 역할 |
|------|------|------|
| `:app` | `com.android.application` | 단순 LLM 채팅 데모 (`:npu-llm-engine` 의존) |
| `:app-agent` | `com.android.application` | **자율 AI 에이전트 앱** (`:npu-llm-engine` 의존) |
| `:npu-llm-engine` | `com.android.library` | NPU 추론 엔진 공유 라이브러리 (C++ 네이티브) |
| `llama-cpp-src/` | C/C++ 소스 | llama.cpp 벤더 코드 + Hexagon NPU 백엔드 |

### 1.3 모듈 간 의존성 그래프

```
┌─────────────┐     ┌─────────────┐
│    :app      │     │  :app-agent │
│  (chatbot)   │     │   (agent)   │
└──────┬───────┘     └──────┬──────┘
       │                    │
       │  implementation    │  implementation
       │                    │
       └───────┬────────────┘
               │
        ┌──────▼──────┐
        │:npu-llm-    │
        │  engine     │
        │ (library)   │
        └──────┬──────┘
               │ CMake (소스 빌드)
        ┌──────▼──────┐
        │ llama-cpp-  │
        │    src/     │
        │ (vendor C++)│
        └─────────────┘
```

---

## 2. 빌드 설정 상세

### 2.1 루트 프로젝트 (`build.gradle.kts`)

| 항목 | 값 |
|------|-----|
| AGP | 8.7.0 |
| Kotlin | 2.0.21 |
| Compose 컴파일러 플러그인 | 2.0.21 |

### 2.2 `:app-agent` 모듈 빌드 설정

| 항목 | 값 |
|------|-----|
| namespace | `com.example.npuagent` |
| compileSdk / targetSdk | 35 |
| minSdk | 28 |
| NDK ABI | `arm64-v8a` (단일 아키텍처) |
| CMake | `src/main/cpp/CMakeLists.txt` (PTY JNI 전용) |
| C++ STL | `c++_shared` |
| jniLibs useLegacyPackaging | `true` (proot이 nativeLibraryDir에서 .so를 찾기 위함) |

**외부 라이브러리 의존성**:

| 카테고리 | 라이브러리 | 버전 |
|---------|-----------|------|
| Android Core | `core-ktx` | 1.13.1 |
| Lifecycle | `lifecycle-runtime-ktx`, `lifecycle-viewmodel-compose` | 2.8.6 |
| Compose | BOM 2024.10.00, Material3 | - |
| Navigation | `navigation-compose` | 2.8.3 |
| Coroutines | `kotlinx-coroutines-android` | 1.7.3 |
| Activity | `activity-compose` | 1.9.3 |

### 2.3 `:npu-llm-engine` 모듈 빌드 설정

| 항목 | 값 |
|------|-----|
| 유형 | Android Library |
| namespace | `com.example.npullmengine` |
| CMake | `src/main/cpp/CMakeLists.txt` (llama.cpp 전체 빌드) |
| Hexagon SDK | 필수 (`HEXAGON_SDK_ROOT`) |
| ARM 최적화 | `-march=armv8.2-a+dotprod+i8mm`, LTO, `-O3` |

### 2.4 네이티브 라이브러리 의존성

**빌드 산출물 (CMake)**:

| 라이브러리 | 모듈 | 설명 |
|-----------|------|------|
| `libnpuagent_pty.so` | `:app-agent` | PTY 관리 JNI (forkpty, ioctl) |
| `libnpullmengine.so` | `:npu-llm-engine` | LLM 추론 엔진 (llama.cpp + Hexagon) |

**번들 바이너리 (jniLibs, `app-agent`)**:

| 파일 | 설명 |
|------|------|
| `libproot.so` | proot 바이너리 (DT_NEEDED 패치: `libtalloc.so.2` -> `libtalloc.so`) |
| `libproot_loader.so` | proot 로더 바이너리 |
| `libtalloc.so` | talloc 라이브러리 (proot 의존) |

**번들 HTP 스켈레톤 (assets, `npu-llm-engine`)**:

| 파일 | 설명 |
|------|------|
| `libggml-htp-v75.so` | Hexagon HTP v75 스켈레톤 |
| `libggml-htp-v79.so` | Hexagon HTP v79 스켈레톤 (Galaxy S25 Ultra 대응) |

---

## 3. app-agent 패키지 구조 매핑

### 3.1 패키지 트리

```
com.example.npuagent/
├── MainActivity.kt              # 22줄  - 앱 진입점
├── NpuAgentApplication.kt       # 66줄  - Application 클래스
│
├── agent/                       # 에이전트 코어 로직
│   ├── AgentController.kt       # 185줄 - 에이전트 생명주기 관리자
│   ├── AgenticLoop.kt           # 229줄 - LLM 추론 + 도구 호출 루프
│   ├── EventBus.kt              # 32줄  - 이벤트 버스 (SharedFlow)
│   ├── HeartbeatScheduler.kt    # 32줄  - 자율 행동 스케줄러
│   ├── Tool.kt                  # 13줄  - 도구 인터페이스
│   ├── ToolCallParser.kt        # 54줄  - LLM 출력 파서
│   ├── ToolRouter.kt            # 47줄  - 도구 라우팅 + 실행
│   └── tools/                   # 구체적 도구 구현
│       ├── ShellTool.kt         # 39줄  - 셸 명령 실행
│       ├── FileTools.kt         # 55줄  - 파일 읽기/쓰기
│       ├── MemoryTools.kt       # 80줄  - 메모리 CRUD
│       ├── TaskTools.kt         # 47줄  - 할 일 관리
│       └── NotifyTool.kt        # 28줄  - 사용자 알림
│
├── engine/                      # LLM 엔진 래퍼 (app-agent 전용)
│   ├── LlmEngine.kt             # 90줄  - NpuLlmEngine 어댑터
│   ├── AgentModelRegistry.kt    # 64줄  - 지원 모델 레지스트리
│   ├── GenerateConfig.kt        # 38줄  - 생성 설정 (CHAT / TOOL_CALLING 프리셋)
│   ├── ModelConfig.kt           # 21줄  - 모델 로딩 설정
│   ├── ModelDownloader.kt       # 94줄  - HuggingFace GGUF 다운로더
│   └── PerfInfo.kt              # 28줄  - 성능 메트릭스 DTO
│
├── memory/                      # 에이전트 메모리 시스템
│   ├── MemoryManager.kt         # 60줄  - 메모리 퍼사드
│   ├── CoreMemory.kt            # 136줄 - 장기 메모리 (정체성, 프로필, 태스크)
│   ├── EpisodicMemory.kt        # 129줄 - 에피소딕 메모리 (SQLite)
│   └── ProceduralMemory.kt      # 114줄 - 절차적 메모리 (학습된 패턴)
│
├── sandbox/                     # 리눅스 샌드박스
│   ├── SandboxManager.kt        # 107줄 - proot 세션 관리
│   ├── PtySession.kt            # 127줄 - PTY 세션 (읽기/쓰기/명령실행)
│   ├── PtyNative.kt             # 25줄  - JNI 브릿지 (네이티브 PTY)
│   └── RootfsInstaller.kt       # 253줄 - Ubuntu rootfs 다운로드/설치
│
├── service/                     # Android 서비스
│   └── AgentForegroundService.kt # 112줄 - 포그라운드 서비스 + WakeLock
│
├── ui/                          # Jetpack Compose UI
│   ├── MainScreen.kt            # 103줄 - 네비게이션 + 하단 탭
│   ├── MainViewModel.kt         # 110줄 - 앱 상태 관리
│   ├── ChatScreen.kt            # 272줄 - 채팅 UI
│   ├── TerminalScreen.kt        # 222줄 - 터미널 에뮬레이터 UI
│   ├── SettingsScreen.kt        # 419줄 - 설정 화면
│   └── SettingsViewModel.kt     # 121줄 - 설정 상태 관리
│
└── cpp/                         # 네이티브 코드
    └── pty_jni.cpp              # 157줄 - PTY forkpty/ioctl JNI
```

### 3.2 파일 규모 통계

| 패키지 | 파일 수 | 총 줄 수 | 평균 |
|--------|---------|---------|------|
| agent (코어) | 7 | 592 | 84.6 |
| agent/tools | 5 | 249 | 49.8 |
| engine | 6 | 335 | 55.8 |
| memory | 4 | 439 | 109.8 |
| sandbox | 4 | 512 | 128.0 |
| service | 1 | 112 | 112.0 |
| ui | 6 | 1,247 | 207.8 |
| 루트 | 2 | 88 | 44.0 |
| **합계** | **35 Kotlin** | **3,574** | **102.1** |

**600줄 제한 준수**: 모든 파일이 419줄 이하로 600줄 제한을 충족합니다.

---

## 4. npu-llm-engine 모듈 구조

### 4.1 Kotlin 레이어

```
com.example.npullmengine/
├── NpuLlmEngine.kt       # 175줄 - JNI 래퍼 + 엔진 수명 관리
├── NpuLlmConfig.kt       # 93줄  - 설정 data class + JSON 직렬화
├── NpuInitializer.kt     # 148줄 - Hexagon NPU 탐지 + HTP 라이브러리 추출
└── (PerfInfo)             # NpuLlmEngine.kt 내부 정의 (169-175줄)
```

### 4.2 C++ 네이티브 레이어

```
npu-llm-engine/src/main/cpp/
├── llm_engine.h           # 59줄  - EngineConfig, PerfInfo, LlmEngine 클래스
├── llm_engine.cpp          # 229줄 - llama.cpp 통합 (모델 로딩, 컨텍스트, 생성)
└── llm_jni.cpp            # 219줄 - JNI 브릿지 (JSON 파서 포함)
```

### 4.3 JNI 인터페이스 설계

```
Kotlin (NpuLlmEngine)              C++ (llm_jni.cpp)                C++ (llm_engine.cpp)
─────────────────────              ─────────────────                ──────────────────────
nativeInit(configJson)  ────────>  Java_..._nativeInit()  ───>  LlmEngine::loadModel()
                                   parseConfig(json)              LlmEngine::createContext()
                                   return engine pointer

nativeGenerate(ptr,     ────────>  Java_..._nativeGenerate() ->  LlmEngine::generate()
  prompt, maxTokens,               safeNewStringUTF()
  topK, topP, temp, seed)

nativeStop(ptr)         ────────>  Java_..._nativeStop()   ───>  LlmEngine::stop()
nativeRelease(ptr)      ────────>  Java_..._nativeRelease() -->  LlmEngine::release()
nativeGetPerf(ptr)      ────────>  Java_..._nativeGetPerf() -->  LlmEngine::getPerf()
```

**JNI 설계 특징**:
- **설정 전달**: JSON 문자열로 직렬화 (`NpuLlmConfig.toJson()` -> `parseConfig()`)
- **엔진 포인터**: `jlong`으로 C++ 객체 포인터를 Java 측에 보관 (`enginePtr`)
- **UTF-8 안전 변환**: `safeNewStringUTF()`로 4바이트 UTF-8을 서로게이트 페어로 변환
- **커스텀 JSON 파서**: 외부 라이브러리 의존 없이 수동 JSON 파싱 (`jsonStr`, `jsonInt`, `jsonFloat`, `jsonBool`)

---

## 5. llama-cpp-src 벤더 코드 구조

### 5.1 디렉토리 구성

```
llama-cpp-src/
├── ggml.c / ggml.h                # GGML 텐서 라이브러리 코어
├── ggml-alloc.c / ggml-alloc.h    # 메모리 할당기
├── ggml-backend.cpp / .h          # 백엔드 추상화 (CPU, NPU 등)
├── ggml-quants.c / .h             # 양자화 커널
├── ggml-cpu/                      # CPU 백엔드
│   └── arch/arm/                  # ARM64 NEON 최적화
├── ggml-hexagon/                  # Hexagon NPU 백엔드 (핵심!)
│   ├── ggml-hexagon.cpp           # Hexagon 메인 백엔드
│   ├── htp-drv.cpp / .h           # HTP 드라이버 (dlopen libcdsprpc.so)
│   └── htp/                       # HTP 스켈레톤
│       └── v73/                   # V73 IDL stub
├── llama.cpp / llama.h            # llama 모델 로더/추론 API
├── llama-*.cpp / .h               # llama 서브모듈 (vocab, batch, model 등)
├── common/                        # 유틸리티 (chat, sampling, jinja 등)
├── models/                        # 모델 아키텍처 구현
├── rn-*.cpp                       # React Native 래퍼 (rn-llama 기반)
└── unicode-data.cpp               # 유니코드 데이터
```

### 5.2 Hexagon NPU 통합 방식

```
libnpullmengine.so 빌드 시 ggml-hexagon 소스를 함께 컴파일:

  ggml-hexagon.cpp  ← Hexagon 백엔드 메인 (GGML 백엔드 인터페이스 구현)
  htp-drv.cpp       ← HTP 디바이스 드라이버 (dlopen("libcdsprpc.so"))
  htp_iface_stub.c  ← IDL 스텁 (build-scripts에서 사전 생성)

런타임 흐름:
  NpuInitializer.initialize()
  → assets에서 HTP .so 추출 → ADSP_LIBRARY_PATH 설정
  → System.loadLibrary("npullmengine")
  → htp-drv.cpp가 dlopen()으로 /vendor/lib64/libcdsprpc.so 로드
  → HTP 세션 생성 → NPU에 오프로드된 추론 실행
```

---

## 6. 데이터 흐름 분석

### 6.1 전체 데이터 흐름 다이어그램

```mermaid
sequenceDiagram
    participant User
    participant UI as ChatScreen/TerminalScreen
    participant VM as MainViewModel
    participant AC as AgentController
    participant EB as EventBus
    participant AL as AgenticLoop
    participant TR as ToolRouter
    participant LE as LlmEngine
    participant NE as NpuLlmEngine (JNI)
    participant SM as SandboxManager
    participant PTY as PtySession
    participant MM as MemoryManager

    User->>UI: 텍스트 입력
    UI->>AC: sendMessage(text)
    AC->>EB: tryEmit(UserChat)
    EB->>AC: events.collect()
    AC->>AL: run(userMessage=text)
    AL->>MM: buildContextBlock()
    AL->>MM: buildSystemPrompt()
    AL->>LE: generate(prompt, config)
    LE->>NE: updateSamplingParams() + generate()
    NE->>NE: nativeGenerate() [C++ llama.cpp]
    NE-->>LE: 생성된 텍스트
    LE-->>AL: LLM 출력
    AL->>AL: ToolCallParser.parse()

    alt 도구 호출 감지
        AL->>TR: execute(toolCall)
        TR->>SM: ShellTool.execute()
        SM->>PTY: executeCommand()
        PTY-->>SM: 명령 결과
        SM-->>TR: ToolResult
        TR-->>AL: ToolResult
        AL->>MM: onToolResult()
        Note over AL: 다음 턴으로 계속 (최대 5턴)
    else 텍스트 응답
        AL->>MM: onChatMessage("assistant", text)
        AL-->>AC: LoopResult
    end

    AC->>AC: addChatMessage()
    AC-->>UI: chatMessages (StateFlow)
    UI-->>User: 채팅 버블 표시
```

### 6.2 초기화 흐름

```
사용자: "에이전트 시작" 버튼 클릭
  │
  ▼
SettingsScreen
  → MainViewModel.initializeAgent(settingsViewModel)
    │
    ├── 1. 모델 다운로드 (필요 시)
    │   └── ModelDownloader.download(model, onProgress)
    │       → HuggingFace에서 GGUF 파일 다운로드
    │
    ├── 2. Rootfs 설치 (필요 시)
    │   └── RootfsInstaller.install(context, onProgress)
    │       → Ubuntu ARM64 rootfs tarball 다운로드 + Java 기반 tar.gz 추출
    │
    ├── 3. NPU HTP 세션 수 설정
    │   └── NpuInitializer.setSessionCount(model.ndev)
    │       → LM_GGML_HEXAGON_NDEV 환경변수 설정
    │
    └── 4. 에이전트 초기화
        └── AgentController.initialize(modelPath, modelConfig)
            ├── LlmEngine.loadModel()
            │   └── NpuLlmEngine.init(context, npuConfig)
            │       └── nativeInit(configJson)
            │           ├── LlmEngine::loadModel()
            │           └── LlmEngine::createContext()
            │
            ├── SandboxManager.createSession()
            │   └── PtyNative.nativeCreateSubprocess()
            │       └── proot -r ubuntu-rootfs /bin/bash
            │
            ├── ToolRouter 구성 (8개 도구 등록)
            ├── AgenticLoop 생성
            ├── EventBus 이벤트 루프 시작
            └── HeartbeatScheduler.start() (3분 간격)
```

### 6.3 에이전트 루프 (Agentic Loop) 상세

```
AgenticLoop.run()
  │
  ├── 1. 시스템 프롬프트 구성
  │   ├── CoreMemory.toPromptBlock() → 정체성 + 사용자 프로필 + 할 일
  │   ├── ToolRouter.getToolDefinitions() → 도구 스키마 (Qwen 2.5 형식)
  │   └── 하트비트 모드 추가 지시 (isHeartbeat 시)
  │
  ├── 2. 대화 기록 구성
  │   ├── MemoryManager.buildContextBlock() → 하트비트 요약 + 최근 에피소드
  │   └── 사용자 메시지 또는 하트비트 프롬프트
  │
  ├── 3. 프롬프트 빌드 (ChatML 형식)
  │   ├── <|im_start|>system ... <|im_end|>
  │   ├── <|im_start|>user ... <|im_end|>
  │   └── <|im_start|>assistant (모델이 여기서부터 생성)
  │   ※ 최대 9000자 슬라이딩 윈도우 (n_ctx=4096 대응)
  │
  ├── 4. LLM 추론 (generate)
  │   └── LlmEngine.generate(fullPrompt, config)
  │       ├── CHAT 모드: temp=0.8, topK=40, maxTokens=1024
  │       └── TOOL_CALLING 모드: temp=0.1, topK=10, maxTokens=512
  │
  ├── 5. 출력 파싱
  │   └── ToolCallParser.parse(llmOutput)
  │       ├── <tool_call>{"name":"shell","arguments":{...}}</tool_call> → ToolCall
  │       ├── NO_ACTION → 루프 종료
  │       └── 순수 텍스트 → 루프 종료
  │
  └── 6. 도구 실행 (반복)
      ├── ToolRouter.execute(toolCall)
      ├── 결과를 대화 기록에 추가 (<tool_response>)
      ├── 도구 출력 잘라내기 (최대 2000자)
      └── 다음 턴으로 → 3번부터 반복
          ※ 최대 5턴, 최대 10회 도구 호출, 120초 타임아웃
```

### 6.4 이벤트 기반 통신

```
EventBus (MutableSharedFlow, extraBufferCapacity=64)
  │
  ├── UserChat(message)     ← AgentController.sendMessage()
  │                         ← ChatScreen 전송 버튼
  │
  ├── Heartbeat             ← HeartbeatScheduler (3분마다)
  │
  ├── ShellOutput(output)   ← (미사용, 향후 확장)
  │
  ├── ShellProcessExit(code) ← (미사용)
  ├── FileChanged(path)      ← (미사용)
  ├── ScheduledTask(taskId)  ← (미사용)
  │
  └── Stop                  ← ChatScreen 중지 버튼

수신: AgentController.startEventLoop()
  → scope.launch { EventBus.events.collect { ... } }
```

### 6.5 UI 상태 흐름

```
┌──────────────────────────────────────────────────────────────┐
│                    MainViewModel                             │
│  ┌────────────────────────────────────────────────────────┐  │
│  │ agentController: AgentController                       │  │
│  │   ├── state: StateFlow<AgentState>                     │  │
│  │   │     (IDLE, LOADING, THINKING, ACTING, HEARTBEAT,   │  │
│  │   │      STOPPED)                                      │  │
│  │   └── chatMessages: StateFlow<List<Pair<role, text>>>  │  │
│  ├── isInitialized: StateFlow<Boolean>                    │  │
│  ├── downloadProgress: StateFlow<Float?>                  │  │
│  ├── initError: StateFlow<String?>                        │  │
│  └── ptySession: PtySession? (computed)                   │  │
│  └────────────────────────────────────────────────────────┘  │
│                                                              │
│  ┌────────────────────────────────────────────────────────┐  │
│  │ SettingsViewModel                                      │  │
│  │   ├── selectedModelId, nCtx, nThreads, nBatch, ...     │  │
│  │   ├── maxTokens, temperature, topK, topP, seed         │  │
│  │   └── (SharedPreferences 영속화)                       │  │
│  └────────────────────────────────────────────────────────┘  │
└──────────────────────────────────────────────────────────────┘
                         │
         ┌───────────────┼───────────────┐
         │               │               │
    ┌────▼────┐    ┌─────▼────┐   ┌──────▼──────┐
    │ChatScreen│    │Terminal  │   │Settings     │
    │         │    │Screen    │   │Screen       │
    │ .collect│    │ .collect │   │ .collect    │
    │ State   │    │ outputFlow│  │ StateFlow   │
    └─────────┘    └──────────┘   └─────────────┘
```

---

## 7. 도구 시스템 (Tool System)

### 7.1 도구 인터페이스

```kotlin
interface Tool {
    val name: String
    val description: String
    val parametersSchema: String  // JSON Schema 문자열
    suspend fun execute(args: JSONObject): ToolResult
}
```

### 7.2 등록된 도구 목록

| 도구 | 클래스 | 설명 |
|------|--------|------|
| `shell` | `ShellTool` | proot 샌드박스에서 리눅스 명령 실행 (30초 타임아웃) |
| `file_read` | `FileReadTool` | 앱 filesDir 기준 파일 읽기 (최대 8000자) |
| `file_write` | `FileWriteTool` | 앱 filesDir 기준 파일 쓰기 |
| `memory_read` | `MemoryReadTool` | 메모리 섹션 읽기 (identity, user_profile, task_queue, recent_episodes) |
| `memory_update` | `MemoryUpdateTool` | 메모리 섹션 갱신 (identity, user_profile) |
| `task_add` | `TaskAddTool` | 할 일 추가 (제목, 설명, 우선순위) |
| `task_complete` | `TaskCompleteTool` | 할 일 완료 표시 |
| `notify_user` | `NotifyTool` | 사용자에게 알림 메시지 전송 |

### 7.3 도구 호출 형식 (Qwen 2.5 공식 형식)

LLM에 주입되는 도구 정의:
```
<tools>
{"type":"function","function":{"name":"shell","description":"...","parameters":{...}}}
...
</tools>

For each function call, return a json object ... within <tool_call></tool_call> XML tags:
<tool_call>
{"name": <function-name>, "arguments": <args-json-object>}
</tool_call>
```

LLM 출력에서 도구 호출 파싱:
```
정규식: <tool_call>\s*(\{.*?\})\s*</tool_call>  (DOT_MATCHES_ALL)
```

---

## 8. 메모리 시스템 (Memory System)

### 8.1 3층 메모리 아키텍처

```
┌─────────────────────────────────────────────┐
│              MemoryManager (퍼사드)           │
│  ┌──────────┐ ┌──────────┐ ┌──────────────┐ │
│  │ Core     │ │ Episodic │ │ Procedural   │ │
│  │ Memory   │ │ Memory   │ │ Memory       │ │
│  │          │ │          │ │              │ │
│  │ 파일 기반│ │ SQLite   │ │ JSON 파일    │ │
│  └──────────┘ └──────────┘ └──────────────┘ │
└─────────────────────────────────────────────┘
```

### 8.2 CoreMemory (장기 메모리)

- **저장 위치**: `filesDir/agent-memory/core/`
- **구성 파일**:
  - `IDENTITY.md` -- 에이전트 정체성 (기본값: "NPU Agent, Galaxy S25 Ultra의 NPU에서 구동...")
  - `USER_PROFILE.md` -- 사용자 프로필 (대화를 통해 학습)
  - `TASK_QUEUE.json` -- 할 일 목록 (id, title, status, priority, description)
- **프롬프트 삽입**: `toPromptBlock()`로 시스템 프롬프트에 매 턴 주입

### 8.3 EpisodicMemory (에피소딕 메모리)

- **저장 방식**: SQLite (`episodic.db`)
- **테이블**: `episodes(id, timestamp, type, role, content, summary, metadata)`
- **인덱스**: `idx_episodes_time`, `idx_episodes_type`
- **이벤트 유형**: `chat`, `heartbeat`, `tool_result`, `action`
- **사용**: 최근 활동을 컨텍스트 블록으로 변환 (`toRecentContextBlock()`)
- **가지치기**: `pruneOldEpisodes(keepDays=30)`

### 8.4 ProceduralMemory (절차적 메모리)

- **저장 위치**: `filesDir/agent-memory/procedural/procedures.json`
- **데이터 구조**: `Procedure(name, steps, successCount, failureCount, lastFailureReason, learnedFix, confidence)`
- **학습 메커니즘**: `recordSuccess(name)`, `recordFailure(name, reason)`
- **신뢰도**: 성공/실패 비율로 자동 계산

---

## 9. 샌드박스 시스템 (Sandbox System)

### 9.1 아키텍처

```
┌──────────────────────────────────────────┐
│            SandboxManager                │
│  ┌────────────────────────────────────┐  │
│  │        PtySession                  │  │
│  │  ┌──────────┐  ┌────────────────┐  │  │
│  │  │InputStream│  │OutputStream   │  │  │
│  │  │ (read)    │  │ (write)       │  │  │
│  │  └─────┬─────┘  └───────┬───────┘  │  │
│  │        │     fd (PTY)    │          │  │
│  └────────┼─────────────────┼──────────┘  │
│           │                 │             │
│  ┌────────▼─────────────────▼──────────┐  │
│  │      PtyNative (JNI)               │  │
│  │  nativeCreateSubprocess()          │  │
│  │  nativeResizeWindow()              │  │
│  │  nativeClose()                     │  │
│  │  nativeWaitFor()                   │  │
│  └────────┬────────────────────────────┘  │
│           │                               │
│  ┌────────▼────────────────────────────┐  │
│  │      pty_jni.cpp                    │  │
│  │  forkpty() → 자식 프로세스          │  │
│  │    ├── sigprocmask(SIG_UNBLOCK)    │  │
│  │    ├── /proc/self/fd 정리          │  │
│  │    ├── chdir(workDir)              │  │
│  │    ├── putenv(환경변수)             │  │
│  │    └── execvp(cmd, args)            │  │
│  └─────────────────────────────────────┘  │
└──────────────────────────────────────────┘

자식 프로세스 (rootfs 설치 시):
  proot -r /data/.../ubuntu-rootfs \
         -0 -b /dev -b /proc -b /sys \
         -w /root --link2symlink --kill-on-exit \
         /bin/bash --login

자식 프로세스 (fallback):
  /system/bin/sh -l
```

### 9.2 명령 실행 메커니즘

`PtySession.executeCommand()`:
1. 마커 문자열 생성: `___CMD_DONE_<timestamp>___`
2. 명령 + 마커 echo 전송: `"$command; echo $marker\n"`
3. `outputFlow` 수집하여 마커 출현 감지
4. 마커까지의 출력을 결과로 반환
5. 타임아웃: 30초 (기본값)

### 9.3 RootfsInstaller

- **다운로드 URL**: `https://cdimage.ubuntu.com/.../ubuntu-base-24.04.4-base-arm64.tar.gz`
- **설치 경로**: `filesDir/ubuntu-rootfs/`
- **검증**: `bin/bash` 존재 여부 확인
- **특이점**: 순수 Java tar.gz 파서 구현 (Android toybox의 `--no-hard-links` 미지원 대응)
  - 하드 링크를 심볼릭 링크로 자동 변환
  - 파일 권한(실행 가능) 설정

---

## 10. 코드 품질 평가

### 10.1 600줄 제한 준수

| 파일 | 줄 수 | 상태 |
|------|------|------|
| SettingsScreen.kt | 419 | 통과 |
| ChatScreen.kt | 272 | 통과 |
| RootfsInstaller.kt | 253 | 통과 |
| AgenticLoop.kt | 229 | 통과 |
| llm_engine.cpp | 229 | 통과 |
| llm_jni.cpp | 219 | 통과 |
| 나머지 전체 | < 200 | 통과 |

모든 파일이 600줄 제한을 준수합니다.

### 10.2 모듈화 수준: 양호

**잘된 점**:
- 패키지별 관심사 분리가 명확 (agent / engine / memory / sandbox / ui / service)
- 도구 시스템이 `Tool` 인터페이스로 잘 추상화됨 (Open-Closed 원칙)
- 엔진 라이브러리(`:npu-llm-engine`)가 독립 모듈로 분리되어 재사용 가능
- MemoryManager가 퍼사드 패턴으로 3개 메모리 서브시스템을 통합
- EventBus를 통한 느슨한 결합 (이벤트 기반 아키텍처)

**개선 가능한 점**:
- `AgentController`가 engine, memory, sandbox를 모두 public으로 노출 (185줄이지만 책임이 많음)
- `MainViewModel`이 `SettingsViewModel`에 직접 의존 (DI 미사용)
- `PerfInfo`가 `:app-agent`와 `:npu-llm-engine` 양쪽에 중복 정의됨

### 10.3 관심사 분리 (Separation of Concerns)

```
┌─────────────────────────────────────────────────────────┐
│  Presentation Layer (UI)                                │
│  - Jetpack Compose Screens (Composable)                 │
│  - ViewModels (AndroidViewModel)                        │
│  - StateFlow로 단방향 데이터 흐름                       │
├─────────────────────────────────────────────────────────┤
│  Domain Layer (Agent Logic)                             │
│  - AgentController (오케스트레이터)                     │
│  - AgenticLoop (추론 + 도구 호출 루프)                  │
│  - Tool 인터페이스 + 구현체                             │
│  - EventBus (이벤트 기반 통신)                          │
├─────────────────────────────────────────────────────────┤
│  Infrastructure Layer                                   │
│  - LlmEngine → NpuLlmEngine (JNI) → llama.cpp (C++)   │
│  - SandboxManager → PtySession → PtyNative (JNI) → C++ │
│  - MemoryManager → CoreMemory (File) / Episodic (DB)   │
│  - ModelDownloader (HTTP)                               │
│  - RootfsInstaller (HTTP + tar.gz)                      │
├─────────────────────────────────────────────────────────┤
│  Platform Layer (Android Services)                      │
│  - AgentForegroundService (WakeLock + Notification)     │
│  - NpuAgentApplication (NPU 초기화, 배터리 면제)        │
└─────────────────────────────────────────────────────────┘
```

### 10.4 에러 처리 패턴

| 패턴 | 위치 | 평가 |
|------|------|------|
| try-catch + Log | 모든 레이어 | 양호 - 일관된 로깅 |
| Result<T> 반환 | ModelDownloader, RootfsInstaller | 양호 - 실패 전파 |
| ToolResult(success, output) | 도구 실행 | 양호 - 구조화된 결과 |
| StateFlow<AgentState> | AgentController | 양호 - UI에 상태 전달 |
| 타임아웃 | AgenticLoop (120s), PtySession (30s) | 양호 - 무한 루프 방지 |
| Fallback | SandboxManager (rootfs 없으면 /system/bin/sh) | 양호 - 우아한 저하 |
| Mutex | AgentController.loopMutex | 양호 - 동시 접근 방지 |

### 10.5 동시성 모델

| 구성 요소 | 디스패처 | 패턴 |
|-----------|---------|------|
| AgentController.scope | `SupervisorJob + Dispatchers.Default` | 코루틴 |
| EventBus | `MutableSharedFlow` | 이벤트 스트림 |
| PTY 읽기 | `Dispatchers.IO` | 백그라운드 I/O |
| 모델 로딩 | `Dispatchers.IO` (withContext) | 블로킹 JNI 호출 |
| LLM 추론 | `Dispatchers.IO` (withContext) | 블로킹 JNI 호출 |
| HeartbeatScheduler | scope.launch + delay | 주기적 작업 |
| UI 상태 | `StateFlow` | Compose recomposition |

---

## 11. 지원 모델 및 설정

### 11.1 모델 레지스트리

| 모델 ID | 이름 | 파라미터 | 양자화 | 크기 | HTP 세션 | 기본 nCtx |
|---------|------|---------|--------|------|---------|----------|
| `qwen2.5-3b` | Qwen2.5 3B Instruct | 3B | Q4_0 | 1820MB | 1 | 4096 |
| `phi-4-mini` | Phi-4 Mini 3.8B | 3.8B | Q4_K_M | 2330MB | 2 | 4096 |
| `yi-1.5-6b` | Yi-1.5 6B Chat | 6B | Q4_K_M | 3480MB | 2 | 4096 |

### 11.2 생성 프리셋

| 프리셋 | maxTokens | temperature | topK | topP | 용도 |
|--------|-----------|-------------|------|------|------|
| CHAT | 1024 | 0.8 | 40 | 0.9 | 자유 대화 (첫 턴) |
| TOOL_CALLING | 512 | 0.1 | 10 | 0.9 | 도구 호출 (2턴 이후) |

---

## 12. Android 매니페스트 구성

### 12.1 퍼미션

| 퍼미션 | 용도 |
|--------|------|
| `INTERNET` | 모델 다운로드, rootfs 다운로드 |
| `FOREGROUND_SERVICE` | 백그라운드 에이전트 동작 |
| `FOREGROUND_SERVICE_SPECIAL_USE` | specialUse 서비스 타입 |
| `WAKE_LOCK` | 추론 중 화면 꺼짐 방지 |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 배터리 최적화 면제 |
| `READ_EXTERNAL_STORAGE` | 외부 저장소 읽기 |
| `MANAGE_EXTERNAL_STORAGE` | 전체 파일 접근 |

### 12.2 컴포넌트

| 컴포넌트 | 유형 | 설명 |
|---------|------|------|
| `MainActivity` | Activity | Compose 호스트 |
| `AgentForegroundService` | Service | specialUse, WakeLock (10시간) |
| `<uses-native-library>` | - | `libcdsprpc.so` (Qualcomm FastRPC) |

---

## 13. 전체 아키텍처 다이어그램

```
╔═══════════════════════════════════════════════════════════════════╗
║                        app-agent APK                             ║
║                                                                   ║
║  ┌────────────────────────────────────────────────────────────┐   ║
║  │  UI Layer (Jetpack Compose + Material3)                    │   ║
║  │  ┌──────────┐  ┌──────────────┐  ┌──────────────────────┐ │   ║
║  │  │ChatScreen│  │TerminalScreen│  │  SettingsScreen      │ │   ║
║  │  └────┬─────┘  └──────┬───────┘  └──────────┬───────────┘ │   ║
║  │       │               │                     │              │   ║
║  │  ┌────▼───────────────▼─────────────────────▼────────────┐ │   ║
║  │  │  MainViewModel          SettingsViewModel             │ │   ║
║  │  │  (StateFlow)            (SharedPreferences)           │ │   ║
║  │  └──────────────────────┬────────────────────────────────┘ │   ║
║  └─────────────────────────┼──────────────────────────────────┘   ║
║                            │                                      ║
║  ┌─────────────────────────▼──────────────────────────────────┐   ║
║  │  Agent Layer                                                │   ║
║  │  ┌─────────────────────────────────────────────────────────┐│   ║
║  │  │  AgentController (오케스트레이터)                       ││   ║
║  │  │  ├── AgenticLoop (추론+도구 루프)                       ││   ║
║  │  │  │   ├── ToolCallParser (LLM 출력 파서)                 ││   ║
║  │  │  │   └── ToolRouter → [shell, file_read, file_write,   ││   ║
║  │  │  │                      memory_read, memory_update,     ││   ║
║  │  │  │                      task_add, task_complete,        ││   ║
║  │  │  │                      notify_user]                    ││   ║
║  │  │  ├── EventBus (SharedFlow)                              ││   ║
║  │  │  └── HeartbeatScheduler (3분 간격)                      ││   ║
║  │  └─────────────────────────────────────────────────────────┘│   ║
║  └─────────────────────────┬──────────────────────────────────┘   ║
║                            │                                      ║
║  ┌──────────┬──────────────┼──────────────┬─────────────────┐    ║
║  │          │              │              │                 │    ║
║  │  ┌───────▼──────┐ ┌────▼─────┐ ┌──────▼────────┐       │    ║
║  │  │ LlmEngine    │ │ Sandbox  │ │ MemoryManager │       │    ║
║  │  │ (래퍼)       │ │ Manager  │ │ (퍼사드)      │       │    ║
║  │  └───────┬──────┘ └────┬─────┘ └──────┬────────┘       │    ║
║  │          │             │              │                 │    ║
║  │  ┌───────▼──────┐ ┌────▼─────┐ ┌──────▼────────┐       │    ║
║  │  │ ModelConfig  │ │PtySession│ │ CoreMemory    │       │    ║
║  │  │ GenerateConf │ │PtyNative │ │ EpisodicMem   │       │    ║
║  │  │ ModelDownldr │ │Rootfs    │ │ ProceduralMem │       │    ║
║  │  │ ModelRegstry │ │Installer │ │               │       │    ║
║  │  └───────┬──────┘ └────┬─────┘ └───────────────┘       │    ║
║  │          │             │                                │    ║
║  └──────────┼─────────────┼────────────────────────────────┘    ║
║             │             │                                      ║
║  ┌──────────▼─────────────▼────────────────────────────────┐    ║
║  │  Native Layer (C/C++ JNI)                                │    ║
║  │  ┌────────────────────┐  ┌────────────────────────────┐  │    ║
║  │  │ libnpullmengine.so │  │ libnpuagent_pty.so         │  │    ║
║  │  │ (llama.cpp +       │  │ (forkpty, ioctl, waitpid)  │  │    ║
║  │  │  ggml-hexagon +    │  │                            │  │    ║
║  │  │  Hexagon HTP)      │  │ libproot.so + libtalloc.so │  │    ║
║  │  └────────┬───────────┘  └────────────────────────────┘  │    ║
║  └───────────┼──────────────────────────────────────────────┘    ║
║              │                                                    ║
╠══════════════╪════════════════════════════════════════════════════╣
║  Hardware    │                                                    ║
║  ┌───────────▼──────────────────────────────────────────────┐    ║
║  │  Qualcomm Hexagon V79 NPU (Galaxy S25 Ultra SM8750)      │    ║
║  │  ├── libcdsprpc.so (FastRPC, /vendor/lib64/)             │    ║
║  │  └── HTP 스켈레톤 (libggml-htp-v79.so)                  │    ║
║  └──────────────────────────────────────────────────────────┘    ║
╚═══════════════════════════════════════════════════════════════════╝
```

---

## 14. 요약 및 핵심 특징

### 14.1 아키텍처 요약

이 앱은 **온디바이스 자율 AI 에이전트**로, 다음 핵심 특징을 가집니다:

1. **NPU 전용 추론**: Qualcomm Hexagon V79 NPU에서 LLM을 구동하여 CPU/GPU 없이 추론 수행
2. **proot 기반 리눅스 샌드박스**: Ubuntu ARM64 rootfs를 proot으로 마운트하여 에이전트가 리눅스 명령을 자유롭게 실행
3. **에이전틱 루프**: LLM이 도구를 호출하고, 도구 결과를 다시 LLM에 피드백하는 반복적 추론-행동 루프 (최대 5턴)
4. **3층 메모리**: 장기 메모리(Core), 에피소딕 메모리(SQLite), 절차적 메모리(학습)로 구성
5. **자율 행동**: 3분마다 하트비트로 자발적 행동 수행 (할 일 점검, 사용자 알림 등)
6. **ChatML 프롬프트**: Qwen 2.5 공식 도구 호출 형식을 사용

### 14.2 코드 규모

| 영역 | 파일 수 | 줄 수 |
|------|---------|------|
| app-agent Kotlin | 35 | 3,574 |
| app-agent C++ (PTY) | 1 | 157 |
| npu-llm-engine Kotlin | 3+1 (test) | 416 |
| npu-llm-engine C++ | 3 | 507 |
| **커스텀 코드 합계** | **43** | **4,654** |
| llama-cpp-src (벤더) | ~100+ | ~수십만 줄 |

### 14.3 OpenClaw 모바일 대응 매핑

| OpenClaw (데스크톱) | NPU Agent (모바일) |
|--------------------|-------------------|
| Claude API / 로컬 LLM | Hexagon NPU 온디바이스 LLM |
| Docker / VM 샌드박스 | proot + Ubuntu rootfs |
| Bash 도구 | ShellTool (proot 내 bash) |
| 파일 도구 | FileReadTool / FileWriteTool |
| 메모리 시스템 | CoreMemory + EpisodicMemory + ProceduralMemory |
| 에이전틱 루프 | AgenticLoop (최대 5턴, 10회 도구 호출) |
| 스케줄링 | HeartbeatScheduler (3분 간격) |
