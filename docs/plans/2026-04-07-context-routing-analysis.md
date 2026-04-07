# AIBO Context 판별 + 모델 분기 시스템 심층 분석 보고서

**작성일**: 2026-04-07
**대상**: AIBO 프로젝트 (Galaxy S25 NPU 자율 AI 에이전트)
**목적**: 단일 모델 아키텍처에서 Context 판별 기반 듀얼 모델 분기 아키텍처로의 리팩토링 설계

---

## 목차

1. [현재 아키텍처 분석](#1-현재-아키텍처-분석)
2. [Context 판별기 설계 분석](#2-context-판별기-설계-분석)
3. [듀얼 모델 아키텍처 설계](#3-듀얼-모델-아키텍처-설계)
4. [채팅 모드(2-A) 응답 포맷 설계](#4-채팅-모드2-a-응답-포맷-설계)
5. [도구 모드(2-B) 흐름 설계](#5-도구-모드2-b-흐름-설계)
6. [이벤트 흐름 재설계](#6-이벤트-흐름-재설계)
7. [구현 영향 분석](#7-구현-영향-분석)

---

## 1. 현재 아키텍처 분석

### 1.1 단일 모델 구조의 전체 흐름

현재 AIBO는 **하나의 LLM 엔진**(`LlmEngine`)에 **하나의 모델**을 로딩하여 모든 입력을 처리합니다.

```
┌─────────────────────────────────────────────────────────┐
│                    EventBus (SharedFlow)                  │
│  ┌──────────┐ ┌──────────┐ ┌──────────┐ ┌──────────┐   │
│  │ UserChat  │ │ShellOutput│ │WatchSensor│ │ Heartbeat│   │
│  └─────┬────┘ └─────┬────┘ └─────┬────┘ └─────┬────┘   │
└────────┼────────────┼────────────┼────────────┼─────────┘
         │            │            │            │
         v            v            v            v
┌─────────────────────────────────────────────────────────┐
│              AgentController.startEventLoop()             │
│                                                           │
│  withTimeoutOrNull(180s) { EventBus.events.first() }     │
│                                                           │
│  UserChat     → handleUserChat(msg)                       │
│  ShellOutput  → handleShellOutput(output)                 │
│  WatchSensor  → AiboLifeEngine이 규칙 기반 처리           │
│  WatchInteract→ AiboLifeEngine 즉시 반응 + EventBus      │
│  null(타임아웃)→ handleHeartbeat()                         │
└──────────────────────┬──────────────────────────────────┘
                       │
                       v
┌─────────────────────────────────────────────────────────┐
│              AgenticLoop.run()                            │
│                                                           │
│  1. buildSystemPrompt() ← CoreMemory.IDENTITY +          │
│     ToolRouter.getToolDefinitions() +                     │
│     SensorContextProvider.getSensorContext()               │
│                                                           │
│  2. Phase 1 (ACTION): GBNF = ACTION_GRAMMAR              │
│     → LLM이 도구 호출 또는 NO_ACTION 생성                  │
│                                                           │
│  3. 도구 실행: ToolRouter.execute(toolCall)                │
│                                                           │
│  4. Phase 2 (REPORT): GBNF = REPORT_GRAMMAR              │
│     → LLM이 notify_user로 결과 보고                       │
│                                                           │
│  maxTurns=5, maxToolCalls=10                              │
└──────────────────────┬──────────────────────────────────┘
                       │
                       v
┌─────────────────────────────────────────────────────────┐
│  결과: LoopResult(response, toolCallsMade, turns)         │
│  → chatMessages에 추가                                    │
│  → 워치에 감정 표현 (AiboLifeEngine)                      │
└─────────────────────────────────────────────────────────┘
```

### 1.2 AgenticLoop의 ACTION/REPORT 2단계 구조 상세

AgenticLoop는 GBNF 문법 전환을 통해 **2단계 추론**을 강제합니다:

**Phase 1 - ACTION (totalToolCalls == 0):**
```
ACTION_GRAMMAR 허용 출력:
  root        ::= tool-call | no-action
  tool-call   ::= "<tool_call>\n" tool-json "\n</tool_call>"
  no-action   ::= "NO_ACTION"
  action-name ::= "shell" | "shell_bg" | "shell_check" | "shell_kill" |
                   "file_read" | "file_write" | "memory_read" |
                   "memory_update" | "task_add" | "task_complete" |
                   "watch_emotion" | "watch_gaze" | "watch_effect"
```
- `notify_user`가 **제외**되어 있어 LLM이 즉시 텍스트 응답하는 것을 방지
- 반드시 도구를 실행하거나 `NO_ACTION`을 선택해야 함

**Phase 2 - REPORT (totalToolCalls > 0):**
```
REPORT_GRAMMAR 허용 출력:
  root        ::= "<tool_call>\n" tool-json "\n</tool_call>"
  tool-json   ::= "{\"name\": \"notify_user\", \"arguments\": " arguments "}"
```
- 오직 `notify_user`만 허용
- 도구 실행 결과를 사용자에게 보고하도록 강제

**핵심 특성:**
- 도구 호출이 0번인 상태에서는 ACTION 문법, 1번 이상이면 REPORT 문법
- 텍스트만 반환하면 "도구를 사용하세요" 피드백 후 재시도 (최대 2회)
- `NO_ACTION` → 빈 응답으로 루프 종료 (하트비트에서 행동 불필요 시)

### 1.3 모델 로딩/전환 메커니즘 (AgentModelRegistry)

```kotlin
// AgentModelRegistry: 3개 모델 정의
models = [
  qwen2.5-3b:  1.8GB, ndev=1, timeout=15분, nCtx=4096
  phi-4-mini:  2.3GB, ndev=2, timeout=15분, nCtx=4096
  yi-1.5-6b:   3.5GB, ndev=2, timeout=30분, nCtx=2048
]
```

**현재 모델 전환 흐름:**
1. `SettingsViewModel.selectModel(modelId)` → UI 상태 변경 + 기본값 적용
2. "에이전트 시작" 버튼 → `MainViewModel.initializeAgent()`
3. `AgentController.stop()` → 기존 엔진/세션 해제
4. `AgentController.initialize(modelPath, config)` → 새 모델 로딩
5. `NpuInitializer.setSessionCount(ndev)` → HTP 세션 수 설정

**제약사항:**
- `LlmEngine`는 단일 인스턴스 (`NpuLlmEngine`)
- `engine.loadModel()` 호출 시 기존 모델은 자동 해제 (내부적으로)
- 모델 교체 시 반드시 에이전트 중지 → 재시작 필요 (핫스왑 불가)
- HTP 세션 카운트(`ndev`)는 **첫 로드 전 1회만** 설정 가능 (`ggml-hexagon` 제약)

### 1.4 GBNF 문법 제약의 동작 원리

GBNF(Grammar-Based Narrowing Format)는 LLM의 출력을 **문법적으로 강제**합니다:

```
LlmEngine.generate(prompt, config, grammar)
                                      ↓
NpuLlmEngine.generate(prompt, maxTokens, grammar)
                                           ↓
ggml-hexagon NPU 백엔드: 토큰 생성 시 문법에 맞는 토큰만 허용
```

- 문법이 빈 문자열(`""`)이면 자유 생성
- 문법이 있으면 **토큰 레벨에서** 문법 규칙에 맞지 않는 토큰의 확률을 0으로 마스킹
- JSON 구조를 강제하므로 파싱 실패를 크게 줄임
- 단, 문법이 복잡할수록 생성 속도가 약간 저하됨

---

## 2. Context 판별기 설계 분석

### 2.1 입력 유형 분류

현재 `EventBus`에 정의된 입력 이벤트 유형:

| 이벤트 | 소스 | 특성 | 현재 처리 |
|--------|------|------|----------|
| `UserChat(message)` | 사용자 직접 입력 | 자유 텍스트, 의도 불명확 | `agenticLoop.run(userMessage=msg)` |
| `ShellOutput(output)` | 백그라운드 셸 | 기술적 출력, 항상 도구 컨텍스트 | `agenticLoop.run(userMessage="셸 출력:...")` |
| `ShellProcessExit(code)` | 셸 프로세스 종료 | 상태 코드, 도구 결과 | (현재 미처리) |
| `WatchSensor(data)` | 워치 센서 | 심박/걷기/배터리 | `AiboLifeEngine` 규칙 기반 |
| `WatchInteraction(event)` | 워치 터치/제스처 | 즉시 반응 필요 | `AiboLifeEngine` + EventBus |
| `Heartbeat` (null timeout) | 3분 유휴 | 자율 점검 | `agenticLoop.run(isHeartbeat=true)` |
| `ScheduledTask(id)` | 예약 작업 | 도구 실행 필요 | (현재 미처리) |
| `FileChanged(path)` | 파일 변경 | 도구 컨텍스트 | (현재 미처리) |

### 2.2 채팅(2-A) vs 도구(2-B) 판별 기준

각 입력에 대한 라우팅 결정 기준:

```
┌─────────────────────────────────────────────────────┐
│                  Context 판별 매트릭스                │
├─────────────────┬──────────┬──────────┬─────────────┤
│ 입력 유형        │ 채팅(2-A)│ 도구(2-B)│ 판별 방법    │
├─────────────────┼──────────┼──────────┼─────────────┤
│ 일반 대화        │    O     │          │ 규칙 기반    │
│ 감정 표현 요청   │    O     │          │ 규칙 기반    │
│ 질문 (지식)      │    O     │          │ 규칙 기반    │
│ "파일 읽어줘"    │          │    O     │ 키워드 매칭  │
│ "명령어 실행해"  │          │    O     │ 키워드 매칭  │
│ "할일 추가해"    │          │    O     │ 키워드 매칭  │
│ "뭔가 설치해줘"  │          │    O     │ 키워드 매칭  │
│ ShellOutput      │          │    O     │ 이벤트 타입  │
│ ShellProcessExit │          │    O     │ 이벤트 타입  │
│ FileChanged      │          │    O     │ 이벤트 타입  │
│ ScheduledTask    │          │    O     │ 이벤트 타입  │
│ WatchInteraction │    O     │          │ 이벤트 타입  │
│ Heartbeat        │    ?     │    ?     │ 하이브리드   │
│ 모호한 요청      │    ?     │    ?     │ LLM 판단    │
└─────────────────┴──────────┴──────────┴─────────────┘
```

### 2.3 판별 방법 선택지 분석

#### 선택지 A: 키워드 기반 규칙 (Rule-based)

```kotlin
// 개념 코드
object ContextClassifier {
    private val TOOL_KEYWORDS = listOf(
        "실행", "설치", "삭제", "파일", "명령", "셸", "shell",
        "다운로드", "업로드", "메모리", "할일", "태스크",
        "읽어", "써줘", "만들어", "복사", "이동"
    )

    fun classify(event: AgentEvent): ContextType {
        return when (event) {
            is AgentEvent.ShellOutput,
            is AgentEvent.ShellProcessExit,
            is AgentEvent.FileChanged,
            is AgentEvent.ScheduledTask -> ContextType.TOOL  // 확정적

            is AgentEvent.WatchInteraction -> ContextType.CHAT  // 확정적

            is AgentEvent.UserChat -> {
                val msg = event.message.lowercase()
                if (TOOL_KEYWORDS.any { msg.contains(it) }) {
                    ContextType.TOOL
                } else {
                    ContextType.CHAT
                }
            }

            else -> ContextType.CHAT  // 기본값
        }
    }
}
```

| 항목 | 평가 |
|------|------|
| **속도** | 즉시 (< 1ms) |
| **정확도** | 70~80% (모호한 요청에 취약) |
| **구현 복잡도** | 낮음 |
| **유지보수** | 키워드 목록 관리 필요 |
| **NPU 부하** | 없음 |
| **오분류 리스크** | "파일이 뭐야?" → TOOL로 오판 가능 |

#### 선택지 B: 소형 분류 모델 (Classifier Model)

```
입력 텍스트 → TinyBERT/DistilBERT (50MB~) → [CHAT | TOOL]
```

| 항목 | 평가 |
|------|------|
| **속도** | ~50ms (CPU) / ~10ms (NPU) |
| **정확도** | 90~95% (학습 데이터 품질에 의존) |
| **구현 복잡도** | 높음 (학습 데이터 수집, 모델 학습, 배포 파이프라인) |
| **유지보수** | 재학습 필요 |
| **NPU 부하** | 추가 모델 로딩 필요 (NPU 세션 1개 추가 점유) |
| **오분류 리스크** | 학습 데이터 분포에 크게 의존 |

**결론: 현 단계에서 비현실적.** Galaxy S25 NPU의 HTP 세션이 제한적(최대 4개)이므로 분류 모델에 1개를 할당하면 메인 모델의 가용 세션이 줄어듬.

#### 선택지 C: LLM 자체 판단 (Current Extension)

```
시스템 프롬프트에 추가:
"입력을 분석하여 먼저 [CHAT] 또는 [TOOL]을 출력하세요."

→ LLM이 첫 토큰으로 분기 결정 → 이후 해당 모드의 문법 적용
```

| 항목 | 평가 |
|------|------|
| **속도** | prefill + 1토큰 (~수초, NPU 모델 크기에 따라) |
| **정확도** | 85~90% (모델 능력에 의존) |
| **구현 복잡도** | 중간 |
| **유지보수** | 프롬프트 튜닝으로 개선 가능 |
| **NPU 부하** | 매 요청마다 LLM 추론 1회 추가 |
| **오분류 리스크** | 3B 모델의 분류 능력 한계 |

**문제점:** 듀얼 모델 구조에서는 "어떤 모델로 판별할 것인가"의 순환 문제 발생. 판별 자체에 LLM 추론이 필요하면 응답 지연이 2배로 증가.

#### 선택지 D: 하이브리드 (규칙 우선 + 모호 시 LLM) -- **권장**

```
┌────────────────────────────────────────────────────────┐
│                  하이브리드 판별기                       │
│                                                         │
│  Step 1: 이벤트 타입 기반 확정 분류 (즉시, 0ms)          │
│    ShellOutput/FileChanged/ScheduledTask → TOOL          │
│    WatchInteraction → CHAT                               │
│                                                         │
│  Step 2: UserChat의 키워드/패턴 매칭 (< 1ms)            │
│    강한 도구 신호 (명령형 + 도구 키워드) → TOOL           │
│    강한 채팅 신호 (감정/인사/질문) → CHAT                │
│                                                         │
│  Step 3: 모호한 경우 → Qwen(빠른 모델)에게 판별 위임     │
│    GBNF로 "[CHAT]" 또는 "[TOOL]" 1토큰만 생성           │
│    결과에 따라 분기                                      │
│                                                         │
│  Step 4: Heartbeat → 할일 큐 확인                       │
│    pending tasks 있음 → TOOL (Yi)                       │
│    없음 → CHAT (Qwen, 자율 감정 표현)                   │
└────────────────────────────────────────────────────────┘
```

| 항목 | 평가 |
|------|------|
| **속도** | 대부분 < 1ms, 모호 시 ~2초 |
| **정확도** | 92~97% (규칙 확정 + LLM 보완) |
| **구현 복잡도** | 중간 |
| **유지보수** | 규칙 + 프롬프트 양쪽 조정 |
| **NPU 부하** | 모호한 경우에만 추가 추론 |
| **오분류 복구** | CHAT에서 도구 필요 감지 시 TOOL로 에스컬레이션 가능 |

**하이브리드가 최적인 이유:**
1. 명확한 경우(이벤트 타입, 강한 키워드)는 즉시 분류 → 지연 없음
2. UserChat의 60~70%는 규칙으로 분류 가능 → LLM 호출 최소화
3. 모호한 10~20%만 Qwen 판별 → 빠른 모델이므로 지연 최소
4. 오분류 시 에스컬레이션 메커니즘으로 복구 가능

---

## 3. 듀얼 모델 아키텍처 설계

### 3.1 NPU 메모리 제약 분석

**Galaxy S25 Ultra NPU (Hexagon V79) 사양:**
- HTP(Hexagon Tensor Processor) 세션: 최대 4개
- 세션당 메모리: ~2GB
- 총 가용 NPU 메모리: ~8GB (공유 메모리 풀)

**모델별 메모리 사용:**

| 모델 | 파일 크기 | 런타임 메모리 | HTP 세션 | KV 캐시 (nCtx=4096) |
|------|----------|-------------|---------|-------------------|
| Qwen2.5 3B (Q4_0) | 1.8GB | ~2.5GB | 1개 | ~512MB |
| Yi-1.5 6B (Q4_K_M) | 3.5GB | ~4.5GB | 2개 | ~256MB (nCtx=2048) |
| **합계** | 5.3GB | **~7.0GB** | **3개** | ~768MB |

**동시 로딩 가능성 분석:**

```
시나리오 1: Qwen(1 세션) + Yi(2 세션) = 3 세션 → 가능 (4개 중 3개 사용)
시나리오 2: 메모리 ~7.0GB + KV캐시 ~768MB = ~7.8GB → 8GB 한계에 근접

결론: 이론적으로 동시 로딩 가능하나, 메모리 압박이 심해
      OOM(Out of Memory) 리스크가 높음.
      KV 캐시 크기를 줄이거나 양자화(q4_0)하면 완화 가능.
```

### 3.2 모델 로딩 전략 비교

#### 전략 A: 동시 로딩 (Dual Engine)

```kotlin
class DualLlmEngine {
    val chatEngine = NpuLlmEngine()   // Qwen용
    val toolEngine = NpuLlmEngine()   // Yi용
    
    suspend fun loadBoth(ctx: Context, qwenPath: String, yiPath: String) {
        chatEngine.init(ctx, qwenConfig)
        toolEngine.init(ctx, yiConfig)
    }
}
```

| 항목 | 평가 |
|------|------|
| **전환 속도** | 즉시 (이미 로딩됨) |
| **메모리** | ~7.8GB (위험) |
| **HTP 세션** | 3/4 상시 점유 |
| **안정성** | OOM 리스크 높음 |
| **구현** | `NpuLlmEngine` 2개 인스턴스 → 내부 글로벌 상태 충돌 가능성 확인 필요 |

**핵심 리스크:** `ggml-hexagon` 라이브러리가 단일 엔진 인스턴스만 지원할 가능성이 높음. HTP 세션 초기화가 프로세스 레벨에서 한 번만 수행되므로, 두 개의 `NpuLlmEngine` 인스턴스가 동일 HTP 컨텍스트를 공유하면 충돌 발생.

#### 전략 B: 핫스왑 (Hot Swap) -- **현실적 제약으로 비권장**

```kotlin
class HotSwapEngine {
    private val engine = NpuLlmEngine()
    private var currentModel: String? = null
    
    suspend fun ensureModel(ctx: Context, modelPath: String, config: ModelConfig) {
        if (currentModel != modelPath) {
            engine.release()
            engine.init(ctx, config.toNpuConfig(modelPath))
            currentModel = modelPath
        }
    }
}
```

| 항목 | 평가 |
|------|------|
| **전환 속도** | 모델 로딩 시간 (Qwen ~30초, Yi ~60초) |
| **메모리** | 한 모델 분량만 사용 |
| **HTP 세션** | 1~2개만 점유 |
| **안정성** | 높음 |
| **사용성** | 매 분기마다 30~60초 대기 → **사용 불가 수준** |

#### 전략 C: 주 모델 + 지연 로딩 (Primary + Lazy) -- **권장**

```
┌─────────────────────────────────────────────────────────┐
│              Primary + Lazy Loading 전략                  │
│                                                           │
│  기본: Qwen(채팅) 항상 로딩 (주 모델)                      │
│                                                           │
│  도구 필요 시:                                            │
│    1. Qwen을 unload                                       │
│    2. Yi를 load (30~60초)                                 │
│    3. Yi로 에이전틱 루프 실행                              │
│    4. 완료 후: Yi unload → Qwen reload                    │
│                                                           │
│  최적화: Yi 사용 후 일정 시간 유지 (연속 도구 호출 대비)    │
│    → 5분 유휴 후 자동 Qwen 복귀                           │
└─────────────────────────────────────────────────────────┘
```

| 항목 | 평가 |
|------|------|
| **전환 속도** | 첫 도구 호출 시 30~60초, 연속 호출은 즉시 |
| **메모리** | 한 모델 분량 |
| **HTP 세션** | 1~2개 |
| **안정성** | 높음 |
| **사용성** | 대부분 즉시 응답(채팅), 도구 시에만 대기 |

**핵심 장점:** 사용자 체감 80%는 채팅이므로 즉시 응답. 도구 필요 시에만 모델 전환 비용 발생. 전환 중 워치에 "모델 로딩 중" 감정 표시 가능.

#### 전략 D: Qwen 만능 + Yi 에스컬레이션 -- **최종 권장**

```
┌─────────────────────────────────────────────────────────┐
│           Qwen 만능 + Yi 에스컬레이션 전략                 │
│                                                           │
│  Qwen이 기본적으로 모든 것을 처리:                         │
│    - 채팅: CHAT_GRAMMAR → 감정 포함 응답                  │
│    - 간단한 도구: ACTION_GRAMMAR → 단일 도구 호출          │
│                                                           │
│  복잡한 도구 체인이 필요한 경우에만 Yi 로딩:               │
│    - 다단계 셸 명령                                       │
│    - 파일 읽기→수정→실행 체인                              │
│    - 설치/빌드 등 장시간 작업                              │
│                                                           │
│  에스컬레이션 조건:                                       │
│    - Qwen이 도구 호출 실패 (파싱 오류 2회)                │
│    - 복잡도 높은 키워드 감지 ("설치", "빌드", "배포")       │
│    - 사용자 명시적 요청 ("정밀 모드로 해줘")               │
└─────────────────────────────────────────────────────────┘
```

이 전략은 **전략 C의 발전형**으로, Qwen이 간단한 도구도 처리할 수 있게 하여 모델 전환 빈도를 최소화합니다.

### 3.3 Qwen(채팅용)과 Yi(도구용)의 특성 차이

| 특성 | Qwen2.5 3B | Yi-1.5 6B |
|------|-----------|----------|
| **파라미터** | 3B | 6B |
| **양자화** | Q4_0 | Q4_K_M |
| **한국어** | 우수 | 양호 |
| **도구 호출** | 보통 (3B 한계) | 우수 |
| **추론 체인** | 짧은 체인 가능 | 긴 체인 안정적 |
| **prefill 속도** | ~120초/2턴 | ~272초/2턴 |
| **생성 속도** | 빠름 | 느림 |
| **컨텍스트** | 4096 | 2048 |
| **적합 역할** | 빠른 대화 + 감정 | 복잡한 도구 체인 |

### 3.4 모델별 GBNF 문법 전략

**Qwen용 문법 3종:**

1. **CHAT_GRAMMAR**: 채팅 모드 전용 (감정 정보 포함)
2. **SIMPLE_ACTION_GRAMMAR**: 단일 도구 호출 (간단한 작업)
3. **CLASSIFY_GRAMMAR**: 모호한 입력의 분류 판단

**Yi용 문법 2종:**

1. **ACTION_GRAMMAR**: 기존과 동일 (다단계 도구 호출)
2. **REPORT_GRAMMAR**: 기존과 동일 (notify_user 강제)

### 3.5 설정 화면에서 모델 교체 시 핫스왑 메커니즘

현재는 설정에서 단일 모델을 선택하지만, 새 아키텍처에서는:

```
설정 화면 변경:
  기존: "모델 선택" (1개)
  신규: "채팅 모델" (Qwen/Phi-4 등) + "도구 모델" (Yi/Qwen 등)

교체 흐름:
  1. 사용자가 채팅 모델 변경 → 에이전트 재시작 필요
  2. 사용자가 도구 모델 변경 → 다음 도구 호출 시 자동 적용
  3. "동일 모델 사용" 옵션 → 단일 모델 모드 (기존 방식)
```

---

## 4. 채팅 모드(2-A) 응답 포맷 설계

### 4.1 Qwen 반환 데이터 구조

```json
{
  "text": "오늘 날씨가 좋네요! 산책하기 좋은 날이에요.",
  "emotion": "HAPPY",
  "intensity": 0.8,
  "gaze": { "x": 0.5, "y": 0.3 }
}
```

| 필드 | 타입 | 필수 | 설명 |
|------|------|------|------|
| `text` | string | O | 사용자에게 보여줄 텍스트 응답 |
| `emotion` | string | O | 감정 종류 (VALID_EMOTIONS 중 하나) |
| `intensity` | number | X | 감정 강도 (0.0~1.0, 기본 0.5) |
| `gaze` | object | X | 시선 방향 (x: -1.0~1.0, y: -1.0~1.0) |

### 4.2 CHAT_GRAMMAR 설계

```
root        ::= "{" ws
                "\"text\":" ws string "," ws
                "\"emotion\":" ws emotion-value
                ( "," ws "\"intensity\":" ws intensity )?
                ( "," ws "\"gaze\":" ws gaze-obj )?
                ws "}"

emotion-value ::= "\"NEUTRAL\"" | "\"HAPPY\"" | "\"ANGRY\"" | "\"SAD\"" |
                  "\"SURPRISED\"" | "\"SLEEPY\"" | "\"CURIOUS\"" |
                  "\"LOVE\"" | "\"DIZZY\"" | "\"STAR\"" | "\"GROOVE\""

intensity   ::= "0" ( "." [0-9] [0-9]? )? | "1" ( ".0" "0"? )?

gaze-obj    ::= "{" ws
                "\"x\":" ws signed-float "," ws
                "\"y\":" ws signed-float
                ws "}"

signed-float ::= "-"? [0-9] ( "." [0-9]+ )?

string      ::= "\"" chars "\""
chars       ::= char*
char        ::= [^"\\] | "\\" escape
escape      ::= ["\\nrt/]
ws          ::= [ \t\n]*
```

**설계 포인트:**
- `emotion` 필드는 열거형으로 강제 → 워치의 `Emotion` enum과 1:1 매칭
- `intensity`는 선택적 → 기본값 0.5로 처리
- `gaze`는 선택적 → 없으면 워치가 자율 시선 유지
- `text`가 첫 번째 필드 → LLM이 텍스트를 먼저 생성하고 감정을 후결정

### 4.3 파싱 및 워치 전달 흐름

```
Qwen 출력 (CHAT_GRAMMAR 강제)
  │
  ├─ JSON 파싱 → ChatResponse 데이터 클래스
  │
  ├─ text → addChatMessage("assistant", text)
  │       → 노티피케이션 (필요 시)
  │
  ├─ emotion + intensity → AiboProtocol.EmotionCommand
  │                       → wearableBridge.sendEmotionCommand()
  │
  └─ gaze (있을 경우) → AiboProtocol.GazeCommand
                        → wearableBridge.sendGazeCommand()
```

```kotlin
// 파싱 코드 개념
data class ChatResponse(
    val text: String,
    val emotion: String,
    val intensity: Float = 0.5f,
    val gaze: Pair<Float, Float>? = null
)

fun parseChatResponse(jsonOutput: String): ChatResponse {
    val json = JSONObject(jsonOutput)
    return ChatResponse(
        text = json.getString("text"),
        emotion = json.getString("emotion"),
        intensity = json.optDouble("intensity", 0.5).toFloat(),
        gaze = if (json.has("gaze")) {
            val g = json.getJSONObject("gaze")
            g.getDouble("x").toFloat() to g.getDouble("y").toFloat()
        } else null
    )
}
```

---

## 5. 도구 모드(2-B) 흐름 설계

### 5.1 기존 ACTION/REPORT 구조 유지 여부

**결론: 유지하되 확장한다.**

기존 2단계 구조는 검증된 안정적 패턴이며, Yi 모델의 도구 호출 특성과도 잘 맞습니다.

```
변경 사항:
  기존: ACTION → 도구 실행 → REPORT(notify_user)
  신규: ACTION → 도구 실행 → ... (반복) → REPORT(notify_user + emotion)
```

### 5.2 Yi 모델의 도구 호출 문법 조정

Yi-1.5 6B는 `nCtx=2048`로 Qwen보다 컨텍스트가 짧습니다. 따라서:

```
최적화 사항:
  1. 시스템 프롬프트 간소화 (도구 정의만 포함, 감정 규칙 제거)
  2. 대화 히스토리 최소화 (직전 사용자 메시지 + 도구 결과만)
  3. MAX_PROMPT_CHARS를 4000으로 축소 (2048 토큰 대응)
  4. 도구 출력 truncation 더 공격적으로 (1000자)
```

**Yi용 시스템 프롬프트 구조:**

```
<|im_start|>system
너는 AIBO의 도구 실행 엔진이다.
사용자 요청을 도구 호출로 수행하고 결과를 보고한다.

## 도구 목록
<tools>
[도구 정의 - 감정 도구 제외]
</tools>

## 규칙
- 반드시 <tool_call> 형식으로 도구를 호출한다
- 결과 보고 시 notify_user를 사용한다
- 간결하게 보고한다
<|im_end|>
```

### 5.3 도구 실행 결과 → 감정 표현 + 노티피케이션 흐름

도구 모드의 결과는 **Yi가 생성한 텍스트 + 도구 성공/실패 상태**입니다.
감정 표현은 Yi가 아닌 **규칙 기반**으로 처리합니다:

```
Yi 도구 루프 완료
  │
  ├─ LoopResult 반환
  │
  ├─ toolCallsMade > 0 && response.isNotBlank()
  │   │
  │   ├─ 성공: AiboLifeEngine.onTaskCompleted(true)
  │   │   → HAPPY 감정 + success 진동
  │   │
  │   └─ 실패: AiboLifeEngine.onTaskCompleted(false)
  │       → SAD 감정 + error 진동
  │
  ├─ addChatMessage("assistant", response)
  │
  └─ [선택] Qwen으로 결과를 "감성적으로" 재포장
      → "명령이 성공적으로 실행되었어요! 결과를 확인해보세요."
      (추가 LLM 호출이므로 선택적)
```

---

## 6. 이벤트 흐름 재설계

### 6.1 새로운 전체 이벤트 흐름

```
┌─────────────────────────────────────────────────────────────────┐
│                         EventBus                                 │
│  UserChat | ShellOutput | WatchInteraction | Heartbeat(null)     │
└───────────────────────────┬─────────────────────────────────────┘
                            │
                            v
┌─────────────────────────────────────────────────────────────────┐
│                    ContextRouter (신규)                           │
│                                                                   │
│  Step 1: 이벤트 타입 기반 확정 분류                               │
│    ShellOutput/FileChanged/ScheduledTask → TOOL                   │
│    WatchInteraction → CHAT                                        │
│                                                                   │
│  Step 2: UserChat 키워드/패턴 분석                                │
│    강한 도구 신호 → TOOL                                          │
│    강한 채팅 신호 → CHAT                                          │
│    모호 → Step 3                                                  │
│                                                                   │
│  Step 3: Qwen 판별 (CLASSIFY_GRAMMAR)                            │
│    → "CHAT" 또는 "TOOL"                                          │
│                                                                   │
│  Step 4: Heartbeat 분기                                           │
│    pending tasks → TOOL                                           │
│    sensor context → CHAT                                          │
│    nothing → NO_ACTION                                            │
└──────────┬──────────────────────────────┬───────────────────────┘
           │ CHAT                          │ TOOL
           v                               v
┌──────────────────────┐    ┌──────────────────────────────────┐
│  ChatLoop (신규)      │    │  ToolLoop (기존 AgenticLoop 개조) │
│                       │    │                                   │
│  Qwen + CHAT_GRAMMAR  │    │  전략에 따라:                     │
│                       │    │    Qwen(간단) 또는 Yi(복잡)       │
│  입력: message/sensor │    │                                   │
│  출력: ChatResponse   │    │  ACTION → 도구 → REPORT          │
│    {text, emotion,    │    │                                   │
│     intensity, gaze}  │    │  출력: LoopResult                │
└──────────┬───────────┘    └──────────┬───────────────────────┘
           │                            │
           v                            v
┌─────────────────────────────────────────────────────────────────┐
│                    ResponseDispatcher (신규)                      │
│                                                                   │
│  ChatResponse:                                                    │
│    → text → chatMessages + 노티피케이션                           │
│    → emotion → wearableBridge.sendEmotionCommand()                │
│    → gaze → wearableBridge.sendGazeCommand()                      │
│                                                                   │
│  LoopResult:                                                      │
│    → response → chatMessages + 노티피케이션                       │
│    → success/fail → AiboLifeEngine.onTaskCompleted()              │
│    → [선택] Qwen으로 감성 재포장                                  │
└─────────────────────────────────────────────────────────────────┘
```

### 6.2 하트비트 라우팅 전략

하트비트는 **복합적** 성격을 가집니다:

```
하트비트 발동 (3분 유휴)
  │
  ├─ 할 일 큐 확인: memory.core.getTaskQueue()
  │   │
  │   ├─ pending/in_progress 태스크 있음
  │   │   → TOOL 분기 (Yi): 태스크 실행
  │   │   → 시스템 프롬프트: "대기 중인 태스크를 실행하세요"
  │   │
  │   └─ 태스크 없음
  │       │
  │       ├─ 센서 데이터 있음 (워치 연결 중)
  │       │   → CHAT 분기 (Qwen): 감정 표현
  │       │   → "워치 상태를 확인하고 적절한 반응을 하세요"
  │       │
  │       └─ 센서 데이터 없음
  │           → NO_ACTION (아무것도 안 함)
  │
  └─ 결과 처리: ResponseDispatcher
```

**핵심 결정:** 하트비트의 태스크 확인은 **LLM 호출 전에** `CoreMemory.getTaskQueue()`로 수행합니다. 이는 0ms 비용의 메모리 읽기이므로 불필요한 LLM 추론을 방지합니다.

### 6.3 센서 이벤트 라우팅

```
현재: WatchSensor → AiboLifeEngine (규칙 기반, LLM 불필요)
유지: 센서 데이터는 규칙 기반으로 즉시 처리 (변경 없음)

추가: 센서 컨텍스트를 ChatLoop의 시스템 프롬프트에 주입
      → Qwen이 "걷는 중이시네요! 산책 즐기세요~" 같은 맥락 응답 가능
```

### 6.4 에스컬레이션 메커니즘

CHAT 모드에서 도구가 필요한 상황을 감지하는 장치:

```kotlin
// ChatLoop에서 에스컬레이션 감지
fun runChat(message: String): ChatResult {
    val response = qwenGenerate(message, CHAT_GRAMMAR)
    val parsed = parseChatResponse(response)

    // 에스컬레이션 감지: 텍스트에 도구 필요성 암시
    if (needsEscalation(parsed.text)) {
        return ChatResult.EscalateToTool(originalMessage = message)
    }

    return ChatResult.Success(parsed)
}

// 에스컬레이션 조건 (규칙 기반)
fun needsEscalation(responseText: String): Boolean {
    val escalationPatterns = listOf(
        "할 수 없", "도구가 필요", "명령을 실행",
        "확인해볼게", "파일을 열어"
    )
    return escalationPatterns.any { responseText.contains(it) }
}
```

---

## 7. 구현 영향 분석

### 7.1 변경해야 할 파일 목록과 변경 규모

| 파일 | 변경 규모 | 설명 |
|------|----------|------|
| `AgentController.kt` | **대규모** | ContextRouter 통합, ChatLoop/ToolLoop 분기, 듀얼 엔진 관리 |
| `AgenticLoop.kt` | **중규모** | ToolLoop으로 리네이밍, Yi 전용 최적화, 감정 도구 제거 |
| `EventBus.kt` | **소규모** | ContextType enum 추가 (이벤트 구조는 유지) |
| `LlmEngine.kt` | **중규모** | 모델 핫스왑 지원, 현재 모델 ID 추적, unload/reload 메서드 |
| `AgentModelRegistry.kt` | **중규모** | 모델 역할(CHAT/TOOL) 태그 추가, 듀얼 모델 조합 정의 |
| `ModelConfig.kt` | **소규모** | 역할별 기본 설정 추가 |
| `GenerateConfig.kt` | **소규모** | CHAT_RESPONSE 프리셋 추가 |
| `CoreMemory.kt` | **소규모** | 채팅 모델용 간소화 프롬프트 메서드 |
| `MemoryManager.kt` | **소규모** | 채팅/도구 모드별 컨텍스트 빌더 |
| `ToolRouter.kt` | **소규모** | 채팅용 도구 목록 (감정 도구만) vs 도구용 전체 목록 분리 |
| `ToolCallParser.kt` | **중규모** | ChatResponse 파싱 추가 |
| `MainViewModel.kt` | **중규모** | 듀얼 모델 초기화 흐름, 모델 전환 상태 관리 |
| `SettingsViewModel.kt` | **중규모** | 채팅/도구 모델 각각 선택 UI 상태 |
| `SettingsScreen.kt` | **중규모** | 모델 역할별 선택 UI, 라우팅 모드 설정 |
| `AiboLifeEngine.kt` | **소규모** | 도구 완료 시 감정 매핑 강화 |
| `SensorContextProvider.kt` | **변경 없음** | 기존 그대로 사용 |
| `AiboProtocol.kt` | **변경 없음** | 기존 그대로 사용 |

### 7.2 새로 생성해야 할 파일

| 파일 | 위치 | 설명 |
|------|------|------|
| **`ContextRouter.kt`** | `agent/` | 입력 분류기. 이벤트 타입 + 키워드 + LLM 판별 하이브리드 로직 |
| **`ChatLoop.kt`** | `agent/` | Qwen 전용 채팅 루프. CHAT_GRAMMAR 사용, ChatResponse 생성 |
| **`ChatResponseParser.kt`** | `agent/` | ChatResponse JSON 파싱 및 유효성 검증 |
| **`ContextType.kt`** | `agent/` | enum class ContextType { CHAT, TOOL, UNKNOWN } |
| **`ModelRole.kt`** | `engine/` | enum class ModelRole { CHAT, TOOL } + 모델-역할 매핑 |
| **`DualModelManager.kt`** | `engine/` | 듀얼 모델 로딩/전환/해제 관리자 |
| **`ResponseDispatcher.kt`** | `agent/` | ChatResponse/LoopResult를 UI + 워치로 분배 |

### 7.3 하위 호환성 고려사항

```
1. 단일 모델 모드 유지:
   - 설정에서 "동일 모델 사용" 선택 시 기존과 동일하게 동작
   - ContextRouter가 모든 입력을 단일 모델로 라우팅
   - 기존 AgenticLoop 로직 그대로 사용

2. 모델 미다운로드 시:
   - 도구 모델(Yi)이 다운로드되지 않은 경우
   - Qwen이 모든 것을 처리 (성능은 저하되지만 동작은 함)
   - 설정에서 Yi 다운로드 유도

3. API 호환성:
   - AgentController의 public API 유지
     (sendMessage, stop, release, state, chatMessages)
   - 내부 구현만 변경
   - MainViewModel의 initializeAgent() 시그니처 유지

4. 메모리 포맷 호환:
   - CoreMemory, EpisodicMemory 파일 형식 변경 없음
   - 기존 메모리 데이터 그대로 사용 가능

5. 워치 프로토콜 호환:
   - AiboProtocol 변경 없음
   - 워치 앱 업데이트 불필요
```

### 7.4 전체 아키텍처 다이어그램 (신규)

```
┌─────────────────── AIBO 신규 아키텍처 ───────────────────┐
│                                                           │
│  ┌─────────┐   ┌────────────┐   ┌──────────────────┐     │
│  │ UI Layer│   │SettingsVM  │   │ MainViewModel    │     │
│  │(Compose)│◄──│            │──►│                  │     │
│  └────┬────┘   │ chatModel  │   │ initializeAgent()│     │
│       │        │ toolModel  │   │ stopAgent()      │     │
│       │        └────────────┘   └────────┬─────────┘     │
│       │                                   │               │
│       v                                   v               │
│  ┌──────────────────────────────────────────────────┐    │
│  │              AgentController                      │    │
│  │                                                    │    │
│  │  ┌────────────────┐  ┌─────────────────────────┐  │    │
│  │  │  ContextRouter  │  │  DualModelManager       │  │    │
│  │  │  (판별기)       │  │  chatEngine: LlmEngine  │  │    │
│  │  │                 │  │  toolEngine: LlmEngine?  │  │    │
│  │  │ classify(event) │  │  currentMode: ModelRole  │  │    │
│  │  └────────┬────────┘  └───────────┬─────────────┘  │    │
│  │           │                        │                │    │
│  │     ┌─────┴─────┐                 │                │    │
│  │     │           │                 │                │    │
│  │     v           v                 │                │    │
│  │  ┌───────┐  ┌────────┐           │                │    │
│  │  │ChatLoop│  │ToolLoop│◄──────────┘                │    │
│  │  │(Qwen)  │  │(Yi)    │                            │    │
│  │  │        │  │        │                            │    │
│  │  │CHAT_   │  │ACTION_ │                            │    │
│  │  │GRAMMAR │  │GRAMMAR │                            │    │
│  │  └───┬────┘  └───┬────┘                            │    │
│  │      │            │                                 │    │
│  │      v            v                                 │    │
│  │  ┌──────────────────────────────────────────────┐  │    │
│  │  │           ResponseDispatcher                  │  │    │
│  │  │                                                │  │    │
│  │  │  ChatResponse → UI + 워치(감정/시선)           │  │    │
│  │  │  LoopResult   → UI + 워치(성공/실패 진동)      │  │    │
│  │  └──────────────────────────────────────────────┘  │    │
│  └──────────────────────────────────────────────────────┘   │
│                                                           │
│  ┌──────────┐  ┌──────────┐  ┌──────────────────────┐    │
│  │MemoryMgr │  │ToolRouter│  │  AiboLifeEngine      │    │
│  │          │  │          │  │  (규칙 기반 즉시 반응) │    │
│  └──────────┘  └──────────┘  └──────────────────────┘    │
│                                                           │
│  ┌──────────────────────────────────────────────────────┐ │
│  │              WearableBridge (워치 통신)                │ │
│  └──────────────────────────────────────────────────────┘ │
└───────────────────────────────────────────────────────────┘
```

### 7.5 구현 우선순위 (단계별 로드맵)

```
Phase 1: 기반 구축 (1~2일)
  ├─ ContextType.kt, ModelRole.kt 생성
  ├─ ContextRouter.kt 생성 (규칙 기반만, LLM 판별 미포함)
  ├─ ChatResponseParser.kt 생성
  └─ CHAT_GRAMMAR 정의 및 테스트

Phase 2: ChatLoop 구현 (2~3일)
  ├─ ChatLoop.kt 생성 (Qwen + CHAT_GRAMMAR)
  ├─ ResponseDispatcher.kt 생성
  ├─ AgentController 리팩토링 (ChatLoop 통합)
  └─ 채팅 모드 E2E 테스트

Phase 3: 듀얼 모델 관리 (2~3일)
  ├─ DualModelManager.kt 생성
  ├─ LlmEngine.kt에 unload/reload 추가
  ├─ AgenticLoop → ToolLoop 리팩토링
  └─ 도구 모드 E2E 테스트

Phase 4: UI + 통합 (1~2일)
  ├─ SettingsViewModel 듀얼 모델 선택 지원
  ├─ SettingsScreen UI 업데이트
  ├─ 하위 호환 모드 ("단일 모델") 테스트
  └─ 전체 통합 테스트

Phase 5: 최적화 (1~2일)
  ├─ ContextRouter에 LLM 판별 (모호한 입력) 추가
  ├─ 에스컬레이션 메커니즘 구현
  ├─ 모델 전환 시 워치 감정 표현
  └─ 성능 벤치마크 및 튜닝
```

---

## 부록: 핵심 코드 스니펫

### A. ContextRouter 핵심 로직

```kotlin
package com.example.npuagent.agent

enum class ContextType { CHAT, TOOL, UNKNOWN }

class ContextRouter(
    private val memory: MemoryManager,
    private val chatEngine: LlmEngine? = null  // 모호한 입력 판별용
) {
    companion object {
        private val TOOL_STRONG_SIGNALS = listOf(
            "실행해", "설치해", "삭제해", "만들어줘", "파일을",
            "명령어", "셸", "shell", "빌드", "컴파일", "배포",
            "다운로드", "업로드", "저장해", "수정해"
        )

        private val CHAT_STRONG_SIGNALS = listOf(
            "안녕", "고마워", "어때", "기분", "날씨", "뭐해",
            "좋아", "싫어", "사랑", "재밌", "심심", "궁금",
            "알려줘", "설명해", "뭐야", "왜", "어떻게"
        )

        // GBNF: "CHAT" 또는 "TOOL" 1토큰만 생성
        private const val CLASSIFY_GRAMMAR = """
root ::= "CHAT" | "TOOL"
"""
    }

    fun classify(event: AgentEvent): ContextType {
        // Step 1: 이벤트 타입으로 확정
        return when (event) {
            is AgentEvent.ShellOutput,
            is AgentEvent.ShellProcessExit,
            is AgentEvent.FileChanged,
            is AgentEvent.ScheduledTask -> ContextType.TOOL

            is AgentEvent.WatchInteraction -> ContextType.CHAT

            is AgentEvent.UserChat -> classifyUserChat(event.message)

            else -> ContextType.CHAT
        }
    }

    fun classifyHeartbeat(): ContextType {
        val pendingTasks = memory.core.getTaskQueue()
            .filter { it.status in listOf("pending", "in_progress") }
        return if (pendingTasks.isNotEmpty()) ContextType.TOOL
        else ContextType.CHAT
    }

    private fun classifyUserChat(message: String): ContextType {
        val lower = message.lowercase()

        // Step 2: 강한 신호 매칭
        val toolScore = TOOL_STRONG_SIGNALS.count { lower.contains(it) }
        val chatScore = CHAT_STRONG_SIGNALS.count { lower.contains(it) }

        if (toolScore > 0 && chatScore == 0) return ContextType.TOOL
        if (chatScore > 0 && toolScore == 0) return ContextType.CHAT
        if (toolScore > chatScore) return ContextType.TOOL
        if (chatScore > toolScore) return ContextType.CHAT

        // Step 3: 모호 → LLM 판별 또는 기본값
        // (Phase 5에서 LLM 판별 추가)
        return ContextType.CHAT  // 기본: 채팅으로 안전하게 라우팅
    }
}
```

### B. ChatLoop 핵심 로직

```kotlin
package com.example.npuagent.agent

class ChatLoop(
    private val engine: LlmEngine,
    private val memory: MemoryManager,
    private val sensorProvider: SensorContextProvider?,
    private val chatConfig: GenerateConfig = GenerateConfig.CHAT_RESPONSE,
    private val onStatus: ((String) -> Unit)? = null
) {
    companion object {
        private const val TAG = "ChatLoop"

        private const val CHAT_GRAMMAR = """
root        ::= "{" ws "\"text\":" ws string "," ws "\"emotion\":" ws emotion ws "}"
emotion     ::= "\"NEUTRAL\"" | "\"HAPPY\"" | "\"ANGRY\"" | "\"SAD\"" | "\"SURPRISED\"" | "\"SLEEPY\"" | "\"CURIOUS\"" | "\"LOVE\"" | "\"DIZZY\"" | "\"STAR\"" | "\"GROOVE\""
string      ::= "\"" chars "\""
chars       ::= char*
char        ::= [^"\\] | "\\" escape
escape      ::= ["\\nrt/]
ws          ::= [ \t\n]*
"""
    }

    data class ChatResult(
        val text: String,
        val emotion: String,
        val escalate: Boolean = false
    )

    suspend fun run(userMessage: String): ChatResult {
        val prompt = buildChatPrompt(userMessage)
        onStatus?.invoke("💬 응답 생성 중...")

        val output = engine.generate(prompt, chatConfig, CHAT_GRAMMAR.trim())

        if (output.isBlank() || output.startsWith("[오류")) {
            return ChatResult("응답을 생성하지 못했습니다.", "SAD")
        }

        return try {
            val parsed = ChatResponseParser.parse(output)
            memory.onChatMessage("assistant", parsed.text)
            parsed
        } catch (e: Exception) {
            ChatResult(output, "NEUTRAL")
        }
    }

    private fun buildChatPrompt(userMessage: String): String = buildString {
        appendLine("<|im_start|>system")
        appendLine(memory.buildChatSystemPrompt())  // 간소화된 프롬프트
        sensorProvider?.getSensorContext()?.let {
            if (it.isNotBlank()) {
                appendLine()
                appendLine("## 현재 워치 상태")
                appendLine(it)
            }
        }
        appendLine()
        appendLine("반드시 JSON으로 응답: {\"text\": \"...\", \"emotion\": \"...\"}")
        appendLine("<|im_end|>")
        appendLine("<|im_start|>user")
        appendLine(userMessage)
        appendLine("<|im_end|>")
        append("<|im_start|>assistant")
    }
}
```

### C. DualModelManager 핵심 로직

```kotlin
package com.example.npuagent.engine

enum class ModelRole { CHAT, TOOL }

class DualModelManager(
    private val engine: LlmEngine
) {
    companion object {
        private const val TAG = "DualModelManager"
        private const val IDLE_TIMEOUT_MS = 5 * 60 * 1000L  // 5분
    }

    private var currentRole: ModelRole? = null
    private var currentModelId: String? = null
    private var chatModelPath: String? = null
    private var toolModelPath: String? = null
    private var chatModelConfig: ModelConfig? = null
    private var toolModelConfig: ModelConfig? = null
    private var lastToolUseMs: Long = 0L

    fun configure(
        chatPath: String, chatConfig: ModelConfig,
        toolPath: String?, toolConfig: ModelConfig?
    ) {
        chatModelPath = chatPath
        chatModelConfig = chatConfig
        toolModelPath = toolPath
        toolModelConfig = toolConfig
    }

    suspend fun ensureModel(
        context: android.content.Context,
        role: ModelRole
    ): Boolean {
        val targetPath = when (role) {
            ModelRole.CHAT -> chatModelPath
            ModelRole.TOOL -> toolModelPath ?: chatModelPath  // 폴백
        } ?: return false

        val targetConfig = when (role) {
            ModelRole.CHAT -> chatModelConfig
            ModelRole.TOOL -> toolModelConfig ?: chatModelConfig
        } ?: return false

        if (currentRole == role && engine.isLoaded) {
            return true  // 이미 올바른 모델 로딩됨
        }

        // 모델 전환 필요
        Log.i(TAG, "Switching model: $currentRole → $role")
        engine.stop()
        engine.release()

        val loaded = engine.loadModel(context, targetPath, targetConfig)
        if (loaded) {
            currentRole = role
            if (role == ModelRole.TOOL) lastToolUseMs = System.currentTimeMillis()
        }
        return loaded
    }

    /**
     * 도구 모델 사용 후 유휴 시간이 지나면 채팅 모델로 자동 복귀
     */
    suspend fun checkIdleRevert(context: android.content.Context) {
        if (currentRole == ModelRole.TOOL &&
            System.currentTimeMillis() - lastToolUseMs > IDLE_TIMEOUT_MS
        ) {
            Log.i(TAG, "Idle revert: TOOL → CHAT")
            ensureModel(context, ModelRole.CHAT)
        }
    }
}
```

---

## 결론

### 권장 아키텍처: 하이브리드 판별 + Qwen 만능 + Yi 에스컬레이션

1. **ContextRouter**: 규칙 기반 확정 분류 (80%) + 모호 시 Qwen 판별 (20%)
2. **기본 모드**: Qwen이 채팅 + 간단한 도구 모두 처리 (CHAT_GRAMMAR / ACTION_GRAMMAR 전환)
3. **에스컬레이션**: 복잡한 도구 체인이 필요할 때만 Yi 로딩
4. **모델 관리**: 단일 엔진 + 핫스왑 (Primary + Lazy Loading)
5. **하위 호환**: "단일 모델" 옵션으로 기존 동작 유지

이 아키텍처는 **사용자 체감 응답 속도를 최적화**하면서도 **복잡한 도구 작업의 품질을 보장**합니다. 대부분의 상호작용은 Qwen의 즉시 응답으로 처리되며, Yi는 정말 필요한 경우에만 로딩됩니다.
