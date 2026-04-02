# 셸 출력 필터링 + 프롬프트 최적화 구현 플랜

> **For Claude:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Qwen 3B의 셸 출력 환각을 제거하고, Yi 6B의 타임아웃을 300초 내로 해결한다.

**Architecture:** (1) ShellTool에서 stderr/proot 노이즈를 필터링하여 모델에 깨끗한 출력만 전달, (2) 시스템 프롬프트를 ~450토큰 축소하여 Yi 6B prefill 30%+ 단축, (3) 모델별 동적 타임아웃 적용, (4) 전 과정에 상세 로깅 강화.

**Tech Stack:** Kotlin, Android PTY, llama.cpp GBNF

---

### Task 1: ShellTool 셸 출력 필터링 + 로깅 강화

**Files:**
- Modify: `app-agent/src/main/java/com/example/npuagent/agent/tools/ShellTool.kt`

**Step 1: ShellTool.execute()에 출력 필터링 추가**

셸 출력에서 proot 노이즈를 제거하고, 필터링 전후를 로깅:

```kotlin
override suspend fun execute(args: JSONObject): ToolResult {
    val command = args.optString("command", "")
    Log.d(TAG, "execute() command=${command.take(200)}")
    if (command.isBlank()) return ToolResult(false, "명령이 비어있습니다")

    val session = sandbox.getCurrentSession()
    if (session == null) {
        Log.e(TAG, "No sandbox session available")
        return ToolResult(false, "샌드박스 세션이 없습니다. 먼저 샌드박스를 시작하세요.")
    }

    val startTime = System.currentTimeMillis()
    return try {
        val rawOutput = session.executeCommand(command, timeoutMs = 30000)
        val duration = System.currentTimeMillis() - startTime
        Log.i(TAG, "Command completed in ${duration}ms, rawOutput=${rawOutput.length} chars")

        // Filter proot/stderr noise
        val filtered = filterShellOutput(rawOutput)
        Log.d(TAG, "Filtered output: ${filtered.length} chars (removed ${rawOutput.length - filtered.length} chars noise)")
        if (filtered != rawOutput) {
            Log.d(TAG, "Noise removed: ${rawOutput.lines().filter { isNoiseLine(it) }.joinToString(" | ") { it.take(80) }}")
        }

        ToolResult(true, filtered.take(4000))
    } catch (e: Exception) {
        val duration = System.currentTimeMillis() - startTime
        Log.e(TAG, "Command failed after ${duration}ms: ${e.message}", e)
        ToolResult(false, "명령 실행 실패: ${e.message}")
    }
}

/** proot/stderr 노이즈 라인을 필터링 */
private fun filterShellOutput(output: String): String {
    return output.lines()
        .filterNot { isNoiseLine(it) }
        .joinToString("\n")
        .trim()
}

private fun isNoiseLine(line: String): Boolean {
    val trimmed = line.trim()
    return trimmed.startsWith("groups: cannot find name for group ID") ||
           trimmed.startsWith("groups: ") && trimmed.contains("cannot find") ||
           trimmed == "groups" ||
           trimmed.startsWith("WARNING: ") && trimmed.contains("proot") ||
           trimmed.startsWith("proot warning:")
}
```

**Step 2: 빌드 확인**

Run: `./gradlew :app-agent:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

---

### Task 2: 시스템 프롬프트 축소 (~450토큰 절감)

**Files:**
- Modify: `app-agent/src/main/java/com/example/npuagent/agent/AgenticLoop.kt` (buildSystemPrompt 메서드)

**Step 1: few-shot 예시 3개 → 1개로 축소, 멀티턴 예시 제거**

현재 (예시 3개 + 멀티턴 1개 = ~330토큰):
- shell 예시, notify_user 예시, file_write 예시, 멀티턴 pwd→notify_user 예시

변경 후 (예시 1개 = ~80토큰):
- shell 예시만 유지 (GBNF 문법이 형식을 강제하므로 다수 예시 불필요)
- 멀티턴 예시 제거 (REPORT_GRAMMAR이 notify_user를 강제하므로 불필요)

```kotlin
private fun buildSystemPrompt(isHeartbeat: Boolean): String = buildString {
    append(memory.buildSystemPrompt())
    appendLine()
    appendLine("## 필수 규칙")
    appendLine("모든 응답은 반드시 <tool_call> 형식의 도구 호출로 수행하세요.")
    appendLine("사용자에게 말할 때는 notify_user 도구를 사용하세요.")
    appendLine()
    append(toolRouter.getToolDefinitions())
    appendLine()
    appendLine("## 예시")
    appendLine("사용자: 홈 디렉토리가 어디야?")
    appendLine("어시스턴트:")
    appendLine("<tool_call>")
    appendLine("""{"name": "shell", "arguments": {"command": "pwd"}}""")
    appendLine("</tool_call>")
    if (isHeartbeat) {
        appendLine()
        appendLine("## 하트비트 모드")
        appendLine("메모리와 할 일을 점검하세요. 행동이 필요 없으면 NO_ACTION을 출력하세요.")
    }
}
```

**Step 2: buildPrompt()의 MAX_PROMPT_CHARS를 n_ctx 기반으로 동적 조정**

현재 하드코딩된 9000 → 모델의 n_ctx에서 계산:

AgenticLoop 생성자에 maxPromptChars 파라미터를 추가하거나, companion object에서 계산.
간단하게: MAX_PROMPT_CHARS를 6000으로 축소 (n_ctx=2048에서 ~2000토큰 = 6000 chars).

**Step 3: 빌드 확인**

Run: `./gradlew :app-agent:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

---

### Task 3: 모델별 동적 타임아웃 + 로깅 강화

**Files:**
- Modify: `app-agent/src/main/java/com/example/npuagent/engine/AgentModelRegistry.kt` (ModelInfo에 timeoutMs 필드 추가)
- Modify: `app-agent/src/main/java/com/example/npuagent/agent/AgenticLoop.kt` (생성자에 timeoutMs 파라미터)
- Modify: `app-agent/src/main/java/com/example/npuagent/agent/AgentController.kt` (타임아웃 전달)

**Step 1: ModelInfo에 timeoutMs 추가**

```kotlin
data class ModelInfo(
    ...
    val timeoutMs: Long = 300_000L,  // 기본 5분
    ...
)

// Qwen 3B: 300_000 (기본값)
// Yi 6B: defaultModelConfig = ModelConfig(nCtx = 2048, nBatch = 256), timeoutMs = 600_000L
```

**Step 2: AgenticLoop에서 동적 타임아웃 사용**

```kotlin
class AgenticLoop(
    ...
    private val timeoutMs: Long = 300_000L,
    ...
)
// TOTAL_TIMEOUT_MS 상수 제거, timeoutMs 인스턴스 변수 사용
```

**Step 3: AgentController에서 모델의 타임아웃 전달**

```kotlin
agenticLoop = AgenticLoop(engine, toolRouter, memory, timeoutMs = currentModelInfo.timeoutMs) { ... }
```

**Step 4: 에이전틱 루프 전체에 상세 로깅 추가**

모든 주요 지점에 시간 측정 로깅:
- 루프 시작 시: `Log.i(TAG, "Loop started: timeout=${timeoutMs}ms, maxTurns=$MAX_TURNS")`
- LLM 호출 전: `Log.i(TAG, "Turn $turns: calling LLM (prompt=${fullPrompt.length} chars, ~${fullPrompt.length/3} tok, phase=$phase)")`
- LLM 호출 후: `Log.i(TAG, "Turn $turns: LLM returned ${llmOutput.length} chars in ${duration}ms")`
- 도구 실행 전후: 이미 존재
- 루프 종료 시: `Log.i(TAG, "Loop done: total=${totalDuration}ms, turns=$turns, tools=$totalToolCalls, response=${finalResponse.take(50)}")`

---

### Task 4: 빌드 + Qwen 3B 디바이스 테스트

**Step 1: 전체 빌드**

Run: `./gradlew :app-agent:assembleDebug`
Expected: BUILD SUCCESSFUL

**Step 2: 디바이스 설치 + Qwen 3B 테스트**

1. `adb install -r app-agent/build/outputs/apk/debug/app-agent-debug.apk`
2. 앱 실행 → Settings → Qwen2.5 3B 선택 → 에이전트 시작
3. Chat: "What is my home directory?" 전송
4. 로그 확인: `adb shell run-as com.example.npuagent cat files/npu-agent.log`

검증 항목:
- [ ] Turn 1: shell("echo $HOME" 또는 "pwd") 실행 성공
- [ ] 셸 출력에서 "groups: cannot find" 노이즈 필터링됨
- [ ] Turn 2: notify_user로 정확한 홈 디렉토리 경로 전달
- [ ] 필터링 로그: "Noise removed:" 또는 "removed X chars noise" 표시
- [ ] 전체 시간 300초 이내

---

### Task 5: Yi 6B 디바이스 테스트

**Step 1: Yi 6B 테스트**

1. Settings → Yi-1.5 6B 선택 → n_ctx=2048 (기본값) → 에이전트 시작
2. Chat: "What is my home directory?" 전송
3. 로그 확인

검증 항목:
- [ ] 프롬프트 토큰 수가 2048 이하 (프롬프트 축소 효과)
- [ ] Turn 1: shell 도구 실행 성공
- [ ] Turn 2: notify_user 완료
- [ ] 전체 시간 300초 이내 (또는 600초 타임아웃 내)
- [ ] 타임아웃 로그에 600000ms 표시
