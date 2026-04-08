# GBNF Grammar + Logit Bias를 이용한 step_done 유도 기법 리서치

> 작성일: 2026-04-07
> 대상: qwen-sandbox-agent (Qwen3-4B Q4_0, Hexagon NPU)
> 문제: 에이전트 루프에서 `<step_done>` 대신 `<tool_call>`만 반복 생성

---

## 1. 문제 분석

### 1.1 현재 상황

ACTION_GRAMMAR의 `root ::= tool-call | step-done` 규칙은 두 분기를 동등하게 허용하지만,
Qwen3-4B Q4_0 모델이 `<tool_call>` 분기만 반복 선택하고 `<step_done>`을 생성하지 않는다.

```
root → tool-call  (모델이 항상 이쪽을 선택)
root → step-done  (모델이 선택하지 않음)
```

### 1.2 근본 원인 추정

1. **토큰 확률 불균형**: `<tool_call>`의 시작 토큰 `<`가 `<step_done>`의 시작 토큰과 동일하므로,
   이후 `t`(tool) vs `s`(step) 분기에서 모델이 `t`에 더 높은 확률을 부여
2. **컨텍스트 편향**: 시스템 프롬프트에 도구 정의가 많아 도구 호출 패턴이 강화됨
3. **양자화 영향**: Q4_0의 낮은 정밀도가 미세한 확률 차이를 증폭
4. **소형 모델 한계**: 4B 파라미터 모델의 지시 추종 능력 부족

### 1.3 현재 코드 구조

```
PlanExecuteLoop.executeStep()
  └── engine.generate(prompt, config=ACTION, grammar=ACTION_GRAMMAR)
        └── NpuLlmEngine.generate()  [Kotlin]
              └── nativeGenerate()  [JNI]
                    └── LlmEngine::generate()  [C++]
                          └── sampler chain:
                                grammar → top_k → top_p → temp → dist
```

**핵심**: sampler chain에 현재 `logit_bias` sampler가 없고, grammar만 사용 중.

---

## 2. 기법별 상세 분석

### 기법 1: logit_bias로 step_done 시작 토큰 부스팅

#### 개요

llama.cpp의 `llama_sampler_init_logit_bias()` API를 사용하여
`<step_done>` 시작 토큰에 양수 바이어스를, `<tool_call>` 시작 토큰에
점진적 음수 바이어스를 적용한다.

#### llama.cpp C++ 수준 지원

**완전 지원됨.** llama.cpp에 `llama_sampler_init_logit_bias()`가 내장되어 있다.

```cpp
// llama.h에서 정의
typedef struct llama_logit_bias {
    llama_token token;
    float bias;
} llama_logit_bias;

struct llama_sampler * llama_sampler_init_logit_bias(
    int32_t n_vocab,
    int32_t n_logit_bias,
    const llama_logit_bias * logit_bias);
```

sampler chain에 추가하면 매 토큰 생성 시 지정 토큰의 logit에 바이어스 값을 더한다.
grammar sampler와 **독립적으로 동작**하며, 두 sampler를 함께 chain에 넣을 수 있다.

#### 동작 원리

```
1. 모델이 logit 벡터 생성
2. grammar sampler: 문법 위반 토큰 → -inf 마스킹
3. logit_bias sampler: 지정 토큰에 bias 값 추가
4. top_k → top_p → temp → dist: 최종 샘플링
```

grammar가 `<`로 시작하는 두 분기를 허용한 후, `<` 다음에 올 토큰(`t` vs `s`)에
바이어스를 적용하여 `step_done` 쪽 확률을 높일 수 있다.

#### 현재 코드에서의 적용 방법

**C++ 레이어 변경** (`llm_engine.h` / `llm_engine.cpp`):

```cpp
// llm_engine.h - generate 시그니처에 logit_bias 파라미터 추가
struct LogitBiasEntry {
    int32_t token_id;
    float bias;
};

std::string generate(const std::string& prompt, int max_tokens,
                     int top_k, float top_p, float temperature, int seed,
                     const std::string& grammar = "",
                     const std::vector<LogitBiasEntry>& logit_bias = {},
                     std::function<bool(const std::string&)> cb = nullptr);
```

```cpp
// llm_engine.cpp - sampler chain에 logit_bias 추가
if (sampler_) { llama_sampler_free(sampler_); sampler_ = nullptr; }
auto sp = llama_sampler_chain_default_params();
sampler_ = llama_sampler_chain_init(sp);

// 1. Grammar sampler (최우선)
if (!grammar.empty()) {
    auto* gs = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
    if (gs) llama_sampler_chain_add(sampler_, gs);
}

// 2. Logit bias sampler (grammar 뒤에 추가)
if (!logit_bias.empty()) {
    std::vector<llama_logit_bias> biases(logit_bias.size());
    for (size_t i = 0; i < logit_bias.size(); i++) {
        biases[i] = {logit_bias[i].token_id, logit_bias[i].bias};
    }
    llama_sampler_chain_add(sampler_,
        llama_sampler_init_logit_bias(
            llama_vocab_n_tokens(vocab),
            (int32_t)biases.size(),
            biases.data()));
}

// 3. 나머지 sampler
llama_sampler_chain_add(sampler_, llama_sampler_init_top_k(top_k));
llama_sampler_chain_add(sampler_, llama_sampler_init_top_p(top_p, 1));
llama_sampler_chain_add(sampler_, llama_sampler_init_temp(temperature));
llama_sampler_chain_add(sampler_, llama_sampler_init_dist(seed));
```

**JNI 레이어 변경** (`llm_jni.cpp`):

logit_bias 배열을 JNI를 통해 전달하는 방법은 두 가지:
- (A) JSON 문자열로 직렬화하여 전달 (간단, 현재 패턴과 일치)
- (B) int[]/float[] 배열 2개로 전달 (성능 우수)

**Kotlin 레이어 변경** (`NpuLlmEngine.kt`):

```kotlin
// 방법 A: JSON 문자열로 전달
private external fun nativeGenerate(
    enginePtr: Long, prompt: String, maxTokens: Int,
    topK: Int, topP: Float, temperature: Float,
    repetitionPenalty: Float, seed: Int,
    grammar: String, logitBiasJson: String  // 추가
): String
```

**PlanExecuteLoop에서 호출 시**:

```kotlin
// 도구 호출 횟수에 따라 동적으로 bias 조정
val stepDoneTokenBias = when {
    attempts >= 5 -> 5.0f   // 5회 이상: 강한 유도
    attempts >= 3 -> 3.0f   // 3회 이상: 중간 유도
    attempts >= 1 -> 1.0f   // 1회 이상: 약한 유도
    else -> 0.0f            // 첫 시도: 바이어스 없음
}
```

#### 장단점

| 장점 | 단점 |
|------|------|
| llama.cpp 네이티브 API, 안정적 | step_done 관련 토큰 ID를 사전에 파악해야 함 |
| grammar과 자연스럽게 조합 | 토큰 ID가 모델마다 다름 (하드코딩 주의) |
| 호출 횟수에 따라 동적 조정 가능 | 과도한 바이어스는 품질 저하 유발 |
| 기존 sampler chain에 추가만 하면 됨 | |

#### 필요한 토큰 ID 확인 방법

```cpp
// Qwen3 모델에서 특정 문자열의 토큰 ID 확인
const char* test = "<step_done>";
int n = llama_tokenize(vocab, test, strlen(test), tokens, 32, false, false);
// 결과: [<, step, _, done, >] 또는 [<step, _done, >] 등 (토크나이저에 따라 다름)
```

실행 시점에 동적으로 토큰 ID를 확인하는 것이 안전하다.

#### 적용 난이도: ★★★☆☆ (중간)

---

### 기법 2: 도구 호출 횟수 기반 Grammar 동적 전환

#### 개요

도구 실행 횟수에 따라 ACTION_GRAMMAR를 동적으로 전환한다.
- 0~N-1회: `root ::= tool-call | step-done` (양쪽 허용)
- N회 이상: `root ::= step-done` (step_done만 허용)

#### llama.cpp C++ 수준 지원

**완전 지원됨.** llama.cpp에서 grammar는 매 `generate()` 호출 시 sampler chain과 함께
새로 초기화되므로, 호출 간 grammar 교체는 자연스럽게 지원된다.
mid-generation 중 grammar 변경은 불가하지만, 이 기법에서는 호출 간 교체만 필요하다.

#### 동작 원리

```
executeStep() 루프:
  attempt 1: grammar = ACTION_GRAMMAR (tool-call | step-done)
  attempt 2: grammar = ACTION_GRAMMAR (tool-call | step-done)
  attempt 3: grammar = ACTION_GRAMMAR (tool-call | step-done)
  attempt 4: grammar = STEP_DONE_ONLY_GRAMMAR (step-done만)
  ...
```

#### 현재 코드에서의 적용 방법

**PlanExecuteLoop.kt 변경**:

```kotlin
companion object {
    /** step_done 전용 Grammar로 전환하기 전 최대 도구 호출 횟수 */
    const val FORCE_STEP_DONE_AFTER = 5
}

// step_done 전용 Grammar
private val STEP_DONE_ONLY_GRAMMAR = """
    root         ::= step-done
    step-done    ::= "<step_done>" summary-text "</step_done>"
    summary-text ::= summary-char+
    summary-char ::= [^\x00-\x1f<] | "<" [^/] | "</" [^s] | "</s" [^t]
""".trimIndent()

// executeStep() 내부
val grammar = if (attempts >= FORCE_STEP_DONE_AFTER) {
    STEP_DONE_ONLY_GRAMMAR
} else {
    ACTION_GRAMMAR
}

val output = engine.generate(
    prompt = prompt,
    config = GenerateConfig.ACTION,
    grammar = grammar  // 동적 전환
)
```

**C++ 레이어 변경**: 불필요 (이미 grammar 파라미터를 매번 받고 있음)

**JNI 레이어 변경**: 불필요

#### 점진적 전환 (개선안)

강제 전환이 아닌 점진적 전환도 가능하다:

```kotlin
private fun getGrammarForAttempt(attempt: Int, maxAttempts: Int): String {
    return when {
        // 마지막 2회는 step_done 전용
        attempt >= maxAttempts - 2 -> STEP_DONE_ONLY_GRAMMAR
        // 중간부터는 step_done 우선 Grammar (tool-call도 허용하되 순서 변경)
        attempt >= maxAttempts / 2 -> STEP_DONE_FIRST_GRAMMAR
        // 초기에는 기본 Grammar
        else -> ACTION_GRAMMAR
    }
}

// step_done이 먼저 오는 Grammar (GBNF에서 순서는 확률에 영향 없지만,
// 프롬프트 엔지니어링과 결합하면 유도 효과)
private val STEP_DONE_FIRST_GRAMMAR = """
    root        ::= step-done | tool-call
    ...
""".trimIndent()
```

**중요**: GBNF에서 `|` (OR) 연산자의 좌우 순서는 확률에 영향을 주지 않는다.
grammar sampler는 허용/금지만 결정하고, 확률 자체는 모델이 결정한다.
따라서 순서 변경만으로는 효과가 없으며, step_done 전용 Grammar로의 완전 전환이 필요하다.

#### 장단점

| 장점 | 단점 |
|------|------|
| C++/JNI 변경 불필요 (Kotlin만) | 강제 전환 시 모델이 무의미한 요약 생성 가능 |
| 구현이 가장 간단 | 적절한 전환 시점 결정이 어려움 |
| 확실하게 step_done 생성 보장 | 도구 호출이 정말 필요한 상황에서도 차단 |
| 기존 아키텍처와 완벽 호환 | |

#### 적용 난이도: ★☆☆☆☆ (매우 쉬움)

---

### 기법 3: logit_bias + Grammar 동적 전환 조합 (권장)

#### 개요

기법 1과 기법 2를 조합한다. 초기에는 logit_bias로 부드럽게 유도하고,
임계점을 넘으면 Grammar를 step_done 전용으로 전환한다.

#### 동작 원리

```
attempt 1: ACTION_GRAMMAR + bias(step_done, +0.0)  → 자유 선택
attempt 2: ACTION_GRAMMAR + bias(step_done, +1.0)  → 약한 유도
attempt 3: ACTION_GRAMMAR + bias(step_done, +2.0)  → 중간 유도
attempt 4: ACTION_GRAMMAR + bias(step_done, +4.0)  → 강한 유도
attempt 5: STEP_DONE_ONLY_GRAMMAR                   → 강제 전환
```

#### 적용 방법

기법 1의 logit_bias sampler chain 코드 + 기법 2의 Grammar 전환 로직을
`executeStep()` 루프 내에서 결합한다. `toolCallCount < FORCE_STEP_DONE_AFTER`이면
logit_bias로 부드럽게 유도하고, 임계점 도달 시 STEP_DONE_ONLY_GRAMMAR로 강제 전환.

#### 적용 난이도: ★★★☆☆ (중간)

---

### 기법 4: 프롬프트 엔지니어링으로 step_done 유도

#### 개요

Grammar나 sampler 변경 없이, 프롬프트 내용만 수정하여 모델이 step_done을
선택하도록 유도한다. 가장 비침습적인 방법.

#### llama.cpp C++ 수준 지원

해당 없음 (순수 프롬프트 레벨 변경).

#### 적용 방법

**1. 시스템 프롬프트 강화**:

```kotlin
private val EXECUTION_SYSTEM_PROMPT_SUFFIX = """
규칙:
1. 도구 호출: <tool_call>{"name":"도구명","arguments":{...}}</tool_call>
2. 한번에 1개 도구만 호출
3. 도구 결과를 확인하고 필요하면 추가 호출
4. 스텝 완료 시: <step_done>요약</step_done>
5. 현재 스텝이 완전히 완료되었을 때만 step_done 출력
6. 중요: 도구 결과가 충분한 정보를 제공하면 즉시 <step_done>으로 마무리할 것
7. 최대 3회 도구 호출 후에는 반드시 <step_done>으로 마무리해야 함
""".trim()
```

**2. 도구 호출 횟수에 따른 컨텍스트 힌트 추가**:

```kotlin
// conversationTurns에 시스템 힌트 추가
if (toolCallCount >= 2) {
    conversationTurns.add(ConversationTurn(
        assistantOutput = output,
        toolName = null,
        toolOutput = "[시스템] 도구를 ${toolCallCount}회 호출했습니다. " +
            "충분한 정보가 수집되었으면 <step_done>요약</step_done>으로 " +
            "마무리하세요."
    ))
}
```

**3. Few-shot 예시 포함**:

```
# 올바른 패턴 예시:
도구 호출 → 결과 확인 → <step_done>작업 완료 요약</step_done>
```

#### 장단점

| 장점 | 단점 |
|------|------|
| 코드 변경 최소 (프롬프트만) | 4B 소형 모델에서 효과 제한적 |
| C++/JNI 전혀 변경 불필요 | 프롬프트가 길어져 컨텍스트 소비 |
| 다른 기법과 쉽게 조합 가능 | 확실한 보장 없음 |

#### 적용 난이도: ★☆☆☆☆ (매우 쉬움)

---

### 기법 5: repetition_penalty로 tool_call 반복 억제

#### 개요

llama.cpp의 `repeat_penalty`, `presence_penalty`, `frequency_penalty`를 활용하여
`<tool_call>` 토큰 시퀀스의 반복을 억제한다.

#### llama.cpp C++ 수준 지원

**완전 지원됨.** `llama_sampler_init_penalties()` API가 존재한다.

```cpp
struct llama_sampler * llama_sampler_init_penalties(
    int32_t penalty_last_n,    // 마지막 N개 토큰 고려
    float penalty_repeat,      // 반복 패널티 (1.0 = 비활성)
    float penalty_freq,        // 빈도 패널티 (0.0 = 비활성)
    float penalty_present);    // 존재 패널티 (0.0 = 비활성)
```

또한 DRY(Don't Repeat Yourself) sampler도 시퀀스 반복을 억제한다.

#### 현재 코드에서의 적용 방법

**C++ 레이어 변경** (`llm_engine.cpp`):

```cpp
// sampler chain에 penalties sampler 추가
llama_sampler_chain_add(sampler_,
    llama_sampler_init_penalties(
        64,    // 마지막 64개 토큰 고려
        1.1f,  // repeat_penalty (기본값보다 약간 높게)
        0.0f,  // frequency_penalty
        0.0f   // presence_penalty
    ));
```

**JNI/Kotlin 레이어 변경**: `repetitionPenalty` 파라미터가 이미
`NpuLlmEngine.kt`에 존재하지만 `llm_jni.cpp`에서 사용하지 않는 상태.
이를 연결하면 된다.

#### 한계

- repetition_penalty는 **모든** 토큰의 반복을 억제하므로,
  `<tool_call>` 뿐 아니라 정상적인 반복 패턴도 영향받음
- step_done을 **적극적으로 유도**하지는 않고, tool_call 반복만 억제
- Grammar 내에서 `<tool_call>`과 `<step_done>`이 완전히 다른 분기이므로,
  전자의 반복 억제가 반드시 후자의 선택으로 이어지지는 않음

#### 적용 난이도: ★★☆☆☆ (쉬움)

---

### 기법 6: Qwen3 `<|im_end|>` 토큰을 step_done 트리거로 매핑

#### 개요

Grammar 없이 자유 생성 시 Qwen3가 자연스럽게 생성하는 `<|im_end|>` (token id 151645)를
step_done 신호로 해석한다.

#### 동작 원리

```
1. Grammar 미적용 또는 느슨한 Grammar 적용
2. 모델이 도구 호출 JSON 또는 자유 텍스트 생성
3. <|im_end|> 토큰 감지 시 → 생성 중단
4. 생성된 텍스트를 파싱:
   - <tool_call> 패턴 → 도구 실행
   - 그 외 → step_done으로 해석 (자유 텍스트 = 요약)
```

#### 현재 코드에서의 적용 방법

이 기법은 현재 아키텍처와 **충돌**한다:
- 현재 `LlmEngine::generate()`에서 `llama_vocab_is_eog(vocab, tok)`으로
  EOS/EOG 토큰을 감지하면 생성을 중단함 (193행)
- `<|im_end|>`는 Qwen3에서 eot token이므로, 이미 생성 중단 트리거로 동작
- 문제는 Grammar가 `<|im_end|>` 토큰을 허용하지 않기 때문에
  모델이 자연스러운 종료 신호를 보낼 수 없다는 점

#### 변형: Grammar에 EOS 분기 추가

```gbnf
root ::= tool-call | step-done | eos-signal
eos-signal ::= ""  # 빈 문자열 (EOS 토큰이 곧바로 오는 경우)
```

이 방법은 GBNF에서 빈 문자열 규칙이 불안정할 수 있어 권장하지 않는다.

#### 장단점

| 장점 | 단점 |
|------|------|
| Qwen3 모델의 자연스러운 동작 활용 | 현재 Grammar 기반 아키텍처와 충돌 |
| 모델이 스스로 종료 시점 결정 | 출력 형식 보장 불가 (Grammar 없이) |
| | JSON 파싱 실패 위험 증가 |

#### 적용 난이도: ★★★★☆ (어려움, 아키텍처 변경 필요)

---

## 3. 기법 비교 및 권장안

### 3.1 비교표

| 기법 | 효과 확실성 | 구현 난이도 | C++ 변경 | JNI 변경 | Kotlin 변경 | 품질 영향 |
|------|-----------|-----------|---------|---------|------------|---------|
| 1. logit_bias | 중 | 중 | O | O | O | 낮음 |
| 2. Grammar 전환 | 상 | 하 | X | X | O | 중 (강제 시) |
| 3. 조합 (1+2) | 상 | 중 | O | O | O | 낮음 |
| 4. 프롬프트 | 하 | 하 | X | X | O | 없음 |
| 5. repetition_penalty | 중하 | 하 | O | △ | △ | 중 |
| 6. EOS 매핑 | 중 | 상 | O | O | O | 상 |

### 3.2 권장 구현 순서

**Phase 1 (즉시 적용, Kotlin만 변경):**

1. **기법 4: 프롬프트 강화** -- 비용 없이 효과 확인
2. **기법 2: Grammar 동적 전환** -- 가장 확실한 안전장치

```kotlin
// PlanExecuteLoop.kt 변경만으로 구현 가능
val grammar = if (toolCallCount >= FORCE_STEP_DONE_AFTER) {
    STEP_DONE_ONLY_GRAMMAR
} else {
    ACTION_GRAMMAR
}
```

**Phase 2 (C++ 변경 포함):**

3. **기법 1: logit_bias** -- Phase 1으로 부족할 경우
4. **기법 5: repetition_penalty 연결** -- 이미 Kotlin에 파라미터 존재, JNI 연결만 필요

**Phase 3 (고급 최적화):**

5. **기법 3: logit_bias + Grammar 전환 조합** -- 최적의 품질/안정성 균형

### 3.3 최종 권장안

**즉시 적용할 것: 기법 2 (Grammar 동적 전환)**

이유:
- C++/JNI 변경 불필요, PlanExecuteLoop.kt만 수정
- step_done 생성을 100% 보장
- FORCE_STEP_DONE_AFTER 값 조정으로 유연하게 튜닝 가능
- 기존 MAX_STEP_ATTEMPTS 안전장치와 자연스럽게 통합

**함께 적용할 것: 기법 4 (프롬프트 강화)**

이유:
- Grammar 강제 전환 전에 모델이 자발적으로 step_done을 선택하도록 유도
- 강제 전환 빈도를 줄여 출력 품질 유지

---

## 4. 향후 과제

### 4.1 Phase 2 구현 시 고려사항

- logit_bias 토큰 ID를 런타임에 동적으로 확인하는 유틸리티 함수 필요
- JNI 인터페이스에 logit_bias 배열 전달 메커니즘 추가
- `repetitionPenalty` 파라미터가 이미 Kotlin에 존재하나 JNI에서 미사용 -- 연결 필요

### 4.2 테스트 계획

1. **단위 테스트**: STEP_DONE_ONLY_GRAMMAR으로 생성 시 항상 step_done 형식 출력 확인
2. **통합 테스트**: toolCallCount 기반 Grammar 전환 로직 검증
3. **엔드투엔드 테스트**: 실제 에이전트 루프에서 무한 tool_call 반복이 해소되는지 확인
4. **품질 테스트**: 강제 step_done의 요약 품질이 적절한지 확인

### 4.3 모니터링 지표

- 스텝 당 평균 도구 호출 횟수
- Grammar 강제 전환 발생 빈도
- 강제 전환 후 생성된 요약의 품질 (수동 검토)

---

## 참고 자료

- llama.cpp `llama_sampler_init_logit_bias()`: `llama-cpp-src/llama-sampler.cpp:3572`
- llama.cpp `llama_sampler_init_grammar()`: `llama-cpp-src/llama-sampler.cpp`
- llama.cpp `llama_sampler_init_penalties()`: `llama-cpp-src/llama-sampler.cpp`
- 현재 sampler chain: `npu-engine/src/main/cpp/llm_engine.cpp:155-165`
- 현재 JNI: `npu-engine/src/main/cpp/llm_jni.cpp:180-201`
- ACTION_GRAMMAR 정의: `app/.../agent/PlanExecuteLoop.kt:464-485`
- Qwen3 토큰 정보: `<|im_end|>` = token id 151645 (eot token)
