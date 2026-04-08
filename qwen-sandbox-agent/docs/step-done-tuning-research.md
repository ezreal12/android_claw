# Qwen3-4B step_done 출력 유도 프롬프트 튜닝 리서치

> 작성일: 2026-04-07
> 대상 모델: Qwen3-4B Q4_0 (enable_thinking=False)
> 문제: Plan-then-Execute 루프에서 모델이 step_done 대신 tool_call만 반복 생성

---

## 목차

1. [문제 분석](#1-문제-분석)
2. [기법 1: Few-shot 예시로 종료 패턴 학습](#2-기법-1-few-shot-예시로-종료-패턴-학습)
3. [기법 2: 시스템 프롬프트 강화](#3-기법-2-시스템-프롬프트-강화)
4. [기법 3: 도구 결과에 종료 힌트 삽입](#4-기법-3-도구-결과에-종료-힌트-삽입)
5. [기법 4: Progressive Logit Bias](#5-기법-4-progressive-logit-bias)
6. [기법 5: GBNF Grammar 가중치 조정](#6-기법-5-gbnf-grammar-가중치-조정)
7. [기법 6: 외부 종료 판단 메커니즘](#7-기법-6-외부-종료-판단-메커니즘)
8. [기법 7: Repetition/Presence Penalty 활용](#8-기법-7-repetitionpresence-penalty-활용)
9. [구현 우선순위 및 권장사항](#9-구현-우선순위-및-권장사항)

---

## 1. 문제 분석

### 1.1 증상

```
스텝 1 시작: "현재 디렉토리 파일 목록 확인"
  → LLM: <tool_call>{"name":"shell","arguments":{"command":"ls"}}</tool_call>
  → 결과: file1.txt file2.py ...
  → LLM: <tool_call>{"name":"shell","arguments":{"command":"ls -l | grep 'tmp/'"}}</tool_call>  ← step_done 대신 추가 호출
  → 결과: ...
  → LLM: <tool_call>...  ← 또 다른 tool_call
  → ... (MAX_STEP_ATTEMPTS=8 도달까지 반복)
```

### 1.2 원인 분석

| 원인 | 설명 | 근거 |
|------|------|------|
| **확률 분포 편향** | GBNF Grammar가 `tool-call \| step-done`을 허용하지만, 모델 내부 확률이 `<tool_call>` 토큰 시퀀스에 강하게 편향 | 소형 모델은 학습 데이터에서 "도구 호출 후 추가 행동" 패턴을 더 많이 본 것으로 추정 |
| **종료 신호 인식 부족** | 4B 모델은 "작업이 완료되었다"는 맥락 판단 능력이 약함 | 소형 LLM은 추상적/암시적 지시에 약하고, 명시적 예시가 필요 (fabwebstudio.com) |
| **프롬프트 내 종료 예시 부재** | 현재 시스템 프롬프트에 규칙만 있고, step_done 출력의 구체적 예시가 없음 | Few-shot이 tool calling 성능 개선에 가장 효과적 (LangChain 벤치마크) |
| **도구 결과 후 맥락 부족** | 도구 결과 피드백에 "이 결과로 충분한지 판단하라"는 힌트가 없음 | ReAct 패턴에서 observation 후 termination 판단이 핵심 |

### 1.3 현재 코드 상태

**ACTION_GRAMMAR** (PromptBuilder.kt): `root ::= tool-call | step-done` -- 구조적으로 step_done 출력이 가능한 상태

**EXECUTION_SYSTEM_PROMPT_SUFFIX**:
```
규칙:
1. 도구 호출: <tool_call>{"name":"도구명","arguments":{...}}</tool_call>
2. 한번에 1개 도구만 호출
3. 도구 결과를 확인하고 필요하면 추가 호출
4. 스텝 완료 시: <step_done>요약</step_done>
5. 현재 스텝이 완전히 완료되었을 때만 step_done 출력
```

문제: 규칙 3번("필요하면 추가 호출")이 모델에게 tool_call을 계속하도록 유도하고, 규칙 5번("완전히 완료되었을 때만")이 step_done 출력의 문턱을 높임.

---

## 2. 기법 1: Few-shot 예시로 종료 패턴 학습

### 2.1 원리

소형 LLM에서 가장 효과적인 기법. 추상적 규칙 대신 구체적 입출력 예시를 보여주면 모델이 패턴을 인식한다. LangChain의 벤치마크에서 few-shot prompting이 tool calling 정확도를 유의미하게 개선했으며, Anthropic도 "examples are pictures worth a thousand words"라고 권장한다.

### 2.2 구현 방법

**시스템 프롬프트에 완전한 대화 trajectory 예시 추가:**

```
예시:
<tool_call>
{"name":"shell","arguments":{"command":"ls /home"}}
</tool_call>

<tool_response>
[도구 결과: shell]
user1 user2 shared
</tool_response>

<step_done>홈 디렉토리에 user1, user2, shared 3개 폴더 확인 완료</step_done>
```

### 2.3 구현 코드 (PlanExecuteLoop.kt 수정)

```kotlin
private val EXECUTION_SYSTEM_PROMPT_SUFFIX = """
규칙:
1. 도구 호출: <tool_call>{"name":"도구명","arguments":{...}}</tool_call>
2. 한번에 1개 도구만 호출
3. 도구 결과가 현재 스텝 목표에 충분하면 즉시 step_done 출력
4. 스텝 완료 시: <step_done>요약</step_done>
5. 추가 도구 호출은 현재 스텝 목표에 꼭 필요한 경우에만

예시 1 (단일 도구 → 완료):
도구 호출 후 결과가 스텝 목표에 충분하면 바로 step_done:
<tool_call>
{"name":"shell","arguments":{"command":"cat /etc/hostname"}}
</tool_call>
결과를 받은 후:
<step_done>호스트명은 sandbox-01 확인됨</step_done>

예시 2 (복수 도구 → 완료):
<tool_call>
{"name":"file_read","arguments":{"path":"/etc/nginx/nginx.conf"}}
</tool_call>
결과를 받은 후 수정이 필요한 경우:
<tool_call>
{"name":"shell","arguments":{"command":"sed -i 's/80/8080/' /etc/nginx/nginx.conf"}}
</tool_call>
수정 완료 결과를 받은 후:
<step_done>nginx 포트를 80에서 8080으로 변경 완료</step_done>
""".trim()
```

### 2.4 적용 가능성

| 항목 | 평가 |
|------|------|
| 난이도 | 낮음 (프롬프트 텍스트 수정만 필요) |
| 효과 예상 | **높음** (소형 LLM에서 가장 검증된 방법) |
| 토큰 비용 | ~150 토큰 추가 (예시 2개 기준) |
| 부작용 | 컨텍스트 창 소비 증가, 8192 토큰 예산 내 관리 필요 |
| **우선순위** | **1순위** |

### 2.5 주의사항

- 예시가 너무 많으면 토큰 예산 초과. **2개 예시**가 적정선 (단일 도구→완료, 복수 도구→완료)
- 예시의 도구 이름과 실제 사용 도구가 일치해야 효과적
- 예시 내용은 실제 사용 시나리오와 유사해야 함

---

## 3. 기법 2: 시스템 프롬프트 강화

### 3.1 원리

현재 프롬프트의 규칙 3번 "도구 결과를 확인하고 필요하면 추가 호출"이 모호하여, 소형 모델이 "항상 추가 호출이 필요하다"고 해석할 수 있다. 종료 조건을 더 명시적이고 강하게 서술한다.

### 3.2 현재 vs 개선 비교

**현재:**
```
3. 도구 결과를 확인하고 필요하면 추가 호출
4. 스텝 완료 시: <step_done>요약</step_done>
5. 현재 스텝이 완전히 완료되었을 때만 step_done 출력
```

**개선안:**
```
3. 도구 결과가 현재 스텝의 목표를 달성했으면 반드시 <step_done>을 출력
4. 추가 도구 호출은 현재 스텝 목표 달성에 필수적인 경우에만 허용
5. 대부분의 스텝은 1-2회 도구 호출로 완료됨
6. 스텝 완료 시: <step_done>요약</step_done>
```

### 3.3 핵심 변경점

1. **"필요하면 추가 호출" → "목표 달성했으면 반드시 step_done"**: 기본 동작을 종료로 설정
2. **"완전히 완료되었을 때만" 제거**: 종료 문턱을 낮춤
3. **"1-2회 도구 호출로 완료" 추가**: 기대치를 명시적으로 설정
4. **"반드시" 키워드 사용**: 소형 모델에서 강한 지시어가 효과적

### 3.4 적용 가능성

| 항목 | 평가 |
|------|------|
| 난이도 | 매우 낮음 |
| 효과 예상 | 중간 (단독으로는 부족할 수 있으나, Few-shot과 결합 시 효과 증폭) |
| 토큰 비용 | 거의 동일 (~20 토큰 차이) |
| 부작용 | 없음 |
| **우선순위** | **1순위 (Few-shot과 함께)** |

---

## 4. 기법 3: 도구 결과에 종료 힌트 삽입

### 4.1 원리

ReAct 패턴에서 observation(도구 결과) 이후에 모델이 "이 정보로 충분한지" 판단해야 한다. 소형 모델에서는 이 판단이 약하므로, 도구 결과 전달 시 명시적 힌트를 삽입하여 종료 판단을 유도한다. 이 기법은 ReAct 에이전트에서 "nudge"라고 불리는 접근이다.

### 4.2 구현 방법

**PlanExecuteLoop.kt의 도구 결과 피드백 부분 수정:**

```kotlin
// 현재:
append("<tool_response>\n")
append("[도구 결과: ${turn.toolName}]\n")
append(turn.toolOutput)
append("\n</tool_response>")

// 개선안:
append("<tool_response>\n")
append("[도구 결과: ${turn.toolName}]\n")
append(turn.toolOutput)
append("\n</tool_response>")
append("\n위 결과로 현재 스텝이 완료되었으면 <step_done>으로 요약하세요.")
```

### 4.3 점진적 강화 (Progressive Nudge)

시도 횟수에 따라 힌트 강도를 높이는 변형:

```kotlin
val nudge = when (attempts) {
    1, 2 -> ""  // 처음 1-2회는 힌트 없음
    3, 4 -> "\n위 결과로 현재 스텝이 완료되었으면 <step_done>으로 요약하세요."
    5, 6 -> "\n중요: 현재 스텝의 목표가 달성되었습니다. 반드시 <step_done>을 출력하세요."
    else -> "\n경고: 최대 시도 횟수에 근접했습니다. 지금까지의 결과를 기반으로 <step_done>을 출력하세요."
}
```

### 4.4 적용 가능성

| 항목 | 평가 |
|------|------|
| 난이도 | 낮음 (코드 몇 줄 수정) |
| 효과 예상 | **높음** (도구 결과 직후 즉각적 영향) |
| 토큰 비용 | 시도당 ~20-30 토큰 추가 |
| 부작용 | 모델이 힌트를 그대로 출력에 포함할 가능성 (Grammar로 방지됨) |
| **우선순위** | **2순위** |

### 4.5 주의사항

- 이 힌트는 `user` 역할의 메시지에 포함되므로, 모델이 이를 사용자 지시로 인식
- GBNF Grammar가 출력을 `tool-call | step-done`으로 제한하므로, 힌트 텍스트가 출력에 섞일 위험은 없음
- 처음부터 강한 힌트를 주면 필요한 추가 도구 호출까지 건너뛸 수 있으므로, 점진적 강화가 바람직

---

## 5. 기법 4: Progressive Logit Bias

### 5.1 원리

llama.cpp의 logit bias 기능을 활용하여, `<step_done>` 시작 토큰의 확률을 시도 횟수에 따라 점진적으로 높이는 방법. llama.cpp GitHub Discussion #21050에서 `</think>` 토큰에 대해 동일한 progressive bias 접근이 구현된 바 있다.

### 5.2 동작 원리

```
시도 1: logit_bias("<step_done>") = +0.0  (편향 없음)
시도 2: logit_bias("<step_done>") = +0.5
시도 3: logit_bias("<step_done>") = +1.5
시도 4: logit_bias("<step_done>") = +3.0
시도 5: logit_bias("<step_done>") = +5.0  (강하게 유도)
시도 6+: logit_bias("<step_done>") = +8.0 (거의 강제)
```

### 5.3 구현 방법

```kotlin
// LlmEngine에 logit bias 파라미터 추가
data class GenerateConfig(
    val temperature: Float,
    val topP: Float,
    val maxTokens: Int,
    val repetitionPenalty: Float,
    val logitBias: Map<Int, Float> = emptyMap()  // 추가
)

// PlanExecuteLoop.kt에서 시도 횟수에 따른 bias 계산
private fun calculateStepDoneBias(attempt: Int): Float {
    return when (attempt) {
        1 -> 0.0f
        2 -> 0.5f
        3 -> 1.5f
        4 -> 3.0f
        5 -> 5.0f
        else -> 8.0f
    }
}

// 엔진 호출 시 bias 적용
val stepDoneTokenId = engine.tokenize("<step_done>").first()
val config = GenerateConfig.ACTION.copy(
    logitBias = mapOf(stepDoneTokenId to calculateStepDoneBias(attempts))
)
val output = engine.generate(prompt, config, ACTION_GRAMMAR)
```

### 5.4 적용 가능성

| 항목 | 평가 |
|------|------|
| 난이도 | **높음** (LlmEngine 인터페이스 수정, NPU 런타임에서 logit bias 지원 필요) |
| 효과 예상 | **매우 높음** (토큰 확률을 직접 조작) |
| 토큰 비용 | 없음 (디코딩 단계에서 작동) |
| 부작용 | bias가 너무 강하면 부자연스러운 조기 종료 가능 |
| **우선순위** | **3순위** (엔진 레벨 수정 필요하므로) |

### 5.5 NPU 런타임 고려사항

- Samsung Galaxy S25 Ultra의 QNN NPU 런타임에서 logit bias를 직접 지원하는지 확인 필요
- 지원하지 않는 경우, 디코딩 후 softmax 전에 logit 배열에 직접 값을 더하는 커스텀 구현 필요
- `<step_done>` 문자열이 여러 토큰으로 분할될 수 있으므로, 첫 번째 토큰(`<`)만 bias를 적용하면 Grammar가 나머지를 처리

---

## 6. 기법 5: GBNF Grammar 가중치 조정

### 6.1 현재 Grammar 분석

```gbnf
root ::= tool-call | step-done
```

현재 Grammar는 `tool-call`과 `step-done`을 동등한 대안으로 정의하고 있다. Grammar 자체는 확률 가중치를 부여하는 메커니즘이 없으며, 모델의 토큰 확률에 의존한다.

### 6.2 Grammar 순서 변경

GBNF에서는 대안의 순서가 확률에 직접 영향을 주지 않지만, 일부 구현에서 첫 번째 대안을 약간 선호하는 경향이 관찰된다.

```gbnf
# 현재: tool-call이 먼저
root ::= tool-call | step-done

# 변경: step-done을 먼저 배치
root ::= step-done | tool-call
```

### 6.3 Grammar에 "최소 시도" 로직 포함 (불가)

GBNF는 상태 비저장(stateless)이므로, "N번째 시도 후에는 step-done만 허용" 같은 로직을 Grammar 자체에 넣을 수 없다. 이 로직은 호스트 코드에서 처리해야 한다.

### 6.4 시도 횟수 기반 Grammar 전환

```kotlin
// 마지막 시도에서는 step-done만 허용하는 Grammar로 전환
private val STEP_DONE_ONLY_GRAMMAR = """
    root ::= "<step_done>" summary-text "</step_done>"
    summary-text ::= summary-char+
    summary-char ::= [^\x00-\x1f<] | "<" [^/] | "</" [^s] | "</s" [^t]
""".trimIndent()

// executeStep() 내부:
val grammar = if (attempts >= MAX_STEP_ATTEMPTS - 1) {
    STEP_DONE_ONLY_GRAMMAR  // 마지막 시도는 강제 종료
} else {
    ACTION_GRAMMAR
}
```

### 6.5 적용 가능성

| 항목 | 평가 |
|------|------|
| 난이도 | 낮음 (Grammar 전환 로직 추가) |
| 효과 예상 | **높음** (마지막 시도 강제 종료는 확실한 해결) |
| 토큰 비용 | 없음 |
| 부작용 | 강제 종료 시 불완전한 요약이 생성될 수 있음 |
| **우선순위** | **2순위** |

### 6.6 개선된 전환 전략

```kotlin
val grammar = when {
    // 마지막 2회 시도: step_done만 허용
    attempts >= MAX_STEP_ATTEMPTS - 1 -> STEP_DONE_ONLY_GRAMMAR
    // 중간 시도: step_done을 Grammar에서 먼저 배치
    attempts >= MAX_STEP_ATTEMPTS / 2 -> ACTION_GRAMMAR_STEP_DONE_FIRST
    // 초기 시도: 기본 Grammar
    else -> ACTION_GRAMMAR
}
```

---

## 7. 기법 6: 외부 종료 판단 메커니즘

### 7.1 원리

LLM의 자체 판단에 의존하지 않고, 외부 로직으로 "이 스텝이 완료되었는지" 판단하는 방법. 소형 모델에서 LLM 자체 종료 판단이 불안정할 때의 보완책이다.

### 7.2 휴리스틱 기반 자동 종료

도구 결과의 성공/실패를 기반으로 호스트 코드에서 종료를 판단:

```kotlin
private fun shouldAutoComplete(
    task: String,
    toolName: String,
    toolResult: ToolResult,
    attempts: Int
): Boolean {
    // 조건 1: 도구 실행 성공 + 3회 이상 시도
    if (toolResult.success && attempts >= 3) return true

    // 조건 2: 같은 도구를 2회 연속 호출 (루프 감지)
    if (isRepeatedToolCall(toolName)) return true

    // 조건 3: 도구 결과가 비어있음 (더 이상 할 것이 없음)
    if (toolResult.output.isBlank()) return true

    return false
}

// 자동 종료 시 step_done을 호스트에서 생성
if (shouldAutoComplete(task, parseResult.name, toolResult, attempts)) {
    val summary = "자동 완료: ${task} (${toolResult.output.take(100)})"
    return StepResult(summary = summary, success = true)
}
```

### 7.3 루프 감지

```kotlin
private fun isRepeatedToolCall(
    currentCall: ToolCallResult,
    conversationTurns: List<ConversationTurn>
): Boolean {
    if (conversationTurns.isEmpty()) return false
    val lastTurn = conversationTurns.last()
    // 이전 호출과 동일한 도구+인자인 경우 루프로 판단
    return lastTurn.toolName == currentCall.name &&
           lastTurn.assistantOutput.contains(currentCall.arguments.toString())
}
```

### 7.4 적용 가능성

| 항목 | 평가 |
|------|------|
| 난이도 | 중간 (판단 로직 설계 필요) |
| 효과 예상 | 중간 (휴리스틱이 모든 케이스를 커버하기 어려움) |
| 토큰 비용 | 없음 |
| 부작용 | 실제로 추가 도구 호출이 필요한 경우에도 조기 종료할 위험 |
| **우선순위** | **4순위 (보조 안전장치)** |

---

## 8. 기법 7: Repetition/Presence Penalty 활용

### 8.1 원리

모델이 `<tool_call>` 토큰 시퀀스를 반복 생성하므로, repetition penalty를 높이면 동일 패턴 반복 확률이 감소한다.

### 8.2 동적 Repetition Penalty

현재 `repetition_penalty=1.05`를 시도 횟수에 따라 동적 조정:

```kotlin
private fun calculateRepetitionPenalty(attempt: Int): Float = when (attempt) {
    1, 2 -> 1.05f; 3, 4 -> 1.10f; 5, 6 -> 1.15f; else -> 1.20f
}
```

### 8.3 적용 가능성

| 항목 | 평가 |
|------|------|
| 난이도 | 낮음 (GenerateConfig 파라미터 변경) |
| 효과 예상 | 중간 (간접적 효과, tool_call 반복 자체를 억제) |
| 부작용 | penalty가 너무 높으면 유효한 tool_call도 억제 |
| **우선순위** | **3순위** |

주의: Qwen3 공식 권장 repetition_penalty=1.05. 1.2 이상은 출력 품질 저하 가능. Presence penalty가 더 적합할 수 있으나 NPU 런타임 지원 확인 필요.

---

## 9. 구현 우선순위 및 권장사항

### 9.1 우선순위 종합

| 순위 | 기법 | 난이도 | 효과 | 부작용 | 구현 시간 |
|------|------|--------|------|--------|-----------|
| **1** | **Few-shot 예시 + 프롬프트 강화** | 낮음 | 높음 | 낮음 | 30분 |
| **2** | **도구 결과 종료 힌트 + Grammar 전환** | 낮음 | 높음 | 낮음 | 1시간 |
| **3** | **동적 Repetition Penalty + Logit Bias** | 중~높음 | 높음 | 중간 | 2-3시간 |
| **4** | **외부 종료 판단 (보조)** | 중간 | 중간 | 중간 | 1시간 |

### 9.2 권장 구현 순서

**Phase 1 (즉시 적용 - 프롬프트 레벨):**

1. 시스템 프롬프트 규칙 문구 강화 (기법 2)
2. Few-shot 예시 2개 추가 (기법 1)
3. 도구 결과에 종료 힌트 삽입 (기법 3)

**Phase 2 (효과 부족 시 - Grammar 레벨):**

4. 마지막 2회 시도에서 STEP_DONE_ONLY_GRAMMAR 전환 (기법 5)
5. Grammar 순서 변경: step-done을 먼저 배치

**Phase 3 (추가 개선 - 엔진 레벨):**

6. 동적 Repetition Penalty (기법 7)
7. Progressive Logit Bias (기법 4, 엔진 수정 필요)

**Phase 4 (안전장치):**

8. 루프 감지 + 외부 자동 종료 (기법 6)

### 9.3 Phase 1 통합 구현 예시

```kotlin
// EXECUTION_SYSTEM_PROMPT_SUFFIX 전체 교체
private val EXECUTION_SYSTEM_PROMPT_SUFFIX = """
규칙:
1. 도구 호출: <tool_call>{"name":"도구명","arguments":{...}}</tool_call>
2. 한번에 1개 도구만 호출
3. 도구 결과가 현재 스텝의 목표를 달성했으면 반드시 <step_done>을 출력
4. 추가 도구 호출은 현재 스텝 목표 달성에 필수적인 경우에만
5. 대부분의 스텝은 1-2회 도구 호출로 완료됨
6. 스텝 완료 시: <step_done>요약</step_done>

예시 1 (조회 후 완료):
<tool_call>
{"name":"shell","arguments":{"command":"cat /etc/hostname"}}
</tool_call>
결과를 받은 후:
<step_done>호스트명 sandbox-01 확인 완료</step_done>

예시 2 (수정 후 완료):
<tool_call>
{"name":"file_read","arguments":{"path":"/etc/nginx/nginx.conf"}}
</tool_call>
결과를 확인 후 수정:
<tool_call>
{"name":"shell","arguments":{"command":"sed -i 's/80/8080/' /etc/nginx/nginx.conf"}}
</tool_call>
수정 결과를 받은 후:
<step_done>nginx 포트 80을 8080으로 변경 완료</step_done>
""".trim()
```

```kotlin
// 도구 결과 피드백에 종료 힌트 추가 (PlanExecuteLoop.kt)
// buildExecutionPrompt 내 도구 결과 래핑 부분:
if (turn.toolName != null) {
    append("<tool_response>\n")
    append("[도구 결과: ${turn.toolName}]\n")
    append(turn.toolOutput)
    append("\n</tool_response>")
    // 3회 이상 시도 시 종료 힌트 추가
    if (conversationTurns.indexOf(turn) >= 2) {
        append("\n위 결과로 현재 스텝이 완료되었으면 <step_done>으로 요약하세요.")
    }
}
```

### 9.4 토큰 예산 영향 분석

```
Phase 1 적용 후 토큰 배분 (8192 토큰 기준):

  시스템 프롬프트 + 도구 + few-shot: ~600 토큰 (기존 ~455 → +145)
  현재 계획 (JSON):                  ~200 토큰
  이전 스텝 요약들:                    ~400 토큰
  현재 스텝 컨텍스트:                  ~2500 토큰
    ├ 스텝 지시:                        ~100 토큰
    ├ 적응형 실행 히스토리:               ~1200 토큰
    └ 최신 도구 출력 + 힌트:              ~1200 토큰
  생성 영역:                          ~2000 토큰
  안전 마진:                          ~2492 토큰
  합계:                               ~8192 토큰
```

few-shot 예시 추가에 따른 토큰 증가(~145)는 기존 안전 마진(~2337)으로 충분히 흡수 가능.

### 9.5 측정 방법

기법 적용 후 효과를 측정하기 위한 지표:

1. **step_done 성공률**: 전체 스텝 중 MAX_STEP_ATTEMPTS 이내에 step_done을 출력한 비율
2. **평균 시도 횟수**: step_done까지 걸린 평균 도구 호출 횟수
3. **스텝 완료 품질**: step_done 요약의 정확성과 완성도
4. **총 LLM 호출 수**: 전체 작업 완료까지의 LLM 호출 횟수

```kotlin
// 측정 코드 예시
Log.i(TAG, "METRIC step_done_success=$stepDoneSuccess " +
    "attempts=$attempts " +
    "total_calls=$totalLlmCalls " +
    "step_index=$stepIndex")
```

---

## 부록: 참고 자료

- [Prompt Engineering for Smaller LLMs](https://fabwebstudio.com/blog/prompt-engineering-for-smaller-ll-ms-tips-for-developers) - 소형 모델 프롬프트 기법
- [Structured Text Generation](https://www.dataiku.com/stories/blog/your-guide-to-structured-text-generation) - constrained decoding + 프롬프트 결합
- [ReAct Pattern](https://mbrenndoerfer.com/writing/react-pattern-llm-reasoning-action-agents) - `finish[answer]`로 종료, 루프 감지 시 nudge
- [Agent Loop Anatomy](https://stevekinney.com/writing/agent-loops) - tool call=계속, text=종료 패턴
- [Ralph Loop](https://www.alibabacloud.com/blog/from-react-to-ralph-loop-a-continuous-iteration-paradigm-for-ai-agents_602799) - 외부 강제 종료, completion promise
- [LangChain Few-shot Tool Calling](https://blog.langchain.com/few-shot-prompting-to-improve-tool-calling-performance/) - trajectory few-shot으로 성능 향상
- [Anthropic Context Engineering](https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents) - "examples are pictures worth a thousand words"
- [GBNF-Constrained Generation](https://www.jamesdrandall.com/posts/gbnf-constrained-generation/) - Grammar가 형식 강제, 대안 선택은 모델 확률 의존
- [Grammar-CoT for small LLMs](https://hillesheim-tech.de/publications/Grammar-CoT-LLMs.pdf) - 소형 LLM grammar constrained CoT
- [Grammar-Constrained Decoding (ACL 2025)](https://aclanthology.org/2025.acl-industry.34.pdf) - Qwen2.5 grammar 적용 시 형식 준수율 98%+
- [llama.cpp logit bias](https://github.com/ggml-org/llama.cpp/blob/master/tools/completion/README.md) - `--logit-bias TOKEN_ID(+/-)BIAS`
- [Progressive logit-bias (Discussion #21050)](https://github.com/ggml-org/llama.cpp/discussions/21050) - 점진적 bias 적용 사례
- [Repetition Penalties 비교](https://mbrenndoerfer.com/writing/repetition-penalties-language-model-generation) - repetition/frequency/presence penalty
- [Qwen3 무한 루프](https://huggingface.co/lmstudio-community/Qwen3-32B-GGUF/discussions/1) - temperature=0 금지, 0.6+top_p=0.95 권장
- [Qwen3 실행 가이드](https://unsloth.ai/docs/models/tutorials/qwen3-how-to-run-and-fine-tune) - looping 시 context length 확보
- [HF tool calling infinite loop](https://discuss.huggingface.co/t/tool-calling-gets-stuck-in-an-infinite-loop/149792) - Qwen 포함 다수 모델 무한 루프 보고
