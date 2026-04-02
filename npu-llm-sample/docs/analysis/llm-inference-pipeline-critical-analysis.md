# NPU Agent LLM 추론 파이프라인 심층 분석

> **분석 대상**: npu-llm-sample 프로젝트의 전체 LLM 추론 경로
> **분석 일자**: 2026-04-01
> **분석 범위**: AgenticLoop.kt → LlmEngine.kt → NpuLlmEngine.kt → llm_jni.cpp → llm_engine.cpp

---

## 1. 프롬프트 -> 토큰 -> 추론 -> 파싱 전체 흐름 분석

### 1.1 전체 데이터 흐름도

```
사용자 메시지 "파일 목록 보여줘"
    │
    ▼
AgenticLoop.run()
    │
    ├── buildSystemPrompt()
    │     ├── CoreMemory.toPromptBlock()    ← 정체성 + 유저 프로필 + 할 일
    │     └── ToolRouter.getToolDefinitions() ← 도구 정의 (<tools>...</tools>)
    │
    ├── MemoryManager.buildContextBlock()    ← 하트비트 요약 + 최근 활동
    │
    ├── buildPrompt()                        ← ChatML 조립
    │     └── <|im_start|>system\n{system}\n<|im_end|>
    │         <|im_start|>user\n{user}\n<|im_end|>
    │         <|im_start|>assistant           ← 여기서부터 모델이 생성
    │
    ▼
LlmEngine.generate(fullPrompt, config)
    │
    ▼
NpuLlmEngine.generate(prompt, maxTokens)
    │                                        ⚠️ temperature, topK, topP 무시됨!
    ▼
nativeGenerate(enginePtr, prompt, maxTokens, topK, topP, temperature, seed)
    │                                        ⚠️ 여기서 사용되는 topK/topP/temperature는
    │                                           NpuLlmConfig의 값 (init 시점 고정)
    ▼
llm_engine.cpp :: LlmEngine::generate()
    ├── llama_tokenize()                     ← 프롬프트 → 토큰 변환
    ├── for(batch) llama_decode()            ← Prefill (배치 분할)
    ├── for(max_tokens) {
    │     llama_sampler_sample()             ← 토큰 샘플링
    │     llama_token_to_piece()             ← 토큰 → 텍스트 변환
    │     llama_decode(one_token)            ← Decode (1토큰씩)
    │   }
    ▼
결과 문자열 반환
    │
    ▼
ToolCallParser.parse(llmOutput)
    ├── NO_ACTION 체크
    ├── <tool_call>{JSON}</tool_call> 매칭
    │     └── JSON 파싱 → ToolCall(name, arguments)
    └── 매칭 실패 → 순수 텍스트 응답
```

### 1.2 각 단계에서의 데이터 손실 및 잠재적 장애점

#### 단계 1: buildPrompt() - ChatML 조립

**문제**: 프롬프트 길이 제어가 전혀 없다.

```kotlin
// AgenticLoop.kt:60
val fullPrompt = buildPrompt(systemPrompt, conversationHistory)
```

`buildPrompt()`는 systemPrompt와 전체 conversationHistory를 아무런 길이 체크 없이 연결한다. n_ctx=4096 토큰 환경에서 프롬프트가 3500 토큰을 초과하면, maxTokens=1024를 위한 공간이 없어 생성이 사실상 불가능해진다. 그런데 **이 상황을 감지하는 코드가 어디에도 없다.**

#### 단계 2: LlmEngine.generate() - GenerateConfig 전달 실패

**치명적 결함 발견**: GenerateConfig의 sampling 파라미터가 실제 생성에 전달되지 않는다.

```kotlin
// LlmEngine.kt:51
val result = engine.generate(prompt, config.maxTokens)
```

LlmEngine은 `config.maxTokens`만 NpuLlmEngine에 전달한다. `config.temperature`, `config.topK`, `config.topP`는 **완전히 무시된다.**

```kotlin
// NpuLlmEngine.kt:118-119
val cfg = config ?: error("Config not set")
val tokens = if (maxTokens > 0) maxTokens else cfg.maxTokens
```

NpuLlmEngine.generate()는 init 시점에 설정된 `NpuLlmConfig`의 sampling 파라미터를 사용한다. 즉:

| GenerateConfig 필드 | CHAT 프리셋 | TOOL_CALLING 프리셋 | 실제 사용 값 |
|---------------------|------------|-------------------|-------------|
| maxTokens | 1024 | 512 | **전달됨** (유일하게 동작) |
| temperature | 0.8 | 0.1 | **무시됨** (NpuLlmConfig.temperature 사용) |
| topK | 40 | 10 | **무시됨** (NpuLlmConfig.topK 사용) |
| topP | 0.9 | 0.9 | **무시됨** (NpuLlmConfig.topP 사용) |
| seed | 42 | 42 | **무시됨** (NpuLlmConfig.seed 사용) |

**결과**: AgenticLoop이 `chatConfig`와 `toolConfig`를 구분해서 전달하는 설계가 완전히 무의미하다. 도구 호출 시 temperature=0.1로 정밀한 출력을 기대하지만, 실제로는 NpuLlmConfig의 기본값 0.8이 적용된다. 이는 도구 호출의 JSON 출력 정확도를 심각하게 저하시킨다.

**수정 방향**: NpuLlmEngine.generate()가 이미 JNI 레벨에서 topK, topP, temperature, seed를 파라미터로 받도록 설계되어 있다:

```kotlin
// NpuLlmEngine.kt:33-35
private external fun nativeGenerate(
    enginePtr: Long, prompt: String, maxTokens: Int,
    topK: Int, topP: Float, temperature: Float, seed: Int
): String
```

하지만 Kotlin 레벨의 generate() 함수가 이 파라미터들을 노출하지 않는다. LlmEngine.generate()에서 GenerateConfig의 모든 값을 전달하도록 수정해야 한다.

#### 단계 3: nativeGenerate() - KV 캐시 미초기화

```cpp
// llm_engine.cpp:130
generating_.store(true);
```

**문제**: generate()가 호출될 때마다 KV 캐시를 초기화(clear)하는 코드가 없다. 이전 생성의 KV 캐시 상태가 남아있으면, 새 프롬프트의 prefill이 이전 상태 위에 쌓인다. 멀티턴 대화에서 AgenticLoop이 매 턴마다 전체 프롬프트를 재구성하여 generate()를 호출하는데, 이 경우 KV 캐시에는 **이전 턴의 전체 프롬프트 + 현재 턴의 전체 프롬프트**가 누적된다.

이는 두 가지 결과를 초래한다:
1. n_ctx 한도 초과로 인한 prefill 실패 (llama_decode 반환값 != 0)
2. 모델이 이전 프롬프트의 잔여 KV 캐시를 현재 컨텍스트로 오인하여 비정상 출력

**필수 수정**: generate() 시작 시 `llama_kv_self_clear(ctx_)` 호출 추가.

#### 단계 4: ToolCallParser - 취약한 파싱

```kotlin
// ToolCallParser.kt:8
private val TOOL_CALL_REGEX = Regex(
    """<tool_call>\s*(\{.*?\})\s*</tool_call>""",
    RegexOption.DOT_MATCHES_ALL
)
```

**문제 1**: `\{.*?\}` (non-greedy match)는 중첩된 JSON 객체를 올바르게 매칭하지 못한다. `{"name":"ls","arguments":{"path":"/home"}}` 같은 경우, 첫 번째 `}`에서 매칭이 끝나 `{"name":"ls","arguments":{"path":"/home"}` 까지만 캡처된다. 결과적으로 JSON 파싱이 실패한다.

**문제 2**: 3B 모델은 빈번하게 `<tool_call>` 태그 없이 JSON만 출력하거나, 태그를 잘못 닫거나(`</tool_call` 뒤에 `>` 누락), 태그 내에 설명 텍스트를 섞어 넣는다. 이런 경우 모두 파싱이 실패하여 순수 텍스트로 처리된다.

**문제 3**: 첫 번째 매칭만 추출한다. LLM이 여러 도구를 한 번에 호출하려는 경우(parallel tool calling) 두 번째 이후의 도구 호출은 무시된다.

### 1.3 토큰 예산 분석 (n_ctx=4096 기준)

ChatML 포맷의 각 구성 요소가 소비하는 예상 토큰 수:

| 구성 요소 | 내용 | 예상 토큰 수 |
|-----------|------|-------------|
| System prompt - Identity | 정체성 텍스트 (5줄) | ~80 |
| System prompt - User Profile | 유저 프로필 (2줄) | ~30 |
| System prompt - Task Queue | 할 일 목록 (0~5개) | ~50~200 |
| System prompt - Tool Definitions | `<tools>` 블록 (도구 3~5개) | **~300~600** |
| System prompt - Heartbeat mode | 하트비트 지시문 (선택) | ~40 |
| Context - Heartbeat summaries | 최근 3건 | ~60 |
| Context - Recent episodes | 최근 10건 (각 200자 제한) | **~400~800** |
| User message | 사용자 입력 | ~20~100 |
| ChatML 오버헤드 | `<\|im_start\|>`, `<\|im_end\|>` 등 | ~30 |
| **Prefill 합계** | | **~1010~1890** |
| **생성 여유분** | 4096 - prefill | **~2206~3086** |

도구 호출 결과가 conversation history에 누적되면 상황이 급격히 악화된다:

| 턴 | 누적 히스토리 | Prefill 예상 | 생성 여유분 |
|----|-------------|-------------|------------|
| 1턴 | 유저 메시지 1개 | ~1100 | ~3000 |
| 2턴 | + assistant 출력 + tool result | ~1800 | ~2300 |
| 3턴 | + assistant 출력 + tool result | ~2500 | ~1600 |
| 4턴 | + assistant 출력 + tool result | ~3200 | ~900 |
| 5턴 | + assistant 출력 + tool result | **~3900** | **~200** |

**결론**: MAX_TURNS=5를 도달하기 전에 컨텍스트 윈도우가 고갈될 가능성이 매우 높다. 특히 도구 결과가 긴 경우(예: `ls` 명령의 출력이 수백 줄) 2~3턴 만에 한계에 도달한다. **컨텍스트 윈도우 관리 전략이 전혀 없다는 것이 가장 큰 구조적 결함이다.**

---

## 2. ChatML 적용 검증

### 2.1 buildPrompt() 구현 분석

```kotlin
// AgenticLoop.kt:156-189
private fun buildPrompt(...): String = buildString {
    appendLine("<|im_start|>system")
    appendLine(systemPrompt)
    appendLine("<|im_end|>")
    // ... history forEach ...
    append("<|im_start|>assistant")  // 마지막: 모델 생성 시작점
}
```

**Qwen 2.5 공식 ChatML 포맷과의 비교:**

```
# Qwen 2.5 공식
<|im_start|>system
You are Qwen...<|im_end|>
<|im_start|>user
Hello<|im_end|>
<|im_start|>assistant

# 우리 구현
<|im_start|>system\n
{systemPrompt}\n
<|im_end|>\n
<|im_start|>user\n
{content}\n
<|im_end|>\n
<|im_start|>assistant
```

**문제 1: 줄바꿈(\n) 처리의 불일치**

`appendLine()` 사용으로 각 ChatML 태그 뒤에 `\n`이 추가된다. 즉 `<|im_end|>\n`이 된다. 공식 포맷에서 `<|im_end|>` 뒤에는 줄바꿈이 올 수 있지만, `<|im_start|>` 바로 뒤에도 줄바꿈이 추가되어 `<|im_start|>\nsystem\n` 형태가 된다. 

실제로 `appendLine("<|im_start|>system")`은 `<|im_start|>system\n`을 생성하고, 이는 Qwen 2.5의 ChatML에서는 문법적으로 유효하다. 그러나 마지막 줄의 `append("<|im_start|>assistant")`는 `appendLine` 대신 `append`를 사용하여 `\n`을 붙이지 않는데, 이것은 올바른 처리이다 — 모델이 `\n` 이후부터 생성을 시작해야 하기 때문이다.

하지만 여기서 더 심각한 문제가 있다:

**문제 2: Special Token이 일반 텍스트로 처리될 가능성**

llama.cpp의 `llama_tokenize()` 호출을 보자:

```cpp
// llm_engine.cpp:140-141
int n = llama_tokenize(vocab, prompt.c_str(), (int)prompt.size(),
                       tokens.data(), (int)tokens.size(), true, true);
```

마지막 두 인자는 `add_special=true`, `parse_special=true`이다. `parse_special=true`는 프롬프트 텍스트 안의 `<|im_start|>`, `<|im_end|>` 같은 특수 토큰 문자열을 **실제 special token ID로 변환**하라는 의미이다.

이것이 **올바르게 설정되어 있다**. 만약 `parse_special=false`였다면, `<|im_start|>`가 `<`, `|`, `im`, `_`, `start`, `|`, `>` 같은 일반 토큰들로 분해되어 ChatML 포맷이 완전히 깨졌을 것이다.

**문제 3: tool role의 비표준 처리**

```kotlin
// AgenticLoop.kt:178-183
"tool" -> {
    appendLine("<|im_start|>user")
    appendLine("<tool_response>")
    appendLine(content)
    appendLine("</tool_response>")
    appendLine("<|im_end|>")
}
```

도구 결과를 `<|im_start|>user` role 안에 `<tool_response>` 태그로 감싸고 있다. Qwen 2.5는 공식적으로 `<|im_start|>tool` role을 지원하지 않으므로, user role로 대체하는 것은 합리적인 선택이다. 그러나 모델이 이 패턴을 "사용자가 도구 결과를 보내주는 것"으로 올바르게 이해할지는 **파인튜닝 데이터에 따라 다르다**. 기본 Qwen 2.5 3B는 이런 패턴을 명시적으로 학습하지 않았을 가능성이 높다.

### 2.2 도구 정의 포맷 검증

```kotlin
// ToolRouter.kt:14-26
appendLine("You are provided with function signatures within <tools></tools> XML tags:")
appendLine("<tools>")
for (tool in tools) {
    appendLine("""{"type": "function", "function": {"name": "${tool.name}", ...}}""")
}
appendLine("</tools>")
```

이 포맷은 Qwen 2.5의 공식 function calling 포맷과 **일치한다**. Qwen 2.5는 `<tools>` XML 태그 안에 JSON function 정의를 넣는 방식을 사용하며, 도구 호출 결과도 `<tool_call>` 태그로 감싸는 패턴이다. 이 부분은 최근 커밋 `2e114e5`에서 올바르게 수정된 것으로 보인다.

---

## 3. Generate 파라미터 분석

### 3.1 프리셋 정의

```kotlin
// GenerateConfig.kt
val TOOL_CALLING = GenerateConfig(
    maxTokens = 512, temperature = 0.1f, topK = 10, topP = 0.9f, seed = 42
)
val CHAT = GenerateConfig(
    maxTokens = 1024, temperature = 0.8f, topK = 40, topP = 0.9f, seed = 42
)
```

**프리셋 설계 자체의 분석:**

| 파라미터 | CHAT | TOOL_CALLING | 평가 |
|---------|------|-------------|------|
| maxTokens | 1024 | 512 | CHAT: 적절. TOOL_CALLING: `<tool_call>{"name":"...","arguments":{...}}</tool_call>` 구조에 512는 충분 |
| temperature | 0.8 | 0.1 | CHAT: 약간 높음 (3B 모델은 0.6-0.7 권장). TOOL_CALLING: 0.1은 적절 |
| topK | 40 | 10 | TOOL_CALLING의 10은 구조화 출력에 적절 |
| topP | 0.9 | 0.9 | TOOL_CALLING에서 0.8이 더 좋을 수 있음 |
| seed | 42 | 42 | 고정 seed는 디버깅에 좋지만 다양성을 제한함 |

**문제는 프리셋 설계가 아니라, 앞서 분석한 대로 이 값들이 실제 추론에 전달되지 않는다는 것이다.**

### 3.2 프리셋 전환 로직의 결함

```kotlin
// AgenticLoop.kt:63
val config = if (turns == 1 && !isHeartbeat) chatConfig else toolConfig
```

이 로직의 의미: "첫 번째 턴에서만 CHAT 프리셋, 이후 모든 턴은 TOOL_CALLING 프리셋."

**문제 1**: 이 가정이 틀렸다. 첫 번째 턴에서도 도구를 호출할 수 있고 (사용자가 "파일 목록 보여줘"라고 했을 때), 마지막 턴에서 사용자에게 자연어 응답을 해야 할 수도 있다. 턴 번호가 아니라 **현재 컨텍스트의 의도**에 따라 전환해야 한다.

**문제 2**: 하트비트 모드에서는 `turns == 1`이어도 toolConfig를 사용한다. 하트비트는 "할 일 점검 → 필요시 도구 호출"이므로 이 선택은 합리적이다. 하지만 이 역시 실제 추론에 반영되지 않으므로 무의미하다.

### 3.3 NpuLlmConfig의 실제 사용 파라미터

LlmEngine.loadModel()에서 NpuLlmConfig를 생성할 때, ModelConfig의 값을 사용한다:

```kotlin
// LlmEngine.kt:27-35
val npuConfig = NpuLlmConfig(
    modelPath = modelPath,
    contextSize = config.nCtx,     // ModelConfig.nCtx (기본 4096)
    batchSize = config.nBatch,     // ModelConfig.nBatch (기본 512)
    nThreads = config.nThreads,    // ModelConfig.nThreads (기본 4)
    nGpuLayers = config.nGpuLayers,// ModelConfig.nGpuLayers (기본 99)
    flashAttention = config.flashAttn,
    kvCacheType = config.kvCacheType
)
```

NpuLlmConfig의 sampling 기본값: `temperature=0.8, topK=40, topP=0.9, seed=42`.
이것이 모든 생성에서 실제로 사용되는 값이다. **TOOL_CALLING 프리셋의 temperature=0.1은 절대 적용되지 않는다.**

---

## 4. 배치 분할 검증

### 4.1 현재 구현

```cpp
// llm_engine.cpp:107-109
uint32_t batch = config.batch_size > 0
    ? static_cast<uint32_t>(config.batch_size)
    : (n_ctx <= 512 ? 256u : 512u);
cp.n_batch  = batch;
cp.n_ubatch = batch;
```

```cpp
// llm_engine.cpp:160-167
int batch_size = llama_n_batch(ctx_);
for (size_t i = 0; i < (size_t)n; i += batch_size) {
    int chunk = std::min(batch_size, (int)((size_t)n - i));
    if (llama_decode(ctx_, llama_batch_get_one(tokens.data() + i, chunk)) != 0) {
        // 오류 처리
        prefill_ok = false;
        break;
    }
}
```

### 4.2 배치 분할의 정확성 분석

**llama_batch_get_one() + 순차적 llama_decode()의 동작:**

llama.cpp에서 `llama_batch_get_one(tokens + offset, chunk_size)`는 연속된 토큰 청크를 하나의 배치로 만든다. 순차적으로 호출하면 KV 캐시에 이전 청크의 상태가 자동으로 누적된다. 이 패턴은 llama.cpp의 표준적인 chunked prefill 방식이므로 **구현 자체는 올바르다.**

**그러나 주의할 점:**

1. `n_batch = n_ubatch = 512`로 설정되어 있다. llama.cpp에서 `n_ubatch`는 "미크로 배치" 크기로, llama_decode() 내부에서 실제 연산 단위이다. `n_batch >= n_ubatch`이어야 하며, 같게 설정한 것은 문제가 없다.

2. 프롬프트가 512 토큰 이하면 1회 decode, 513~1024면 2회, 1025~1536이면 3회 호출된다. 각 llama_decode() 호출은 **블로킹**이므로, 3회 호출 시 총 prefill 시간이 단순히 3배가 된다.

### 4.3 NPU에서의 Chunked Prefill 성능 영향

Hexagon V79 NPU에서의 배치 처리 특성:

- 벤치마크 결과에 따르면 Qwen 2.5 3B의 prefill 속도는 **37.9 tok/s**
- 이 수치는 n_batch=512 기준으로 측정된 것
- 배치 크기를 줄이면(예: 256) NPU 활용도가 떨어져 throughput이 감소
- 배치 크기를 늘리면 메모리 사용량이 증가

**NPU 고유 문제:** ggml-hexagon 백엔드는 각 llama_decode() 호출마다 HTP(Hexagon Tensor Processor) 세션에 작업을 제출한다. 배치 분할로 인해 3회 decode가 발생하면 HTP에 3번의 작업 제출이 발생하며, 각 제출에는 FastRPC 오버헤드가 있다. 이는 CPU/GPU 백엔드에서는 무시할 수 있지만, NPU에서는 수 밀리초의 추가 레이턴시가 발생할 수 있다.

### 4.4 autoContextSize의 위험성

```cpp
// llm_engine.cpp:45-52
static int autoContextSize(const std::string& path) {
    struct stat st;
    if (stat(path.c_str(), &st) != 0) return 2048;
    int64_t mb = st.st_size / (1024 * 1024);
    if (mb >= 3000) return 512;
    if (mb >= 1500) return 1024;
    return 2048;
}
```

ModelConfig의 기본값은 `nCtx=4096`이지만, NpuLlmConfig에서 `contextSize=0`으로 설정되면 이 auto 함수가 작동한다. Qwen 2.5 3B Q4_K_M은 약 1820MB이므로 `n_ctx=1024`가 설정된다.

**치명적 모순**: AgenticLoop은 n_ctx=4096을 가정하고 프롬프트를 구성하지만, 실제 엔진이 n_ctx=1024로 동작하면 대부분의 프롬프트가 잘리거나 decode가 실패한다. 물론 ModelConfig에서 `nCtx=4096`을 명시적으로 전달하면 auto 함수는 무시되지만, 이 의존성이 문서화되어 있지 않다.

---

## 5. 3B 모델의 한계 분석

### 5.1 Qwen 2.5 3B의 Tool Calling 성능

serena 메모리에 기록된 데이터에 따르면:

- **BFCL 벤치마크**: 80.5% (Non-Live 92.5%, Live 73.0%)
- 이는 "20%의 도구 호출이 실패한다"는 의미
- Live 환경(실제 API 호출)에서는 **27%가 실패**

### 5.2 3B 모델의 공통 실패 모드

| 실패 유형 | 빈도 | 예시 | 현재 처리 |
|-----------|------|------|----------|
| **할루시네이션된 도구 이름** | 높음 | `execute_command` 대신 `run_shell` 생성 | ToolRouter에서 "알 수 없는 도구" 에러 → 루프 종료 |
| **잘못된 JSON** | 높음 | 닫히지 않은 중괄호, 따옴표 누락 | JSONObject 파싱 실패 → 텍스트로 처리 |
| **누락된 arguments** | 중간 | required 파라미터 빠짐 | Tool.execute()에서 처리해야 함 (구현에 따라 다름) |
| **태그 누락/오류** | 중간 | `<tool_call>` 없이 JSON만 출력 | 파싱 실패 → 텍스트로 처리 |
| **텍스트와 도구 호출 혼합** | 높음 | "파일 목록을 확인하겠습니다. <tool_call>..." | 정규식이 매칭은 하지만, textResponse가 null이 됨 |
| **다중 도구 호출** | 낮음 | 두 개의 <tool_call> 블록 생성 | 첫 번째만 파싱, 나머지 무시 |

### 5.3 ToolCallParser의 실패 복구 능력 평가

현재 에러 복구 메커니즘:

```kotlin
// AgenticLoop.kt:108-118
} else {
    // Parse error
    consecutiveParseErrors++
    if (consecutiveParseErrors >= 2) {
        finalResponse = llmOutput  // 포기하고 raw 출력 반환
        break
    }
    val feedback = ToolCallParser.buildParseErrorFeedback(llmOutput, "도구 호출 형식 오류")
    conversationHistory.add("system" to feedback)
}
```

**평가:**

1. **피드백 메시지가 너무 일반적이다**: "올바른 형식: `<tool_call>{"name":"도구이름","arguments":{...}}</tool_call>`"만 안내한다. 3B 모델에게는 **구체적인 오류 지점**을 알려줘야 한다. 예: "JSON에 닫는 중괄호가 없습니다", "도구 이름 'run_shell'은 존재하지 않습니다. 사용 가능한 도구: execute_command, read_file, write_file"

2. **연속 2회 실패로 포기하는 것은 너무 빠르다**: 3B 모델의 실패율 20~27%를 감안하면, 3~4회 재시도가 적절하다. 단, 재시도마다 프롬프트가 길어지므로 토큰 예산과의 균형이 필요하다.

3. **구조적 복구 시도가 없다**: JSON 파싱이 실패했을 때, regex로 도구 이름만 추출하거나, 불완전한 JSON을 보정(예: 닫는 `}` 추가)하는 시도가 없다.

### 5.4 MAX_TOOL_CALLS=10의 현실성

**결론: 3B 모델에서 MAX_TOOL_CALLS=10은 비현실적이다.**

- 각 도구 호출은 1턴을 소비한다 (현재 구현에서 1턴 = 1도구)
- MAX_TURNS=5이므로 실제로 최대 5회 도구 호출이 가능하다 (MAX_TOOL_CALLS=10에 먼저 도달 불가)
- 5턴에 도달하기 전에 컨텍스트 윈도우가 고갈될 가능성이 높다
- 3B 모델이 5회 연속 올바른 도구 호출을 할 확률: 0.8^5 = **32.8%** (BFCL 기준)
- 현실적 성공 시나리오: 1~2회 도구 호출 후 텍스트 응답

**권장**: MAX_TURNS=3, MAX_TOOL_CALLS=3으로 축소하고, 도구 호출 실패 시 빠르게 텍스트 응답으로 폴백하는 전략이 더 적합하다.

---

## 6. 성능 병목 분석

### 6.1 벤치마크 데이터 기반 레이턴시 계산

Galaxy S25 Ultra, Qwen 2.5 3B, NPU 전용 모드:
- Prefill: **37.9 tok/s**
- Generation: **9.3 tok/s**
- 모델 로딩: 1757ms (1회만)

### 6.2 턴별 레이턴시 시뮬레이션

**시나리오: 사용자가 "현재 디렉토리 파일 목록 보여줘"라고 입력**

| 단계 | 토큰 수 | 속도 | 소요 시간 |
|------|---------|------|----------|
| **턴 1: Prefill** | ~1100 토큰 | 37.9 tok/s | **29.0초** |
| **턴 1: Generation** | ~80 토큰 (도구 호출 JSON) | 9.3 tok/s | **8.6초** |
| **도구 실행** | ls 명령 | - | ~0.1초 |
| **턴 2: Prefill** | ~1600 토큰 (누적) | 37.9 tok/s | **42.2초** |
| **턴 2: Generation** | ~100 토큰 (텍스트 응답) | 9.3 tok/s | **10.8초** |
| **총 소요 시간** | | | **~90.7초** |

**이것은 단순한 "파일 목록 보기" 요청에 대한 응답 시간이다.**

### 6.3 KV 캐시 미초기화 시 추가 오버헤드

앞서 분석한 대로 KV 캐시가 초기화되지 않으면, 턴 2의 prefill은 턴 1의 KV 캐시 위에 추가된다. 이 경우:
- 턴 2의 실제 KV 캐시 크기: ~1100 (턴 1) + ~1600 (턴 2) = **~2700 토큰**
- n_ctx=4096을 초과하지는 않지만, 모델이 턴 1의 잔여 KV 상태를 참조하여 비정상적인 출력을 생성할 수 있다

### 6.4 120초 타임아웃과의 관계

```kotlin
const val TOTAL_TIMEOUT_MS = 120_000L  // 2분
```

위 시뮬레이션에서 2턴(1회 도구 호출 + 최종 응답)에 ~91초가 소요된다. 3턴이 필요한 복잡한 요청은 120초 타임아웃에 **거의 확실히** 걸린다.

### 6.5 자동 컨텍스트 크기 축소의 "속도 개선" 함정

autoContextSize()가 Qwen 2.5 3B (1820MB)에 대해 n_ctx=1024를 반환하면:
- KV 캐시 메모리가 75% 감소
- prefill 토큰 수가 제한되어 prefill 시간이 단축
- **그러나** 에이전트 루프의 멀티턴 대화가 불가능해짐 (1024 토큰으로는 시스템 프롬프트 + 도구 정의만으로 가득 참)

이는 "빠르지만 무능한" 에이전트를 만드는 결과를 낳는다.

---

## 7. 스트리밍 미지원 문제

### 7.1 현재 구현의 블로킹 특성

```kotlin
// NpuLlmEngine.kt:114-125
suspend fun generate(prompt: String, maxTokens: Int = 0): String =
    withContext(Dispatchers.IO) {
        // ...
        val result = nativeGenerate(...)
        result.replace('\u0000', ' ')
    }
```

`nativeGenerate()`는 **동기 함수**로, 모든 토큰 생성이 완료된 후에야 전체 결과 문자열을 반환한다. UI 스레드와 분리되어 있지만(Dispatchers.IO), AgenticLoop은 이 결과를 기다린 후에야 다음 단계로 진행한다.

### 7.2 C++ 레벨의 스트리밍 인프라 (미사용)

흥미롭게도, C++ 엔진에는 **이미 스트리밍 콜백 인프라가 존재한다**:

```cpp
// llm_engine.h:43
std::string generate(const std::string& prompt, int max_tokens,
                     int top_k, float top_p, float temperature, int seed,
                     std::function<bool(const std::string&)> token_callback = nullptr);
```

```cpp
// llm_engine.cpp:188-191
if (nc > 0) {
    std::string piece(buf, nc);
    result += piece;
    if (cb && !cb(piece)) break;  // 콜백이 false 반환하면 생성 중단
}
```

`token_callback`은 각 토큰이 생성될 때마다 호출되며, `false`를 반환하면 조기 중단할 수 있다. **이 기능이 JNI 레이어에서 완전히 무시되고 있다.**

```cpp
// llm_jni.cpp:182-183
result = engine->generate(p, (int)maxTokens, (int)topK, topP,
                          temperature, (int)seed);
// token_callback 파라미터 전달 안 함 → nullptr (기본값)
```

### 7.3 스트리밍 미지원의 UX 영향

앞서 계산한 레이턴시를 기반으로:

| 이벤트 | 시간 | 사용자 경험 |
|--------|------|-----------|
| 사용자 메시지 전송 | 0초 | |
| Prefill 시작 | 0.1초 | **화면 변화 없음** |
| Prefill 완료 | ~29초 | **여전히 변화 없음** — "앱이 멈춘 건가?" |
| 첫 번째 토큰 생성 | ~29.1초 | **여전히 변화 없음** |
| 마지막 토큰 생성 | ~38초 | |
| generate() 반환 | ~38초 | **비로소 전체 응답이 한꺼번에 표시** |
| 도구 실행 + 2턴 | ~91초 | **한참 후에야 최종 응답** |

**비교**: Claude Code, ChatGPT, Gemini 등 모든 주류 AI 앱은 스트리밍을 통해 첫 토큰이 생성되는 즉시 화면에 표시한다. 사용자는 "모델이 응답을 생성 중"이라는 시각적 피드백을 0.5~2초 내에 받는다.

우리 앱에서 사용자는 **29초 동안 아무런 피드백 없이** 기다려야 한다. 이는 모바일 앱의 UX 관점에서 치명적이다.

### 7.4 스트리밍 구현 시 고려사항

스트리밍을 구현하려면:

1. **JNI 레이어**: nativeGenerate에 Java callback을 전달하는 새로운 JNI 함수 필요
   ```cpp
   // 필요한 새 JNI 시그니처
   JNIEXPORT void JNICALL nativeGenerateStream(
       JNIEnv* env, jobject thiz, jlong ptr, jstring prompt,
       jint maxTokens, ..., jobject callback);
   ```

2. **Kotlin 레이어**: Flow 기반 API
   ```kotlin
   fun generateStream(prompt: String, config: GenerateConfig): Flow<String>
   ```

3. **AgenticLoop**: 스트리밍 중에도 `<tool_call>` 태그를 실시간 감지하여 도구 호출을 시작할 수 있어야 한다. 이는 ToolCallParser의 점진적 파싱(incremental parsing) 지원이 필요하다.

4. **NPU 특이사항**: HTP 세션에서의 token-by-token callback이 FastRPC 오버헤드를 유발할 수 있다. 토큰 단위가 아닌 청크 단위(예: 5~10 토큰)로 콜백하는 것이 효율적일 수 있다.

---

## 8. 종합 결함 요약 및 우선순위

### 치명적 (기능이 의도대로 동작하지 않음)

| # | 결함 | 영향 | 파일 |
|---|------|------|------|
| **C1** | GenerateConfig의 temperature/topK/topP가 실제 추론에 전달되지 않음 | 도구 호출 시 temperature=0.8로 동작하여 JSON 정확도 심각 저하 | `LlmEngine.kt:51`, `NpuLlmEngine.kt:114-125` |
| **C2** | generate() 호출 간 KV 캐시 미초기화 | 멀티턴 대화에서 KV 캐시 누적으로 인한 비정상 출력 또는 decode 실패 | `llm_engine.cpp:124-205` |
| **C3** | 프롬프트 길이 제어 부재 | 3턴 이후 컨텍스트 윈도우 초과로 인한 prefill 실패 | `AgenticLoop.kt:60` |

### 심각 (UX 또는 안정성에 큰 영향)

| # | 결함 | 영향 | 파일 |
|---|------|------|------|
| **S1** | 스트리밍 미지원 | 29~91초 무응답 대기 | `NpuLlmEngine.kt`, `llm_jni.cpp` |
| **S2** | ToolCallParser의 중첩 JSON 미처리 | arguments에 객체가 포함되면 파싱 실패 | `ToolCallParser.kt:8` |
| **S3** | 파싱 실패 시 복구 전략 부재 | 20~27% 실패율에 대한 대응 없음 | `ToolCallParser.kt`, `AgenticLoop.kt` |

### 개선 필요 (성능 또는 설계)

| # | 결함 | 영향 | 파일 |
|---|------|------|------|
| **I1** | MAX_TOOL_CALLS=10, MAX_TURNS=5가 비현실적 | 실제로 도달 불가능하며, 도달하면 타임아웃 | `AgenticLoop.kt:18-19` |
| **I2** | autoContextSize와 ModelConfig.nCtx의 충돌 가능성 | 의도치 않은 컨텍스트 크기 설정 | `llm_engine.cpp:45-52` |
| **I3** | 도구 결과 길이 제한 없음 | `ls /` 같은 명령의 결과가 수백 줄이면 컨텍스트 즉시 고갈 | `AgenticLoop.kt:105` |
| **I4** | 고정 seed=42 | 동일 입력에 동일 출력으로 에러 복구 재시도 무의미 | `GenerateConfig.kt` |

---

## 9. 이상적인 온디바이스 에이전트 추론 파이프라인과의 비교

### 9.1 현재 구현 vs 이상적 구현

| 영역 | 현재 | 이상적 | 격차 |
|------|------|--------|------|
| **프롬프트 관리** | 무제한 누적 | 슬라이딩 윈도우 + 요약 기반 compaction | 심각 |
| **Sampling 제어** | 고정 (init 시점) | 턴별 동적 전환 (도구: 0.1, 대화: 0.7) | 치명적 |
| **KV 캐시** | 미관리 | 턴 시작 시 clear + 시스템 프롬프트 캐싱 | 치명적 |
| **스트리밍** | 없음 | Flow 기반 실시간 토큰 스트리밍 | 심각 |
| **파싱 복구** | 2회 재시도 후 포기 | 점진적 파싱 + 부분 JSON 보정 + constrained decoding | 중간 |
| **토큰 예산** | 추적 없음 | 토큰 카운터 + 자동 히스토리 truncation | 심각 |
| **도구 결과** | 전체 포함 | 길이 제한 + 요약 | 중간 |
| **에러 피드백** | 일반적 | 구체적 오류 지점 + 사용 가능 도구 목록 | 낮음 |

### 9.2 즉시 수정해야 할 3가지

1. **GenerateConfig 전달 경로 수정**: NpuLlmEngine.generate()에 temperature, topK, topP, seed를 파라미터로 전달. JNI 시그니처는 이미 지원하고 있으므로 Kotlin 레이어만 수정하면 된다.

2. **KV 캐시 초기화 추가**: llm_engine.cpp의 generate() 시작 부분에 `llama_kv_self_clear(ctx_)` 한 줄 추가.

3. **프롬프트 토큰 예산 관리**: buildPrompt() 전에 llama_tokenize()로 토큰 수를 추정하고, 예산 초과 시 가장 오래된 히스토리부터 제거.

이 3가지만 수정해도 에이전트의 기본 동작 정확성이 크게 개선될 것이다.
