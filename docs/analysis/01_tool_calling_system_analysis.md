# NPU Agent Tool Calling 시스템 심층 분석 보고서

> 분석 대상: `npu-llm-sample/app-agent` (Kotlin/Android)
> 분석 일자: 2026-04-07
> 목적: Qwen 모델 기반 tool calling의 제약과 한계를 파악하고, 리눅스 기반 새 앱에서의 개선 방향 도출

---

## 목차

1. [시스템 아키텍처 개요](#1-시스템-아키텍처-개요)
2. [Tool Call 파싱 메커니즘 분석](#2-tool-call-파싱-메커니즘-분석)
3. [에이전틱 루프 설계 분석](#3-에이전틱-루프-설계-분석)
4. [도구 정의 및 시스템 프롬프트 분석](#4-도구-정의-및-시스템-프롬프트-분석)
5. [도구 구현체 분석](#5-도구-구현체-분석)
6. [제약 사항 종합 정리](#6-제약-사항-종합-정리)
7. [개선 방향 제안](#7-개선-방향-제안)

---

## 1. 시스템 아키텍처 개요

### 1.1 핵심 컴포넌트 구조

```
AgentController (진입점)
  ├── LlmEngine (NPU 추론 엔진)
  │     └── NpuLlmEngine (JNI → Hexagon NPU)
  ├── ToolRouter (도구 라우팅)
  │     └── Tool[] (11개 도구)
  ├── MemoryManager (메모리 관리)
  │     ├── CoreMemory (정체성, 프로필, 할일)
  │     ├── EpisodicMemory (에피소드 기억)
  │     └── ProceduralMemory (절차 기억)
  ├── AgenticLoop (에이전틱 루프 핵심)
  ├── EventBus (이벤트 버스)
  └── SandboxManager (리눅스 샌드박스)
```

### 1.2 데이터 흐름

```
사용자 입력
  → EventBus.emit(UserChat)
    → AgentController.handleUserChat()
      → AgenticLoop.run()
        → buildSystemPrompt() + buildPrompt()  (ChatML 형식)
        → LlmEngine.generate(prompt, config, grammar)
        → ToolCallParser.parse(llmOutput)
        → ToolRouter.execute(toolCall)
        → [결과를 conversationHistory에 추가]
        → [루프 반복 또는 종료]
      → 최종 응답 반환
```

### 1.3 사용 모델 정보

| 모델 | 크기 | 양자화 | 컨텍스트 | 타임아웃 |
|------|------|--------|----------|---------|
| **Qwen2.5 3B** (기본) | 1.8GB | Q4_0 | 4096 | 15분 |
| Phi-4 Mini 3.8B | 2.3GB | Q4_K_M | 4096 | 15분 |
| Yi-1.5 6B | 3.5GB | Q4_K_M | 2048 | 30분 |

---

## 2. Tool Call 파싱 메커니즘 분석

### 2.1 파싱 구조

**파일**: `ToolCallParser.kt`

파서는 단일 정규표현식 기반으로 구현되어 있다:

```kotlin
private val TOOL_CALL_REGEX = Regex(
    """<tool_call>\s*(\{.*?\})\s*</tool_call>""",
    RegexOption.DOT_MATCHES_ALL
)
```

#### 파싱 로직 흐름:

```
LLM 출력
  → isNoAction() 체크 (NO_ACTION 포함 여부)
  → TOOL_CALL_REGEX.find() (정규식 매칭)
    → 매칭 성공 → JSONObject 파싱
      → 성공: ToolCall(name, arguments) 반환
      → 실패: (llmOutput, null) 텍스트로 반환
    → 매칭 실패 → (text, null) 순수 텍스트로 반환
```

### 2.2 정규표현식 기반 파싱의 한계

#### 문제 1: 탐욕적(Greedy) 매칭 불가 - 비탐욕적(Non-Greedy) 매칭의 위험

```kotlin
// 현재: non-greedy .*?
"""<tool_call>\s*(\{.*?\})\s*</tool_call>"""
```

비탐욕적 `.*?`는 가능한 **가장 짧은 문자열**을 매칭한다. 만약 LLM이 다음과 같은 중첩 JSON을 생성하면:

```json
<tool_call>
{"name": "shell", "arguments": {"command": "echo '{\"key\": \"value\"}'"}
</tool_call>
```

`.*?`는 첫 번째 `}`에서 매칭을 종료하여 `{"name": "shell", "arguments": {"command": "echo '{\"key\": \"value\"}`만 캡처한다. 이는 불완전한 JSON이 되어 파싱이 실패한다.

#### 문제 2: 단일 Tool Call만 지원

```kotlin
val match = TOOL_CALL_REGEX.find(llmOutput)  // 첫 번째 매칭만 반환
```

`find()`는 첫 번째 매칭만 반환한다. LLM이 여러 도구를 동시에 호출하고자 할 때 (예: 파일 읽기 후 셸 실행) 첫 번째 호출만 인식된다. 이는 병렬 도구 실행을 원천적으로 차단한다.

#### 문제 3: JSON 파싱 실패 시 폴백 전략 부재

```kotlin
} catch (e: Exception) {
    // JSON 파싱 실패 - 텍스트로 처리
    Log.e(TAG, "JSON parse error: ${e.message}", e)
    Pair(llmOutput, null)  // 전체 LLM 출력을 텍스트로 반환
}
```

JSON 파싱이 실패하면 LLM의 전체 출력(`<tool_call>` 태그 포함)이 텍스트 응답으로 취급된다. 부분적 복구(fuzzy JSON 파싱, 이스케이프 문자 수정 등)를 시도하지 않는다.

### 2.3 스트리밍 환경에서의 불완전한 Tool Call 처리

현재 시스템은 **스트리밍 생성을 사용하지 않는다**. `NpuLlmEngine.generate()`는 전체 텍스트를 한 번에 반환하는 동기(blocking) 방식이다:

```kotlin
// NpuLlmEngine.kt - JNI 호출, 전체 결과를 한 번에 반환
val result = nativeGenerate(
    enginePtr, prompt, tokens,
    cfg.topK, cfg.topP, cfg.temperature, cfg.seed,
    grammar
)
```

이 방식의 제약:
- **사용자 피드백 부재**: 생성 중 진행 상황을 알 수 없다
- **중간 취소 불가**: `stop()` 메서드가 있지만 생성 루프 내에서 체크되는지 불확실
- **토큰 단위 파싱 불가**: 스트리밍이 없으므로 `<tool_call>` 태그가 완성되는 시점을 실시간으로 감지할 수 없다

### 2.4 Grammar 기반 제약의 이중 구조

GBNF(Grammar-Based Constrained Generation)를 사용하여 LLM 출력을 구조적으로 강제한다:

```kotlin
/** Phase 1: 액션 도구만 허용 (notify_user 제외) + NO_ACTION */
private const val ACTION_GRAMMAR = """
root        ::= tool-call | no-action
tool-call   ::= "<tool_call>\n" tool-json "\n</tool_call>"
no-action   ::= "NO_ACTION"
tool-json   ::= "{\"name\": \"" action-name "\", \"arguments\": " arguments "}"
action-name ::= "shell" | "shell_bg" | "shell_check" | ...
""" + JSON_RULES

/** Phase 2: 결과 보고만 허용 (notify_user 강제) */
private const val REPORT_GRAMMAR = """
root        ::= "<tool_call>\n" tool-json "\n</tool_call>"
tool-json   ::= "{\"name\": \"notify_user\", \"arguments\": " arguments "}"
""" + JSON_RULES
```

**Grammar의 한계점**:

1. **Phase 전환 로직 결함**: `totalToolCalls == 0`이면 ACTION, 아니면 REPORT. 이는 **첫 도구 실행 후 무조건 notify_user만 강제**한다. 즉 도구를 2개 이상 연속 호출할 수 없다.

```kotlin
// AgenticLoop.kt 97행
val grammar = if (totalToolCalls == 0) ACTION_GRAMMAR.trim() else REPORT_GRAMMAR.trim()
```

2. **도구 이름 하드코딩**: 새 도구를 추가할 때마다 Grammar의 `action-name` 규칙을 수동으로 갱신해야 한다.

3. **JSON 문법의 한계**: `chars` 규칙이 기본적인 이스케이프만 지원한다:
```
char        ::= [^"\\] | "\\" escape
escape      ::= ["\\nrt/]
```
유니코드 이스케이프(`\uXXXX`)가 미지원이어서, 한국어 등 비-ASCII 문자를 JSON 문자열의 이스케이프 시퀀스로 표현할 수 없다.

---

## 3. 에이전틱 루프 설계 분석

### 3.1 루프 구조

**파일**: `AgenticLoop.kt`

```
while (turns < MAX_TURNS && totalToolCalls < MAX_TOOL_CALLS) {
    turns++

    1. buildPrompt() → 전체 프롬프트 구성
    2. Grammar 선택 (ACTION or REPORT)
    3. engine.generate() → LLM 호출
    4. ToolCallParser.parse() → 출력 분석
    5. 분기 처리:
       - NO_ACTION → break
       - 텍스트만 (도구 없음) → 재시도 또는 수락
       - 도구 호출 → 실행 → 결과를 history에 추가
       - 파싱 에러 → 피드백 후 재시도
}
```

### 3.2 반복 횟수 제한

```kotlin
const val MAX_TURNS = 5         // 최대 LLM 호출 횟수
const val MAX_TOOL_CALLS = 10   // 최대 도구 실행 횟수
```

**문제점**: `MAX_TURNS = 5`와 Phase 전환 로직의 결합 효과:
- Turn 1: ACTION Grammar → 도구 호출 (totalToolCalls = 1)
- Turn 2: REPORT Grammar → notify_user 강제
- **실질적으로 1턴 ACTION + 1턴 REPORT = 2턴으로 끝남**
- MAX_TURNS = 5와 MAX_TOOL_CALLS = 10은 사실상 도달 불가

### 3.3 루프 종료 조건 상세

| 조건 | 코드 위치 | 설명 |
|------|----------|------|
| `turns >= MAX_TURNS` | while 조건 | 5턴 초과 |
| `totalToolCalls >= MAX_TOOL_CALLS` | while 조건 | 10회 도구 호출 초과 |
| `NO_ACTION` | 127행 | LLM이 행동 불필요 판단 |
| `notify_user` 호출 | 162행 | 사용자 응답 완료 |
| LLM 빈 출력 | 112행 | 컨텍스트 윈도우 초과 등 |
| LLM 오류 출력 | 118행 | `[오류`로 시작하는 출력 |
| `consecutiveParseErrors >= 2` | 137/189행 | 연속 파싱 실패 2회 |
| `withTimeout(timeoutMs)` | 64행 | 전체 루프 타임아웃 |

### 3.4 도구 실행 결과의 컨텍스트 전달 방식

```kotlin
// 도구 결과 → 대화 히스토리에 추가
conversationHistory.add("assistant" to llmOutput)
conversationHistory.add("tool" to "[도구 결과: ${toolCall.name}]\n$truncatedOutput")
```

ChatML 형식으로 변환:
```
<|im_start|>user
<tool_response>
[도구 결과: shell]
$ pwd
/home/user
</tool_response>
<|im_end|>
```

**주의사항**: tool 역할을 `user` 역할의 `<tool_response>` 래퍼로 변환한다. 이는 Qwen의 ChatML 형식에서 전용 `tool` 역할이 없기 때문이다. 하지만 이 변환이 모델의 역할 인식에 혼란을 줄 수 있다.

### 3.5 프롬프트 슬라이딩 윈도우

```kotlin
private fun buildPrompt(...): String {
    val MAX_PROMPT_CHARS = 6000  // ~2000 tokens for n_ctx=2048 compatibility
    // ...
    // Build history from newest to oldest, stop when budget exceeded
    for (i in history.indices.reversed()) {
        val block = formatBlock(role, content)
        if (totalChars + block.length > MAX_PROMPT_CHARS && historyBlocks.isNotEmpty()) {
            break  // Budget exceeded, stop adding older history
        }
        historyBlocks.add(0, block)
    }
}
```

**문제점**:
1. **6000자 하드코딩**: `n_ctx=4096`인 Qwen 모델에서도 `n_ctx=2048` 호환성을 위해 6000자로 제한. 컨텍스트의 절반 이상을 낭비한다.
2. **문자 기반 추정**: `토큰 ≠ 문자`. 한국어는 1문자 = 약 2-3토큰이므로, 6000자는 실제로 12,000-18,000토큰이 될 수 있다. 반대로 영문은 1단어 ≈ 1-2토큰이므로 과소 추정된다.
3. **오래된 히스토리 삭제**: 가장 오래된 메시지부터 삭제하지만, 가장 오래된 메시지가 중요한 컨텍스트(사용자의 원래 요청 등)일 수 있다.

### 3.6 도구 출력 절삭

```kotlin
private const val MAX_TOOL_OUTPUT_CHARS = 2000

val truncatedOutput = if (result.output.length > MAX_TOOL_OUTPUT_CHARS) {
    val keep = MAX_TOOL_OUTPUT_CHARS / 2
    result.output.take(keep) +
        "\n...[${result.output.length - MAX_TOOL_OUTPUT_CHARS} chars truncated]...\n" +
        result.output.takeLast(keep)
} else {
    result.output
}
```

앞 1000자 + 뒤 1000자만 보존. 중간 부분이 중요한 정보(에러 메시지, 검색 결과 등)를 포함할 경우 손실된다.

### 3.7 타임아웃 처리

```kotlin
// 전체 루프 타임아웃
suspend fun run(...): LoopResult = try {
    withTimeout(timeoutMs) { ... }
} catch (e: kotlinx.coroutines.TimeoutCancellationException) {
    LoopResult("[오류: 시간 초과]", 0, 0)
}
```

- 기본 타임아웃: `900,000ms` (15분)
- Qwen 3B: 15분, Phi-4: 15분, Yi-1.5: 30분
- 개별 LLM 호출에 대한 타임아웃은 없음 (전체 루프 단위)
- 도구 실행 타임아웃은 ShellTool에서 별도 관리 (30초~180초)

---

## 4. 도구 정의 및 시스템 프롬프트 분석

### 4.1 시스템 프롬프트 구조

**파일**: `AgenticLoop.kt` - `buildSystemPrompt()`

```kotlin
fun buildSystemPrompt(isHeartbeat: Boolean): String = buildString {
    append(memory.buildSystemPrompt())  // CoreMemory: 정체성 + 프로필 + 할일
    appendLine("## 필수 규칙")
    appendLine("모든 응답은 반드시 <tool_call> 형식의 도구 호출로 수행하세요.")
    appendLine("사용자에게 말할 때는 notify_user 도구를 사용하세요.")
    append(toolRouter.getToolDefinitions())  // 도구 정의
    appendLine("## 예시")
    // 1개의 예시만 제공
}
```

**문제점**:
1. **예시 부족**: 단 1개의 예시(`pwd` 명령 실행)만 제공. 복잡한 도구 사용 패턴에 대한 예시 없음
2. **부정 예시 없음**: "이렇게 하지 마세요"라는 안티패턴 예시 없음
3. **한국어 시스템 프롬프트**: 모델이 한국어 프롬프트를 잘 이해하는지에 따라 도구 호출 품질이 좌우됨

### 4.2 도구 정의 형식

**파일**: `ToolRouter.kt` - `getToolDefinitions()`

```kotlin
fun getToolDefinitions(): String = buildString {
    appendLine("# Tools")
    appendLine("You may call one or more functions to assist with the user query.")
    appendLine()
    appendLine("<tools>")
    for (tool in tools) {
        appendLine("""{"type": "function", "function": {"name": "${tool.name}",
            "description": "${tool.description}",
            "parameters": ${tool.parametersSchema}}}""")
    }
    appendLine("</tools>")
    appendLine()
    appendLine("<tool_call>")
    appendLine("""{"name": <function-name>, "arguments": <args-json-object>}""")
    appendLine("</tool_call>")
}
```

**문제점**:
1. **OpenAI 스타일 vs Qwen 스타일 혼재**: 도구 정의는 OpenAI function calling 형식이지만, 호출 형식은 커스텀 XML 태그
2. **description 내 특수문자 미이스케이프**: 도구 설명에 큰따옴표가 포함되면 JSON이 깨짐
3. **영/한 혼용**: 프레임("You may call one or more functions")은 영어, 도구 설명은 한국어

### 4.3 등록된 도구 목록

| 도구명 | 설명 | 파라미터 |
|--------|------|---------|
| `shell` | 셸 명령 실행 | `command: string` |
| `shell_bg` | 백그라운드 실행 | `command: string` |
| `shell_check` | 백그라운드 작업 상태 확인 | `id: string` |
| `shell_kill` | 백그라운드 작업 중지 | `id: string` |
| `file_read` | 파일 내용 읽기 | `path: string` |
| `file_write` | 파일에 내용 작성 | `path: string, content: string` |
| `memory_read` | 메모리 읽기 | `section: string` |
| `memory_update` | 메모리 업데이트 | `section: string, content: string` |
| `task_add` | 할 일 추가 | `title: string, description?: string, priority?: int` |
| `task_complete` | 할 일 완료 | `task_id: string` |
| `notify_user` | 사용자 알림 | `message: string` |

### 4.4 Qwen이 도구를 제대로 호출하지 못하는 패턴

분석 결과 다음 패턴에서 도구 호출 실패가 예상된다:

#### 패턴 1: 텍스트 응답으로 대체

Grammar 제약에도 불구하고, LLM이 텍스트만 생성하는 경우:

```kotlin
if (textResponse != null && toolCall == null) {
    consecutiveParseErrors++
    // 2번 연속이면 텍스트를 수락
    if (consecutiveParseErrors >= 2) {
        finalResponse = textResponse
        break
    }
    // 재시도 유도
    conversationHistory.add("system" to
        "[시스템] 반드시 도구를 사용하세요...")
}
```

이 코드 경로의 존재 자체가 "Grammar 제약이 100% 작동하지 않는다"는 것을 시사한다.

#### 패턴 2: 복잡한 인자의 JSON 직렬화 실패

셸 명령에 특수문자(따옴표, 백슬래시, 개행)가 포함될 때:

```
# LLM이 생성하길 기대하는 것
{"name": "shell", "arguments": {"command": "echo \"hello world\""}}

# LLM이 실제 생성할 수 있는 것 (JSON 이스케이프 실패)
{"name": "shell", "arguments": {"command": "echo "hello world""}}
```

Grammar의 `char` 규칙이 기본 이스케이프만 지원하므로, 복잡한 명령어에서 JSON 생성 실패 가능성이 높다.

#### 패턴 3: 도구 선택 오류

3B 모델의 한계로 올바른 도구를 선택하지 못하는 경우:
- "파일을 만들어줘" → `shell`로 `echo > file` 대신 `file_write` 사용 기대이지만, 모델이 혼동
- "이 작업 상태 확인" → `shell_check`이 아닌 `shell`로 `ps aux` 시도

#### 패턴 4: Phase 전환 이해 실패

Phase 2(REPORT)에서 `notify_user`만 허용되지만, 모델이 추가 도구 사용을 시도하다 Grammar 제약에 의해 출력이 왜곡되는 경우. Grammar가 강제하므로 JSON은 유효하지만, 메시지 내용이 의도와 다를 수 있다.

---

## 5. 도구 구현체 분석

### 5.1 ShellTool - 동적 타임아웃

```kotlin
private fun estimateTimeout(command: String): Long {
    val cmd = command.trim().lowercase()
    return when {
        cmd.startsWith("wget ") || ... -> NETWORK_TIMEOUT_MS    // 120초
        cmd.startsWith("apt ") || ... -> PACKAGE_TIMEOUT_MS     // 180초
        cmd.startsWith("make") || ... -> BUILD_TIMEOUT_MS       // 120초
        else -> DEFAULT_TIMEOUT_MS                               // 30초
    }
}
```

**한계**:
- `startsWith` 기반이므로 파이프라인(`echo | apt install`)을 인식하지 못함
- 사용자가 자체 스크립트를 실행하면 항상 30초 기본값 적용
- `curl`의 다운로드(`-o` 플래그) 감지 로직에 버그 가능성: `cmd.startsWith("curl ") && (cmd.contains(" -o"))` - `&&`가 `||` 체인 내에서 우선순위 문제

```kotlin
// 현재 코드 (100행)
cmd.startsWith("wget ") || cmd.startsWith("curl ") && (cmd.contains(" -o") || cmd.contains(" -O"))
```

Kotlin 연산자 우선순위에서 `&&`가 `||`보다 우선이므로, 이 표현식은:
```
cmd.startsWith("wget ") || (cmd.startsWith("curl ") && (cmd.contains(" -o") || cmd.contains(" -O")))
```
로 해석된다. wget은 무조건 120초, curl은 `-o`/`-O` 플래그가 있을 때만 120초. **이 동작은 의도된 것일 수 있으나 명시적 괄호가 없어 의도 파악이 어렵다.**

### 5.2 ShellTool - 출력 필터링

```kotlin
private fun isNoiseLine(line: String): Boolean {
    val t = line.trim()
    return t.startsWith("groups: cannot find name for group ID") ||
           t.startsWith("proot warning:") ||
           // ...
}
```

`proot` 관련 노이즈를 필터링한다. 이는 **안드로이드에서 proot를 사용하여 리눅스 샌드박스를 구현**했음을 나타낸다. proot의 제약(불완전한 시스템콜 에뮬레이션)이 도구 실행의 안정성에 영향을 준다.

### 5.3 FileTools - 경로 제한

```kotlin
class FileReadTool(private val baseDir: File) : Tool {
    override suspend fun execute(args: JSONObject): ToolResult {
        val file = File(baseDir, path)  // baseDir 상대 경로로 강제
    }
}
```

파일 도구는 `context.filesDir` 기준 상대 경로만 지원한다. 절대 경로 접근이 불가능하여, 시스템 파일이나 샌드박스 외부 파일을 읽을 수 없다. **하지만 `shell` 도구로 `cat /etc/passwd` 등이 가능하므로, 파일 도구의 경로 제한이 보안 효과가 제한적이다.**

### 5.4 NotifyTool - 최종 응답 메커니즘

```kotlin
class NotifyTool(private val onNotify: (String) -> Unit) : Tool {
    override suspend fun execute(args: JSONObject): ToolResult {
        onNotify(message)
        return ToolResult(true, "알림 전송 완료")
    }
}
```

`notify_user`는 사용자에게 최종 메시지를 전달하는 유일한 공식 경로이다. AgenticLoop에서 이 도구 호출 시 즉시 루프를 종료한다:

```kotlin
if (toolCall.name == "notify_user") {
    finalResponse = toolCall.arguments.optString("message", result.output)
    break  // 루프 즉시 종료
}
```

**문제**: 도구를 실행하고 그 결과를 정리하여 사용자에게 보고하려면, 반드시 2턴이 필요하다 (ACTION → REPORT). 하지만 Phase 전환이 `totalToolCalls == 0` 기준이므로, 도구 실행 후 자동으로 REPORT 단계로 전환되어 의도대로 작동한다. **다만, 2개 이상의 도구를 연쇄적으로 사용해야 하는 복잡한 작업은 불가능하다.**

### 5.5 백그라운드 도구 시스템 (ShellBg/ShellCheck/ShellKill)

```kotlin
// ShellBgTool - nohup + & + PID 추적
val bgCommand = "nohup sh -c '$escapedCmd' > $logFile 2>&1 & echo \$! > $pidFile"

// ShellCheckTool - kill -0으로 프로세스 생존 확인
val psResult = session.executeCommand(
    "kill -0 ${entry.pid} 2>/dev/null && echo RUNNING || echo DONE",
    timeoutMs = 3000
)

// ShellKillTool - SIGTERM 후 SIGKILL
"kill ${entry.pid} 2>&1; sleep 1; kill -0 ${entry.pid} 2>/dev/null && kill -9 ${entry.pid}"
```

백그라운드 도구 시스템은 잘 설계되어 있으나, **Phase 전환 제약**으로 인해 실질적으로 활용이 어렵다:
1. Turn 1: `shell_bg` 실행 → totalToolCalls = 1
2. Turn 2: REPORT Grammar 강제 → `shell_check`를 호출할 수 없음
3. 사용자가 별도로 "상태 확인해줘"라고 요청해야 `shell_check` 사용 가능

---

## 6. 제약 사항 종합 정리

### 6.1 아키텍처 수준 제약

| # | 제약 | 심각도 | 설명 |
|---|------|--------|------|
| A1 | **1턴 도구 제한** | 치명적 | Phase 전환 로직으로 인해 ACTION 1회 → REPORT 강제. 다단계 추론 불가 |
| A2 | **단일 도구 호출** | 높음 | 정규식 `find()`로 첫 매칭만 처리. 병렬 도구 호출 불가 |
| A3 | **컨텍스트 윈도우 낭비** | 높음 | MAX_PROMPT_CHARS=6000(~2000토큰) 하드코딩으로 n_ctx=4096의 절반만 사용 |
| A4 | **스트리밍 미지원** | 중간 | 전체 생성 완료까지 UI 피드백 없음 |
| A5 | **문자 기반 토큰 추정** | 중간 | 한국어/영어 토큰 비율 차이 무시 |

### 6.2 파싱 수준 제약

| # | 제약 | 심각도 | 설명 |
|---|------|--------|------|
| P1 | **중첩 JSON 파싱 실패** | 높음 | Non-greedy `.*?`가 중첩 중괄호에서 오작동 |
| P2 | **유니코드 이스케이프 미지원** | 중간 | Grammar의 escape 규칙에 `\uXXXX` 미포함 |
| P3 | **폴백 전략 부재** | 중간 | JSON 파싱 실패 시 복구 시도 없이 텍스트로 처리 |
| P4 | **도구 이름 하드코딩** | 낮음 | Grammar에 도구 이름이 리터럴로 포함, 동적 생성 필요 |

### 6.3 도구 수준 제약

| # | 제약 | 심각도 | 설명 |
|---|------|--------|------|
| T1 | **파일 도구 경로 제한** | 중간 | baseDir 상대 경로만 지원, 절대 경로 불가 |
| T2 | **도구 출력 절삭** | 중간 | 2000자 초과 시 중간 부분 손실 |
| T3 | **셸 타임아웃 추정 한계** | 낮음 | 파이프라인, 스크립트 실행 시 부정확한 타임아웃 |
| T4 | **파일 읽기 8000자 제한** | 낮음 | 큰 파일 전체 읽기 불가 |

### 6.4 모델 수준 제약

| # | 제약 | 심각도 | 설명 |
|---|------|--------|------|
| M1 | **3B 모델의 추론 한계** | 치명적 | 복잡한 도구 선택/인자 생성 능력 부족 |
| M2 | **NPU 전용 실행** | 높음 | CPU/GPU 폴백 불가, 디바이스 의존성 |
| M3 | **양자화 품질 저하** | 중간 | Q4_0 양자화로 인한 정확도 손실 |
| M4 | **느린 추론 속도** | 중간 | prefill ~120초(3B 기준), 인터랙티브 사용 불가 |

### 6.5 하드코딩된 값 목록

```kotlin
// AgenticLoop.kt
MAX_TURNS = 5
MAX_TOOL_CALLS = 10
MAX_TOOL_OUTPUT_CHARS = 2000
MAX_PROMPT_CHARS = 6000

// ShellTool.kt
DEFAULT_TIMEOUT_MS = 30_000L
NETWORK_TIMEOUT_MS = 120_000L
PACKAGE_TIMEOUT_MS = 180_000L
BUILD_TIMEOUT_MS = 120_000L
MAX_OUTPUT_CHARS = 4000

// FileReadTool.kt
content.take(8000)  // 파일 읽기 제한

// AgentController.kt
HEARTBEAT_INTERVAL_MS = 180_000L  // 3분
modelTimeoutMs = 900_000L  // 15분

// EventBus.kt
extraBufferCapacity = 64
```

---

## 7. 개선 방향 제안

### 7.1 다단계 도구 실행 지원 (최우선)

**현재 문제**: Phase 1(ACTION) → Phase 2(REPORT) 구조로 1회 도구 사용만 가능

**개선 방안**:
```
[Before] totalToolCalls == 0 → ACTION, else → REPORT
[After]  각 턴마다 LLM이 ACTION 또는 REPORT를 선택 가능

새로운 Grammar 구조:
root ::= tool-call | report | no-action
tool-call ::= "<tool_call>\n" tool-json "\n</tool_call>"
report ::= "<tool_call>\n" notify-json "\n</tool_call>"
```

또는 Grammar를 제거하고, **LLM이 자유롭게 생성하되 파서가 robust하게 처리**하는 방식으로 전환.

### 7.2 Robust한 Tool Call 파서 구현

```python
# 정규식 대신 상태 기계(state machine) 기반 파서
class ToolCallParser:
    def parse(self, output: str) -> list[ToolCall]:
        # 1차: XML 태그 매칭
        # 2차: JSON 파싱 (중첩 중괄호 대응)
        # 3차: Fuzzy JSON 복구 (따옴표 누락, 이스케이프 오류 수정)
        # 4차: LLM에게 재생성 요청 (structured output)
```

**핵심 개선점**:
- 중첩 JSON 처리를 위한 bracket counting
- 여러 `<tool_call>` 블록 동시 파싱 (병렬 도구 호출)
- JSON 복구 로직 (missing quotes, unescaped characters)

### 7.3 토큰 기반 컨텍스트 관리

```python
# 문자 수 대신 토크나이저 기반 토큰 수 계산
import tiktoken  # 또는 해당 모델의 토크나이저

def count_tokens(text: str) -> int:
    return len(tokenizer.encode(text))

def build_prompt(history, max_tokens=3000):
    # 토큰 기반 슬라이딩 윈도우
    # 시스템 프롬프트 + 최신 메시지부터 추가
    # 중요한 첫 메시지(사용자 원래 요청)는 항상 보존
```

### 7.4 스트리밍 생성 + 실시간 파싱

리눅스 기반 새 앱에서는 llama.cpp의 스트리밍 API를 직접 활용 가능:

```python
# 토큰 단위 스트리밍 생성
for token in llm.generate_stream(prompt):
    buffer += token
    # <tool_call> 태그 시작 감지 → 도구 호출 모드 진입
    # </tool_call> 태그 종료 감지 → 즉시 도구 실행
    # 일반 텍스트 → 실시간 UI 업데이트
```

### 7.5 도구 정의 동적 생성

```python
# Grammar를 도구 목록에서 동적으로 생성
def build_grammar(tools: list[Tool]) -> str:
    action_names = " | ".join(f'"{t.name}"' for t in tools)
    return f"""
    root        ::= tool-call | no-action
    tool-call   ::= "<tool_call>\\n" tool-json "\\n</tool_call>"
    tool-json   ::= '{{"name": "' action-name '", "arguments": ' arguments '}}'
    action-name ::= {action_names}
    """
```

### 7.6 리눅스 네이티브 환경 활용

**현재(안드로이드)**: proot 기반 리눅스 에뮬레이션 → 시스템콜 오버헤드, 불완전한 호환성

**개선(리눅스 네이티브)**:
- proot 불필요 → 셸 노이즈 필터링 제거 가능
- 직접 프로세스 관리 → 더 정확한 PID 추적
- 파일 시스템 직접 접근 → 경로 제한 완화
- GPU/NPU 하이브리드 추론 가능 → 더 큰 모델 사용 가능

### 7.7 에이전틱 루프 ReAct 패턴 적용

현재의 2-Phase 구조를 ReAct(Reasoning-Acting) 패턴으로 개선:

```
while not done:
    # Thought: LLM이 추론 과정을 텍스트로 생성
    # Action: 도구 호출 결정
    # Observation: 도구 실행 결과
    # ... 반복 ...
    # Final Answer: 최종 응답

    output = llm.generate(prompt)

    if has_tool_call(output):
        thought, tool_call = parse(output)
        result = execute(tool_call)
        history.append(thought, tool_call, result)
        continue  # 다음 Thought-Action-Observation 사이클

    if has_final_answer(output):
        return output
```

### 7.8 오류 복구 전략 강화

```python
class RobustAgenticLoop:
    def handle_parse_error(self, raw_output, error):
        # 1단계: JSON 복구 시도
        fixed_json = self.fix_json(raw_output)
        if fixed_json:
            return self.parse_tool_call(fixed_json)

        # 2단계: LLM에게 재포맷 요청
        retry_prompt = f"이전 출력의 형식이 올바르지 않습니다.\n잘못된 출력: {raw_output}\n올바른 형식으로 다시 생성하세요."
        return self.retry_with_prompt(retry_prompt)

        # 3단계: 사용자에게 오류 보고
        return self.report_error_to_user(error)
```

---

## 부록: 핵심 파일 경로 참조

| 파일 | 역할 | 줄 수 |
|------|------|-------|
| `agent/AgenticLoop.kt` | 에이전틱 루프 핵심 | 306 |
| `agent/ToolCallParser.kt` | 도구 호출 파싱 | 54 |
| `agent/ToolRouter.kt` | 도구 라우팅 | 48 |
| `agent/Tool.kt` | 도구 인터페이스 | 17 |
| `agent/EventBus.kt` | 이벤트 버스 | 32 |
| `agent/AgentController.kt` | 에이전트 컨트롤러 | 207 |
| `agent/tools/ShellTool.kt` | 셸 도구 | 137 |
| `agent/tools/ShellBgTool.kt` | 백그라운드 셸 | 72 |
| `agent/tools/ShellCheckTool.kt` | 백그라운드 상태 확인 | 79 |
| `agent/tools/ShellKillTool.kt` | 백그라운드 종료 | 61 |
| `agent/tools/FileTools.kt` | 파일 읽기/쓰기 | 55 |
| `agent/tools/MemoryTools.kt` | 메모리 읽기/쓰기 | 80 |
| `agent/tools/NotifyTool.kt` | 사용자 알림 | 28 |
| `agent/tools/TaskTools.kt` | 할일 관리 | 47 |
| `engine/LlmEngine.kt` | LLM 엔진 래퍼 | 90 |
| `engine/GenerateConfig.kt` | 생성 설정 | 46 |
| `engine/ModelConfig.kt` | 모델 설정 | 21 |
| `engine/AgentModelRegistry.kt` | 모델 레지스트리 | 68 |
| `memory/MemoryManager.kt` | 메모리 관리자 | 60 |
| `memory/CoreMemory.kt` | 코어 메모리 | 136 |

---

## 핵심 결론

1. **가장 큰 제약은 1턴 도구 제한**: Phase 전환 로직이 다단계 추론을 원천 차단한다. 새 앱에서는 ReAct 패턴 기반의 자유로운 다단계 루프가 필수적이다.

2. **파싱의 취약성**: 정규식 기반 파싱은 중첩 JSON, 특수문자에 취약하다. 상태 기계 또는 전용 JSON 파서로 교체해야 한다.

3. **컨텍스트 관리의 비효율**: 문자 수 기반 추정과 하드코딩된 제한이 모델 능력의 절반을 낭비한다. 토크나이저 기반 정확한 토큰 계산이 필요하다.

4. **리눅스 네이티브 환경은 많은 문제를 해결한다**: proot 오버헤드 제거, 직접 프로세스 관리, GPU 활용으로 더 큰 모델 사용 가능. 현재 시스템의 여러 workaround(노이즈 필터링, 경로 제한)가 불필요해진다.

5. **모델 크기가 근본적 한계**: 3B Q4_0 모델의 추론 능력으로는 정교한 도구 사용이 어렵다. 리눅스 환경에서 7B-14B급 모델을 사용하면 도구 호출 정확도가 크게 향상될 것이다.
