# NPU LLM 런타임 인프라 계층 심층 분석

> 분석 일자: 2026-04-06  
> 분석 대상: `npu-llm-engine` 모듈, `npu-llm-sample/app`, `llama-cpp-src`, `cui-llama.rn`

---

## 목차

1. [아키텍처 개요](#1-아키텍처-개요)
2. [npu-llm-engine 모듈 분석](#2-npu-llm-engine-모듈-분석)
3. [llama.cpp 네이티브 빌드 구조](#3-llamacpp-네이티브-빌드-구조)
4. [cui-llama.rn 분석](#4-cui-llamarn-분석)
5. [NPU 가속 메커니즘](#5-npu-가속-메커니즘)
6. [모델 관리](#6-모델-관리)
7. [성능 특성](#7-성능-특성)
8. [빌드 시스템](#8-빌드-시스템)
9. [API 인터페이스](#9-api-인터페이스)
10. [제약 사항](#10-제약-사항)
11. [확장 가능성 - 워치 연동 관점](#11-확장-가능성---워치-연동-관점)

---

## 1. 아키텍처 개요

전체 인프라는 **4계층 스택**으로 구성된다:

```
┌─────────────────────────────────────────────────────────┐
│  에이전트 앱 (app-agent)                                  │
│  Kotlin/Compose UI + 에이전틱 루프                        │
├─────────────────────────────────────────────────────────┤
│  npu-llm-engine 모듈                                     │
│  Kotlin API (NpuLlmEngine) + JNI 래퍼 (llm_jni.cpp)     │
├─────────────────────────────────────────────────────────┤
│  llama.cpp 네이티브 코어                                  │
│  llm_engine.cpp → llama.h → ggml 백엔드                  │
├─────────────────────────────────────────────────────────┤
│  Qualcomm Hexagon NPU 백엔드                             │
│  ggml-hexagon.cpp → htp-drv.cpp → DSP/HTP 하드웨어      │
└─────────────────────────────────────────────────────────┘
```

별도로 **cui-llama.rn**은 React Native 앱에서 동일한 llama.cpp 코어를 **JSI 바인딩**으로 사용하는 프로젝트로, Hexagon NPU 백엔드를 공유한다.

두 프로젝트의 관계:

| 항목 | npu-llm-engine | cui-llama.rn |
|------|---------------|-------------|
| 플랫폼 | Native Android (Kotlin) | React Native (TypeScript + JSI) |
| 브릿지 | JNI (llm_jni.cpp) | JSI (RNLlamaJSI.cpp) |
| llama.cpp 소스 | `llama-cpp-src/` (복사본) | `cpp/` (`LM_` 접두사 적용) |
| NPU 백엔드 | `ggml-hexagon/` | `cpp/ggml-hexagon/` |
| HTP Skel 빌드 | cui-llama.rn에서 빌드 후 복사 | 직접 빌드 |

---

## 2. npu-llm-engine 모듈 분석

### 2.1 모듈 구조

```
npu-llm-engine/
├── build.gradle.kts           # Android Library 모듈 빌드 설정
└── src/main/
    ├── java/com/example/npullmengine/
    │   ├── NpuLlmEngine.kt    # 메인 엔진 API (Kotlin)
    │   ├── NpuLlmConfig.kt    # 설정 데이터 클래스
    │   ├── NpuInitializer.kt  # NPU 초기화 + SoC 감지
    │   └── AppLogger.kt       # 듀얼 로거 (logcat + 파일)
    └── cpp/
        ├── CMakeLists.txt     # 네이티브 빌드 설정
        ├── llm_jni.cpp        # JNI 브릿지
        ├── llm_engine.cpp     # C++ 엔진 래퍼
        ├── llm_engine.h       # 엔진 헤더
        └── native_file_log.h  # C++ 파일 로깅
```

### 2.2 NpuLlmEngine.kt - 메인 엔진 API

NPU 전용 LLM 추론 엔진으로, **CPU/GPU 폴백 없이** Hexagon NPU만 사용한다.

```kotlin
class NpuLlmEngine {
    private var enginePtr: Long = 0L   // 네이티브 엔진 포인터
    private var config: NpuLlmConfig? = null

    val isLoaded: Boolean get() = enginePtr != 0L

    // JNI 네이티브 메서드 선언
    private external fun nativeInit(configJson: String): Long
    private external fun nativeGenerate(
        enginePtr: Long, prompt: String, maxTokens: Int,
        topK: Int, topP: Float, temperature: Float, seed: Int,
        grammar: String
    ): String
    private external fun nativeStop(enginePtr: Long)
    private external fun nativeRelease(enginePtr: Long)
    private external fun nativeGetPerf(enginePtr: Long): String
}
```

**핵심 설계 원칙:**

1. **NPU 전용 모드**: `initializeNpu()`에서 `NpuInitializer.isHexagonSupported()`가 false이면 `UnsupportedOperationException`을 던진다.
2. **싱글톤 HTP 세션**: "HTP sessions are created once per process"로, 모델 교체 시 세션을 재사용한다.
3. **코루틴 기반 비동기**: `init()`과 `generate()` 모두 `suspend fun`으로 `Dispatchers.IO`에서 실행된다.
4. **런타임 샘플링 파라미터 변경**: `updateSamplingParams()`로 모델 리로드 없이 CHAT/TOOL_CALLING 프리셋 전환이 가능하다.

**초기화 시퀀스:**

```
initializeNpu(context)
  → NpuInitializer.isHexagonSupported()   // SoC 감지
  → NpuInitializer.initialize(context)     // HTP 라이브러리 추출 + ADSP_LIBRARY_PATH 설정
  → System.loadLibrary("npullmengine")     // JNI 라이브러리 로드
  → nativeSetLogPath(logFilePath)          // C++ 로거 경로 설정

init(context, config)
  → cfg.validate()                         // 파라미터 유효성 검증
  → nativeInit(cfg.toJson())               // JSON으로 직렬화하여 JNI 전달
    → parseConfig(json)                    // C++에서 JSON 파싱
    → engine->loadModel(cfg)               // llama_model_load_from_file()
    → engine->createContext(cfg)           // llama_init_from_model()
```

### 2.3 NpuLlmConfig.kt - 설정 체계

설정은 JSON으로 직렬화되어 JNI를 통해 C++ 엔진에 전달된다.

```kotlin
data class NpuLlmConfig(
    val modelPath: String,              // GGUF 모델 파일 절대 경로
    val contextSize: Int = 0,           // KV 캐시 크기 (0=자동)
    val batchSize: Int = 0,             // 프롬프트 처리 배치 크기 (0=자동)
    val nThreads: Int = 4,              // CPU 디코드 스레드 수
    val nGpuLayers: Int = 99,           // NPU 오프로드 레이어 (99=전체)
    val maxTokens: Int = 256,           // 생성 최대 토큰
    val topK: Int = 40,                 // Top-K 샘플링
    val topP: Float = 0.9f,             // Top-P 샘플링
    val temperature: Float = 0.8f,      // 온도
    val seed: Int = 42,                 // 랜덤 시드
    val flashAttention: Boolean = true, // Flash Attention 활성화
    val kvCacheType: String = "q8_0",   // KV 캐시 양자화 ("f16", "q8_0", "q4_0")
    val useMlock: Boolean = false,      // 메모리 잠금 (모바일은 false 권장)
)
```

**컨텍스트 크기 자동 결정 로직** (C++ `autoContextSize`):

| 모델 파일 크기 | 자동 설정 컨텍스트 크기 |
|-------------|-------------------|
| >= 3000 MB | 512 |
| >= 1500 MB | 1024 |
| < 1500 MB | 2048 |

**KV 캐시 양자화별 메모리 절감:**

| 타입 | 메모리 사용 | 품질 영향 |
|------|----------|---------|
| `f16` | 100% (기본) | 없음 |
| `q8_0` | ~50% | 미미 |
| `q4_0` | ~25% | 약간 저하 |

### 2.4 NpuInitializer.kt - Hexagon NPU 초기화

NPU 백엔드 초기화는 **네이티브 라이브러리 로드 이전에** 완료되어야 한다. `ADSP_LIBRARY_PATH` 환경 변수가 설정된 상태에서 네이티브 라이브러리의 static initializer가 실행되기 때문이다.

**SoC 감지 로직 (다계층 감지):**

```kotlin
fun isHexagonSupported(): Boolean {
    // 1단계: 알려진 SoC 모델 패턴 매칭
    //   SM8450, SM8550, SM8635, SM8650, SM8750, SM8845, SM8850
    
    // 2단계: Qualcomm 힌트 + Snapdragon 8 시리즈 패턴
    //   SM8xxx 패턴 + "SNAPDRAGON 8" 마케팅명
    
    // 3단계: 폴백 - Qualcomm 힌트 + 코드네임 휴리스틱
    //   taro, kalama, pineapple, sun, lanai
}
```

**HTP 라이브러리 추출:**

앱 assets에 포함된 `ggml-hexagon/*.so` 파일을 앱 내부 저장소로 추출하고, `ADSP_LIBRARY_PATH` 환경 변수를 설정한다.

```kotlin
private val HTP_LIBS = arrayOf(
    "libggml-htp-v69.so", "libggml-htp-v73.so",
    "libggml-htp-v75.so", "libggml-htp-v79.so", "libggml-htp-v81.so"
)
```

각 버전은 Hexagon DSP 아키텍처 버전에 대응:

| HTP 버전 | Hexagon 아키텍처 | 대응 SoC | 마케팅명 |
|---------|----------------|---------|--------|
| v69 | Hexagon v69 | SM8450 | Snapdragon 8 Gen 1 |
| v73 | Hexagon v73 | SM8550 | Snapdragon 8 Gen 2 |
| v75 | Hexagon v75 | SM8650 | Snapdragon 8 Gen 3 |
| v79 | Hexagon v79 | SM8750 | Snapdragon 8 Elite |
| v81 | Hexagon v81 | SM8850 | (차기 플래그십) |

### 2.5 C++ 네이티브 엔진 (llm_engine.cpp)

**LlmEngine 클래스 구조:**

```cpp
class LlmEngine {
    llama_model*   model_    = nullptr;    // 모델 가중치
    llama_context* ctx_      = nullptr;    // 추론 컨텍스트
    llama_sampler* sampler_  = nullptr;    // 샘플링 체인
    std::atomic<bool> stop_flag_{false};   // 중지 플래그
    std::atomic<bool> generating_{false};  // 생성 중 플래그
    PerfInfo perf_{};                      // 성능 메트릭
};
```

**추론 파이프라인 (generate 함수):**

```
1. KV 캐시 클리어 (매 턴 전체 프롬프트 재구성)
   llama_memory_clear(llama_get_memory(ctx_), true)

2. 토큰화
   llama_tokenize(vocab, prompt, ..., true, true)   // add_special=true, parse_special=true

3. 샘플러 체인 구성
   llama_sampler_chain_init(sp)
   ├── [선택] llama_sampler_init_grammar(vocab, grammar, "root")  // GBNF 문법
   ├── llama_sampler_init_top_k(top_k)
   ├── llama_sampler_init_top_p(top_p, 1)
   ├── llama_sampler_init_temp(temperature)
   └── llama_sampler_init_dist(seed)

4. Prefill (프롬프트 처리) - 배치 분할
   for (i = 0; i < n; i += batch_size):
       llama_decode(ctx_, llama_batch_get_one(tokens + i, chunk))
   
5. 토큰 생성 루프
   for (i = 0; i < max_tokens; i++):
       tok = llama_sampler_sample(sampler_, ctx_, -1)
       if (llama_vocab_is_eog(vocab, tok)) break    // EOS 감지
       piece = llama_token_to_piece(vocab, tok, ...)
       result += piece
       if (callback) callback(piece)                 // 스트리밍 콜백
       llama_decode(ctx_, llama_batch_get_one(&tok, 1))
```

**JNI 브릿지 (llm_jni.cpp) 핵심 기능:**

1. **JSON 설정 파싱**: 외부 JSON 라이브러리 없이 자체 구현 (`jsonStr`, `jsonInt`, `jsonFloat`, `jsonBool`)
2. **UTF-8 안전 변환**: `safeNewStringUTF()`에서 4바이트 UTF-8을 Modified UTF-8 서로게이트 쌍으로 변환 (JNI 호환성)
3. **성능 메트릭 JSON 직렬화**: `nativeGetPerf()`에서 `snprintf`로 JSON 문자열 생성

### 2.6 AppLogger - 듀얼 로깅 시스템

Logcat과 파일 로깅을 동시에 수행하며, C++ 네이티브 코드와 동일한 파일(`npu-agent.log`)에 기록한다.

```
Kotlin 앱 코드 → AppLogger.i(tag, msg) → logcat + npu-agent.log
C++ 네이티브  → npu_log::fileLog(...)   → npu-agent.log
```

- 최대 파일 크기: 30MB (초과 시 리셋)
- 파일명: `{filesDir}/npu-agent.log`
- 타임스탬프 형식: `yyyy-MM-dd HH:mm:ss.SSS`

---

## 3. llama.cpp 네이티브 빌드 구조

### 3.1 소스 디렉토리 구조

```
llama-cpp-src/
├── ggml.c / ggml.h              # GGML 텐서 라이브러리 코어
├── ggml-alloc.c                 # 텐서 메모리 할당기
├── ggml-backend.cpp             # 백엔드 추상화 계층
├── ggml-backend-reg.cpp         # 백엔드 레지스트리
├── ggml-quants.c                # 양자화 커널 (Q4_0, Q8_0 등)
├── gguf.cpp                     # GGUF 파일 포맷 파서
├── ggml-cpu/                    # CPU 백엔드
│   ├── *.c / *.cpp              # CPU 연산 커널
│   └── arch/arm/                # ARM64 최적화 (NEON, dotprod, i8mm)
├── ggml-hexagon/                # Hexagon NPU 백엔드 ★
│   ├── ggml-hexagon.cpp         # 메인 백엔드 구현 (120K 줄)
│   ├── htp-drv.cpp              # HTP 드라이버 인터페이스
│   ├── htp-drv.h                # 드라이버 API
│   ├── htp-utils.c/h            # HTP 유틸리티
│   ├── op-desc.h                # 연산 디스크립터
│   └── htp/                     # HTP Skel 라이브러리 빌드
│       ├── main.c               # DSP 측 메인 루프
│       ├── matmul-ops.c         # 행렬 곱 연산 (123K)
│       ├── flash-attn-ops.c     # Flash Attention 연산
│       ├── softmax-ops.c        # Softmax 연산
│       ├── rope-ops.c           # RoPE 위치 인코딩
│       ├── binary-ops.c         # 이진 연산
│       ├── act-ops.c            # 활성화 함수
│       ├── hvx-*.h/c            # HVX (Hexagon Vector Extension) SIMD
│       ├── worker-pool.c/h      # DSP 워커 풀
│       ├── htp_iface.idl        # FastRPC IDL 정의
│       └── cmake-toolchain.cmake # Hexagon 크로스 컴파일 툴체인
├── llama*.cpp                   # llama 모델 코어
├── common/                      # 공통 유틸리티 + Jinja 템플릿
├── rn-llama.cpp                 # React Native llama 래퍼
├── rn-completion.cpp            # 텍스트 완성
├── rn-slot.cpp                  # 슬롯 관리
└── rn-slot-manager.cpp          # 병렬 슬롯 매니저
```

### 3.2 CMake 빌드 설정

`npu-llm-engine/src/main/cpp/CMakeLists.txt`의 주요 설정:

```cmake
# C++17 필수
set(CMAKE_CXX_STANDARD 17)

# CPU 백엔드 + ARM64 최적화
target_compile_options(npullmengine PRIVATE
    -DLM_GGML_USE_CPU
    -DLM_GGML_USE_CPU_REPACK
    -march=armv8.2-a+dotprod+i8mm    # ARM8.2 dotprod + i8mm
    -O3 -DNDEBUG -flto               # LTO 최적화
)

# Hexagon NPU 백엔드 (필수)
target_compile_options(npullmengine PRIVATE -DLM_GGML_USE_HEXAGON)
target_sources(npullmengine PRIVATE
    ${LLAMA_SRC_DIR}/ggml-hexagon/ggml-hexagon.cpp
    ${LLAMA_SRC_DIR}/ggml-hexagon/htp-drv.cpp
    ${HTP_STUB_FILE}                  # IDL stub (사전 생성 필요)
)
```

**Hexagon SDK 의존성:**

```cmake
# HEXAGON_SDK_ROOT 필수 (없으면 빌드 실패)
target_include_directories(npullmengine PRIVATE
    ${HEXAGON_SDK_ROOT}/incs
    ${HEXAGON_SDK_ROOT}/incs/stddef
    ${HEXAGON_SDK_ROOT}/ipc/fastrpc/rpcmem/inc
)

# libcdsprpc.so는 런타임에 dlopen으로 동적 로드
# (Android linker namespace 제약으로 직접 링크 불가)
target_link_libraries(npullmengine PRIVATE dl)
```

### 3.3 심볼 접두사 시스템

cui-llama.rn과 공유되는 소스에서 llama.cpp의 모든 심볼은 `LM_`/`lm_` 접두사가 적용된다:

```
ggml_*            → lm_ggml_*
llama_*           → llama_*  (npu-llm-engine에서는 원본 유지)
GGML_TYPE_Q8_0    → LM_GGML_TYPE_Q8_0
GGML_USE_HEXAGON  → LM_GGML_USE_HEXAGON
```

---

## 4. cui-llama.rn 분석

### 4.1 아키텍처 개요

```
TypeScript API (src/index.ts)
    ↓ JSI 바인딩 (global function)
C++ JSI 브릿지 (cpp/jsi/RNLlamaJSI.cpp)
    ↓
C++ 코어 (rn-llama.cpp, rn-completion.cpp)
    ↓
llama.cpp (LM_ 접두사)
    ↓
ggml 백엔드 (CPU / Hexagon / OpenCL)
```

### 4.2 TypeScript API (src/index.ts)

JSI 바인딩 설치 과정:

```typescript
export const installJsi = async () => {
  // 1. TurboModule을 통해 네이티브 install() 호출
  const installed = await RNLlama.install()
  // 2. 네이티브에서 global에 등록한 JSI 함수들을 수거
  bindJsiFromGlobal()
}
```

JSI에 등록되는 주요 함수들:

```typescript
const jsiBindingKeys = [
  'llamaInitContext',          // 모델 로드 + 컨텍스트 생성
  'llamaReleaseContext',       // 컨텍스트 해제
  'llamaCompletion',           // 텍스트 생성
  'llamaStopCompletion',       // 생성 중단
  'llamaGetFormattedChat',     // 채팅 포맷팅 (Jinja 지원)
  'llamaTokenize',             // 토큰화
  'llamaDetokenize',           // 디토큰화
  'llamaEmbedding',            // 임베딩 추출
  'llamaRerank',               // 리랭킹
  'llamaBench',                // 벤치마크
  'llamaQueueCompletion',      // 병렬 큐 완성
  'llamaInitMultimodal',       // 멀티모달 초기화
  // ... 총 30+ 함수
]
```

### 4.3 LlamaContext 클래스

상위 앱이 사용하는 메인 인터페이스:

```typescript
export class LlamaContext {
  id: number                        // 컨텍스트 ID
  gpu: boolean                      // GPU 사용 여부
  devices: string[]                 // 활성 디바이스
  model: { desc, size, nParams, chatTemplates, ... }

  // 핵심 메서드
  async completion(params, callback?)   // 텍스트 생성 (스트리밍)
  async getFormattedChat(messages, ...) // OAI 호환 채팅 포맷팅
  async tokenize(text)                  // 토큰화
  async embedding(text)                 // 임베딩

  // 병렬 처리 네임스페이스
  parallel = {
    completion(params, onToken?)        // 비동기 큐 완성
    embedding(text, params?)            // 비동기 큐 임베딩
    rerank(query, documents, params?)   // 비동기 큐 리랭킹
    enable(config?)                     // 병렬 모드 활성화
    getStatus()                         // 병렬 상태 조회
  }
}
```

**컨텍스트 생성 파라미터** (`NativeContextParams`):

```typescript
{
  model: string,                    // 모델 파일 경로
  n_ctx?: number,                   // 컨텍스트 크기
  n_batch?: number,                 // 배치 크기
  n_parallel?: number,              // 병렬 시퀀스 수 (기본 8)
  n_threads?: number,               // CPU 스레드 수
  n_gpu_layers?: number,            // GPU/NPU 오프로드 레이어
  flash_attn_type?: string,         // Flash Attention 타입
  cache_type_k?: string,            // K 캐시 양자화
  cache_type_v?: string,            // V 캐시 양자화
  lora?: string,                    // LoRA 어댑터 경로
  cpu_mask?: string,                // CPU 어피니티 마스크
  devices?: string[],               // 백엔드 디바이스 선택
}
```

### 4.4 Android 네이티브 로더 (RNLlama.java)

cui-llama.rn의 Android 네이티브 로더는 **계단식 라이브러리 선택**을 수행한다:

```java
// CPU 기능 감지에 따른 라이브러리 선택 우선순위
if (hasDotProd && hasI8mm && hasHexagon && hasAdreno) {
    // 최적: dotprod + i8mm + Hexagon NPU + OpenCL GPU
    tryLoadLibrary("rnllama_jni_v8_2_dotprod_i8mm_hexagon_opencl");
}
if (hasDotProd && hasI8mm) {
    tryLoadLibrary("rnllama_jni_v8_2_dotprod_i8mm");
}
if (hasDotProd) {
    tryLoadLibrary("rnllama_jni_v8_2_dotprod");
}
// ... 폴백 체인
```

HTP 라이브러리 추출 과정도 npu-llm-engine과 동일하지만, 디렉토리 해상도가 더 유연하다:

```java
File[] candidates = {
    context.getDir("rnllama-htp", MODE_PRIVATE),
    new File(context.getFilesDir(), "rnllama-htp"),
    new File(context.getCodeCacheDir(), "rnllama-htp"),
    new File(context.getCacheDir(), "rnllama-htp"),
    new File(context.getExternalFilesDir(null), "rnllama-htp")
};
```

### 4.5 주요 차이점: npu-llm-engine vs cui-llama.rn

| 특성 | npu-llm-engine | cui-llama.rn |
|------|---------------|-------------|
| API 복잡도 | 단순 (init/generate/stop/release) | 풍부 (30+ JSI 함수) |
| 병렬 디코딩 | 미지원 | 슬롯 기반 병렬 지원 |
| 스트리밍 | 콜백 기반 (C++ 내부) | JSI 콜백 (JS까지 전달) |
| 멀티모달 | 미지원 | 비전/오디오 지원 |
| Tool Calling | 문법 기반 (GBNF grammar) | Jinja + 문법 + 자동 파싱 |
| LoRA | 미지원 | 런타임 로드/언로드 |
| TTS | 미지원 | OuteTTS 지원 |
| 모델 벤치마크 | PerfInfo만 | 상세 벤치마크 API |
| 세션 관리 | 없음 (매 턴 캐시 클리어) | save/load 지원 |

---

## 5. NPU 가속 메커니즘

### 5.1 Qualcomm Hexagon HTP 아키텍처

Hexagon Tensor Processor(HTP)는 Qualcomm의 NPU 유닛으로, ggml 백엔드로 통합된다.

**통신 구조:**

```
Android 앱 프로세스 (HLOS)
    ↓ FastRPC (Inter-Processor Communication)
Hexagon DSP/HTP 프로세서
    ↓ HVX (Hexagon Vector Extensions)
연산 실행 (matmul, softmax, RoPE, ...)
```

**ggml-hexagon.cpp 핵심 구조:**

```cpp
// 백엔드 세션 (프로세스당 N개)
struct lm_ggml_hexagon_session {
    remote_handle64  handle;        // FastRPC 핸들
    dspqueue_t       queue;         // DSP 비동기 큐
    uint32_t         session_id;    // HTP 세션 ID
    uint32_t         domain_id;     // DSP 도메인 ID
    std::atomic<int> op_pending;    // 대기 중 연산 수
};

// 연산 큐잉 (비동기)
void enqueue(htp_general_req &req, dspqueue_buffer *bufs, uint32_t n_bufs, bool sync) {
    op_pending++;  // 원자적 증가
    dspqueue_write(queue, 0, n_bufs, bufs, sizeof(req), &req, DSPQUEUE_TIMEOUT);
    if (sync) flush();  // 동기 모드면 즉시 대기
}

// 응답 대기 (flush)
void flush() {
    while (op_pending) {
        dspqueue_read(queue, &flags, HTP_MAX_PACKET_BUFFERS, &n_bufs, bufs, ...);
        // 응답 처리
        op_pending--;
    }
}
```

### 5.2 DSP 측 연산 구현

`htp/` 디렉토리에 Hexagon DSP에서 실행되는 실제 연산 커널이 구현되어 있다:

| 파일 | 크기 | 연산 |
|-----|------|------|
| `matmul-ops.c` | 123K | 행렬 곱 (핵심 연산, 가장 큼) |
| `flash-attn-ops.c` | 27K | Flash Attention |
| `act-ops.c` | 37K | 활성화 함수 (SiLU, GELU 등) |
| `binary-ops.c` | 37K | 이진 연산 (add, mul 등) |
| `softmax-ops.c` | 16K | Softmax |
| `rope-ops.c` | 20K | RoPE 위치 인코딩 |
| `unary-ops.c` | 15K | 단항 연산 |
| `hvx-utils.c` | 37K | HVX SIMD 유틸리티 |

**HVX (Hexagon Vector Extension) 활용:**

```
hvx-arith.h   → 벡터 산술 연산 (23K)
hvx-base.h    → 기본 HVX 타입 정의
hvx-copy.h    → 벡터 메모리 복사 (14K)
hvx-div.h     → 벡터 나누기
hvx-exp.h/c   → 벡터 지수 함수
hvx-sigmoid.h/c → 벡터 시그모이드
hvx-sqrt.h    → 벡터 제곱근
hvx-scale.h   → 벡터 스케일링
hvx-reduce.h  → 벡터 리덕션
```

### 5.3 HTP 드라이버 인터페이스 (htp-drv.cpp)

FastRPC API를 동적 로딩(dlopen)으로 접근한다:

```cpp
// 런타임에 libcdsprpc.so에서 함수 포인터 획득
rpcmem_alloc_pfn  = dlsym("rpcmem_alloc");
rpcmem_free_pfn   = dlsym("rpcmem_free");
dspqueue_create_pfn = dlsym("dspqueue_create");
dspqueue_write_pfn  = dlsym("dspqueue_write");
dspqueue_read_pfn   = dlsym("dspqueue_read");
remote_handle64_open_pfn = dlsym("remote_handle64_open");
```

**IDL 인터페이스 (htp_iface.idl):**

Hexagon SDK의 QAIC 컴파일러로 `htp_iface.idl`에서 `htp_iface_stub.c`를 생성한다. 이것이 HLOS(Android) 측 RPC 스텁이다.

### 5.4 세션 수 관리

환경 변수 `LM_GGML_HEXAGON_NDEV`로 HTP 세션 수를 제어한다:

```kotlin
// npu-llm-engine: 동적 설정 가능
fun setSessionCount(ndev: Int) {
    Os.setenv("LM_GGML_HEXAGON_NDEV", ndev.toString(), true)
}

// npu-llm-sample/app: 고정 16세션
Os.setenv("LM_GGML_HEXAGON_NDEV", "16", true)
```

---

## 6. 모델 관리

### 6.1 모델 레지스트리

`ModelRegistry.kt`에 지원 모델이 하드코딩되어 있다:

| 모델 ID | 파라미터 | 양자화 | 파일 크기 | 설명 |
|---------|---------|-------|---------|------|
| `qwen2.5-0.5b` | 0.5B | Q4_0 | 350 MB | NPU 테스트용 초경량 |
| `qwen2.5-1.5b` | 1.5B | Q4_0 | 1000 MB | 경량 다국어 (한국어 포함) |
| `qwen2.5-3b` | 3B | Q4_0 | 1820 MB | **NPU 최적 크기, 한국어 우수 (권장)** |
| `llama-3.2-1b` | 1B | Q4_0 | 770 MB | Meta 모바일 최적화, 128K 문맥 |
| `llama-3.2-3b` | 3B | Q4_0 | 1920 MB | Hexagon 기본 타겟 모델 |
| `phi-4-mini` | 3.8B | Q4_K_M | 2330 MB | 추론/수학 강점, MIT 라이선스 |
| `gemma-3-1b` | 1B | Q4_0 | 600 MB | Google QAT 최적화 |
| `smollm2-1.7b` | 1.7B | Q4_0 | 1000 MB | HuggingFace 초경량 |
| `yi-1.5-6b` | 6B | Q4_K_M | 3480 MB | NPU 완전 오프로드 가능 최대 모델 |

### 6.2 모델 다운로드 메커니즘

`ModelDownloader.kt`에서 HuggingFace GGUF 파일을 직접 다운로드한다:

```kotlin
object ModelDownloader {
    // 모델 저장 경로: {filesDir}/models/{filename}
    fun getModelDir(context: Context): File = File(context.filesDir, "models")
    
    suspend fun download(context: Context, model: ModelInfo, onProgress: (Float) -> Unit): Result<File> {
        // 1. 기존 파일 확인 (이미 다운로드 완료면 스킵)
        // 2. .tmp 파일로 다운로드 (8KB 버퍼)
        // 3. 완료 후 원본 파일명으로 rename (원자적 교체)
        // 4. 실패 시 .tmp 파일 삭제
    }
}
```

**다운로드 특성:**
- 연결 타임아웃: 30초
- 읽기 타임아웃: 60초
- 리디렉트 자동 추적 (`instanceFollowRedirects = true`)
- 진행률 콜백: `onProgress(downloadedBytes / totalBytes)`
- User-Agent: `npu-llm-sample/1.0`

### 6.3 모델 로딩 / 스위칭

**npu-llm-engine에서의 모델 스위칭:**

```kotlin
// 이전 모델 해제 + 새 모델 로드 (HTP 세션 재사용)
suspend fun init(context: Context, cfg: NpuLlmConfig): Boolean {
    if (enginePtr != 0L) {
        nativeRelease(enginePtr)   // 이전 엔진 해제
        enginePtr = 0L
    }
    cfg.validate()
    enginePtr = nativeInit(cfg.toJson())  // 새 모델 로드
}
```

C++ 측에서의 모델 로딩:

```cpp
bool LlmEngine::loadModel(const EngineConfig& config) {
    llama_backend_init();
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = config.n_gpu_layers;  // 99 = 전체 NPU 오프로드
    mp.use_mlock = config.use_mlock;
    model_ = llama_model_load_from_file(config.model_path.c_str(), mp);
}
```

---

## 7. 성능 특성

### 7.1 성능 메트릭 수집

```cpp
struct PerfInfo {
    float prompt_tok_per_sec;     // Prefill 속도 (토큰/초)
    float gen_tok_per_sec;        // 생성 속도 (토큰/초)
    int   n_prompt_tokens;        // 프롬프트 토큰 수
    int   n_generated_tokens;     // 생성된 토큰 수
    float load_time_ms;           // 모델 로드 시간 (ms)
};
```

Kotlin API에서의 성능 조회:

```kotlin
data class PerfInfo(
    val ppTokPerSec: Float = 0f,      // Prefill tok/s
    val tgTokPerSec: Float = 0f,      // Token generation tok/s
    val nPromptTokens: Int = 0,
    val nGeneratedTokens: Int = 0,
    val loadTimeMs: Float = 0f
)

val perf = engine.getPerf()
// perf.tgTokPerSec → 실제 토큰 생성 속도
```

### 7.2 메모리 최적화

**KV 캐시 양자화 (기본 q8_0):**

```cpp
int kv_type = resolveGgmlType(config.kv_cache_type);
// "q8_0" → LM_GGML_TYPE_Q8_0 (메모리 50% 절감)
// "q4_0" → LM_GGML_TYPE_Q4_0 (메모리 75% 절감)
cp.type_k = static_cast<lm_ggml_type>(kv_type);
cp.type_v = static_cast<lm_ggml_type>(kv_type);
```

**Flash Attention:**

```cpp
if (config.flash_attention) {
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
}
// 컴퓨트 버퍼 메모리 감소 효과
```

**자동 컨텍스트/배치 크기:**

```cpp
// 큰 모델 → 작은 컨텍스트 (메모리 절약)
static int autoContextSize(const std::string& path) {
    int64_t mb = file_size / (1024 * 1024);
    if (mb >= 3000) return 512;   // 6B 모델 → 512 토큰
    if (mb >= 1500) return 1024;  // 3B 모델 → 1024 토큰
    return 2048;                   // 소형 모델 → 2048 토큰
}

// 배치 크기도 컨텍스트에 맞춤
uint32_t batch = (n_ctx <= 512) ? 256 : 512;
```

### 7.3 NPU vs CPU 성능 비교 (예상치)

> 아래는 Qualcomm Hexagon NPU 가속이 적용된 경우의 일반적 성능 범위.
> 실제 값은 모델, 프롬프트 길이, 디바이스에 따라 다름.

| 지표 | CPU만 (4 스레드) | NPU 가속 | 비고 |
|------|---------------|---------|------|
| Prefill (3B, Q4_0) | ~50 tok/s | ~200+ tok/s | NPU에서 matmul 오프로드 |
| Generation (3B, Q4_0) | ~15-20 tok/s | ~30-50 tok/s | 디코드는 메모리 바운드 |
| 모델 로드 | ~2-5초 | ~2-5초 | I/O 바운드 (동일) |
| 메모리 (3B, q8_0 KV) | ~2.5 GB | ~2.5 GB | 모델 가중치는 동일 |

---

## 8. 빌드 시스템

### 8.1 Gradle 멀티모듈 구조

```
npu-llm-sample/
├── settings.gradle.kts
│   include(":app")              # 기본 LLM 샘플 앱
│   include(":app-agent")        # 에이전트 앱 (NPU 엔진 사용)
│   include(":npu-llm-engine")   # NPU LLM 엔진 라이브러리 ★
├── build.gradle.kts
│   com.android.application v8.7.0
│   org.jetbrains.kotlin.android v2.0.21
│   org.jetbrains.kotlin.plugin.compose v2.0.21
└── llama-cpp-src/               # 공유 네이티브 소스
```

### 8.2 npu-llm-engine 모듈 빌드 설정

```kotlin
// build.gradle.kts
android {
    namespace = "com.example.npullmengine"
    compileSdk = 35
    defaultConfig {
        minSdk = 28                    // Android 9.0 Pie 이상
        ndk { abiFilters += "arm64-v8a" }  // ARM64 전용
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DANDROID_ARM_NEON=TRUE",
                    "-DHEXAGON_SDK_ROOT=$hexagonSdk"  // Hexagon SDK 경로
                )
                cppFlags += "-std=c++17"
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}
```

### 8.3 빌드 스크립트 체인

전체 빌드 프로세스:

```
1. setup-env.sh           → Hexagon SDK 다운로드/설치
2. build-htp-skel.sh      → HTP Skel 라이브러리 빌드 (Docker 또는 네이티브)
3. build-apk.sh           → Gradle APK 빌드
```

**setup-env.sh:**

```bash
# Hexagon SDK v6.4.0.2 다운로드 및 설치
HEXAGON_SDK_VERSION="6.4.0.2"
HEXAGON_TOOLS_VERSION="19.0.04"
ANDROID_NDK_VERSION="27.2.12479018"

# 환경 변수 설정
export HEXAGON_SDK_ROOT="$HOME/.hexagon-sdk/6.4.0.2"
export HEXAGON_TOOLS_ROOT="$HEXAGON_SDK_ROOT/tools/HEXAGON_Tools/19.0.04"
```

**build-htp-skel.sh:**

```bash
# Docker 빌드 (권장) - Hexagon 크로스 컴파일러가 포함된 이미지 사용
DOCKER_IMAGE="ghcr.io/snapdragon-toolchain/arm64-android:v0.3"

# DSP 버전별 빌드 (v75 = Snapdragon 8 Gen 3, v79 = Snapdragon 8 Elite)
DSP_VERSIONS="v75 v79"

# 빌드 결과물: libggml-htp-v75.so, libggml-htp-v79.so
# → app/src/main/assets/ggml-hexagon/ 에 복사
```

**빌드 결과물 배치:**

```
app/src/main/assets/ggml-hexagon/
├── libggml-htp-v69.so    # Snapdragon 8 Gen 1
├── libggml-htp-v73.so    # Snapdragon 8 Gen 2
├── libggml-htp-v75.so    # Snapdragon 8 Gen 3
├── libggml-htp-v79.so    # Snapdragon 8 Elite
└── libggml-htp-v81.so    # 차기 플래그십
```

---

## 9. API 인터페이스

### 9.1 npu-llm-engine Kotlin API

상위 에이전트 앱이 사용하는 API:

```kotlin
// ── 초기화 ──────────────────────────────────────
NpuLlmEngine.initializeNpu(context)           // NPU 백엔드 초기화 (1회)

val engine = NpuLlmEngine()
val config = NpuLlmConfig(
    modelPath = "/data/.../model.gguf",
    contextSize = 1024,
    maxTokens = 256,
    flashAttention = true,
    kvCacheType = "q8_0"
)
engine.init(context, config)                   // 모델 로드

// ── 추론 ────────────────────────────────────────
val result = engine.generate(prompt, maxTokens = 512, grammar = "")
// grammar 파라미터로 GBNF 문법 강제 가능 (Tool Calling용)

// ── 런타임 조정 ────────────────────────────────
engine.updateSamplingParams(topK=10, topP=0.5f, temperature=0.1f, seed=42)
// 모델 리로드 없이 샘플링 변경 (CHAT ↔ TOOL_CALLING 전환)

// ── 성능 조회 ──────────────────────────────────
val perf = engine.getPerf()
println("생성 속도: ${perf.tgTokPerSec} tok/s")

// ── 중지/해제 ──────────────────────────────────
engine.stop()                                  // 생성 중단
engine.release()                               // 리소스 해제
```

### 9.2 cui-llama.rn TypeScript API

React Native 앱이 사용하는 API:

```typescript
// ── 초기화 ──────────────────────────────────────
await installJsi()
const context = await initLlama({
  model: '/path/to/model.gguf',
  n_ctx: 2048,
  n_gpu_layers: 99,
  flash_attn_type: 'on',
  cache_type_k: 'q8_0',
  cache_type_v: 'q8_0',
  n_threads: 4,
})

// ── 텍스트 생성 (스트리밍) ───────────────────────
const result = await context.completion(
  {
    messages: [
      { role: 'system', content: 'You are helpful.' },
      { role: 'user', content: 'Hello' }
    ],
    n_predict: 256,
    temperature: 0.8,
    top_k: 40,
    top_p: 0.9,
    jinja: true,
    tools: [...],              // Tool Calling 지원
  },
  (data) => {
    // 토큰 스트리밍 콜백
    console.log(data.token)
    // data.tool_calls, data.reasoning_content 등 파싱된 결과
  }
)

// ── 병렬 디코딩 ──────────────────────────────────
await context.parallel.enable({ n_parallel: 4 })
const { requestId, promise, stop } = await context.parallel.completion(
  params,
  (reqId, data) => console.log(`[${reqId}] ${data.token}`)
)
const finalResult = await promise

// ── 임베딩 ──────────────────────────────────────
const { embedding } = await context.embedding("text to embed")

// ── 벤치마크 ────────────────────────────────────
const bench = await context.bench(512, 128, 1, 4)
// bench.speedPp → Prefill 속도, bench.speedTg → 생성 속도

// ── 해제 ────────────────────────────────────────
await context.release()
```

### 9.3 npu-llm-sample 기본 앱 API (LlmEngine.kt)

구형(simpler) API로, npu-llm-engine의 전신:

```kotlin
class LlmEngine {
    suspend fun loadModel(modelPath: String): Boolean
    suspend fun generate(prompt: String, maxTokens: Int = 256): String
    fun stop()
    fun release()
    fun getPerf(): PerfInfo
}
```

npu-llm-engine 대비 차이점:
- 설정 간소화 (모델 경로만 받음, 나머지 하드코딩)
- 문법 파라미터 미지원
- 샘플링 파라미터 런타임 변경 불가
- 에러 처리가 문자열 반환 (`"[오류: 모델 미로딩]"`)

---

## 10. 제약 사항

### 10.1 모델 크기 제한

| 제약 | 값 | 근거 |
|-----|---|------|
| NPU 완전 오프로드 최대 | ~6B (Q4_K_M) | Yi-1.5-6B가 레지스트리 최대 모델 |
| 실용적 권장 | 3B (Q4_0) | "NPU 최적 크기"로 명시 |
| 파일 크기 최대 | ~3.5 GB | 모바일 저장소 제한 |
| 컨텍스트 크기 | 512~2048 | 모델 크기에 따라 자동 조절 |
| 최대 생성 토큰 | 4096 | `NpuLlmConfig.validate()` 제한 |

### 10.2 NPU 호환성

**지원 디바이스 (SoC 패턴 기반):**

```
SM8450 → Snapdragon 8 Gen 1 (taro)
SM8550 → Snapdragon 8 Gen 2 (kalama)
SM8635 → Snapdragon 8s Gen 3
SM8650 → Snapdragon 8 Gen 3 (pineapple)
SM8750 → Snapdragon 8 Elite (sun)
SM8845 → (차기)
SM8850 → (차기, lanai)
```

**비지원 환경:**
- Snapdragon 7 시리즈 이하
- MediaTek, Samsung Exynos, Google Tensor
- x86/x86_64 에뮬레이터
- 32비트 ARM 디바이스

### 10.3 알려진 기술 제약

1. **KV 캐시 재사용 불가**: 매 생성 턴마다 `llama_memory_clear()`로 전체 KV 캐시를 클리어한다. 멀티턴 대화에서 이전 컨텍스트를 캐싱하지 못해 매번 전체 프롬프트를 재처리해야 한다.

   ```cpp
   // llm_engine.cpp
   llama_memory_clear(llama_get_memory(ctx_), true);
   // "Our app reconstructs the full prompt each turn, so old cache is invalid."
   ```

2. **단일 생성 스레드**: `generating_` 원자 변수로 동시 생성을 차단한다. 동시에 1개의 추론만 가능하다.

   ```cpp
   if (generating_.load()) { LOGE("generate: busy"); return ""; }
   ```

3. **스트리밍 미노출**: C++ 엔진에 `token_callback` 파라미터가 있으나, JNI 레벨에서 `nativeGenerate`는 완성된 문자열만 반환한다. 토큰 단위 스트리밍이 Kotlin API에 노출되지 않는다.

4. **Hexagon SDK 빌드 의존성**: `HEXAGON_SDK_ROOT`가 없으면 빌드 자체가 실패한다 (`FATAL_ERROR`). CI/CD에서 Hexagon SDK 설치가 필수이다.

5. **UTF-8/Modified UTF-8 변환**: JNI의 Modified UTF-8 제약으로 4바이트 유니코드(이모지 등)를 서로게이트 쌍으로 변환해야 한다. `safeNewStringUTF()`에서 처리하지만 성능 오버헤드가 있다.

6. **세션 수 하드코딩**: `LM_GGML_HEXAGON_NDEV=16`이 여러 곳에 하드코딩되어 있어, 디바이스별 최적화가 어렵다.

---

## 11. 확장 가능성 - 워치 연동 관점

### 11.1 실시간 스트리밍 가능성

**현재 상태:**
- C++ 엔진에 `std::function<bool(const std::string&)> token_callback`이 이미 구현되어 있다.
- JNI 레이어에서 콜백이 노출되지 않아 Kotlin API에서 스트리밍 불가.

**확장 방안:**
```kotlin
// 제안: JNI 콜백을 통한 스트리밍 API
suspend fun generateStream(
    prompt: String,
    onToken: (String) -> Boolean,  // false 반환 시 중단
    maxTokens: Int = 0,
    grammar: String = ""
)
```

구현 시 JNI에서 `jobject` 콜백을 C++ `token_callback`에 연결하면 된다.

### 11.2 저지연 추론 최적화

**워치 연동 시나리오에서의 지연 구성:**

```
[스마트워치] → [BLE] → [스마트폰 에이전트 앱] → [NPU 추론] → [BLE] → [워치]
    요청          ~20ms       수신/전처리              ~50-300ms        ~20ms     응답
                                                    (토큰 생성 시간)
```

**지연 최적화 포인트:**

1. **KV 캐시 유지**: 현재 매 턴 클리어 → 이전 컨텍스트 캐싱으로 Prefill 시간 제거 가능.
   예: 1000 토큰 프롬프트 Prefill이 ~200ms인데, 캐시 재사용 시 0ms.

2. **작은 모델 + 짧은 응답**: 워치 시나리오에서 0.5B~1.5B 모델로 20-50 토큰 응답이면 첫 토큰까지 ~50ms, 전체 ~200ms 내 완료 가능.

3. **토큰 스트리밍**: 첫 토큰을 BLE로 즉시 전송하면 체감 지연을 대폭 줄일 수 있다.

4. **프롬프트 압축**: 워치 쿼리는 짧으므로 시스템 프롬프트를 최소화하고, 사전 토큰화된 프롬프트 캐시 활용.

### 11.3 BLE 연동 아키텍처 제안

```
┌──────────────┐     BLE GATT      ┌────────────────────────────┐
│  스마트워치    │ ←────────────→  │  스마트폰                     │
│              │   Characteristic   │  ┌─────────────────────┐   │
│  요청 전송    │ ──── Write ───→  │  │ BLE Service          │   │
│              │                    │  │  ↓                   │   │
│  토큰 수신    │ ← Notification ── │  │ Agent Controller     │   │
│  (스트리밍)   │                    │  │  ↓                   │   │
│              │                    │  │ NpuLlmEngine         │   │
│  결과 표시    │                    │  │  ↓                   │   │
│              │                    │  │ Hexagon NPU          │   │
└──────────────┘                    │  └─────────────────────┘   │
                                    └────────────────────────────┘
```

**BLE 전송 최적화:**
- BLE 5.0 MTU: 최대 251 바이트 → 토큰 단위 전송에 충분
- Notification 모드로 토큰 스트리밍 (지연 ~10-15ms per notification)
- 압축/배치 전송: 여러 토큰을 모아서 전송하여 BLE 오버헤드 감소

### 11.4 현재 인프라의 워치 연동 적합성 평가

| 항목 | 평가 | 상세 |
|------|------|------|
| NPU 추론 속도 | 적합 | 3B 모델 기준 ~30-50 tok/s는 워치 UX에 충분 |
| 첫 토큰 지연 | 개선 필요 | KV 캐시 미재사용으로 Prefill 시간 추가 |
| 스트리밍 | 개선 필요 | JNI 콜백 미노출, Kotlin API 확장 필요 |
| 메모리 사용 | 양호 | q8_0 KV 캐시 + Flash Attention으로 최적화됨 |
| 모델 크기 | 적합 | 0.5B~3B 모델이 워치 시나리오에 적절 |
| 안정성 | 양호 | stop_flag 기반 생성 중단, 에러 핸들링 구현됨 |
| 전력 효율 | 양호 | NPU는 CPU 대비 와트당 성능이 높음 |
| 동시 처리 | 제한 | 단일 추론만 가능, 워치 + 앱 동시 요청 불가 |

### 11.5 권장 확장 로드맵

1. **단기 (1-2주)**: JNI 콜백을 통한 토큰 스트리밍 API 노출
2. **단기 (1-2주)**: BLE GATT 서비스 프로토타입 (요청/응답 Characteristic)
3. **중기 (2-4주)**: KV 캐시 재사용으로 멀티턴 Prefill 최적화
4. **중기 (2-4주)**: 워치 전용 경량 프롬프트 템플릿 + 응답 압축
5. **장기 (1-2개월)**: 요청 큐잉으로 워치 + 앱 동시 요청 지원

---

## 부록: 파일 참조

### npu-llm-engine 모듈
- `/home/siusiu/sandbox3/npu-llm-sample/npu-llm-engine/src/main/java/com/example/npullmengine/NpuLlmEngine.kt`
- `/home/siusiu/sandbox3/npu-llm-sample/npu-llm-engine/src/main/java/com/example/npullmengine/NpuLlmConfig.kt`
- `/home/siusiu/sandbox3/npu-llm-sample/npu-llm-engine/src/main/java/com/example/npullmengine/NpuInitializer.kt`
- `/home/siusiu/sandbox3/npu-llm-sample/npu-llm-engine/src/main/java/com/example/npullmengine/AppLogger.kt`
- `/home/siusiu/sandbox3/npu-llm-sample/npu-llm-engine/src/main/cpp/llm_engine.cpp`
- `/home/siusiu/sandbox3/npu-llm-sample/npu-llm-engine/src/main/cpp/llm_jni.cpp`
- `/home/siusiu/sandbox3/npu-llm-sample/npu-llm-engine/src/main/cpp/CMakeLists.txt`
- `/home/siusiu/sandbox3/npu-llm-sample/npu-llm-engine/build.gradle.kts`

### npu-llm-sample 기본 앱
- `/home/siusiu/sandbox3/npu-llm-sample/app/src/main/java/com/example/npullm/LlmEngine.kt`
- `/home/siusiu/sandbox3/npu-llm-sample/app/src/main/java/com/example/npullm/ModelRegistry.kt`
- `/home/siusiu/sandbox3/npu-llm-sample/app/src/main/java/com/example/npullm/NpuInitializer.kt`
- `/home/siusiu/sandbox3/npu-llm-sample/app/src/main/java/com/example/npullm/ModelDownloader.kt`

### Hexagon NPU 백엔드
- `/home/siusiu/sandbox3/npu-llm-sample/llama-cpp-src/ggml-hexagon/ggml-hexagon.cpp`
- `/home/siusiu/sandbox3/npu-llm-sample/llama-cpp-src/ggml-hexagon/htp-drv.cpp`
- `/home/siusiu/sandbox3/npu-llm-sample/llama-cpp-src/ggml-hexagon/CMakeLists.txt`
- `/home/siusiu/sandbox3/npu-llm-sample/llama-cpp-src/ggml-hexagon/htp/` (DSP 커널 소스)

### cui-llama.rn
- `/home/siusiu/sandbox3/cui-llama.rn/src/index.ts`
- `/home/siusiu/sandbox3/cui-llama.rn/src/types.ts`
- `/home/siusiu/sandbox3/cui-llama.rn/src/NativeRNLlama.ts`
- `/home/siusiu/sandbox3/cui-llama.rn/android/src/main/java/com/rnllama/RNLlama.java`
- `/home/siusiu/sandbox3/cui-llama.rn/android/src/main/java/com/rnllama/RNLlamaModule.java`

### 빌드 스크립트
- `/home/siusiu/sandbox3/npu-llm-sample/build-scripts/setup-env.sh`
- `/home/siusiu/sandbox3/npu-llm-sample/build-scripts/build-htp-skel.sh`
- `/home/siusiu/sandbox3/npu-llm-sample/build-scripts/build-apk.sh`
- `/home/siusiu/sandbox3/npu-llm-sample/settings.gradle.kts`
- `/home/siusiu/sandbox3/npu-llm-sample/build.gradle.kts`
