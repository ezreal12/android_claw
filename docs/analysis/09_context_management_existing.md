# 09. 컨텍스트 윈도우 관리 기존 코드 및 문서 조사

> 작성일: 2026-04-07
> 목적: Qwen3 모델 NPU 기반 다단계 에이전트 루프에서 4096 토큰 컨텍스트 윈도우 관리의 현황 파악 및 개선점 도출

---

## 1. AgenticLoop.kt의 컨텍스트 관리 코드

**파일**: `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/agent/AgenticLoop.kt`

### 1.1 핵심 상수

```kotlin
// 19-21행
const val MAX_TURNS = 5
const val MAX_TOOL_CALLS = 10
private const val MAX_TOOL_OUTPUT_CHARS = 2000
```

- `MAX_TURNS`: 에이전틱 루프 최대 반복 횟수. 실제로는 컨텍스트 윈도우 부족으로 2-3턴이 한계.
- `MAX_TOOL_CALLS`: 총 도구 호출 횟수 제한. 10회까지 허용하지만 컨텍스트 제약으로 실질적 사용 불가.
- `MAX_TOOL_OUTPUT_CHARS`: 도구 출력 크기 제한. 2000자로 잘라서 컨텍스트 보호.

### 1.2 MAX_PROMPT_CHARS와 슬라이딩 윈도우

```kotlin
// 245행 - buildPrompt() 내부
val MAX_PROMPT_CHARS = 6000  // ~2000 tokens for n_ctx=2048 compatibility
```

**현재 방식**: 프롬프트 전체를 6000자(약 2000 토큰)로 하드코딩 제한.

**슬라이딩 윈도우 구현** (284-297행):
```kotlin
// 최신 → 오래된 순서로 히스토리를 추가하다가 예산 초과 시 중단
for (i in history.indices.reversed()) {
    val (role, content) = history[i]
    val block = formatBlock(role, content)
    if (totalChars + block.length > MAX_PROMPT_CHARS && historyBlocks.isNotEmpty()) {
        Log.w(TAG, "buildPrompt: sliding window trimmed ${i + 1} oldest entries")
        break  // Budget exceeded, stop adding older history
    }
    historyBlocks.add(0, block)  // prepend to maintain chronological order
    totalChars += block.length
}
```

**문제점**:
- `n_ctx=4096`에서 6000자(~2000 토큰)는 컨텍스트의 **절반 미만**만 사용
- 문자 수 기반 추정은 토크나이저 기반보다 부정확 (한국어는 1문자 = 1-3 토큰)
- 가장 오래된 메시지부터 삭제하지만, 사용자의 원래 요청이 사라질 수 있음

### 1.3 프롬프트 빌드 방식 (ChatML 포맷)

```kotlin
// 248-304행 - ChatML 템플릿 적용
fun buildPrompt(systemPrompt: String, history: List<Pair<String, String>>): String {
    // 시스템 블록 (고정)
    val systemBlock = "<|im_start|>system\n${systemPrompt}\n<|im_end|>"

    // 히스토리 블록 (슬라이딩 윈도우)
    // user → <|im_start|>user ... <|im_end|>
    // assistant → <|im_start|>assistant ... <|im_end|>
    // tool → <|im_start|>user\n<tool_response> ... </tool_response>\n<|im_end|>

    // 마지막에 assistant 턴 열기
    append("<|im_start|>assistant")
}
```

**구성 요소별 토큰 비용 추정**:
| 구성 요소 | 예상 크기 | 예상 토큰 |
|-----------|----------|----------|
| 시스템 프롬프트 (identity + profile + tasks + tools + rules) | ~2000-3000자 | ~800-1200 |
| 메모리 컨텍스트 블록 (하트비트 + 최근 활동) | ~500-1000자 | ~200-400 |
| 사용자 메시지 | ~100-500자 | ~50-200 |
| 도구 호출 + 결과 (1턴) | ~2000-3000자 | ~700-1000 |
| ChatML 태그 오버헤드 | ~200자 | ~50-100 |
| **총합 (1턴 도구 사용)** | **~5000-7500자** | **~1800-2900** |

### 1.4 도구 결과의 컨텍스트 주입

```kotlin
// 170-181행 - 도구 결과 잘라내기 및 히스토리 추가
val truncatedOutput = if (result.output.length > MAX_TOOL_OUTPUT_CHARS) {
    val keep = MAX_TOOL_OUTPUT_CHARS / 2
    result.output.take(keep) +
        "\n...[${result.output.length - MAX_TOOL_OUTPUT_CHARS} chars truncated]...\n" +
        result.output.takeLast(keep)
} else {
    result.output
}

// 히스토리에 추가
conversationHistory.add("assistant" to llmOutput)
conversationHistory.add("tool" to "[도구 결과: ${toolCall.name}]\n$truncatedOutput")
```

**잘라내기 전략**: 앞 1000자 + 뒤 1000자를 보존하고 중간을 삭제. 셸 출력에서 앞부분(명령 에코)과 뒷부분(최종 결과)이 가장 중요하므로 합리적인 전략.

### 1.5 Grammar 기반 2-Phase 구조

```kotlin
// 97-98행
val grammar = if (totalToolCalls == 0) ACTION_GRAMMAR.trim() else REPORT_GRAMMAR.trim()
```

**Phase 1 (ACTION)**: 도구 호출 또는 NO_ACTION 선택
**Phase 2 (REPORT)**: notify_user로 결과 보고

**컨텍스트 관점**: 2-Phase 구조에서 첫 번째 도구 호출 후 바로 보고 단계로 전환되므로, 실질적으로 **1턴 1도구** 패턴. 다단계 루프를 위해서는 이 로직 변경 필요.

### 1.6 LLM 빈 출력 감지

```kotlin
// 112-116행
if (llmOutput.isBlank()) {
    Log.e(TAG, "Turn $turns: LLM returned blank output (prompt ${fullPrompt.length} chars)")
    finalResponse = "[오류: 응답 생성 실패 - 프롬프트(${fullPrompt.length / 3}토큰)가 컨텍스트 윈도우를 초과했을 수 있습니다.]"
    break
}
```

프롬프트가 `n_ctx`를 초과하면 LLM이 빈 출력을 반환하며, 이를 감지하여 에러 메시지를 보여준다. 하지만 실제로는 C++ 엔진에서 prefill 실패가 발생하는 시점이 더 빠르다.

---

## 2. LlmEngine / GenerateConfig / ModelConfig의 컨텍스트 관련 설정

### 2.1 ModelConfig (기본 설정)

**파일**: `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/engine/ModelConfig.kt`

```kotlin
// 1-21행
data class ModelConfig(
    val nGpuLayers: Int = 99,
    val nCtx: Int = 4096,        // ← 기본 컨텍스트 크기
    val nThreads: Int = 4,
    val nBatch: Int = 512,       // ← 배치 크기 (prefill 청크)
    val flashAttn: Boolean = true,
    val kvCacheType: String = "q8_0"  // "f16", "q8_0", "q4_0"
)
```

| 설정 | 기본값 | 영향 |
|------|-------|------|
| `nCtx` | 4096 | KV 캐시 최대 토큰 수. 프롬프트+생성 합산 |
| `nBatch` | 512 | prefill 시 한 번에 처리할 토큰 수 |
| `flashAttn` | true | Flash Attention으로 연산 메모리 절감 |
| `kvCacheType` | "q8_0" | KV 캐시 50% 메모리 절감 (f16 대비) |

### 2.2 GenerateConfig (생성 프리셋)

**파일**: `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/engine/GenerateConfig.kt`

```kotlin
// 22-44행 - 3가지 프리셋
val TOOL_CALLING = GenerateConfig(maxTokens = 512, temperature = 0.1f, topK = 10)
val AGENT = GenerateConfig(maxTokens = 1024, temperature = 0.1f, topK = 10)
val CHAT = GenerateConfig(maxTokens = 1024, temperature = 0.8f, topK = 40)
```

| 프리셋 | maxTokens | 컨텍스트 영향 |
|--------|-----------|-------------|
| AGENT | 1024 | 4096 - 1024 = **3072 토큰**을 프롬프트에 사용 가능 |
| TOOL_CALLING | 512 | 4096 - 512 = **3584 토큰**을 프롬프트에 사용 가능 |
| CHAT | 1024 | 4096 - 1024 = **3072 토큰**을 프롬프트에 사용 가능 |

**핵심 문제**: AGENT 프리셋에서 maxTokens=1024는 출력 토큰 예약. 프롬프트 예산은 최대 3072 토큰이지만, `MAX_PROMPT_CHARS=6000`(~2000 토큰)으로 **1072 토큰을 추가로 낭비**하고 있다.

### 2.3 LlmEngine 래퍼

**파일**: `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/engine/LlmEngine.kt`

```kotlin
// 54-67행
suspend fun generate(prompt: String, config: GenerateConfig, grammar: String = ""): String {
    updateSamplingParams(config)
    val result = engine.generate(prompt, config.maxTokens, grammar)
    return result
}
```

LlmEngine은 NpuLlmEngine을 감싸는 얇은 래퍼로, 컨텍스트 관리 로직 없이 단순 위임한다. 컨텍스트 크기 검증, 프롬프트 길이 체크 등은 **Kotlin 레이어에서 수행하지 않는다**.

### 2.4 NpuLlmConfig (네이티브 설정 전달)

**파일**: `/home/siusiu/sandbox3/npu-llm-sample/npu-llm-engine/src/main/java/com/example/npullmengine/NpuLlmConfig.kt`

```kotlin
// 11-49행
data class NpuLlmConfig(
    val contextSize: Int = 0,      // 0 = 자동 감지 (파일 크기 기반)
    val batchSize: Int = 0,        // 0 = 자동 (컨텍스트 크기 기반 휴리스틱)
    val flashAttention: Boolean = true,
    val kvCacheType: String = "q8_0",
)
```

`contextSize=0`일 때 자동 감지 로직 (C++ llm_engine.cpp 46-53행):
```cpp
static int autoContextSize(const std::string& path) {
    int64_t mb = st.st_size / (1024 * 1024);
    if (mb >= 3000) return 512;   // 3GB+ 모델 → 512 토큰
    if (mb >= 1500) return 1024;  // 1.5GB+ 모델 → 1024 토큰
    return 2048;                   // 기타 → 2048 토큰
}
```

**문제점**: 자동 감지는 파일 크기 기반이라 매우 보수적. Qwen3 3B Q4_K_M(~2GB)은 2048로 설정되어 4096 활용 불가. `ModelConfig.nCtx=4096` 명시가 필수.

---

## 3. Shell 도구의 출력 처리

**파일**: `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/agent/tools/ShellTool.kt`

### 3.1 출력 크기 제한

```kotlin
// 21행
private const val MAX_OUTPUT_CHARS = 4000
```

ShellTool 자체에서 4000자로 출력을 잘라낸다 (55행):
```kotlin
ToolResult(true, filtered.take(MAX_OUTPUT_CHARS))
```

### 3.2 이중 잘라내기 구조

```
ShellTool 실행 → 필터링(노이즈 제거) → .take(4000) [ShellTool]
                                         ↓
AgenticLoop에서 도구 결과 수신 → .take(2000) [MAX_TOOL_OUTPUT_CHARS]
```

**현재 흐름**:
1. ShellTool이 원시 출력에서 노이즈 라인 제거 (proot 경고 등)
2. 필터된 출력을 4000자로 잘라냄
3. AgenticLoop이 다시 2000자로 잘라냄 (앞 1000 + 뒤 1000)

**결과**: 실제로는 2000자만 컨텍스트에 투입됨. ShellTool의 4000자 제한은 사실상 무의미.

### 3.3 노이즈 필터링

```kotlin
// 127-136행
private fun isNoiseLine(line: String): Boolean {
    val t = line.trim()
    return t.startsWith("groups: cannot find name for group ID") ||
           t.startsWith("proot warning:") ||
           t.startsWith("proot info:") ||
           t == "^C"
}
```

proot 환경 특유의 경고 메시지를 필터링하여 컨텍스트 공간을 절약.

### 3.4 타임아웃 출력 처리

```kotlin
// 62-73행 - 타임아웃 시 부분 출력
val msg = buildString {
    appendLine("[TIMEOUT: ${timeoutMs / 1000}초 초과] 명령이 중단되었습니다.")
    if (result.output.isNotBlank()) {
        appendLine("부분 출력:")
        appendLine(filterShellOutput(result.output).takeLast(1500))
    }
    appendLine("TIP: 장시간 작업은 shell_bg 도구를 사용하세요.")
}
```

타임아웃 시에는 **마지막 1500자**만 보존하여 최신 진행 상황을 우선 전달.

---

## 4. C++ 엔진의 KV 캐시 관련 코드

### 4.1 매 턴 KV 캐시 전체 클리어 (핵심 병목)

**파일**: `/home/siusiu/sandbox3/npu-llm-sample/npu-llm-engine/src/main/cpp/llm_engine.cpp`

```cpp
// 132-134행
// Clear KV cache from previous generation.
// Our app reconstructs the full prompt each turn, so old cache is invalid.
llama_memory_clear(llama_get_memory(ctx_), true);
```

**매 generate() 호출 시 KV 캐시를 완전히 초기화한다.** 주석에서 명시하듯, 앱이 매 턴마다 전체 프롬프트를 재구성하기 때문에 이전 캐시가 무효하다는 전제.

**성능 영향**: 시스템 프롬프트 + 도구 정의 등 매 턴 동일한 접두사가 반복되지만, KV 캐시를 재활용하지 못해 매번 전체 prefill 수행. 3072 토큰 프롬프트 기준 prefill에 **~10-15초** 소요.

### 4.2 Prefill 방식

```cpp
// 170-177행
int batch_size = llama_n_batch(ctx_);
for (size_t i = 0; i < (size_t)n; i += batch_size) {
    int chunk = std::min(batch_size, (int)((size_t)n - i));
    if (llama_decode(ctx_, llama_batch_get_one(tokens.data() + i, chunk)) != 0) {
        LOGE("generate: prefill chunk failed");
        prefill_ok = false;
        break;
    }
}
```

배치 크기(기본 512)로 나누어 청크별 prefill 수행. prefill 실패 시 빈 문자열 반환.

### 4.3 컨텍스트 오버플로 미감지

C++ 엔진에서는 `n_ctx` 초과를 **명시적으로 체크하지 않는다**. 토큰 수가 `n_ctx`를 초과하면 `llama_decode()`가 실패하여 빈 문자열이 반환되는 구조.

### 4.4 llama-cpp-src의 KV 캐시 부분 삭제 API 존재

```cpp
// rn-completion.cpp 140행 - 부분 삭제 API 사용 사례
bool cache_remove_success = llama_memory_seq_rm(kv, 0, n_past, -1);

// rn-completion.cpp 253행 - 컨텍스트 시프트 (중간 삭제)
llama_memory_seq_rm(kv, 0, n_keep + 1, n_keep + n_discard + 1);
llama_memory_seq_add(kv, 0, n_keep + 1 + n_discard, n_past, -n_discard);
```

llama.cpp 자체에서는 `llama_memory_seq_rm()`으로 KV 캐시의 특정 범위만 삭제하는 기능이 존재하지만, **우리의 LlmEngine 래퍼에서는 사용하지 않고 전체 클리어만 수행**한다.

### 4.5 rn-completion.cpp의 자동 컨텍스트 시프트

```cpp
// rn-completion.cpp 237-266행
if (embd.size() >= (size_t)parent_ctx->params.n_ctx) {
    if (!parent_ctx->params.ctx_shift) {
        context_full = true;
        return result;
    }
    // Shift context: 중간 토큰 삭제 + KV 캐시 부분 삭제
    const int n_left = n_past - parent_ctx->params.n_keep - 1;
    const int n_discard = n_left / 2;
    llama_memory_seq_rm(kv, 0, n_keep + 1, n_keep + n_discard + 1);
}
```

이 기능은 rn-completion (React Native 바인딩) 전용이며, 우리의 LlmEngine에는 통합되어 있지 않다.

---

## 5. 메모리 시스템의 컨텍스트 보조 역할

### 5.1 MemoryManager (통합 관리자)

**파일**: `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/memory/MemoryManager.kt`

```kotlin
// 22-27행
fun buildSystemPrompt(): String = buildString {
    append(core.toPromptBlock())  // Identity + UserProfile + TaskQueue
}

// 28-38행
fun buildContextBlock(maxEntries: Int = 10): String = buildString {
    val heartbeats = episodic.getRecentHeartbeatSummaries(3)
    // ... 하트비트 요약 추가
    append(episodic.toRecentContextBlock(maxEntries))  // 최근 활동
}
```

**프롬프트 구조**:
```
[시스템 프롬프트]
  ├── CoreMemory.toPromptBlock()
  │    ├── "## 너의 정체성" (IDENTITY.md 파일 내용)
  │    ├── "## 사용자 프로파일" (USER_PROFILE.md 파일 내용)
  │    └── "## 현재 할 일" (TASK_QUEUE.json에서 pending 항목)
  │
[컨텍스트 블록] (system 역할로 히스토리 첫 항목에 추가)
  ├── "## 최근 하트비트 요약" (최근 3개)
  └── "## 최근 활동" (최근 10개 에피소드)
```

### 5.2 CoreMemory (장기 기억)

**파일**: `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/memory/CoreMemory.kt`

- 파일 기반 영속 저장 (`agent-memory/core/`)
- Identity, UserProfile, TaskQueue 3가지 구성
- `toPromptBlock()`으로 매 턴 시스템 프롬프트에 주입

**컨텍스트 비용**: 기본 Identity + UserProfile = ~300자(~100 토큰). TaskQueue는 항목 수에 따라 가변.

### 5.3 EpisodicMemory (에피소드 기억)

**파일**: `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/memory/EpisodicMemory.kt`

- SQLite DB 기반 (`episodic.db`)
- 대화, 하트비트, 도구 결과, 액션 4가지 타입 저장
- `toRecentContextBlock(maxEntries=10)`으로 최근 활동을 컨텍스트에 주입

```kotlin
// 100-112행
fun toRecentContextBlock(maxEntries: Int = 10): String = buildString {
    appendLine("## 최근 활동")
    episodes.forEach { e ->
        appendLine("[$time][${e.type}][${e.role}] ${e.content.take(200)}")
    }
}
```

**컨텍스트 비용**: 에피소드당 ~50-200자. 10개면 ~500-2000자(~200-700 토큰). **content.take(200)**으로 에피소드별 최대 200자 제한.

### 5.4 ProceduralMemory (절차 기억)

**파일**: `/home/siusiu/sandbox3/npu-llm-sample/app-agent/src/main/java/com/example/npuagent/memory/ProceduralMemory.kt`

- JSON 파일 기반 (`procedures.json`)
- 학습된 절차(성공/실패 횟수, confidence 점수)
- **현재 프롬프트에 주입되지 않음** (buildSystemPrompt/buildContextBlock에 포함 안 됨)

### 5.5 메모리의 비LLM 사용

```kotlin
// MemoryManager.kt 40-58행
fun onChatMessage(role: String, content: String) {
    episodic.addEpisode("chat", role, content)
}
fun onToolResult(toolName: String, result: String) {
    episodic.addEpisode("tool_result", "tool", result)
}
```

메모리 시스템은 모든 대화와 도구 결과를 **LLM 외부에서 영속 저장**한다. 이는 KV 캐시가 매 턴 초기화되어도 이전 맥락을 부분적으로 복원할 수 있게 해준다. 하지만 현재는 최근 10개 에피소드의 **요약 버전**만 컨텍스트에 주입하므로, 세부 정보는 손실된다.

---

## 6. 기존 분석 문서에서 컨텍스트 관련 언급 정리

### 6.1 01_tool_calling_system_analysis.md

- **544행**: "컨텍스트 윈도우 낭비: MAX_PROMPT_CHARS=6000(~2000토큰) 하드코딩으로 n_ctx=4096의 절반만 사용" → 높은 우선순위 이슈로 분류
- **278행**: "6000자 하드코딩: n_ctx=4096인 Qwen 모델에서도 n_ctx=2048 호환성을 위해 6000자로 제한"
- **640-661행**: 토큰 기반 컨텍스트 관리 및 스트리밍 생성 방안 제안

### 6.2 03_llm_engine_model_analysis.md

- **324-325행**: "최대 컨텍스트: 32,768 토큰 (모델 지원) vs 4,096 토큰 (앱 설정)"
- **331-348행**: 프롬프트 예산 분석. 실질적으로 1-2턴만 유지 가능
- **455-458행**: "KV 캐시 미재사용 문제: 매 턴마다 전체 KV 캐시를 클리어"
- **709-727행**: KV 캐시 재사용 불가 문제와 개선 방향 (증분 Prefill로 ~7.5초 절약 가능)
- **849-850행**: "nCtx=4096 → 8192-32768 확대, KV 캐시 재사용으로 Prefill 50%+ 절감"

### 6.3 06_android_llama_server_feasibility.md

- **122행**: "KV 캐시: 매 턴 llama_memory_clear() 호출로 전체 초기화"
- **136-173행**: KV 캐시 재사용 구현 방안 (prev_tokens_ 벡터, 공통 접두사 감지, llama_kv_self_seq_rm() 사용)
- **396-404행**: Phase 2 KV 캐시 재사용 구현 계획
- **474행**: 권장 개선 순서: Phase 1 (스트리밍) → Phase 2 (KV 캐시) → Phase 3 (Jinja) → Phase 4 (Tool parsing)

### 6.4 08_android_sandbox_react_feasibility.md

- **291-292행**: n_ctx 기본값 4,096, KV 캐시 타입 q8_0
- **300-324행**: KV 캐시 재사용 유무에 따른 시간 비교 (미사용 ~298초, 재사용 시 ~129초, **57% 절감**)
- **341-379행**: 컨텍스트 윈도우 누적 문제. n_ctx=4096 기준 3턴이 한계, 4턴부터 초과
- **381-420행**: 컨텍스트 요약/압축 전략: 도구 정의 동적 축약, MAX_PROMPT_CHARS=10000으로 확대 제안
- **446행**: "실질적 ReAct 단계: 2-3단계 한계. 4096 토큰 컨텍스트 제약"

---

## 7. 현재 상태 요약 (As-Is)

### 7.1 전체 데이터 흐름

```
사용자 메시지
  ↓
AgenticLoop.run()
  ├── buildSystemPrompt()
  │    ├── CoreMemory.toPromptBlock() [~100 토큰]
  │    ├── "## 필수 규칙" [~50 토큰]
  │    └── ToolRouter.getToolDefinitions() [~300-500 토큰]
  │
  ├── memory.buildContextBlock() [~200-700 토큰]
  │
  ├── 사용자 메시지 / 하트비트 [~50-200 토큰]
  │
  ├── buildPrompt() → ChatML 포맷팅
  │    ├── systemBlock [고정]
  │    ├── historyBlocks [슬라이딩 윈도우, MAX_PROMPT_CHARS=6000]
  │    └── "<|im_start|>assistant" [열린 턴]
  │
  ├── engine.generate(fullPrompt, AGENT, grammar)
  │    ├── NpuLlmEngine.generate()
  │    │    └── nativeGenerate() → C++ LlmEngine.generate()
  │    │         ├── llama_memory_clear() [매번 전체 KV 클리어]
  │    │         ├── llama_tokenize() [전체 프롬프트 재토큰화]
  │    │         ├── llama_decode() × N chunks [전체 prefill]
  │    │         └── 토큰 생성 루프 (max 1024)
  │    │
  │    └── 결과 반환 (도구 호출 JSON 또는 텍스트)
  │
  └── 도구 실행 → 결과 잘라내기(2000자) → 히스토리 추가 → 다음 턴
```

### 7.2 핵심 수치 정리

| 항목 | 현재 값 | 이론적 최적값 | 격차 |
|------|---------|-------------|------|
| n_ctx | 4096 | 4096 (메모리 제약) | - |
| MAX_PROMPT_CHARS | 6000 (~2000 토큰) | ~9000 (~3000 토큰) | **1000 토큰 낭비** |
| maxTokens (AGENT) | 1024 | 512-768 | 256-512 토큰 회수 가능 |
| MAX_TOOL_OUTPUT_CHARS | 2000 | 1500 (요약 전략 시) | - |
| KV 캐시 재사용 | 미사용 (매 턴 클리어) | 접두사 재사용 | **prefill 시간 50%+ 절감** |
| 프롬프트 토큰 정확도 | 문자 수 기반 추정 | 토크나이저 기반 | **부정확** |
| 실질 다단계 루프 | 1턴 (2-Phase) | 2-3턴 (컨텍스트 한계) | 확장 필요 |

---

## 8. 개선 가능한 포인트

### 8.1 즉시 적용 가능 (코드 변경 소규모)

#### P1. MAX_PROMPT_CHARS 동적 계산
```kotlin
// 현재
val MAX_PROMPT_CHARS = 6000

// 개선안: n_ctx 기반 동적 계산
val MAX_PROMPT_CHARS = (modelConfig.nCtx - agentConfig.maxTokens) * 3
// nCtx=4096, maxTokens=1024일 때: (4096 - 1024) * 3 = 9216자 (~3072 토큰)
```

#### P2. AGENT maxTokens 축소
에이전트의 도구 호출 JSON은 200-300 토큰이면 충분. notify_user 메시지도 ~500 토큰이면 충분.
```kotlin
val AGENT = GenerateConfig(maxTokens = 768, ...)  // 1024 → 768으로 축소
// 프롬프트 예산: 4096 - 768 = 3328 토큰으로 256 토큰 추가 확보
```

#### P3. 도구 정의 동적 축약
이미 사용한 도구의 정의를 축약하거나, 현재 Phase에 필요한 도구만 포함.
```kotlin
// Phase 2 (REPORT)에서는 notify_user 도구 정의만 포함
fun getToolDefinitions(phase: String): String = when(phase) {
    "REPORT" -> notifyUserDefinitionOnly()
    else -> fullDefinitions()
}
```

### 8.2 중기 개선 (코드 변경 중규모)

#### P4. KV 캐시 접두사 재사용
C++ 엔진에 prev_tokens_ 벡터를 추가하여 공통 접두사의 KV 캐시를 재활용.
```cpp
// llm_engine.h에 추가
std::vector<llama_token> prev_tokens_;

// generate()에서 변경
auto new_tokens = tokenize(prompt);
int common_len = find_common_prefix(prev_tokens_, new_tokens);
if (common_len > 0) {
    llama_memory_seq_rm(llama_get_memory(ctx_), 0, common_len, -1);
    // common_len 이후만 prefill
} else {
    llama_memory_clear(llama_get_memory(ctx_), true);
}
prev_tokens_ = new_tokens;  // + 생성된 토큰
```

예상 효과: 시스템 프롬프트(~800-1200 토큰)가 매 턴 동일하므로 prefill 시간 **30-50% 절감**.

#### P5. 토크나이저 기반 정확한 토큰 카운팅
C++ 엔진에 토큰 카운트 API를 추가하여 Kotlin에서 정확한 프롬프트 예산 관리.
```kotlin
// LlmEngine에 추가
fun countTokens(text: String): Int = engine.nativeCountTokens(enginePtr, text)

// buildPrompt()에서 사용
val MAX_PROMPT_TOKENS = modelConfig.nCtx - agentConfig.maxTokens
```

#### P6. 도구 결과 LLM 요약
도구 결과가 길 때, 별도 LLM 호출로 요약 후 컨텍스트에 투입.
```kotlin
val summarized = if (result.output.length > 1000) {
    engine.generate("다음을 3줄로 요약:\n${result.output.take(3000)}", 
                    GenerateConfig(maxTokens = 256))
} else result.output
```

주의: 추가 LLM 호출의 시간 비용 (NPU에서 ~5-10초). 도구 결과가 매우 클 때만 선택적 적용.

### 8.3 장기 개선 (아키텍처 변경)

#### P7. 컨텍스트 시프트 통합
rn-completion.cpp의 자동 컨텍스트 시프트 기능을 LlmEngine에 통합. 생성 중 컨텍스트가 가득 차면 중간 토큰을 삭제하고 계속 생성.

#### P8. 메모리 시스템 강화
ProceduralMemory를 프롬프트에 활용하여 자주 사용하는 패턴을 빠르게 인식.
```kotlin
fun buildSystemPrompt(): String = buildString {
    append(core.toPromptBlock())
    // 관련 절차 추가
    val relevant = procedural.getFrequentProcedures(3)
    if (relevant.isNotEmpty()) {
        appendLine("## 학습된 절차")
        relevant.forEach { p ->
            appendLine("- ${p.name}: ${p.steps.joinToString(" → ")}")
        }
    }
}
```

#### P9. 다단계 루프를 위한 Grammar 전환 수정
현재 1턴 1도구 제한(Phase 1 → Phase 2)을 다단계 허용으로 변경.
```kotlin
// 현재: totalToolCalls == 0 → ACTION, 그 외 → REPORT
// 개선: notify_user 호출 전까지 ACTION 유지
val grammar = if (lastToolWasNotifyUser) REPORT_GRAMMAR else ACTION_GRAMMAR
```

---

## 9. 참고 파일 목록

| 파일 | 역할 | 줄 수 |
|------|------|------|
| `npu-llm-sample/app-agent/src/main/java/com/example/npuagent/agent/AgenticLoop.kt` | 에이전틱 루프 핵심 | 306 |
| `npu-llm-sample/app-agent/src/main/java/com/example/npuagent/engine/LlmEngine.kt` | Kotlin LLM 래퍼 | 90 |
| `npu-llm-sample/app-agent/src/main/java/com/example/npuagent/engine/GenerateConfig.kt` | 생성 프리셋 | 46 |
| `npu-llm-sample/app-agent/src/main/java/com/example/npuagent/engine/ModelConfig.kt` | 모델 설정 | 21 |
| `npu-llm-sample/npu-llm-engine/src/main/java/com/example/npullmengine/NpuLlmConfig.kt` | 네이티브 설정 | 93 |
| `npu-llm-sample/npu-llm-engine/src/main/java/com/example/npullmengine/NpuLlmEngine.kt` | 네이티브 엔진 Kotlin | 182 |
| `npu-llm-sample/npu-llm-engine/src/main/cpp/llm_engine.cpp` | C++ 추론 엔진 | 236 |
| `npu-llm-sample/npu-llm-engine/src/main/cpp/llm_engine.h` | C++ 헤더 | 60 |
| `npu-llm-sample/npu-llm-engine/src/main/cpp/llm_jni.cpp` | JNI 브릿지 | 229 |
| `npu-llm-sample/llama-cpp-src/rn-completion.cpp` | llama.cpp KV 캐시 관리 참조 | ~800 |
| `npu-llm-sample/app-agent/src/main/java/com/example/npuagent/agent/tools/ShellTool.kt` | 셸 도구 (출력 제한) | 137 |
| `npu-llm-sample/app-agent/src/main/java/com/example/npuagent/agent/ToolRouter.kt` | 도구 라우터 (정의 생성) | 48 |
| `npu-llm-sample/app-agent/src/main/java/com/example/npuagent/memory/MemoryManager.kt` | 메모리 통합 관리 | 60 |
| `npu-llm-sample/app-agent/src/main/java/com/example/npuagent/memory/CoreMemory.kt` | 장기 기억 | 136 |
| `npu-llm-sample/app-agent/src/main/java/com/example/npuagent/memory/EpisodicMemory.kt` | 에피소드 기억 | 129 |
| `npu-llm-sample/app-agent/src/main/java/com/example/npuagent/memory/ProceduralMemory.kt` | 절차 기억 | 114 |
