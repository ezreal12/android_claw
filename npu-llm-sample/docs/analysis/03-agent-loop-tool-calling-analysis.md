# LLM 에이전트 루프 & 도구 호출 메커니즘 심층 분석

> **분석일**: 2026-04-01
> **대상**: NPU Agent APP (`app-agent` 모듈)
> **핵심 질문**: "LLM이 어떻게 도구를 호출하고, 결과를 받아서, 다음 행동을 결정하는가?"

---

## 목차

1. [아키텍처 개요 및 시퀀스 다이어그램](#1-아키텍처-개요-및-시퀀스-다이어그램)
2. [에이전트 컨트롤러 분석 (AgentController)](#2-에이전트-컨트롤러-분석)
3. [에이전틱 루프 분석 (AgenticLoop)](#3-에이전틱-루프-분석)
4. [프롬프트 엔지니어링 분석](#4-프롬프트-엔지니어링-분석)
5. [도구(Tool) 시스템 분석](#5-도구-시스템-분석)
6. [LLM 출력 파싱 분석 (ToolCallParser)](#6-llm-출력-파싱-분석)
7. [대화 관리 및 메모리 시스템](#7-대화-관리-및-메모리-시스템)
8. [비판적 평가](#8-비판적-평가)

---

## 1. 아키텍처 개요 및 시퀀스 다이어그램

### 1.1 컴포넌트 관계도

```
┌──────────────────────────────────────────────────────────────────┐
│                         MainViewModel                            │
│  (UI 계층 - initializeAgent, sendMessage)                        │
└────────────────────────┬─────────────────────────────────────────┘
                         │ agentController.sendMessage(msg)
                         ▼
┌──────────────────────────────────────────────────────────────────┐
│                      AgentController                             │
│  ┌──────────┐  ┌──────────────┐  ┌───────────────┐              │
│  │ LlmEngine│  │MemoryManager │  │SandboxManager │              │
│  └────┬─────┘  └──────┬───────┘  └───────┬───────┘              │
│       │               │                  │                       │
│  ┌────┴───────────────┴──────────────────┴──────┐               │
│  │              AgenticLoop                      │               │
│  │  ┌────────────┐  ┌────────────┐              │               │
│  │  │ToolRouter  │  │ToolCallParser│             │               │
│  │  └──────┬─────┘  └────────────┘              │               │
│  │         │                                     │               │
│  │  ┌──────┴──────────────────────────┐         │               │
│  │  │ Tools (8개)                      │         │               │
│  │  │ ShellTool, FileReadTool,        │         │               │
│  │  │ FileWriteTool, MemoryReadTool,  │         │               │
│  │  │ MemoryUpdateTool, TaskAddTool,  │         │               │
│  │  │ TaskCompleteTool, NotifyTool    │         │               │
│  │  └─────────────────────────────────┘         │               │
│  └───────────────────────────────────────────────┘              │
│                                                                  │
│  ┌──────────────────┐  ┌──────────┐                             │
│  │HeartbeatScheduler│  │ EventBus │                             │
│  └──────────────────┘  └──────────┘                             │
└──────────────────────────────────────────────────────────────────┘
```

### 1.2 에이전트 루프 전체 시퀀스 다이어그램

```
User            AgentController      EventBus       AgenticLoop       LlmEngine      ToolCallParser    ToolRouter      PtySession
 │                   │                  │                │                │                │               │               │
 │  sendMessage()    │                  │                │                │                │               │               │
 │──────────────────>│                  │                │                │                │               │               │
 │                   │  tryEmit(UserChat)                │                │                │               │               │
 │                   │─────────────────>│                │                │                │               │               │
 │                   │                  │  collect()     │                │                │               │               │
 │                   │<─────────────────│                │                │                │               │               │
 │                   │                  │                │                │                │               │               │
 │                   │  handleUserChat()                 │                │                │               │               │
 │                   │  loopMutex.withLock {             │                │                │               │               │
 │                   │  state=THINKING  │                │                │                │               │               │
 │                   │                  │                │                │                │               │               │
 │                   │  agenticLoop.run(userMessage)     │                │                │               │               │
 │                   │─────────────────────────────────>│                │                │               │               │
 │                   │                  │                │                │                │               │               │
 │                   │                  │  ┌─────────── WHILE LOOP (max 5 turns, 10 tool calls) ──────────────────────┐   │
 │                   │                  │  │             │                │                │               │          │   │
 │                   │                  │  │  buildPrompt(system + history)                │               │          │   │
 │                   │                  │  │             │                │                │               │          │   │
 │                   │                  │  │             │ generate(prompt, config)        │               │          │   │
 │                   │                  │  │             │───────────────>│                │               │          │   │
 │                   │                  │  │             │                │  [LLM inference]               │          │   │
 │                   │                  │  │             │  llmOutput     │                │               │          │   │
 │                   │                  │  │             │<───────────────│                │               │          │   │
 │                   │                  │  │             │                │                │               │          │   │
 │                   │                  │  │             │  parse(llmOutput)               │               │          │   │
 │                   │                  │  │             │───────────────────────────────>│               │          │   │
 │                   │                  │  │             │  (textResponse, toolCall)       │               │          │   │
 │                   │                  │  │             │<───────────────────────────────│               │          │   │
 │                   │                  │  │             │                │                │               │          │   │
 │                   │                  │  │  [Case A: toolCall != null]  │                │               │          │   │
 │                   │                  │  │             │  execute(toolCall)              │               │          │   │
 │                   │                  │  │             │────────────────────────────────────────────────>│          │   │
 │                   │                  │  │             │                │                │               │          │   │
 │                   │                  │  │             │                │                │  [ShellTool]  │          │   │
 │                   │                  │  │             │                │                │  executeCommand()        │   │
 │                   │                  │  │             │                │                │───────────────────────>│ │   │
 │                   │                  │  │             │                │                │  output       │        │ │   │
 │                   │                  │  │             │                │                │<──────────────────────│ │   │
 │                   │                  │  │             │                │                │               │        │ │   │
 │                   │                  │  │             │  ToolResult    │                │               │          │   │
 │                   │                  │  │             │<────────────────────────────────────────────────│          │   │
 │                   │                  │  │             │                │                │               │          │   │
 │                   │                  │  │  conversationHistory += (assistant, llmOutput)│               │          │   │
 │                   │                  │  │  conversationHistory += (tool, result)        │               │          │   │
 │                   │                  │  │             │                │                │               │          │   │
 │                   │                  │  │  [NEXT TURN - LLM sees tool result]           │               │          │   │
 │                   │                  │  │             │                │                │               │          │   │
 │                   │                  │  │  [Case B: textResponse != null && toolCall == null]           │          │   │
 │                   │                  │  │             │  finalResponse = textResponse   │               │          │   │
 │                   │                  │  │             │  BREAK                          │               │          │   │
 │                   │                  │  │             │                │                │               │          │   │
 │                   │                  │  └─────────── END WHILE LOOP ───────────────────────────────────────────────┘   │
 │                   │                  │                │                │                │               │               │
 │                   │  LoopResult      │                │                │                │               │               │
 │                   │<─────────────────────────────────│                │                │               │               │
 │                   │                  │                │                │                │               │               │
 │                   │  addChatMessage("assistant", response)            │                │               │               │
 │                   │  state=IDLE      │                │                │                │               │               │
 │                   │  }               │                │                │                │               │               │
 │  chatMessages     │                  │                │                │                │               │               │
 │<──────────────────│                  │                │                │                │               │               │
```

### 1.3 에이전트 루프 패턴: 단순 ReAct 루프

이 프로젝트의 에이전트 루프는 **단순 ReAct(Reason + Act) 패턴**을 따른다. Plan-and-Execute나 Tree of Thought 등의 복잡한 패턴은 사용하지 않는다.

핵심 구조:
1. **Reason**: LLM이 프롬프트를 받아 생각하고 응답 생성
2. **Act**: 도구 호출이 감지되면 실행
3. **Observe**: 도구 결과를 대화 이력에 추가
4. **Repeat**: 다음 턴에서 LLM이 도구 결과를 보고 다시 판단

---

## 2. 에이전트 컨트롤러 분석

> **파일**: `app-agent/src/main/java/com/example/npuagent/agent/AgentController.kt`

### 2.1 상태 머신

```kotlin
enum class AgentState { IDLE, LOADING, THINKING, ACTING, HEARTBEAT, STOPPED }
```

6개의 상태로 에이전트 생명주기를 관리한다:

| 상태 | 의미 | 전이 조건 |
|------|------|----------|
| `IDLE` | 대기 중, 이벤트 수신 가능 | 초기화 완료, 작업 완료 후 |
| `LOADING` | 모델 로딩 중 | `initialize()` 호출 시 |
| `THINKING` | 사용자 메시지 처리 중 (LLM 추론) | `handleUserChat()` 진입 시 |
| `ACTING` | 셸 출력 반응 중 | `handleShellOutput()` 진입 시 |
| `HEARTBEAT` | 자율 점검 실행 중 | `handleHeartbeat()` 진입 시 |
| `STOPPED` | 에이전트 중지 | `stop()` 호출 또는 로딩 실패 시 |

### 2.2 이벤트 기반 아키텍처

`AgentController`는 **이벤트 기반 아키텍처**를 채택한다. `EventBus`(Kotlin `SharedFlow`)를 통해 비동기 이벤트를 수신하고 처리한다.

```kotlin
// EventBus.kt
sealed class AgentEvent {
    data class UserChat(val message: String) : AgentEvent()
    data class ShellOutput(val output: String) : AgentEvent()
    data class ShellProcessExit(val exitCode: Int) : AgentEvent()
    data class FileChanged(val path: String) : AgentEvent()
    data class ScheduledTask(val taskId: String) : AgentEvent()
    object Heartbeat : AgentEvent()
    object Stop : AgentEvent()
}
```

7가지 이벤트 타입이 정의되어 있지만, 실제로 처리되는 이벤트는 4개이다:

| 이벤트 | 처리 여부 | 핸들러 |
|--------|----------|--------|
| `UserChat` | O | `handleUserChat()` |
| `Heartbeat` | O | `handleHeartbeat()` |
| `ShellOutput` | O | `handleShellOutput()` |
| `Stop` | O | `stop()` |
| `ShellProcessExit` | X | 미구현 (`else -> {}`) |
| `FileChanged` | X | 미구현 |
| `ScheduledTask` | X | 미구현 |

### 2.3 동시성 제어: Mutex

`loopMutex`를 사용하여 에이전틱 루프의 동시 실행을 방지한다:

```kotlin
private val loopMutex = Mutex()

private suspend fun handleUserChat(message: String) {
    loopMutex.withLock {
        _state.value = AgentState.THINKING
        // ... agenticLoop.run(userMessage = message)
        _state.value = AgentState.IDLE
    }
}
```

하트비트에서는 mutex가 이미 잠겨 있으면 건너뛴다:

```kotlin
private suspend fun handleHeartbeat() {
    if (loopMutex.isLocked) {
        Log.d(TAG, "Heartbeat skipped - mutex locked")
        return
    }
    loopMutex.withLock { ... }
}
```

**비판점**: `isLocked` 확인과 `withLock` 사이에 경쟁 조건(race condition)이 발생할 수 있다. 다른 코루틴이 그 사이에 mutex를 획득할 수 있으므로, `tryLock()`을 사용하는 것이 더 안전하다.

### 2.4 초기화 흐름

```kotlin
suspend fun initialize(modelPath: String, config: ModelConfig) {
    _state.value = AgentState.LOADING

    // 1. 모델 로딩
    val loaded = engine.loadModel(context, modelPath, config)

    // 2. 샌드박스 세션 생성
    val session = sandbox.createSession(scope)

    // 3. 도구 빌드 (8개)
    val tools = listOf(
        ShellTool(sandbox),
        FileReadTool(filesDir),
        FileWriteTool(filesDir),
        MemoryReadTool(memory),
        MemoryUpdateTool(memory),
        TaskAddTool(memory),
        TaskCompleteTool(memory),
        NotifyTool { msg -> addChatMessage("system", "🔔 $msg") }
    )
    toolRouter = ToolRouter(tools)
    agenticLoop = AgenticLoop(engine, toolRouter, memory, generateConfig)

    // 4. 이벤트 루프 시작 + 하트비트 시작
    _state.value = AgentState.IDLE
    startEventLoop()
    heartbeat.start()  // 3분마다 Heartbeat 이벤트 발생
}
```

### 2.5 하트비트 메커니즘

`HeartbeatScheduler`는 3분(180,000ms) 간격으로 `AgentEvent.Heartbeat`를 `EventBus`로 발행한다:

```kotlin
class HeartbeatScheduler(private val scope: CoroutineScope) {
    var intervalMs: Long = 180_000L  // 3분 기본값

    fun start(intervalMs: Long = this.intervalMs) {
        job = scope.launch {
            while (isActive) {
                delay(intervalMs)
                EventBus.emit(AgentEvent.Heartbeat)
            }
        }
    }
}
```

하트비트 시 LLM에게 "할 일이 있는지 점검하라"는 프롬프트가 전달되며, LLM은 `NO_ACTION`으로 응답하거나 도구를 호출할 수 있다. 이는 MemGPT/Letta 스타일의 자율 에이전트 패턴이다.

### 2.6 셸 출력 반응

10자 이상의 셸 출력이 발생하면 에이전트가 자동으로 반응한다:

```kotlin
private suspend fun handleShellOutput(output: String) {
    if (output.length > 10) {
        loopMutex.withLock {
            _state.value = AgentState.ACTING
            agenticLoop.run(userMessage = "셸 출력 발생:\n$output")
            _state.value = AgentState.IDLE
        }
    }
}
```

이 메커니즘은 장시간 실행되는 명령의 비동기 출력을 에이전트가 인식하고 대응할 수 있게 한다. 다만, 현재 구현에서는 셸 출력 이벤트의 발생 트리거가 명시적으로 연결되어 있지 않다 (TODO 수준).

---

## 3. 에이전틱 루프 분석

> **파일**: `app-agent/src/main/java/com/example/npuagent/agent/AgenticLoop.kt`

### 3.1 루프 상수

```kotlin
const val MAX_TURNS = 5          // 최대 LLM 호출 횟수
const val MAX_TOOL_CALLS = 10    // 최대 도구 실행 횟수
const val TOTAL_TIMEOUT_MS = 120_000L  // 전체 루프 타임아웃 (2분)
private const val MAX_TOOL_OUTPUT_CHARS = 2000  // 도구 출력 최대 길이
```

### 3.2 루프 핵심 로직 (run 함수)

`run()` 함수는 에이전트 루프의 심장이다. 전체 흐름을 단계별로 분석한다:

#### Step 1: 프롬프트 준비

```kotlin
suspend fun run(
    userMessage: String? = null,
    isHeartbeat: Boolean = false
): LoopResult = try { withTimeout(TOTAL_TIMEOUT_MS) {
    val systemPrompt = buildSystemPrompt(isHeartbeat)
    val conversationHistory = mutableListOf<Pair<String, String>>()

    // 메모리에서 컨텍스트 블록 추가
    val context = memory.buildContextBlock()
    if (context.isNotBlank()) {
        conversationHistory.add("system" to context)
    }

    // 사용자 메시지 또는 하트비트 프롬프트 추가
    if (userMessage != null) {
        conversationHistory.add("user" to userMessage)
        memory.onChatMessage("user", userMessage)
    } else if (isHeartbeat) {
        conversationHistory.add("system" to buildHeartbeatPrompt())
    }
```

- 시스템 프롬프트 = 정체성 + 사용자 프로필 + 할 일 목록 + 도구 정의
- 대화 이력에 메모리 컨텍스트(최근 하트비트 요약, 최근 활동)를 주입
- `memory.onChatMessage()`로 에피소딕 메모리에 기록

#### Step 2: 메인 while 루프

```kotlin
var turns = 0
var totalToolCalls = 0
var finalResponse = ""
var consecutiveParseErrors = 0

while (turns < MAX_TURNS && totalToolCalls < MAX_TOOL_CALLS) {
    turns++

    // 1) 프롬프트 빌드
    val fullPrompt = buildPrompt(systemPrompt, conversationHistory)

    // 2) GenerateConfig 선택
    val config = if (turns == 1 && !isHeartbeat) chatConfig else toolConfig

    // 3) LLM 호출
    val llmOutput = engine.generate(fullPrompt, config)
```

**중요한 설계 결정**: 첫 번째 턴에서는 `CHAT` config(높은 temperature)을, 이후 턴에서는 `TOOL_CALLING` config(낮은 temperature)을 사용한다.

| 파라미터 | CHAT | TOOL_CALLING |
|---------|------|-------------|
| maxTokens | 1024 | 512 |
| temperature | 0.8 | 0.1 |
| topK | 40 | 10 |
| topP | 0.9 | 0.9 |

이 전략은 합리적이다: 첫 응답은 자유로운 사고가 필요하고, 도구 호출 시에는 정확한 JSON 출력이 필요하기 때문이다.

#### Step 3: LLM 출력 분기 처리

```kotlin
    // 빈 응답 또는 오류 처리
    if (llmOutput.isBlank() || llmOutput.startsWith("[오류")) {
        finalResponse = llmOutput
        break
    }

    // 파싱
    val (textResponse, toolCall) = ToolCallParser.parse(llmOutput)

    // NO_ACTION 처리
    if (ToolCallParser.isNoAction(llmOutput)) {
        finalResponse = ""
        break
    }

    // Case A: 순수 텍스트 응답 → 루프 종료
    if (textResponse != null && toolCall == null) {
        finalResponse = textResponse
        if (!isHeartbeat) memory.onChatMessage("assistant", textResponse)
        break
    }

    // Case B: 도구 호출 → 실행 후 다음 턴
    if (toolCall != null) {
        consecutiveParseErrors = 0
        totalToolCalls++
        val result = toolRouter.execute(toolCall)
        memory.onToolResult(toolCall.name, result.output)

        // 대형 출력 잘라내기
        val truncatedOutput = if (result.output.length > MAX_TOOL_OUTPUT_CHARS) {
            val keep = MAX_TOOL_OUTPUT_CHARS / 2
            result.output.take(keep) +
                "\n...[${result.output.length - MAX_TOOL_OUTPUT_CHARS} chars truncated]...\n" +
                result.output.takeLast(keep)
        } else {
            result.output
        }

        // 대화 이력에 추가 → 다음 턴에서 LLM이 결과를 봄
        conversationHistory.add("assistant" to llmOutput)
        conversationHistory.add("tool" to "[도구 결과: ${toolCall.name}]\n$truncatedOutput")
    }

    // Case C: 파싱 실패 → 에러 피드백
    else {
        consecutiveParseErrors++
        if (consecutiveParseErrors >= 2) {
            finalResponse = llmOutput  // 2번 연속 실패 시 원문 반환
            break
        }
        val feedback = ToolCallParser.buildParseErrorFeedback(llmOutput, "도구 호출 형식 오류")
        conversationHistory.add("system" to feedback)
    }
}
```

### 3.3 루프 종료 조건 (5가지)

| # | 조건 | 결과 |
|---|------|------|
| 1 | LLM이 빈 응답 또는 오류 반환 | 오류 메시지 반환 |
| 2 | LLM이 `NO_ACTION` 출력 | 빈 문자열 반환 |
| 3 | LLM이 순수 텍스트 응답 (도구 호출 없음) | 텍스트 반환, 루프 종료 |
| 4 | `turns >= MAX_TURNS` (5) 또는 `totalToolCalls >= MAX_TOOL_CALLS` (10) | 마지막 응답 반환 |
| 5 | 2번 연속 파싱 실패 | 원본 LLM 출력 반환 |

### 3.4 도구 출력 잘라내기 (Truncation)

```kotlin
private const val MAX_TOOL_OUTPUT_CHARS = 2000

val truncatedOutput = if (result.output.length > MAX_TOOL_OUTPUT_CHARS) {
    val keep = MAX_TOOL_OUTPUT_CHARS / 2  // 앞 1000자 + 뒤 1000자
    result.output.take(keep) +
        "\n...[${result.output.length - MAX_TOOL_OUTPUT_CHARS} chars truncated]...\n" +
        result.output.takeLast(keep)
} else {
    result.output
}
```

Head+Tail 전략: 앞 1000자와 뒤 1000자를 보존하고 중간을 생략한다. 셸 출력의 경우 시작(명령어 에코)과 끝(결과/오류 메시지)이 중요하므로 합리적인 전략이다.

---

## 4. 프롬프트 엔지니어링 분석

### 4.1 프롬프트 포맷: ChatML

Qwen 2.5 모델의 공식 ChatML 포맷을 사용한다:

```
<|im_start|>system
{시스템 프롬프트}
<|im_end|>
<|im_start|>user
{사용자 메시지}
<|im_end|>
<|im_start|>assistant
```

`buildPrompt()` 함수에서 역할(role)별 ChatML 블록을 생성한다:

```kotlin
fun formatBlock(role: String, content: String): String = buildString {
    when (role) {
        "system" -> {
            appendLine("<|im_start|>system")
            appendLine(content)
            appendLine("<|im_end|>")
        }
        "user" -> {
            appendLine("<|im_start|>user")
            appendLine(content)
            appendLine("<|im_end|>")
        }
        "assistant" -> {
            appendLine("<|im_start|>assistant")
            appendLine(content)
            appendLine("<|im_end|>")
        }
        "tool" -> {
            appendLine("<|im_start|>user")
            appendLine("<tool_response>")
            appendLine(content)
            appendLine("</tool_response>")
            appendLine("<|im_end|>")
        }
    }
}
```

**주목할 점**: `tool` 역할의 메시지는 `<|im_start|>user` 블록 안에 `<tool_response>` XML 태그로 감싸서 전달된다. 이는 Qwen 2.5의 공식 function calling 포맷을 따른 것이다.

### 4.2 시스템 프롬프트 구조

시스템 프롬프트는 3개의 계층으로 구성된다:

#### 계층 1: 정체성 + 사용자 프로필 + 할 일 (CoreMemory)

```markdown
## 너의 정체성
너는 NPU Agent이다. Galaxy S25 Ultra의 NPU에서 구동되는 자율 AI 에이전트이다.
너는 리눅스 샌드박스(Ubuntu)를 자유롭게 조작할 수 있다.
너는 사용자의 요청에 응답하고, 사용자가 없을 때도 할 일을 스스로 판단하고 행동한다.
행동이 필요 없으면 NO_ACTION을 출력한다.

## 사용자 프로파일
아직 사용자 정보가 수집되지 않았습니다.
대화를 통해 사용자의 이름, 선호, 관심사 등을 학습하세요.

## 현재 할 일
- [pending] 작업 제목 (우선순위: 1)
  작업 설명
```

#### 계층 2: 도구 정의 (ToolRouter)

```markdown
# Tools
You may call one or more functions to assist with the user query.

You are provided with function signatures within <tools></tools> XML tags:
<tools>
{"type": "function", "function": {"name": "shell", "description": "리눅스 셸에서 명령을 실행합니다. sudo 사용 가능.", "parameters": {"type": "object", "properties": {"command": {"type": "string", "description": "실행할 셸 명령"}}, "required": ["command"]}}}
{"type": "function", "function": {"name": "file_read", ...}}
...
</tools>

For each function call, return a json object with function name and arguments within <tool_call></tool_call> XML tags:
<tool_call>
{"name": <function-name>, "arguments": <args-json-object>}
</tool_call>
```

이 형식은 **Qwen 2.5의 공식 도구 호출 프롬프트 형식**을 정확히 따른다. 최근 커밋 `2e114e5`에서 이 형식으로 변경된 것이 확인된다.

#### 계층 3: 하트비트 모드 지시 (조건부)

```markdown
## 하트비트 모드
현재 하트비트 시간입니다. 메모리와 할 일을 점검하고, 필요한 행동을 수행하세요.
행동이 필요 없으면 NO_ACTION을 출력하세요.
```

### 4.3 컨텍스트 윈도우 관리: Sliding Window

```kotlin
private fun buildPrompt(systemPrompt: String, history: List<Pair<String, String>>): String {
    val MAX_PROMPT_CHARS = 9000  // ~3000 tokens (chars/3 approximation for n_ctx=4096)

    // 시스템 프롬프트는 항상 포함
    val systemBlock = buildString { ... }
    val assistantSuffix = "<|im_start|>assistant"

    // 최신 → 오래된 순으로 이력을 추가, 예산 초과 시 중단
    val historyBlocks = mutableListOf<String>()
    var totalChars = systemBlock.length + assistantSuffix.length

    for (i in history.indices.reversed()) {
        val (role, content) = history[i]
        val block = formatBlock(role, content)
        if (totalChars + block.length > MAX_PROMPT_CHARS && historyBlocks.isNotEmpty()) {
            Log.w(TAG, "buildPrompt: sliding window trimmed ${i + 1} oldest entries")
            break  // 예산 초과, 오래된 이력부터 제거
        }
        historyBlocks.add(0, block)  // 시간순 유지를 위해 앞에 삽입
        totalChars += block.length
    }

    return buildString {
        append(systemBlock)
        historyBlocks.forEach { append(it) }
        append(assistantSuffix)  // 어시스턴트 턴 열기
    }
}
```

**슬라이딩 윈도우 전략**:
- `n_ctx=4096` 토큰이므로, 문자 기준 `9000자` (~3000 토큰)로 프롬프트를 제한
- 시스템 프롬프트는 항상 포함 (우선순위 최고)
- 최신 대화부터 역순으로 추가, 예산 초과 시 오래된 이력 삭제
- `<|im_start|>assistant` 접미사로 LLM이 어시스턴트로서 응답하도록 유도

**토큰 추정**: `chars/3` 근사값을 사용한다. 한국어의 경우 실제 토큰당 문자 수가 더 적을 수 있어(~1.5-2자/토큰), 한국어 프롬프트에서는 실제 토큰 수가 예상보다 많을 수 있다.

---

## 5. 도구(Tool) 시스템 분석

### 5.1 도구 인터페이스

```kotlin
// Tool.kt
data class ToolCall(val name: String, val arguments: JSONObject)
data class ToolResult(val success: Boolean, val output: String)

interface Tool {
    val name: String
    val description: String
    val parametersSchema: String  // JSON Schema 문자열
    suspend fun execute(args: JSONObject): ToolResult
}
```

모든 도구는 `Tool` 인터페이스를 구현한다. `suspend fun`이므로 비동기 실행이 가능하다.

### 5.2 등록된 도구 목록 (8개)

| 도구 | 이름 | 설명 | 핵심 기능 |
|------|------|------|----------|
| `ShellTool` | `shell` | 리눅스 셸 명령 실행 | `PtySession.executeCommand()`, 30초 타임아웃, 출력 4000자 제한 |
| `FileReadTool` | `file_read` | 파일 읽기 | `File.readText()`, 8000자 제한, `context.filesDir` 기준 |
| `FileWriteTool` | `file_write` | 파일 쓰기 | `File.writeText()`, 부모 디렉토리 자동 생성 |
| `MemoryReadTool` | `memory_read` | 메모리 섹션 읽기 | identity, user_profile, task_queue, recent_episodes |
| `MemoryUpdateTool` | `memory_update` | 메모리 섹션 업데이트 | identity, user_profile |
| `TaskAddTool` | `task_add` | 할 일 추가 | title, description, priority(0-2) |
| `TaskCompleteTool` | `task_complete` | 할 일 완료 | task_id로 상태 변경 |
| `NotifyTool` | `notify_user` | 사용자 알림 | 콜백으로 채팅 메시지 추가 |

### 5.3 도구 라우팅 (ToolRouter)

```kotlin
class ToolRouter(private val tools: List<Tool>) {
    private val toolMap = tools.associateBy { it.name }

    fun getToolDefinitions(): String = buildString {
        // Qwen 2.5 공식 형식으로 도구 정의 생성
        appendLine("# Tools")
        appendLine("You may call one or more functions to assist with the user query.")
        appendLine("<tools>")
        for (tool in tools) {
            appendLine("""{"type": "function", "function": {"name": "${tool.name}", ...}}""")
        }
        appendLine("</tools>")
        appendLine("<tool_call>")
        appendLine("""{"name": <function-name>, "arguments": <args-json-object>}""")
        appendLine("</tool_call>")
    }

    suspend fun execute(toolCall: ToolCall): ToolResult {
        val tool = toolMap[toolCall.name]
        if (tool == null) {
            return ToolResult(false, "알 수 없는 도구: ${toolCall.name}")
        }
        return try {
            tool.execute(toolCall.arguments)
        } catch (e: Exception) {
            ToolResult(false, "도구 실행 오류: ${e.message}")
        }
    }
}
```

**설계 특징**:
- `associateBy`로 O(1) 도구 검색
- 알 수 없는 도구 호출 시 실패 결과 반환 (예외 아님)
- 도구 실행 중 예외 발생 시 `ToolResult(false, ...)` 반환 (상위로 전파되지 않음)
- 실행 시간 로깅 (성능 모니터링)

### 5.4 ShellTool 심층 분석

가장 핵심적인 도구인 `ShellTool`은 `SandboxManager` → `PtySession`을 통해 실제 리눅스 명령을 실행한다:

```kotlin
class ShellTool(private val sandbox: SandboxManager) : Tool {
    override suspend fun execute(args: JSONObject): ToolResult {
        val command = args.optString("command", "")
        if (command.isBlank()) return ToolResult(false, "명령이 비어있습니다")

        val session = sandbox.getCurrentSession()
            ?: return ToolResult(false, "샌드박스 세션이 없습니다.")

        val output = session.executeCommand(command, timeoutMs = 30000)
        return ToolResult(true, output.take(4000))  // 출력 4000자 제한
    }
}
```

`PtySession.executeCommand()`의 명령 실행 메커니즘:

```kotlin
// PtySession.kt
suspend fun executeCommand(command: String, timeoutMs: Long = 30000): String {
    val marker = "___CMD_DONE_${System.currentTimeMillis()}___"
    val fullCommand = "$command; echo $marker\n"

    // 출력 수집
    val collected = StringBuilder()
    val job = scope.launch {
        outputFlow.collect { text ->
            collected.append(text)
            if (collected.contains(marker)) {
                cancel()  // 마커 발견 시 수집 종료
            }
        }
    }

    write(fullCommand)  // PTY에 명령 전송

    try {
        withTimeout(timeoutMs) { job.join() }
    } catch (e: TimeoutCancellationException) {
        job.cancel()  // 타임아웃 시 수집 중단
    }

    // 마커 제거 후 결과 반환
    val markerIdx = result.indexOf(marker)
    return if (markerIdx >= 0) {
        result.substring(0, markerIdx).trim()
    } else {
        result.trim()
    }
}
```

**마커 기반 명령 완료 감지**: `___CMD_DONE_timestamp___` 마커를 명령 뒤에 echo하여, 명령 실행 완료 시점을 정확히 감지한다. 이는 PTY의 비동기 출력 스트림에서 "명령이 끝났는가?"를 판단하는 실용적인 방법이다.

---

## 6. LLM 출력 파싱 분석

> **파일**: `app-agent/src/main/java/com/example/npuagent/agent/ToolCallParser.kt`

### 6.1 파서 구조

```kotlin
object ToolCallParser {
    private val TOOL_CALL_REGEX = Regex(
        """<tool_call>\s*(\{.*?\})\s*</tool_call>""",
        RegexOption.DOT_MATCHES_ALL
    )
    private const val NO_ACTION = "NO_ACTION"
```

정규식 `<tool_call>\s*(\{.*?\})\s*</tool_call>`로 도구 호출을 추출한다. `DOT_MATCHES_ALL` 옵션으로 여러 줄에 걸친 JSON도 매칭한다.

### 6.2 파싱 흐름

```
LLM 출력
    │
    ▼
NO_ACTION 포함? ──yes──> (null, null) 반환 → 루프 종료
    │ no
    ▼
<tool_call>..JSON..</tool_call> 매칭? ──yes──> JSON 파싱
    │ no                                         │
    ▼                                            ▼
순수 텍스트 응답                           name + arguments 추출
(text, null) 반환                          │
                                           ├─ 성공 → (null, ToolCall) 반환
                                           └─ JSON 오류 → (rawText, null) 반환
```

```kotlin
fun parse(llmOutput: String): Pair<String?, ToolCall?> {
    if (isNoAction(llmOutput)) return Pair(null, null)

    val match = TOOL_CALL_REGEX.find(llmOutput)
    if (match != null) {
        return try {
            val json = JSONObject(match.groupValues[1])
            val name = json.getString("name")
            val arguments = json.optJSONObject("arguments") ?: JSONObject()
            Pair(null, ToolCall(name, arguments))
        } catch (e: Exception) {
            Pair(llmOutput, null)  // JSON 파싱 실패 → 텍스트로 처리
        }
    }

    return Pair(llmOutput.trim(), null)  // 도구 호출 없음
}
```

### 6.3 NO_ACTION 감지

```kotlin
fun isNoAction(output: String): Boolean {
    return output.trim().uppercase().contains(NO_ACTION)
}
```

대소문자 무관하게 `NO_ACTION` 문자열 포함 여부를 확인한다. 하트비트 모드에서 에이전트가 "할 일이 없다"고 판단할 때 사용한다.

### 6.4 파싱 에러 피드백

파싱이 실패하면 LLM에게 올바른 형식을 안내하는 피드백을 전달한다:

```kotlin
fun buildParseErrorFeedback(rawOutput: String, error: String): String {
    return "[시스템] 도구 호출 파싱 실패: $error\n" +
           "올바른 형식: <tool_call>{\"name\":\"도구이름\",\"arguments\":{...}}</tool_call>\n" +
           "다시 시도하거나, 텍스트로 응답하세요."
}
```

이 피드백은 `system` 역할로 대화 이력에 추가되어, 다음 턴에서 LLM이 형식을 교정할 수 있게 한다. 2번 연속 실패하면 포기하고 원본 출력을 반환한다.

### 6.5 파싱 취약점 분석

| 취약점 | 설명 | 위험도 |
|--------|------|--------|
| **Non-greedy 매칭 한계** | `\{.*?\}`는 첫 번째 `}`에서 멈출 수 있어, 중첩된 JSON 객체 파싱 실패 가능 | 높음 |
| **단일 도구 호출만 지원** | `TOOL_CALL_REGEX.find()`는 첫 번째 매칭만 반환. 다중 도구 호출 불가 | 중간 |
| **텍스트 + 도구 혼합 미지원** | LLM이 텍스트와 도구 호출을 함께 출력하면 텍스트 부분이 무시됨 | 중간 |
| **NO_ACTION 오탐** | 텍스트에 "NO_ACTION"이 우연히 포함되면 오작동 | 낮음 |

특히 **중첩 JSON 문제**가 가장 심각하다. 예를 들어:

```json
<tool_call>
{"name": "shell", "arguments": {"command": "echo '{\"key\": \"value\"}'"}}}
</tool_call>
```

이 경우 `.*?`가 첫 번째 `}`에서 멈져 `{"name": "shell", "arguments": {"command": "echo '{\"key\": \"value\"'"}` 까지만 매칭하여 JSON 파싱 오류가 발생할 수 있다.

---

## 7. 대화 관리 및 메모리 시스템

### 7.1 대화 이력 구조

대화 이력은 `mutableListOf<Pair<String, String>>()`로 관리된다. 역할(role)과 내용(content)의 쌍이다:

| 역할 | ChatML 변환 | 용도 |
|------|------------|------|
| `system` | `<\|im_start\|>system` | 메모리 컨텍스트, 하트비트 프롬프트, 파싱 에러 피드백 |
| `user` | `<\|im_start\|>user` | 사용자 메시지 |
| `assistant` | `<\|im_start\|>assistant` | LLM의 이전 응답 (도구 호출 포함) |
| `tool` | `<\|im_start\|>user` + `<tool_response>` 래핑 | 도구 실행 결과 |

**주목할 점**: 대화 이력은 `AgenticLoop.run()` 호출마다 새로 생성된다. 즉, **턴 간 이력은 유지되지만, 세션 간 이력은 유지되지 않는다**. 이전 대화의 맥락은 `MemoryManager.buildContextBlock()`의 에피소딕 메모리 요약으로만 제공된다.

### 7.2 메모리 아키텍처 (3계층)

```
MemoryManager
├── CoreMemory (파일 기반, 영구)
│   ├── IDENTITY.md       ← 에이전트 정체성
│   ├── USER_PROFILE.md   ← 사용자 프로필
│   └── TASK_QUEUE.json   ← 할 일 목록
├── EpisodicMemory (SQLite 기반, 영구)
│   └── episodes 테이블    ← 모든 상호작용 기록
│       (id, timestamp, type, role, content, summary, metadata)
└── ProceduralMemory (JSON 파일 기반, 영구)
    └── procedures.json    ← 학습된 절차/패턴
        (name, steps, successCount, failureCount, learnedFix, confidence)
```

#### CoreMemory: 에이전트의 "자아"

- **IDENTITY.md**: 에이전트가 자신이 누구인지 기술한 파일. LLM이 `memory_update` 도구로 자기 정체성을 업데이트할 수 있다.
- **USER_PROFILE.md**: 사용자 정보. 대화를 통해 학습한 정보를 기록한다.
- **TASK_QUEUE.json**: 에이전트가 자율적으로 관리하는 할 일 목록. 우선순위(0-2)와 상태(pending/in_progress/done/failed) 추적.

#### EpisodicMemory: 경험 기록

SQLite 데이터베이스에 모든 이벤트를 기록한다:
- 채팅 메시지, 하트비트 결과, 도구 실행 결과, 에이전트 행동
- 시간 기반 인덱스로 최근 활동 조회
- `toRecentContextBlock()`으로 최근 10개 에피소드를 프롬프트에 주입
- 30일 이상 오래된 에피소드 자동 삭제 (`pruneOldEpisodes()`)

#### ProceduralMemory: 절차 학습 (현재 미활용)

`ProceduralMemory`는 반복 작업의 성공/실패 패턴을 학습하는 메커니즘이다:

```kotlin
data class Procedure(
    val name: String,
    val steps: List<String>,
    val successCount: Int,
    val failureCount: Int,
    val lastFailureReason: String?,
    val learnedFix: String?,
    val confidence: Float  // 0.0 ~ 1.0
)
```

현재 코드에서 `ProceduralMemory`를 직접 호출하는 도구나 루프 로직은 **존재하지 않는다**. `MemoryManager`에 `procedural` 필드로 초기화되지만, `buildSystemPrompt()`이나 `buildContextBlock()`에서 사용되지 않는다. 향후 확장을 위한 스켈레톤이다.

### 7.3 메모리 → 프롬프트 주입 흐름

```
AgenticLoop.run()
    │
    ├── buildSystemPrompt(isHeartbeat)
    │       └── memory.buildSystemPrompt()
    │               └── core.toPromptBlock()
    │                       ├── 정체성 (IDENTITY.md)
    │                       ├── 사용자 프로필 (USER_PROFILE.md)
    │                       └── 할 일 목록 (TASK_QUEUE.json)
    │
    └── memory.buildContextBlock()
            ├── episodic.getRecentHeartbeatSummaries(3)
            └── episodic.toRecentContextBlock(10)
                    └── 최근 10개 에피소드
```

---

## 8. 비판적 평가

### 8.1 에이전트 루프 견고성 (Robustness)

#### 강점

| 항목 | 평가 | 설명 |
|------|------|------|
| **무한 루프 방지** | 우수 | `MAX_TURNS=5`, `MAX_TOOL_CALLS=10`, `TOTAL_TIMEOUT_MS=120s` 3중 보호 |
| **동시성 제어** | 양호 | `Mutex`로 에이전틱 루프 동시 실행 방지 |
| **도구 실행 에러 격리** | 우수 | `ToolRouter`가 예외를 `ToolResult(false, ...)`로 변환, 루프 중단 없음 |
| **파싱 에러 복구** | 양호 | 에러 피드백 후 재시도, 2회 실패 시 graceful 종료 |
| **타임아웃 계층** | 양호 | 전체 루프 120초 + 개별 명령 30초 |

#### 약점

| 항목 | 위험도 | 설명 |
|------|--------|------|
| **세션 간 대화 이력 없음** | 높음 | `run()` 호출마다 `conversationHistory`가 초기화됨. 이전 대화의 맥락은 에피소딕 메모리 요약(200자 제한)으로만 전달 |
| **토큰 카운팅 부재** | 높음 | `chars/3` 근사값으로 토큰을 추정. 한국어/CJK 문자에서 토큰 수가 과소 추정될 수 있어 컨텍스트 오버플로우 위험 |
| **하트비트 경쟁 조건** | 중간 | `isLocked` 체크 후 `withLock` 사이에 다른 코루틴이 끼어들 수 있음 |
| **GenerateConfig 전환 로직** | 중간 | `turns == 1 && !isHeartbeat`일 때만 CHAT config 사용. 하트비트에서는 항상 TOOL_CALLING(low temp)이므로 자유로운 사고 제한 |
| **도구 결과에 대한 검증 없음** | 중간 | `ShellTool`이 반환한 출력의 의미를 에이전트 루프에서 검증하지 않음. 성공/실패 판단은 전적으로 LLM에 위임 |

### 8.2 도구 호출 포맷 신뢰성 (소형 모델에서)

**Qwen 2.5 3B Q4_0**은 약 3B 파라미터의 양자화 모델이다. 이 규모에서의 도구 호출 신뢰성은 핵심 과제이다.

| 요소 | 설계 | 평가 |
|------|------|------|
| **Qwen 2.5 공식 포맷 사용** | `<tool_call>{JSON}</tool_call>` | 모델 학습 데이터와 일치하여 파싱 성공률 극대화 |
| **도구 호출 시 낮은 temperature** | `temp=0.1, topK=10` | 결정론적 출력으로 형식 준수율 향상 |
| **단순한 JSON 구조** | `{"name": "...", "arguments": {...}}` | 2단계 중첩만 필요하여 소형 모델에서도 생성 가능 |
| **파싱 에러 재시도** | 최대 1회 재시도 + 형식 피드백 | 일시적 파싱 오류 복구 |
| **정규식 비-탐욕적 매칭** | `\{.*?\}` | 중첩 JSON에서 실패 가능 |

**실제 위험 시나리오**:

1. **불완전한 JSON 생성**: 3B 모델은 복잡한 JSON의 괄호 균형을 맞추지 못할 수 있다
2. **도구 이름 오타**: `shell` 대신 `Shell` 또는 `run_shell` 등으로 생성
3. **혼합 출력**: 텍스트와 도구 호출을 함께 출력하여 파싱 혼란
4. **한국어 인코딩 문제**: JSON 값에 한국어가 포함될 때 이스케이프 처리 불일치

### 8.3 주요 에이전트 프레임워크와의 비교

#### vs OpenClaw (Claude Code)

| 기능 | OpenClaw | NPU Agent APP |
|------|----------|---------------|
| **루프 패턴** | 6단계 파이프라인 (Intake → Context → Inference → Execution → Streaming → Persistence) | 단순 ReAct while 루프 |
| **도구 호출 포맷** | Native function calling (API 레벨 지원) | XML 태그 기반 파싱 (클라이언트 사이드) |
| **다중 도구 호출** | 병렬 다중 도구 호출 가능 | 턴당 단일 도구 호출만 가능 |
| **스트리밍** | 실시간 토큰 스트리밍 | 전체 생성 후 일괄 반환 |
| **컨텍스트 관리** | 128K+ 토큰 + 요약 기반 압축 | 9000자(~3000 토큰) 슬라이딩 윈도우 |
| **도구 수** | 18+ (shell, file, browser, MCP 등) | 8개 |
| **프로세스 격리** | Docker/VM 기반 샌드박스 | proot + Ubuntu rootfs (사용자 공간 격리) |
| **모델 규모** | Claude Sonnet/Opus (수백B 파라미터) | Qwen 2.5 3B Q4_0 |

#### vs Open Interpreter

| 기능 | Open Interpreter | NPU Agent APP |
|------|-----------------|---------------|
| **실행 환경** | 데스크톱 (Python) | 모바일 (Android/Kotlin) |
| **모델 지원** | 다중 provider (OpenAI, Anthropic, Ollama 등) | 단일 on-device 모델 |
| **도구 호출** | LiteLLM의 function calling API | 커스텀 XML 파싱 |
| **안전성** | 코드 실행 전 사용자 확인 프롬프트 | 자동 실행 (확인 없음) |
| **자율 모드** | 지원 (--auto_run) | 하트비트 기반 자율 행동 |
| **메모리** | 대화 이력만 | 3계층 메모리 (Core + Episodic + Procedural) |

#### vs MemGPT/Letta

| 기능 | MemGPT/Letta | NPU Agent APP |
|------|-------------|---------------|
| **메모리 아키텍처** | Core Memory + Recall Memory + Archival Memory | Core + Episodic + Procedural |
| **하트비트** | 지원 (idle 상태에서 자율 행동) | 지원 (3분 간격) |
| **self-editing memory** | 도구로 메모리 직접 수정 | `memory_update` 도구로 수정 가능 |
| **컨텍스트 압축** | 동적 요약 기반 압축 | 단순 슬라이딩 윈도우 (요약 없음) |
| **모델 의존성** | 클라우드 대형 모델 | 로컬 소형 모델 |

### 8.4 핵심 개선 제안

#### 우선순위 높음

1. **토큰 카운터 도입**: `chars/3` 대신 실제 tokenizer(tiktoken 또는 sentencepiece)를 사용하여 프롬프트 길이를 정확히 제어. 특히 한국어 프롬프트에서 컨텍스트 오버플로우 방지.

2. **중첩 JSON 파싱 강화**: `ToolCallParser`의 정규식을 개선하거나, 괄호 균형 기반 파서를 구현. 예:
   ```kotlin
   // 괄호 균형 기반 JSON 추출
   fun extractBalancedJson(text: String, startIdx: Int): String? {
       var depth = 0
       for (i in startIdx until text.length) {
           when (text[i]) {
               '{' -> depth++
               '}' -> { depth--; if (depth == 0) return text.substring(startIdx, i + 1) }
           }
       }
       return null
   }
   ```

3. **세션 간 대화 이력 연속성**: `conversationHistory`를 `run()` 외부로 옮기고, 에이전틱 루프가 이전 대화의 맥락을 유지하도록 개선. 현재는 매 `run()` 호출마다 이력이 초기화된다.

#### 우선순위 중간

4. **도구 호출 전 텍스트 보존**: LLM이 "이 파일을 확인해보겠습니다" + `<tool_call>` 형태로 출력할 때, 텍스트 부분을 사용자에게 표시.

5. **다중 도구 호출 지원**: `TOOL_CALL_REGEX.findAll()`을 사용하여 단일 턴에서 여러 도구를 호출할 수 있도록 확장.

6. **안전성 강화**: 위험한 명령(`rm -rf /`, `dd if=/dev/zero` 등)에 대한 필터링 또는 사용자 확인 메커니즘.

#### 우선순위 낮음

7. **ProceduralMemory 활성화**: 현재 스켈레톤 상태인 절차 메모리를 시스템 프롬프트에 통합하여, 에이전트가 반복 작업의 성공 패턴을 학습.

8. **스트리밍 출력**: 현재 전체 생성 후 일괄 반환하는 방식에서, 토큰 단위 스트리밍으로 전환하여 사용자 체감 응답 시간 개선.

9. **미구현 이벤트 처리**: `ShellProcessExit`, `FileChanged`, `ScheduledTask` 이벤트 핸들러 구현.

---

## 부록: 전체 데이터 흐름 요약

```
[사용자 입력]
    │
    ▼
UI (ChatScreen) → MainViewModel.agentController.sendMessage(msg)
    │
    ▼
EventBus.tryEmit(AgentEvent.UserChat(msg))
    │
    ▼
AgentController.startEventLoop() → collect { event ->
    when (event) {
        UserChat → handleUserChat(msg)
    }
}
    │
    ▼
AgentController.handleUserChat(msg)
    │  loopMutex.withLock { state = THINKING }
    │
    ▼
AgenticLoop.run(userMessage = msg)
    │
    ├── [Step 1] buildSystemPrompt()
    │       ├── CoreMemory.toPromptBlock()
    │       │       ├── IDENTITY.md (정체성)
    │       │       ├── USER_PROFILE.md (사용자 프로필)
    │       │       └── TASK_QUEUE.json (할 일)
    │       └── ToolRouter.getToolDefinitions()
    │               └── 8개 도구의 JSON Schema 정의
    │
    ├── [Step 2] buildContextBlock()
    │       ├── EpisodicMemory.getRecentHeartbeatSummaries(3)
    │       └── EpisodicMemory.toRecentContextBlock(10)
    │
    ├── [Step 3] conversationHistory.add("user", msg)
    │
    └── [Step 4] WHILE LOOP
            │
            ├── buildPrompt(system + history)
            │       └── ChatML 포맷으로 조립
            │           시스템 블록 + 이력 블록(슬라이딩 윈도우) + assistant 접미사
            │
            ├── LlmEngine.generate(prompt, config)
            │       └── NpuLlmEngine → llama.cpp → Qwen 2.5 3B 추론
            │
            ├── ToolCallParser.parse(llmOutput)
            │       ├── NO_ACTION → break (빈 응답)
            │       ├── 순수 텍스트 → break (텍스트 응답)
            │       ├── <tool_call> 매칭 → ToolCall 객체 생성
            │       └── 파싱 실패 → 에러 피드백, 재시도
            │
            └── [도구 호출인 경우]
                    ├── ToolRouter.execute(toolCall)
                    │       ├── ShellTool → PtySession.executeCommand()
                    │       │       └── proot + Ubuntu bash에서 명령 실행
                    │       ├── FileReadTool → File.readText()
                    │       ├── FileWriteTool → File.writeText()
                    │       ├── MemoryReadTool → CoreMemory/EpisodicMemory 조회
                    │       ├── MemoryUpdateTool → CoreMemory 업데이트
                    │       ├── TaskAddTool → TASK_QUEUE.json에 추가
                    │       ├── TaskCompleteTool → 작업 상태 변경
                    │       └── NotifyTool → UI 채팅 메시지 추가
                    │
                    ├── 결과 잘라내기 (2000자, Head+Tail)
                    │
                    ├── conversationHistory += (assistant, llmOutput)
                    ├── conversationHistory += (tool, "[도구 결과: name]\n출력")
                    │
                    └── 다음 턴 → LLM이 도구 결과를 보고 다시 판단

[루프 종료]
    │
    ▼
LoopResult(response, toolCallsMade, turns)
    │
    ▼
AgentController → addChatMessage("assistant", response)
    │  state = IDLE
    │
    ▼
UI (ChatScreen) → chatMessages StateFlow 관찰 → 화면에 표시
```

---

## 결론

이 프로젝트의 에이전트 루프는 **소형 on-device 모델의 제약**에 맞게 설계된 실용적인 ReAct 구현이다. Qwen 2.5의 공식 도구 호출 포맷 채택, 이중 GenerateConfig 전략(CHAT vs TOOL_CALLING), 3중 루프 보호(턴/도구/시간), 3계층 메모리 아키텍처 등 핵심 설계 결정은 합리적이다.

가장 큰 제약은 **컨텍스트 윈도우 크기(~3000 토큰)**와 **소형 모델의 도구 호출 신뢰성**이다. 토큰 카운팅 정확도 개선, JSON 파싱 강건성 향상, 세션 간 대화 연속성 확보가 다음 단계의 핵심 과제이다.

OpenClaw/Open Interpreter 등의 데스크톱 에이전트와 비교하면 기능 범위는 제한적이지만, **완전 로컬/오프라인 실행**, **하트비트 기반 자율 행동**, **MemGPT 영감의 self-editing 메모리**라는 차별점을 가진다. 특히 하트비트 + 자기 메모리 편집 조합은 "항상 깨어있는 개인 에이전트"라는 고유한 가치를 제공한다.
