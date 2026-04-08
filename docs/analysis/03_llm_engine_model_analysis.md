# LLM 엔진 및 Qwen 모델 통합 심층 분석

> 분석 일자: 2026-04-07  
> 분석 대상: `npu-llm-sample/app-agent/engine/`, `npu-llm-engine/`, `AgenticLoop.kt`  
> 분석 목적: LLM 엔진과 Qwen 모델의 통합 구조 분석 및 에이전트 연동 제약 도출

---

## 목차

1. [LLM 엔진 아키텍처](#1-llm-엔진-아키텍처)
2. [Qwen 모델 특성과 제약](#2-qwen-모델-특성과-제약)
3. [에이전트-엔진 통합 구조](#3-에이전트-엔진-통합-구조)
4. [모델 레지스트리와 다운로드](#4-모델-레지스트리와-다운로드)
5. [성능 관련 이슈](#5-성능-관련-이슈)
6. [리눅스 환경에서의 개선 방향](#6-리눅스-환경에서의-개선-방향)
7. [핵심 제약 요약 및 개선 로드맵](#7-핵심-제약-요약-및-개선-로드맵)

---

## 1. LLM 엔진 아키텍처

### 1.1 4계층 스택 구조

엔진은 Android/Kotlin API에서 Hexagon NPU 하드웨어까지 4계층으로 구성된다.

```
┌─────────────────────────────────────────────────────────┐
│  [Layer 1] app-agent 래퍼                                │
│  LlmEngine.kt (ModelConfig/GenerateConfig 어댑터)        │
├─────────────────────────────────────────────────────────┤
│  [Layer 2] npu-llm-engine 모듈                           │
│  NpuLlmEngine.kt (Kotlin API) + llm_jni.cpp (JNI)      │
├─────────────────────────────────────────────────────────┤
│  [Layer 3] llm_engine.cpp                                │
│  C++ 래퍼: llama_model + llama_context + llama_sampler   │
├─────────────────────────────────────────────────────────┤
│  [Layer 4] llama.cpp + ggml-hexagon                      │
│  GGUF 파싱 → ggml 텐서 연산 → Hexagon HTP 가속          │
└─────────────────────────────────────────────────────────┘
```

### 1.2 모델 로딩 흐름

```
MainViewModel.initializeAgent()
  │
  ├── NpuInitializer.setSessionCount(model.ndev)   // HTP 세션 수 설정 (환경변수)
  ├── SettingsViewModel.buildModelConfig()          // UI 설정 → ModelConfig
  ├── SettingsViewModel.buildGenerateConfig()       // UI 설정 → GenerateConfig
  │
  └── AgentController.initialize(modelPath, modelConfig)
       │
       ├── LlmEngine.loadModel(context, modelPath, config)
       │    │
       │    ├── NpuLlmConfig 생성 (modelPath, contextSize, batchSize, ...)
       │    └── NpuLlmEngine.init(context, config)
       │         │
       │         ├── initializeNpu() (최초 1회: SoC 감지 + HTP 라이브러리 추출)
       │         ├── System.loadLibrary("npullmengine") (JNI 로드)
       │         ├── nativeRelease() (이전 모델 해제, 세션 재사용)
       │         └── nativeInit(cfg.toJson())
       │              │
       │              └── [C++] llama_model_load_from_file() + llama_init_from_model()
       │                   └── ggml-hexagon 백엔드: HTP 세션 생성/재사용
       │
       ├── SandboxManager.createSession()           // PTY 세션 생성
       ├── 11개 Tool 인스턴스화 + ToolRouter 구성
       ├── AgenticLoop 생성
       └── startEventLoop()
```

**핵심 설계 결정**:
- HTP 세션은 프로세스당 싱글톤으로, 모델 교체 시 기존 세션을 재사용한다.
- 이전 모델이 로드된 상태에서 새 모델 로드 시, `nativeRelease()` 후 `nativeInit()`을 순차 호출한다.
- NPU가 지원되지 않으면 `UnsupportedOperationException`을 던진다 (CPU/GPU 폴백 없음).

### 1.3 모델 언로딩 흐름

```
MainViewModel.stopAgent()
  └── AgentController.stop()
       ├── eventLoopJob.cancel()     // 이벤트 루프 취소
       ├── engine.stop()             // C++ stop_flag_ 설정 → 토큰 생성 중단
       └── sandbox.closeSession()    // PTY 세션 종료

MainViewModel.onCleared() (Activity 소멸 시)
  └── AgentController.release()
       ├── stop()
       ├── engine.release()          // nativeRelease() → C++ 리소스 해제
       └── scope.cancel()            // 코루틴 스코프 취소
```

`engine.release()` 호출 시 C++ 측에서 `llama_model_free()` + `llama_free()` + `llama_sampler_free()`로 메모리를 해제한다. 단, HTP 세션 자체는 프로세스 수명과 동일하다.

### 1.4 추론 파이프라인 구조

```
engine.generate(prompt, config, grammar)
  │
  ├── updateSamplingParams(config)              // 런타임 샘플링 파라미터 적용
  │    └── config 객체의 topK/topP/temperature/seed를 엔진에 반영
  │
  └── NpuLlmEngine.generate(prompt, maxTokens, grammar)
       │
       └── [C++] LlmEngine::generate()
            │
            ├── 1. KV 캐시 클리어
            │    llama_memory_clear(ctx_, true)   ★ 매 턴 전체 초기화
            │
            ├── 2. 토큰화
            │    llama_tokenize(vocab, prompt, add_special=true, parse_special=true)
            │    ※ parse_special=true → <|im_start|> 등 특수 토큰 인식
            │
            ├── 3. 샘플러 체인 구성
            │    ├── [GBNF] llama_sampler_init_grammar(grammar)  // 문법 제약
            │    ├── llama_sampler_init_top_k(topK)
            │    ├── llama_sampler_init_top_p(topP)
            │    ├── llama_sampler_init_temp(temperature)
            │    └── llama_sampler_init_dist(seed)
            │
            ├── 4. Prefill (프롬프트 처리)
            │    for (i = 0; i < n; i += batch_size):
            │        llama_decode(ctx_, batch)   // NPU에서 matmul 가속
            │
            └── 5. 토큰 생성 루프
                 for (i = 0; i < maxTokens; i++):
                     tok = llama_sampler_sample()
                     if (is_eog(tok)) break      // EOS/EOG 감지 → 종료
                     result += token_to_piece(tok)
                     llama_decode(ctx_, single_token_batch)
```

### 1.5 NPU/GPU/CPU 런타임 분기

현재 구현에서는 **런타임 분기가 없다**. NPU 전용(NPU-only) 아키텍처다.

```
nGpuLayers = 99 (기본값)
  → 모든 Transformer 레이어를 NPU에 오프로드
  → GPU/CPU 폴백 코드 없음
  → Hexagon 미지원 디바이스 → 앱 초기화 실패 (Exception)
```

빌드 레벨에서의 백엔드 설정:

| 컴파일 플래그 | 역할 |
|-------------|------|
| `LM_GGML_USE_CPU` | CPU 백엔드 (항상 활성) |
| `LM_GGML_USE_CPU_REPACK` | CPU 메모리 재배치 최적화 |
| `LM_GGML_USE_HEXAGON` | Hexagon NPU 백엔드 (항상 활성) |
| `-march=armv8.2-a+dotprod+i8mm` | ARM8.2 SIMD 최적화 |

CPU 백엔드는 Hexagon이 지원하지 않는 연산(Embedding, RMS Norm 등)에 대한 폴백으로 사용되며, 대부분의 compute-heavy 연산(matmul, attention)은 NPU에서 실행된다.

### 1.6 토큰 생성 설정 (GenerateConfig 프리셋)

```kotlin
data class GenerateConfig(
    val maxTokens: Int = 256,
    val temperature: Float = 0.8f,
    val topK: Int = 40,
    val topP: Float = 0.9f,
    val seed: Int = 42
)
```

| 프리셋 | maxTokens | temperature | topK | topP | 용도 |
|-------|-----------|-------------|------|------|------|
| **기본값** | 256 | 0.8 | 40 | 0.9 | 범용 |
| **TOOL_CALLING** | 512 | 0.1 | 10 | 0.9 | 도구 호출 전용 (정확한 JSON) |
| **AGENT** | 1024 | 0.1 | 10 | 0.9 | 에이전틱 루프 (도구 + 텍스트) |
| **CHAT** | 1024 | 0.8 | 40 | 0.9 | 자유 대화 (Settings UI용) |

**에이전틱 루프에서의 사용**:
- `AgenticLoop`은 항상 `GenerateConfig.AGENT` 프리셋을 사용한다.
- `temperature=0.1`로 거의 결정론적(deterministic) 출력을 보장한다.
- `seed=42`가 고정되어 있어 동일 프롬프트에 대해 재현 가능한 출력을 생성한다.
- `maxTokens=1024`로 도구 호출 JSON + 텍스트 응답을 모두 포함할 수 있는 충분한 공간을 확보한다.

**설계 의도**:
- 도구 호출 시 낮은 temperature로 JSON 형식의 정확도를 높인다.
- GBNF 문법 제약과 결합하여 출력 형식을 이중으로 강제한다.

---

## 2. Qwen 모델 특성과 제약

### 2.1 Qwen 모델이 기본 모델인 이유

AgentModelRegistry에서 `Qwen2.5 3B Instruct`가 기본(`defaultModel`)으로 설정된 이유:

| 평가 항목 | Qwen2.5 3B | Phi-4 Mini 3.8B | Yi-1.5 6B |
|----------|-----------|----------------|----------|
| 한국어 품질 | **최우수** | 영어 중심 | 양호 |
| 파일 크기 | 1.8GB (Q4_0) | 2.3GB (Q4_K_M) | 3.5GB (Q4_K_M) |
| HTP 세션 | 1개 (2GB 이내) | 2개 | 2개 |
| 컨텍스트 크기 | 4096 | 4096 | 2048 |
| 타임아웃 | 15분 | 15분 | 30분 |
| 속도/품질 균형 | **최적** | 추론/수학 특화 | 고품질/느림 |

### 2.2 Qwen의 Tool Calling 프롬프트 형식

**현재 구현 (app-agent)**: Qwen 모델의 native tool calling 형식을 사용하지 **않는다**. 대신 커스텀 프롬프트 + GBNF 문법 제약으로 도구 호출을 구현한다.

**Qwen 네이티브 tool calling 형식** (사용되지 않음):

```
<|im_start|>system
You are Qwen, a helpful assistant.

# Tools

You may call one or more functions to assist with the user query.

You are provided with function signatures within <tools></tools> XML tags:
<tools>
{"type": "function", "function": {"name": "get_weather", "parameters": {"type": "object", "properties": {"location": {"type": "string"}}}}}
</tools>

For each function call, return a json object with function name and arguments within <tool_call></tool_call> XML tags:
<tool_call>
{"name": "get_weather", "arguments": {"location": "Beijing"}}
</tool_call><|im_end|>
```

**현재 앱의 커스텀 구현**:

```
<|im_start|>system
{에이전트 정체성 + 사용자 프로필 + 할 일 목록}

## 필수 규칙
모든 응답은 반드시 <tool_call> 형식의 도구 호출로 수행하세요.
사용자에게 말할 때는 notify_user 도구를 사용하세요.

<tools>
{"type": "function", "function": {"name": "shell", "description": "셸 명령 실행", "parameters": {...}}}
{"type": "function", "function": {"name": "notify_user", ...}}
...
</tools>

## 예시
사용자: 홈 디렉토리가 어디야?
어시스턴트:
<tool_call>
{"name": "shell", "arguments": {"command": "pwd"}}
</tool_call>
<|im_end|>
```

**호환성 분석**:
- Qwen2.5 Instruct는 `<tool_call>` XML 태그 기반 tool calling을 사전 학습되어 있다.
- 앱의 커스텀 프롬프트는 Qwen의 네이티브 형식과 **구조적으로 매우 유사**하다 (`<tool_call>` + JSON).
- 따라서 Qwen 모델이 다른 모델 대비 tool calling 정확도가 높다.
- 그러나 Qwen의 `<|action_start|><|plugin|>` 형식 등 고급 기능은 활용하지 않는다.

### 2.3 ChatML과 Special Tokens 처리

Qwen2.5는 ChatML(Chat Markup Language) 형식을 사용한다. 앱의 프롬프트 빌드도 이와 일치한다.

```
<|im_start|>system    ← 시스템 프롬프트 시작
{system prompt}
<|im_end|>            ← 시스템 프롬프트 종료

<|im_start|>user      ← 사용자 메시지
{user message}
<|im_end|>

<|im_start|>assistant  ← 어시스턴트 응답 (모델이 여기서 생성)
```

**Special Token 처리**:

```cpp
// llm_engine.cpp에서의 토큰화 설정
llama_tokenize(vocab, prompt, ...,
    /* add_special */ true,     // BOS 토큰 자동 추가
    /* parse_special */ true    // <|im_start|> 등 특수 토큰 파싱
)
```

`parse_special=true`는 매우 중요하다. 이 설정이 없으면 `<|im_start|>`가 일반 텍스트로 토큰화되어 모델이 ChatML 구조를 인식하지 못한다.

**tool_response 처리**:

```kotlin
// AgenticLoop.kt - 도구 응답은 user 역할로 래핑
"tool" -> {
    appendLine("<|im_start|>user")
    appendLine("<tool_response>")
    appendLine(content)
    appendLine("</tool_response>")
    appendLine("<|im_end|>")
}
```

Qwen은 별도의 `tool` 역할 토큰이 없으므로, 도구 응답을 `user` 역할 안에 `<tool_response>` 태그로 래핑한다. 이 방식은 Qwen의 사전 학습 데이터와 정확히 일치하지 않지만, GBNF 문법 제약 덕분에 실용적으로 작동한다.

### 2.4 Qwen3의 Thinking/Non-Thinking 모드

현재 앱은 **Qwen2.5**를 사용하며 Qwen3를 지원하지 않는다. Qwen3에서의 변화:

| 특성 | Qwen2.5 (현재) | Qwen3 (미지원) |
|------|--------------|--------------|
| Thinking 모드 | 없음 | `<think>...</think>` 태그 |
| Tool Calling | `<tool_call>` | `<tool_call>` (호환) |
| 컨텍스트 윈도우 | 32K (full), 4K (앱 설정) | 32K-128K |
| 양자화 GGUF | 널리 가용 | 가용 |

**Qwen3 도입 시 고려사항**:
- **Thinking 모드**: `<think>` 태그를 파싱하여 별도 처리 또는 GBNF 문법에 포함 필요
- **Non-Thinking 모드**: `/no_think` 시스템 프롬프트 지시로 비활성화 가능
- **Tool Calling 호환**: `<tool_call>` 형식은 동일하므로 기존 파서 재사용 가능
- **메모리 증가**: Qwen3 모델이 동일 파라미터에서 더 큰 경우 NPU 오프로드 불가능할 수 있음

### 2.5 컨텍스트 윈도우 크기 제한

**모델의 이론적 한계 vs 앱의 실제 설정**:

| 항목 | Qwen2.5 3B 이론치 | 앱 설정 |
|------|-----------------|--------|
| 최대 컨텍스트 | 32,768 토큰 | **4,096 토큰** (ModelConfig.nCtx) |
| KV 캐시 | 동적 | q8_0 양자화 (50% 절감) |
| 프롬프트 최대 | ~32K 토큰 | **~2,000 토큰** (6000자/3) |

**프롬프트 공간 사용 분석**:

```
전체 프롬프트 예산: ~2,000 토큰 (MAX_PROMPT_CHARS=6000)
  ├── 시스템 프롬프트: ~800-1200 토큰
  │    ├── 정체성 + 사용자 프로필: ~100-200 토큰
  │    ├── 도구 정의 (11개 도구 JSON Schema): ~400-600 토큰
  │    ├── 필수 규칙 + 예시: ~200-400 토큰
  │    └── 할 일 목록: 가변
  │
  ├── 메모리 컨텍스트: ~200-400 토큰
  │    ├── 최근 하트비트 결과: ~50-100 토큰
  │    └── 최근 활동 (에피소드): ~150-300 토큰
  │
  └── 대화 히스토리: ~400-1000 토큰 (슬라이딩 윈도우)
       ├── 사용자 메시지: ~50-200 토큰
       ├── 도구 호출: ~50-100 토큰
       └── 도구 결과: ~300-700 토큰 (MAX_TOOL_OUTPUT_CHARS=2000으로 절단)
```

**심각한 제약**: 실질적으로 1-2턴의 대화만 컨텍스트에 유지할 수 있다. 도구 결과가 길어지면 이전 대화가 슬라이딩 윈도우에 의해 잘려나간다.

**개선 경로**:
1. `nCtx`를 8192 이상으로 확대 (메모리 허용 시)
2. `MAX_PROMPT_CHARS`를 비례적으로 확대
3. 시스템 프롬프트 압축 (도구 정의를 축약)
4. 도구 결과 요약 (LLM으로 요약 후 컨텍스트 투입)

---

## 3. 에이전트-엔진 통합 구조

### 3.1 전체 추론 사이클

```
┌─────────────────────────────────────────────────────────────────┐
│                    AgenticLoop.run()                             │
│                                                                 │
│  ┌──────────────────────────────────────────────────────────┐   │
│  │  Phase 1: ACTION (도구 선택)                              │   │
│  │                                                          │   │
│  │  시스템 프롬프트 → 메모리 컨텍스트 → 사용자 메시지         │   │
│  │       ↓                                                  │   │
│  │  [LLM 추론] ← ACTION_GRAMMAR (10개 도구 + NO_ACTION)    │   │
│  │       ↓                                                  │   │
│  │  ToolCallParser.parse(output)                            │   │
│  │       ↓                                                  │   │
│  │  ┌── NO_ACTION → 종료 (행동 불필요)                      │   │
│  │  ├── ToolCall(shell, {command: "ls"}) → 도구 실행        │   │
│  │  └── 파싱 실패 → 재시도 (최대 2회)                       │   │
│  └──────────────────────────────────────────────────────────┘   │
│                          ↓ (도구 실행 후)                        │
│  ┌──────────────────────────────────────────────────────────┐   │
│  │  Phase 2: REPORT (결과 보고)                              │   │
│  │                                                          │   │
│  │  시스템 프롬프트 → 컨텍스트 → 사용자 메시지               │   │
│  │  → 도구 호출 → 도구 결과                                  │   │
│  │       ↓                                                  │   │
│  │  [LLM 추론] ← REPORT_GRAMMAR (notify_user만 허용)       │   │
│  │       ↓                                                  │   │
│  │  notify_user → 사용자에게 응답 전달 → 종료                │   │
│  └──────────────────────────────────────────────────────────┘   │
└─────────────────────────────────────────────────────────────────┘
```

### 3.2 GBNF 문법 기반 2단계 제약 시스템

이것이 에이전트-엔진 통합의 가장 핵심적인 메커니즘이다.

**Phase 1 - ACTION Grammar**:

```bnf
root        ::= tool-call | no-action
tool-call   ::= "<tool_call>\n" tool-json "\n</tool_call>"
no-action   ::= "NO_ACTION"
tool-json   ::= "{\"name\": \"" action-name "\", \"arguments\": " arguments "}"
action-name ::= "shell" | "shell_bg" | "shell_check" | "shell_kill"
              | "file_read" | "file_write"
              | "memory_read" | "memory_update"
              | "task_add" | "task_complete"
```

- `notify_user`가 **의도적으로 제외**되어 있다.
- LLM은 반드시 액션 도구를 호출하거나 `NO_ACTION`을 출력해야 한다.
- JSON 형식이 문법으로 강제되어 파싱 실패율이 매우 낮다.

**Phase 2 - REPORT Grammar**:

```bnf
root        ::= "<tool_call>\n" tool-json "\n</tool_call>"
tool-json   ::= "{\"name\": \"notify_user\", \"arguments\": " arguments "}"
```

- `notify_user`만 허용되어 LLM이 반드시 사용자에게 결과를 보고하도록 강제한다.
- 이 설계는 "행동 먼저 → 보고 다음"의 에이전트 패턴을 구조적으로 보장한다.

**문법 전환 로직**:

```kotlin
val grammar = if (totalToolCalls == 0) ACTION_GRAMMAR else REPORT_GRAMMAR
```

첫 번째 도구 호출이 실행된 후에는 반드시 REPORT 모드로 전환된다. 이는 현재 루프에서 **최대 1개의 액션 도구만 실행**될 수 있음을 의미한다.

### 3.3 멀티턴 대화 컨텍스트 관리

**슬라이딩 윈도우 방식**:

```kotlin
// 예산 기반 역순 빌드
var totalChars = systemBlock.length + assistantSuffix.length  // 고정 비용

for (i in history.indices.reversed()) {  // 최신부터 역순
    val block = formatBlock(role, content)
    if (totalChars + block.length > MAX_PROMPT_CHARS && historyBlocks.isNotEmpty()) {
        break  // 예산 초과 → 오래된 히스토리 절단
    }
    historyBlocks.add(0, block)  // 앞에 삽입 (시간순 유지)
    totalChars += block.length
}
```

**설계 특성**:
- **최신 우선**: 가장 최근 대화부터 포함하고, 오래된 것부터 탈락
- **시스템 프롬프트 보장**: 시스템 프롬프트는 항상 포함 (예산 외)
- **도구 결과 절단**: 2000자 초과 시 양끝 보존 + 중간 절단

**KV 캐시 미재사용 문제**:

```cpp
// 매 턴마다 전체 KV 캐시를 클리어
llama_memory_clear(llama_get_memory(ctx_), true);
```

이 설계의 결과:
- 매 추론 턴마다 전체 프롬프트를 처음부터 재토큰화 + Prefill 수행
- 3B 모델 기준 ~200 tok/s Prefill 속도에서, 1000 토큰 프롬프트 처리에 ~5초 소요
- 2턴 루프 (ACTION + REPORT)에서 Prefill만 ~10초 소요

### 3.4 스트리밍 출력 처리

**현재 상태: 스트리밍 미지원**

```
C++ 엔진:  token_callback 파라미터 존재 (내부적으로 사용 가능)
     ↓
JNI 브릿지: nativeGenerate()는 완성된 String만 반환
     ↓
Kotlin API: 완성된 문자열을 통째로 수신
     ↓
AgenticLoop: 전체 문자열을 한 번에 파싱
```

- C++ 레벨에서는 토큰 콜백이 구현되어 있으나, JNI 레벨에서 노출되지 않는다.
- 사용자 관점에서는 LLM이 전체 응답을 생성할 때까지 대기해야 한다.
- 에이전틱 루프 기준으로, 1턴 당 수 초~수십 초의 블로킹이 발생한다.

### 3.5 루프 제한값과 안전장치

| 제한 | 값 | 목적 |
|-----|---|------|
| MAX_TURNS | 5 | 무한 루프 방지 |
| MAX_TOOL_CALLS | 10 | 과도한 도구 호출 방지 |
| MAX_TOOL_OUTPUT_CHARS | 2000 | 도구 출력 크기 제한 (컨텍스트 보호) |
| MAX_PROMPT_CHARS | 6000 | 컨텍스트 윈도우 초과 방지 |
| timeoutMs | 모델별 (15~30분) | 전체 루프 시간 제한 |
| consecutiveParseErrors | 2회 | 연속 파싱 실패 시 종료 |

**실제 동작 패턴**:

```
일반적인 사용자 질의 → 2턴 (ACTION + REPORT)
복잡한 질의 → 제한에 의해 중단 (MAX_TURNS=5 또는 MAX_TOOL_CALLS=10)
파싱 실패 → 2회 재시도 후 원시 출력 반환
시간 초과 → "[오류: 시간 초과]" 반환
```

현재 GBNF 문법의 2단계 설계로 인해, 실질적으로 **1회 도구 호출 + 1회 보고**가 표준 패턴이다. 복잡한 작업은 여러 번의 사용자-에이전트 대화 턴으로 분할되어야 한다.

---

## 4. 모델 레지스트리와 다운로드

### 4.1 AgentModelRegistry 지원 모델

```kotlin
object AgentModelRegistry {
    val models = listOf(
        ModelInfo(
            id = "qwen2.5-3b",
            displayName = "Qwen2.5 3B",
            parameterSize = "3B",
            quantization = "Q4_0",
            fileSizeMb = 1820,            // ~1.8GB
            downloadUrl = "https://huggingface.co/bartowski/Qwen2.5-3B-Instruct-GGUF/...",
            fileName = "Qwen2.5-3B-Instruct-Q4_0.gguf",
            defaultModelConfig = ModelConfig(nCtx = 4096, nBatch = 512),
            timeoutMs = 900_000L,          // 15분
            ndev = 1                       // 1 HTP 세션
        ),
        // Phi-4 Mini 3.8B, Yi-1.5 6B ...
    )
    val defaultModel = models[0]  // Qwen2.5 3B
}
```

### 4.2 GGUF 형식 관련 사항

| 모델 | 양자화 | 비트/가중치 | 파일 크기 | 품질 영향 |
|------|--------|-----------|----------|---------|
| Qwen2.5 3B | **Q4_0** | 4bit (대칭) | 1.8GB | 기본, 빠름 |
| Phi-4 Mini | **Q4_K_M** | 4bit (혼합) | 2.3GB | Q4_0보다 약간 높은 품질 |
| Yi-1.5 6B | **Q4_K_M** | 4bit (혼합) | 3.5GB | 혼합 양자화로 품질 보존 |

**Q4_0 vs Q4_K_M**:
- `Q4_0`: 균일한 4비트 양자화. 가장 빠르고 작지만 품질 저하 있음.
- `Q4_K_M`: K-quant 혼합 양자화. attention 레이어에 더 높은 비트를 할당하여 품질 보존.
- Qwen2.5 3B가 Q4_0을 사용하는 이유: 파일 크기를 1 HTP 세션(~2GB) 이내로 유지하기 위해.

**GGUF 메타데이터 활용**:
- llama.cpp가 GGUF 헤더에서 모델 아키텍처, 토크나이저 설정, 컨텍스트 크기를 자동 파싱
- chat template도 GGUF에 내장되어 있으나, 앱에서는 이를 사용하지 않고 수동으로 ChatML 형식을 구성

### 4.3 ModelInfo 구조

```kotlin
data class ModelInfo(
    val id: String,                    // 고유 식별자 ("qwen2.5-3b")
    val displayName: String,           // UI 표시명
    val parameterSize: String,         // "3B"
    val quantization: String,          // "Q4_0"
    val fileSizeMb: Int,               // 1820
    val downloadUrl: String,           // HuggingFace URL
    val fileName: String,              // GGUF 파일명
    val license: String,               // "Apache 2.0"
    val description: String,           // 한국어 설명
    val defaultModelConfig: ModelConfig, // 기본 모델 설정
    val timeoutMs: Long = 300_000L,    // 에이전틱 루프 타임아웃
    val ndev: Int = 1                  // HTP 세션 수 (모델 크기/2GB)
)
```

**ndev (HTP 세션 수) 결정 기준**:

```
모델 가중치 크기  →  필요 HTP 세션
  < 2GB          →  1 세션  (Qwen2.5 3B: 1.8GB)
  2GB ~ 4GB      →  2 세션  (Phi-4 Mini: 2.3GB, Yi-1.5 6B: 3.5GB)
  > 4GB          →  미지원 (모바일 메모리 한계)
```

### 4.4 모델 다운로드 메커니즘

```
ModelDownloader.download(context, model, onProgress)
  │
  ├── 이미 다운로드 완료? → Result.success(file) (스킵)
  │
  ├── 다운로드 시작
  │    ├── 임시 파일: {models}/{filename}.tmp
  │    ├── HttpURLConnection (User-Agent: "npu-llm-sample/1.0")
  │    ├── 연결 타임아웃: 30초
  │    ├── 읽기 타임아웃: 60초
  │    ├── 리디렉트 자동 추적
  │    ├── 8KB 버퍼 스트리밍
  │    └── 진행률 콜백: downloadedBytes / totalBytes
  │
  ├── 완료 시: .tmp → 원본 파일명으로 rename (원자적)
  └── 실패 시: .tmp 파일 삭제
```

**모델 전환 메커니즘**:

```
1. SettingsScreen에서 모델 선택 변경
2. "에이전트 재시작" 버튼 클릭
3. MainViewModel.stopAgent() → 현재 모델 언로드
4. MainViewModel.initializeAgent(settingsViewModel)
   ├── 새 모델 다운로드 (필요 시)
   ├── NpuInitializer.setSessionCount(model.ndev) → 환경변수 갱신
   └── AgentController.initialize(newModelPath, newModelConfig)
```

**모델 전환 시 주의사항**:
- 모델 전환은 에이전트 전체 재초기화를 필요로 한다.
- 대화 히스토리는 메모리(EpisodicMemory)에 보존되지만, KV 캐시는 초기화된다.
- HTP 세션 수가 변경되면 프로세스 수준 환경변수가 갱신되나, 기존 세션은 재사용된다.

---

## 5. 성능 관련 이슈

### 5.1 추론 속도 (Tokens/sec)

**PerfInfo 구조**:

```kotlin
data class PerfInfo(
    val ppTokPerSec: Float,    // Prompt Processing (Prefill) 속도
    val tgTokPerSec: Float,    // Text Generation (Decode) 속도
    val nPromptTokens: Int,    // 처리된 프롬프트 토큰 수
    val nGeneratedTokens: Int, // 생성된 토큰 수
    val loadTimeMs: Float      // 모델 로딩 시간
)
```

**예상 성능 (Galaxy S25 Ultra, Snapdragon 8 Elite, Hexagon NPU)**:

| 지표 | Qwen2.5 3B (Q4_0) | Phi-4 Mini (Q4_K_M) | Yi-1.5 6B (Q4_K_M) |
|------|-------------------|---------------------|---------------------|
| Prefill 속도 | ~200+ tok/s | ~150+ tok/s | ~100+ tok/s |
| Generation 속도 | ~30-50 tok/s | ~25-40 tok/s | ~15-25 tok/s |
| 모델 로드 시간 | ~2-5초 | ~3-6초 | ~5-10초 |
| 1턴 Prefill (1000 tok) | ~5초 | ~6.7초 | ~10초 |
| 1턴 Generation (100 tok) | ~2-3초 | ~2.5-4초 | ~4-7초 |

**에이전틱 루프 1사이클 소요 시간 (추정)**:

```
1사이클 = Phase 1 (ACTION) + 도구 실행 + Phase 2 (REPORT)

Phase 1:
  - Prefill (~1500 토큰): ~7.5초
  - Generation (~50 토큰, 도구 호출 JSON): ~1.5초
  - 소계: ~9초

도구 실행 (shell):
  - 명령 실행: 0.5~30초 (명령에 따라)
  - 평균: ~3초

Phase 2:
  - Prefill (~2000 토큰, 도구 결과 포함): ~10초
  - Generation (~100 토큰, notify_user): ~3초
  - 소계: ~13초

전체 1사이클: ~25초 (최적) ~ ~55초 (일반)
```

### 5.2 메모리 사용량

**모델별 메모리 구성 (Qwen2.5 3B, Q4_0, nCtx=4096, KV q8_0)**:

```
모델 가중치 (Q4_0):         ~1.8 GB
KV 캐시 (4096 토큰, q8_0):  ~256 MB  (32 layers × 2 × 4096 × 128 × 0.5B)
컴퓨트 버퍼:                ~64 MB
샘플러:                     ~1 MB
──────────────────────────────────
총 NPU/시스템 메모리:        ~2.1 GB
```

**Android 프로세스 관점**:

```
앱 힙 (Java/Kotlin):        ~50-100 MB (UI, 코루틴, SQLite 등)
네이티브 힙 (C++):          ~2.1 GB (모델 + KV 캐시)
PTY 세션:                   ~10-20 MB
Ubuntu rootfs (디스크):      ~300 MB
──────────────────────────────────
총 프로세스 메모리:          ~2.3 GB
```

Galaxy S25 Ultra의 12GB RAM에서 약 20%를 사용한다. 다른 앱과의 경쟁 시 OOM 위험은 낮다.

### 5.3 NPU 가속 효과

**CPU만 사용 vs NPU 가속 비교**:

| 연산 | CPU (4스레드) | NPU (Hexagon HTP) | 가속 비율 |
|------|-------------|-------------------|---------|
| MatMul (Q4_0) | ~15 GOPS | ~100+ GOPS | ~6-7x |
| Flash Attention | ~5 GOPS | ~50+ GOPS | ~10x |
| Softmax | ~2 GOPS | ~10 GOPS | ~5x |
| RoPE | CPU에서 실행 | CPU에서 실행 | 1x |
| Embedding | CPU에서 실행 | CPU에서 실행 | 1x |

**NPU 오프로드 범위**:
- `nGpuLayers=99`: 모든 Transformer 레이어를 NPU로 오프로드
- Embedding, RMS Norm 등 일부 연산은 CPU에서 실행
- 가장 compute-intensive한 matmul + attention이 NPU에서 실행되므로 전체 속도 향상이 크다

### 5.4 KV 캐시 재사용 불가 문제

현재 가장 큰 성능 병목:

```
매 턴마다 발생하는 불필요한 작업:
  1. KV 캐시 전체 클리어: llama_memory_clear()
  2. 전체 프롬프트 재토큰화: llama_tokenize()
  3. 전체 프롬프트 Prefill: llama_decode() (배치 단위)

2턴 루프에서의 낭비:
  Phase 1: 1500 토큰 Prefill (시스템 프롬프트 + 히스토리)
  Phase 2: 2000 토큰 Prefill (위 전체 + 도구 결과)
  
  → Phase 2에서 Phase 1의 1500 토큰은 이미 처리된 것인데 다시 처리
  → ~1500 토큰 × 2 ÷ 200 tok/s = ~15초의 중복 Prefill
```

**개선 방향**: Phase 2에서 KV 캐시를 유지하고 새로 추가된 토큰(도구 결과)만 증분 Prefill하면 ~7.5초 절약 가능.

---

## 6. 리눅스 환경에서의 개선 방향

### 6.1 llama.cpp 서버 모드 vs 라이브러리 직접 통합

현재 앱은 **라이브러리 직접 통합** 방식이다. 리눅스 환경에서는 두 가지 경로가 가능하다.

**옵션 A: llama.cpp 서버 모드 (llama-server)**

```
┌─────────────┐     HTTP/SSE      ┌──────────────────┐
│  Agent App  │ ←────────────────→ │  llama-server    │
│  (Python/   │   OpenAI-호환 API  │  (별도 프로세스)  │
│   Kotlin)   │                    │  GPU/CPU 가속     │
└─────────────┘                    └──────────────────┘
```

| 장점 | 단점 |
|------|------|
| OpenAI 호환 API (표준) | 프로세스간 통신 오버헤드 |
| 멀티 클라이언트 지원 | 배포 복잡도 증가 |
| 독립적 스케일링 | HTTP 레이턴시 추가 |
| 핫 리로드 가능 | GPU 메모리 관리 별도 |
| 스트리밍 SSE 내장 | - |
| Tool Calling 내장 지원 | - |
| KV 캐시 재사용 가능 | - |

**옵션 B: 라이브러리 직접 통합 (현재 방식의 리눅스 포팅)**

```
┌─────────────────────────────────────┐
│  Agent App                          │
│  ├── Python/Kotlin 에이전트 로직     │
│  ├── llama-cpp-python (ctypes/cffi) │
│  └── libllama.so (직접 링크)         │
└─────────────────────────────────────┘
```

| 장점 | 단점 |
|------|------|
| 최소 레이턴시 | 단일 프로세스 제약 |
| 배포 단순 | 크래시 시 전체 앱 중단 |
| 메모리 효율 | GPU 관리가 앱 책임 |

**권장**: 리눅스 환경에서는 **llama.cpp 서버 모드가 압도적으로 유리**하다.
- OpenAI 호환 API로 에이전트 로직을 깔끔하게 분리
- Tool Calling이 서버 레벨에서 자동 처리 (GBNF 문법 불필요)
- SSE 스트리밍으로 실시간 토큰 전달 가능
- KV 캐시 관리가 서버에서 자동 처리

### 6.2 더 큰 모델 사용 가능성 (RAM 제약 완화)

**모바일 (Galaxy S25 Ultra) vs 리눅스 서버**:

| 자원 | 모바일 | 리눅스 서버 | 리눅스 데스크톱 |
|------|-------|------------|-------------|
| RAM | 12 GB (공유) | 32-256 GB | 16-64 GB |
| GPU VRAM | 없음 (NPU) | 8-80 GB | 8-24 GB |
| 스토리지 | 256-1TB | 수 TB | 수 TB |
| 실용 모델 크기 | 3-6B | 7-70B | 7-14B |

**리눅스 환경에서 사용 가능한 Qwen 모델 확장**:

| 모델 | 파라미터 | Q4_K_M 크기 | 필요 RAM/VRAM | 예상 성능 |
|------|---------|------------|-------------|---------|
| Qwen2.5 3B | 3B | 1.8 GB | 4 GB | ~50 tok/s (CPU), ~100+ tok/s (GPU) |
| Qwen2.5 7B | 7B | 4.4 GB | 8 GB | ~30 tok/s (CPU), ~80 tok/s (GPU) |
| Qwen2.5 14B | 14B | 8.7 GB | 12 GB | ~15 tok/s (CPU), ~60 tok/s (GPU) |
| Qwen2.5 32B | 32B | 19 GB | 24 GB | GPU 전용, ~40 tok/s |
| Qwen2.5 72B | 72B | 42 GB | 48 GB | 고급 GPU, ~20 tok/s |
| **Qwen3 8B** | 8B | ~5 GB | 8 GB | Thinking 모드 지원 |
| **Qwen3 32B** | 32B | ~19 GB | 24 GB | 최고 품질 + Thinking |

**리눅스 환경의 핵심 이점**:
1. **7B 이상 모델**: Tool Calling 정확도가 크게 향상됨
2. **더 넓은 컨텍스트**: 8K-32K 토큰 컨텍스트 실용적으로 사용 가능
3. **GPU 가속**: NVIDIA CUDA, AMD ROCm으로 CPU 대비 3-5x 가속
4. **Qwen3 Thinking 모드**: 복잡한 추론에서 품질 대폭 향상

### 6.3 vLLM, TGI 등 서버 프레임워크 활용

**옵션 비교**:

| 프레임워크 | 장점 | 단점 | 적합도 |
|-----------|------|------|--------|
| **llama.cpp (llama-server)** | 경량, GGUF 직접 지원, CPU/GPU 모두 가능 | 대규모 배치 비효율 | 단일 에이전트 최적 |
| **vLLM** | PagedAttention, 연속 배치, 높은 처리량 | GPU 전용, 무거움 | 다중 에이전트/서버 배포 |
| **TGI (Hugging Face)** | 컨테이너 배포 용이, Safetensors 지원 | GPU 전용, 설정 복잡 | 프로덕션 배포 |
| **Ollama** | 간편한 모델 관리, REST API | 커스터마이징 제한 | 빠른 프로토타이핑 |
| **LocalAI** | OpenAI 호환, GGUF 지원, CPU/GPU | 커뮤니티 유지보수 | 유연한 배포 |

**리눅스 에이전트 아키텍처 권장안**:

```
┌─────────────────────────────────────────────────────────┐
│                    리눅스 에이전트 시스템                   │
│                                                         │
│  ┌───────────────┐    ┌────────────────────────────┐   │
│  │  Agent Core   │    │  LLM 서버 (선택 1)          │   │
│  │  (Python)     │    │                            │   │
│  │               │◄──►│  A. llama-server (경량)     │   │
│  │  - 프롬프트    │    │  B. vLLM (고성능)           │   │
│  │  - 도구 라우팅  │    │  C. Ollama (간편)          │   │
│  │  - 메모리 관리  │    │                            │   │
│  │  - 셸 실행     │    │  OpenAI 호환 API            │   │
│  └───────────────┘    └────────────────────────────┘   │
│         │                                               │
│         ▼                                               │
│  ┌───────────────┐                                     │
│  │  도구 실행 환경 │                                     │
│  │  (네이티브 셸)  │  ← proot 불필요! 직접 실행 가능     │
│  └───────────────┘                                     │
└─────────────────────────────────────────────────────────┘
```

### 6.4 리눅스 환경에서의 주요 개선 포인트

| 현재 제약 (모바일) | 리눅스 개선 | 효과 |
|------------------|-----------|------|
| nCtx=4096, MAX_PROMPT=6000자 | nCtx=8192-32768 | 멀티턴 대화 품질 대폭 향상 |
| KV 캐시 매 턴 클리어 | KV 캐시 재사용 (llama-server) | Prefill 시간 50%+ 절감 |
| 스트리밍 미지원 | SSE 스트리밍 (llama-server) | UX 개선 (실시간 응답) |
| GBNF 문법 기반 Tool Calling | 서버 네이티브 Tool Calling | 파싱 정확도 향상 |
| 3-6B 모델 한계 | 7-70B 모델 사용 가능 | Tool Calling 정확도 + 한국어 품질 |
| 단일 추론 스레드 | 병렬 슬롯 (vLLM/llama-server) | 동시 요청 처리 |
| proot 샌드박스 (오버헤드) | 네이티브 셸 실행 | 셸 명령 속도 10x+ 향상 |
| NPU 전용 (Hexagon) | CUDA/ROCm GPU 가속 | 범용 하드웨어 지원 |

---

## 7. 핵심 제약 요약 및 개선 로드맵

### 7.1 현재 시스템의 핵심 제약

```
[모바일 제약]
  ├── 모델 크기: 3-6B (NPU 메모리 한계)
  ├── 컨텍스트: 실질 ~2000 토큰 (MAX_PROMPT_CHARS=6000)
  ├── 추론 속도: ~30-50 tok/s (Generation)
  ├── KV 캐시: 매 턴 클리어 (중복 Prefill)
  └── 스트리밍: 미지원 (전체 응답 대기)

[에이전트 아키텍처 제약]
  ├── 도구 호출: 1사이클 당 1회 (2단계 문법)
  ├── 멀티턴: 슬라이딩 윈도우로 1-2턴만 유지
  ├── 파싱: 커스텀 GBNF (Qwen 네이티브 format 미활용)
  └── 타임아웃: 1사이클 15-30분 (모바일 배터리 제약)

[Tool Calling 정확도]
  ├── 3B 모델의 한계: 복잡한 JSON 생성 부정확
  ├── 컨텍스트 부족: 도구 결과 절단으로 정보 손실
  └── GBNF 의존: 문법 제약 없으면 형식 위반 빈발
```

### 7.2 리눅스 환경 개선 로드맵

**Phase 1: 즉시 개선 (인프라 전환)**

```
1. llama-server 또는 Ollama 기반 LLM 서버 구축
2. OpenAI 호환 API 클라이언트 구현
3. 네이티브 셸 실행 (proot 제거)
4. 컨텍스트 윈도우 확대 (8192+ 토큰)
```

**Phase 2: 모델 업그레이드**

```
1. Qwen2.5 7B-14B로 업그레이드 (GPU 가용 시)
2. 서버 네이티브 Tool Calling 활용
3. KV 캐시 재사용으로 성능 최적화
4. SSE 스트리밍 구현
```

**Phase 3: 고급 기능**

```
1. Qwen3 Thinking 모드 통합
2. 멀티 에이전트 병렬 실행 (vLLM)
3. RAG (Retrieval-Augmented Generation) 통합
4. LoRA 어댑터로 도메인 특화 파인튜닝
```

### 7.3 모바일-리눅스 호환 아키텍처

에이전트 코어 로직은 LLM 서버 뒤에 추상화하여, 모바일(NPU)과 리눅스(GPU/CPU) 환경에서 동일한 에이전트 로직을 재사용할 수 있다.

```
┌──────────────────────────────────────────────────┐
│              에이전트 코어 (공통)                    │
│  AgenticLoop + ToolRouter + MemoryManager         │
├──────────────────────────────────────────────────┤
│              LLM Provider 추상화                   │
│  interface LlmProvider {                          │
│    suspend fun generate(prompt, config): String   │
│    fun updateParams(config)                       │
│    fun getPerf(): PerfInfo                        │
│  }                                                │
├─────────────────┬────────────────────────────────┤
│  모바일 구현     │  리눅스 구현                      │
│  NpuLlmEngine   │  OpenAI 호환 HTTP 클라이언트      │
│  (직접 JNI)     │  (llama-server / vLLM / Ollama)  │
└─────────────────┴────────────────────────────────┘
```

이 추상화를 통해:
- 에이전틱 루프, 도구 시스템, 메모리 시스템의 코드 재사용
- 환경별 LLM Provider만 교체
- 테스트 시 Mock LLM Provider 사용 가능

---

## 부록: 소스 코드 참조

| 파일 | 경로 | 주요 역할 |
|------|------|---------|
| LlmEngine.kt | `app-agent/.../engine/LlmEngine.kt` | NpuLlmEngine 래퍼 |
| GenerateConfig.kt | `app-agent/.../engine/GenerateConfig.kt` | 생성 파라미터 프리셋 |
| ModelConfig.kt | `app-agent/.../engine/ModelConfig.kt` | 모델 로딩 파라미터 |
| AgentModelRegistry.kt | `app-agent/.../engine/AgentModelRegistry.kt` | 지원 모델 레지스트리 |
| ModelDownloader.kt | `app-agent/.../engine/ModelDownloader.kt` | GGUF 다운로더 |
| PerfInfo.kt | `app-agent/.../engine/PerfInfo.kt` | 성능 메트릭 |
| NpuLlmEngine.kt | `npu-llm-engine/.../NpuLlmEngine.kt` | 네이티브 엔진 API |
| AgenticLoop.kt | `app-agent/.../agent/AgenticLoop.kt` | 추론 루프 + GBNF 문법 |
| AgentController.kt | `app-agent/.../agent/AgentController.kt` | 에이전트 오케스트레이터 |
| ToolCallParser.kt | `app-agent/.../agent/ToolCallParser.kt` | LLM 출력 파서 |
| MainViewModel.kt | `app-agent/.../ui/MainViewModel.kt` | 초기화 + 상태 관리 |
