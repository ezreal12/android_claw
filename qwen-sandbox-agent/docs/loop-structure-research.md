# 에이전트 루프 구조 개선으로 step_done 문제 해결 방법 리서치

## 문제 상황

Qwen3-4B가 에이전트 루프(`PlanExecuteLoop.kt`)에서 `<step_done>` 을 출력하지 않고 `<tool_call>`을 무한 반복하는 문제가 발생한다. 프롬프트 개선이나 GBNF Grammar 조정 이외에, **루프 구조 자체를 앱 레벨에서 개선**하여 해결할 수 있는 방법을 조사하였다.

### 현재 구조 요약 (`PlanExecuteLoop.kt`)

```
executeStep() {
    while (attempts < MAX_STEP_ATTEMPTS && totalLlmCalls < MAX_TOTAL_CALLS) {
        output = engine.generate(prompt, ACTION_GRAMMAR)
        parseResult = ToolCallParser.parseAction(output)
        
        when (parseResult) {
            StepDoneResult -> return StepResult(summary)     // 정상 종료
            ToolCallResult -> toolRouter.execute() → 컨텍스트 추가  // 도구 실행
            ParseError     -> 에러 피드백 추가                // 재시도 유도
        }
    }
    // MAX_STEP_ATTEMPTS 도달 시 미완료로 반환
}
```

**핵심 문제**: 모델이 `step_done`을 선택하지 않으면, `MAX_STEP_ATTEMPTS`(8회) 도달까지 무의미한 도구 호출이 반복되고, 최종적으로 "미완료" 상태로 끝난다. 소형 모델(4B)은 "이 스텝이 완료되었으니 이제 step_done을 출력해야 한다"는 메타 인지적 판단 능력이 부족하여 이 문제가 빈번하다.

---

## 방법 1: 2단계 추론 패턴 (Action -> Reflection)

### 개요

도구 실행 후 **별도의 LLM 호출**로 "이 스텝이 완료되었는가?"를 예/아니오로 판정한다. 원래 도구 호출 판단과 완료 판정을 분리하여, 각각의 프롬프트를 단순화한다.

### 동작 흐름

```
1. LLM 호출 (ACTION_GRAMMAR) → tool_call 파싱 → 도구 실행
2. 도구 결과 수신
3. [NEW] 별도 LLM 호출 (REFLECTION_GRAMMAR) → "완료/미완료" 판정
   - 프롬프트: "현재 스텝의 목표: {task}, 도구 결과: {result}. 이 스텝이 완료되었는가? yes/no"
   - Grammar: root ::= "yes" | "no" (매우 단순)
4. "yes"이면 → step_done으로 처리 (요약은 도구 결과에서 추출)
5. "no"이면 → 다음 도구 호출 루프 진행
```

### 근거

- **Reflexion 프레임워크**: Actor, Evaluator, Self-Reflection 모듈을 분리하여 각각의 판단 정확도를 높이는 패턴 (Shinn et al., 2023)
- **Judge-Planner 패턴**: 별도의 Judge LLM이 계획의 각 스텝을 검증하고 피드백하는 2-에이전트 시스템 (arXiv 2509.02761)
- **핵심 원리**: "생성과 평가를 분리하면 각각의 정확도가 올라간다" (Towards AI, Agent Control Patterns)

### 장점

| 장점 | 설명 |
|------|------|
| 소형 모델 친화적 | "yes/no" 판정은 극히 단순하여 4B 모델에서도 정확도가 높음 |
| Grammar 강제 가능 | `root ::= "yes" | "no"` 로 출력을 완벽히 제어 |
| 기존 로직과 독립적 | executeStep()의 도구 실행 루프를 크게 수정하지 않고 추가 가능 |
| 유연한 판정 기준 | Reflection 프롬프트를 스텝 유형별로 커스터마이징 가능 |

### 단점

| 단점 | 설명 |
|------|------|
| LLM 호출 증가 | 매 도구 실행마다 추가 LLM 호출 1회 (토큰 비용 + 지연) |
| 오판 가능성 | "yes"를 너무 일찍/늦게 반환하는 경우 존재 |
| 컨텍스트 설계 중요 | Reflection 프롬프트에 스텝 목표와 도구 결과를 정확히 전달해야 함 |

### 구현 난이도: **중간**

### 현재 코드 적용 방법

`PlanExecuteLoop.kt`의 `executeStep()` 내부 `ToolCallResult` 처리 후에 Reflection 호출을 추가한다:

```kotlin
is ToolCallParser.ToolCallResult -> {
    // 도구 실행
    val toolResult = toolRouter.execute(parseResult.name, parseResult.arguments)
    
    // [NEW] Reflection: 완료 여부 판정
    val reflectionPrompt = buildReflectionPrompt(task, toolResult.output)
    val reflectionOutput = engine.generate(
        prompt = reflectionPrompt,
        config = GenerateConfig.ACTION,  // 또는 별도의 REFLECTION config
        grammar = REFLECTION_GRAMMAR     // root ::= "yes" | "no"
    )
    
    if (reflectionOutput.trim().lowercase() == "yes") {
        // 앱 레벨에서 step_done 처리
        return StepResult(
            summary = "완료: ${toolResult.output.take(200)}",
            success = true
        )
    }
    
    // "no"이면 기존대로 대화 턴에 추가하고 다음 반복
    conversationTurns.add(...)
}
```

---

## 방법 2: 앱 로직으로 step_done 자동 판정 (모델 판정 제거)

### 개요

LLM에게 step_done 판정을 맡기지 않고, **앱 코드에서 규칙 기반**으로 판정한다. 도구 실행 결과의 성공/실패 상태, exit code, 출력 패턴 등을 분석하여 자동으로 완료 처리한다.

### 동작 흐름

```
1. LLM 호출 → tool_call → 도구 실행 → 결과 수신
2. [NEW] 앱 로직이 판정:
   - 조건 A: tool 실행 성공 (ToolResult.success == true) → 단일 도구 스텝이면 자동 완료
   - 조건 B: shell 도구의 exit code == 0 → 성공으로 간주
   - 조건 C: file_write 성공 후 추가 도구 불필요 → 자동 완료
   - 조건 D: 스텝의 task 설명에 매칭되는 키워드 분석
3. 조건 충족 시 → step_done으로 처리
4. 미충족 시 → 다음 도구 호출 허용 (1회만)
```

### 장점

| 장점 | 설명 |
|------|------|
| 추가 LLM 호출 없음 | 앱 로직만으로 판정하므로 비용/지연 증가 없음 |
| 결정적(deterministic) | 동일 조건에서 항상 동일한 판정 |
| 소형 모델과 무관 | 모델 능력에 의존하지 않음 |

### 단점

| 단점 | 설명 |
|------|------|
| 복잡한 스텝 처리 불가 | 2개 이상의 도구 호출이 필요한 스텝에서 조기 종료 위험 |
| 규칙 설계 어려움 | "어떤 도구 결과가 스텝 완료를 의미하는가?"를 일반화하기 어려움 |
| 유연성 부족 | 새로운 스텝 유형 추가 시 규칙도 추가해야 함 |
| 오판 가능성 | exit code 0이어도 실제로는 스텝이 미완료일 수 있음 |

### 구현 난이도: **낮음** (단순 규칙) ~ **높음** (정교한 규칙)

### 현재 코드 적용 방법

```kotlin
is ToolCallParser.ToolCallResult -> {
    val toolResult = toolRouter.execute(parseResult.name, parseResult.arguments)
    
    // [NEW] 규칙 기반 자동 완료 판정
    val autoComplete = shouldAutoComplete(
        task = task,
        toolName = parseResult.name,
        toolResult = toolResult,
        attemptCount = attempts,
        conversationTurns = conversationTurns
    )
    
    if (autoComplete) {
        return StepResult(
            summary = toolResult.output.take(200),
            success = toolResult.success
        )
    }
    // 기존 로직 계속
}

private fun shouldAutoComplete(
    task: String,
    toolName: String,
    toolResult: ToolResult,
    attemptCount: Int,
    conversationTurns: List<ConversationTurn>
): Boolean {
    // 규칙 1: 성공적인 도구 실행 + 이미 1회 이상 도구 사용
    if (toolResult.success && conversationTurns.isNotEmpty()) return true
    
    // 규칙 2: file_write 성공 시 (파일 쓰기는 보통 최종 작업)
    if (toolName == "file_write" && toolResult.success) return true
    
    // 규칙 3: 다수 시도 후 성공 시
    if (toolResult.success && attemptCount >= 3) return true
    
    return false
}
```

---

## 방법 3: 도구 결과에 명시적 완료 힌트 삽입

### 개요

도구 실행 결과를 LLM에게 전달할 때, **완료를 유도하는 시스템 메시지**를 함께 삽입한다. 모델이 이 힌트를 읽고 step_done을 출력할 확률을 높인다.

### 동작 흐름

```
1. 도구 실행 → 성공 결과 수신
2. [NEW] 결과 앞에 힌트 삽입:
   "[도구 결과: shell] 명령이 성공적으로 실행되었습니다 (exit code: 0).
   이 도구 결과로 현재 스텝의 목표가 달성되었다면, <step_done>요약</step_done>을 출력하세요.
   추가 작업이 필요하면 다음 도구를 호출하세요."
3. LLM이 이 힌트를 보고 step_done 출력 확률 증가
```

### 근거

- **Validation Feedback Loop**: 도구 결과 후 피드백 메시지를 삽입하여 LLM의 다음 행동을 유도하는 패턴
- **SWE-agent의 에러 메시지 패턴**: 잘못된 형식 출력 시 명시적 에러 메시지로 올바른 형식을 유도 (NeurIPS 2024)

### 장점

| 장점 | 설명 |
|------|------|
| 구현 매우 간단 | 도구 결과 문자열에 텍스트 추가만 하면 됨 |
| 추가 LLM 호출 없음 | 기존 루프 구조 그대로 유지 |
| 점진적 개선 가능 | 힌트 텍스트를 실험적으로 조정 가능 |

### 단점

| 단점 | 설명 |
|------|------|
| 보장 없음 | 힌트를 무시하고 계속 tool_call을 출력할 수 있음 (특히 소형 모델) |
| 프롬프트 길이 증가 | 매 턴마다 힌트가 추가되어 컨텍스트 소비 |
| 효과 불확실 | 소형 모델의 지시 따르기 능력에 의존 |

### 구현 난이도: **매우 낮음**

### 현재 코드 적용 방법

`buildExecutionPrompt()`의 도구 결과 삽입 부분을 수정한다:

```kotlin
// 기존 코드 (PlanExecuteLoop.kt 350~354행)
if (turn.toolName != null) {
    append("<tool_response>\n")
    append("[도구 결과: ${turn.toolName}]\n")
    append(turn.toolOutput)
    // [NEW] 완료 힌트 삽입
    if (toolResultIndicatesSuccess(turn.toolOutput)) {
        append("\n\n[시스템] 도구가 성공적으로 실행되었습니다. ")
        append("이 결과로 현재 스텝('$task')이 완료되었다면, ")
        append("<step_done>요약</step_done>을 출력하세요.")
    }
    append("\n</tool_response>")
}
```

---

## 방법 4: 반복 감지 + 자동 완료 (타임아웃 기반)

### 개요

동일한 도구를 연속 N회 호출하거나, 도구 결과가 이전과 동일한 경우 (반복 감지), 앱 레벨에서 강제로 step_done 처리한다.

### 동작 흐름

```
1. 도구 실행 후 결과를 히스토리에 기록
2. [NEW] 반복 감지 로직:
   - 연속 동일 도구 호출 3회 → 자동 완료
   - 도구 결과가 이전 결과와 동일 (또는 유사) → 자동 완료
   - 도구 호출 패턴이 순환 (A→B→A→B) → 자동 완료
3. 감지 시 → 마지막 성공 결과를 요약으로 사용하여 step_done 처리
```

### 근거

- **Maxim AI의 루프 감지 휴리스틱**: 반복적 도구 호출, 높은 코사인 유사도 출력, 진행 없는 다중 스텝을 감지하여 루프 종료
- **Budget Governor 패턴**: 도구 호출 횟수 한도 초과 시 강제 종료 (7 Patterns That Stop Your AI Agent From Going Rogue)
- **OpenClaw의 반복 감지**: 최근 N개 액션이 동일하면 강제 종료

### 장점

| 장점 | 설명 |
|------|------|
| 무한 루프 방지 | 반복이 감지되면 즉시 종료하여 리소스 낭비 방지 |
| 구현 간단 | 히스토리 비교 로직만 추가 |
| 모델 독립적 | 모델 능력에 의존하지 않음 |
| 기존 MAX_STEP_ATTEMPTS와 상호보완 | 기존 안전장치를 더 정교하게 보완 |

### 단점

| 단점 | 설명 |
|------|------|
| 정당한 반복 차단 가능 | 같은 도구를 여러 번 호출해야 하는 정상 작업을 조기 종료 |
| 요약 품질 저하 | LLM이 생성한 요약이 아닌 도구 결과를 기계적으로 자르므로 자연스럽지 않음 |
| 감지 임계값 조정 필요 | N회의 적정값을 찾기 위한 실험 필요 |

### 구현 난이도: **낮음**

### 현재 코드 적용 방법

```kotlin
// executeStep() 내부 ToolCallResult 처리 후
is ToolCallParser.ToolCallResult -> {
    val toolResult = toolRouter.execute(parseResult.name, parseResult.arguments)
    
    // [NEW] 반복 감지
    val isRepeated = detectRepetition(
        conversationTurns = conversationTurns,
        currentToolName = parseResult.name,
        currentToolOutput = toolResult.output
    )
    
    if (isRepeated) {
        Log.w(TAG, "반복 감지: 스텝 $stepIndex 자동 완료 처리")
        return StepResult(
            summary = "자동 완료 (반복 감지): ${toolResult.output.take(200)}",
            success = toolResult.success
        )
    }
    
    // 기존 대화 턴 추가
    conversationTurns.add(...)
}

private fun detectRepetition(
    conversationTurns: List<ConversationTurn>,
    currentToolName: String,
    currentToolOutput: String
): Boolean {
    if (conversationTurns.size < 2) return false
    
    // 최근 2개 턴이 동일 도구 + 동일 결과인지 확인
    val recentSameToolCount = conversationTurns
        .takeLast(2)
        .count { it.toolName == currentToolName }
    
    if (recentSameToolCount >= 2) {
        val lastOutput = conversationTurns.last().toolOutput
        // 결과가 동일하거나 매우 유사한 경우
        if (lastOutput == currentToolOutput || 
            lastOutput.take(100) == currentToolOutput.take(100)) {
            return true
        }
    }
    
    return false
}
```

---

## 방법 5: finish 도구 패턴 (step_done을 도구로 전환)

### 개요

`step_done`을 XML 태그가 아닌 **도구 호출**로 변환한다. `finish`라는 특수 도구를 등록하여, Grammar가 항상 도구 호출만 강제하도록 단순화한다. 모델은 "도구를 호출한다"는 단일 패턴만 학습하면 되므로, `tool_call`과 `step_done` 사이의 선택 부담이 사라진다.

### 동작 흐름

```
1. Grammar를 단순화: root ::= tool-call (step_done 제거)
2. tool-name에 "finish" 추가: tool-name ::= "shell" | "file_read" | ... | "finish"
3. finish 도구의 arguments: {"summary": "완료 요약"}
4. ToolRouter에서 finish 도구가 호출되면 → StepResult 반환
```

### 근거

- **ReAct 에이전트의 `finish` 함수**: OpenAI function calling 기반 ReAct에서 `finish(answer)` 호출로 루프를 종료하는 것이 표준 패턴
- **SWE-agent의 `final_answer()`**: 코드에서 `final_answer()`를 호출하면 `FinalAnswerException`이 발생하여 루프가 종료
- **HuggingFace smolagents**: `final_answer()` 호출이 루프 종료의 유일한 메커니즘. max_steps 도달 시 히스토리에서 응답을 합성

### 장점

| 장점 | 설명 |
|------|------|
| Grammar 단순화 | `root ::= tool-call` 만 남아서 Grammar가 간결해짐 |
| 모델 학습 부담 감소 | "도구 호출" 이라는 단일 패턴만 학습하면 됨 |
| 기존 도구 시스템 재활용 | ToolRouter의 기존 인프라 그대로 사용 |
| Qwen3의 tool calling 학습과 일치 | Qwen3는 tool calling 형식으로 사전학습되어 있으므로 자연스러움 |

### 단점

| 단점 | 설명 |
|------|------|
| finish 호출 시점 판단 여전히 필요 | "finish를 언제 호출할지"는 여전히 모델이 판단해야 함 |
| 기존 파서 변경 필요 | ToolCallParser, ACTION_GRAMMAR 수정 필요 |
| finish 호출 안 할 가능성 | 근본 문제 (완료 판단 능력 부족)는 해결 안 됨 |

### 구현 난이도: **중간**

### 현재 코드 적용 방법

```kotlin
// 1. ACTION_GRAMMAR 수정
private val ACTION_GRAMMAR = """
    root        ::= tool-call
    tool-call   ::= "<tool_call>" ws tool-json ws "</tool_call>"
    tool-json   ::= "{" ws name-key ws "," ws args-key ws "}"
    name-key    ::= "\"name\"" ws ":" ws "\"" tool-name "\""
    tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep" | "finish"
    args-key    ::= "\"arguments\"" ws ":" ws arguments
    ...
""".trimIndent()

// 2. ToolRouter에 finish 도구 등록 (앱 초기화 시)
toolRouter.registerTool(FinishTool())

// 3. executeStep()에서 finish 도구 감지
is ToolCallParser.ToolCallResult -> {
    if (parseResult.name == "finish") {
        val summary = parseResult.arguments.optString("summary", "완료")
        return StepResult(summary = summary, success = true)
    }
    // 기존 도구 실행 로직
}
```

---

## 방법 6: LangChain early_stopping_method="generate" 패턴

### 개요

max_iterations에 도달했을 때, 단순히 "미완료"로 끝내지 않고, **마지막 LLM 호출로 지금까지의 결과를 요약**하여 최종 응답을 생성한다.

### 동작 흐름

```
1. 기존 루프 실행 (최대 MAX_STEP_ATTEMPTS 회)
2. MAX_STEP_ATTEMPTS 도달 시:
   - [기존] return StepResult(summary = "미완료", success = false)
   - [NEW] 마지막 LLM 호출로 대화 히스토리를 요약
   - Grammar 없이 자유 텍스트로 생성
   - return StepResult(summary = generatedSummary, success = true)
```

### 근거

- **LangChain AgentExecutor**: `early_stopping_method="generate"` 옵션으로 max_iterations 도달 시 마지막 LLM 패스를 실행
- **HuggingFace smolagents**: max_steps 도달 시 히스토리에서 응답을 합성하여 graceful degradation 구현
- **핵심 원칙**: "graceful degradation -- 조용히 멈추지 말고, 가능한 결과를 합성하라"

### 장점

| 장점 | 설명 |
|------|------|
| 항상 결과 반환 | MAX_STEP_ATTEMPTS 도달해도 유의미한 요약 반환 |
| 사용자 경험 개선 | "미완료" 대신 실제 작업 내용 요약 제공 |
| 기존 루프 로직 변경 최소 | while 루프 밖에 코드만 추가 |

### 단점

| 단점 | 설명 |
|------|------|
| 추가 LLM 호출 | max_iterations 도달 시 추가 1회 호출 |
| 근본 해결 아님 | step_done을 모델이 올바르게 출력하도록 하는 것이 아닌 "실패 후 보정" |
| 요약 품질 보장 없음 | 마지막 요약 LLM 호출도 실패할 수 있음 |

### 구현 난이도: **낮음**

### 현재 코드 적용 방법

```kotlin
// executeStep() 끝부분 수정 (while 루프 이후)
// 기존: return StepResult("미완료 - $reason", false)

// [NEW] graceful degradation: 히스토리에서 요약 생성
if (conversationTurns.isNotEmpty()) {
    val summaryPrompt = buildStepSummaryPrompt(task, conversationTurns)
    val generatedSummary = engine.generate(
        prompt = summaryPrompt,
        config = GenerateConfig.CHAT,
        grammar = ""  // 자유 텍스트
    )
    return StepResult(
        summary = generatedSummary.take(500),
        success = true  // 부분적 성공
    )
}

return StepResult(summary = "미완료 - $reason", success = false)
```

---

## 종합 비교

| 방법 | 추가 LLM 호출 | 구현 난이도 | 소형 모델 적합성 | 확실성 | 권장도 |
|------|:---:|:---:|:---:|:---:|:---:|
| 1. 2단계 추론 (Reflection) | 매 턴 +1회 | 중간 | 매우 높음 | 높음 | ★★★★★ |
| 2. 앱 로직 자동 판정 | 없음 | 낮음~높음 | 완벽 | 중간 | ★★★☆☆ |
| 3. 완료 힌트 삽입 | 없음 | 매우 낮음 | 낮음 | 낮음 | ★★☆☆☆ |
| 4. 반복 감지 자동 완료 | 없음 | 낮음 | 완벽 | 중간 | ★★★★☆ |
| 5. finish 도구 패턴 | 없음 | 중간 | 높음 | 중간 | ★★★★☆ |
| 6. early_stopping generate | +1회 (실패시만) | 낮음 | 완벽 | 높음 | ★★★★☆ |

---

## 권장 조합 전략

단일 방법으로는 완벽한 해결이 어렵다. **다층 방어(Defense in Depth)** 전략으로 여러 방법을 조합하는 것을 권장한다.

### 1차 방어: 방법 3 (완료 힌트 삽입)

- 구현이 가장 간단하고 부작용이 적음
- 즉시 적용 가능, 일부 케이스에서 효과적

### 2차 방어: 방법 1 (2단계 추론) 또는 방법 5 (finish 도구)

- **방법 1 권장**: 소형 모델에서 가장 확실한 효과. "yes/no" Grammar로 완벽 제어
- **방법 5 대안**: Grammar 단순화 + Qwen3 tool calling 학습 활용. 단, 근본 문제 해결은 아님

### 3차 방어: 방법 4 (반복 감지)

- 1차, 2차가 실패해도 무한 루프 방지
- 현재의 MAX_STEP_ATTEMPTS를 더 정교하게 보완

### 4차 방어 (Fallback): 방법 6 (early_stopping generate)

- 모든 방어가 실패하고 MAX_STEP_ATTEMPTS에 도달해도 유의미한 결과 반환
- "미완료" 대신 그동안의 도구 결과를 종합한 요약 제공

### 코드 변경 범위 정리

```
PlanExecuteLoop.kt:
├── executeStep() 메서드
│   ├── ToolCallResult 처리 블록에 Reflection 호출 추가 (방법 1)
│   ├── ToolCallResult 처리 블록에 반복 감지 추가 (방법 4)
│   └── while 루프 이후 graceful degradation 추가 (방법 6)
├── buildExecutionPrompt() 메서드
│   └── 도구 결과에 완료 힌트 삽입 (방법 3)
├── [NEW] buildReflectionPrompt() 메서드 (방법 1)
├── [NEW] REFLECTION_GRAMMAR 상수 (방법 1)
├── [NEW] detectRepetition() 메서드 (방법 4)
└── [NEW] buildStepSummaryPrompt() 메서드 (방법 6)

ACTION_GRAMMAR (방법 5 선택 시):
└── tool-name에 "finish" 추가, step-done 규칙 제거

ToolRouter.kt (방법 5 선택 시):
└── FinishTool 등록
```

---

## 참고 자료

- Reflexion: Language Agents with Verbal Reinforcement Learning (Shinn et al., 2023)
- Plan Verification for LLM-Based Embodied Task Completion Agents (arXiv 2509.02761)
- SWE-agent: Agent-Computer Interfaces for Software Engineering (NeurIPS 2024)
- LangChain AgentExecutor `early_stopping_method` 문서
- Agent Patterns: Reflection Agent Pattern (agent-patterns.readthedocs.io)
- Maxim AI: Troubleshooting Agent Loops (getmaxim.ai)
- 7 Patterns That Stop Your AI Agent From Going Rogue (dev.to)
- Why AI Agents Get Stuck in Loops (fixbrokenaiapps.com)
- The Anatomy of an Agent Loop (stevekinney.com)
- Oracle: What Is the AI Agent Loop? (blogs.oracle.com)
