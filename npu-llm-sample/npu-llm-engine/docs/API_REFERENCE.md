# NPU LLM Engine API 레퍼런스

> **패키지**: `com.example.npullmengine`
>
> Qualcomm Hexagon NPU 전용 LLM 추론 엔진 라이브러리.
> CPU/GPU 폴백 없이 NPU에서만 동작합니다.

---

## 목차

1. [NpuLlmConfig](#1-npullmconfig)
2. [NpuLlmEngine](#2-npullmengine)
3. [PerfInfo](#3-perfinfo)
4. [NpuInitializer](#4-npuinitializer)
5. [예외 처리](#5-예외-처리)
6. [전체 사용 예시](#6-전체-사용-예시)

---

## 1. NpuLlmConfig

NPU LLM 엔진의 설정을 담는 데이터 클래스입니다.
`NpuLlmEngine.init()`에 전달하여 엔진을 구성합니다.

### 클래스 시그니처

```kotlin
/**
 * Configuration for the NPU LLM Engine.
 *
 * All LLM-related, memory-related, and NPU-related values are configurable.
 * Pass an instance to [NpuLlmEngine.init] to create an engine.
 */
data class NpuLlmConfig(
    val modelPath: String,
    val contextSize: Int = 0,
    val batchSize: Int = 0,
    val nThreads: Int = 4,
    val nGpuLayers: Int = NPU_ALL_LAYERS,
    val maxTokens: Int = 256,
    val topK: Int = 40,
    val topP: Float = 0.9f,
    val temperature: Float = 0.8f,
    val seed: Int = 42,
    val flashAttention: Boolean = true,
    val kvCacheType: String = "q8_0",
    val useMlock: Boolean = false,
)
```

### 프로퍼티

#### 모델 설정

| 프로퍼티 | 타입 | 기본값 | 유효 범위 | 설명 |
|---------|------|-------|----------|------|
| `modelPath` | `String` | *(필수)* | 빈 문자열 불가 | GGUF 모델 파일의 절대 경로 |

#### 컨텍스트 / 메모리 설정

| 프로퍼티 | 타입 | 기본값 | 유효 범위 | 설명 |
|---------|------|-------|----------|------|
| `contextSize` | `Int` | `0` | `>= 0` | KV 캐시 토큰 수. `0` = 모델 파일 크기로 자동 감지 |
| `batchSize` | `Int` | `0` | `>= 0` | 프롬프트 처리 배치 크기. `0` = 자동 (컨텍스트 휴리스틱에 매칭) |
| `nThreads` | `Int` | `4` | `1..16` | 디코드에 사용할 CPU 스레드 수 |

#### NPU 설정

| 프로퍼티 | 타입 | 기본값 | 유효 범위 | 설명 |
|---------|------|-------|----------|------|
| `nGpuLayers` | `Int` | `99` (NPU_ALL_LAYERS) | `1..99` | NPU에 오프로드할 레이어 수. `99` = 전체 레이어 |

#### 생성 파라미터

| 프로퍼티 | 타입 | 기본값 | 유효 범위 | 설명 |
|---------|------|-------|----------|------|
| `maxTokens` | `Int` | `256` | `1..4096` | 호출당 최대 생성 토큰 수 (호출 시 오버라이드 가능) |
| `topK` | `Int` | `40` | `1..1000` | Top-K 샘플링 값 |
| `topP` | `Float` | `0.9f` | `0.0..1.0` | Top-P (nucleus) 샘플링 값 |
| `temperature` | `Float` | `0.8f` | `0.0..2.0` | 샘플링 온도. 높을수록 더 다양한 출력 |
| `seed` | `Int` | `42` | 제한 없음 | 재현성을 위한 랜덤 시드 |

#### 메모리 최적화

| 프로퍼티 | 타입 | 기본값 | 유효 범위 | 설명 |
|---------|------|-------|----------|------|
| `flashAttention` | `Boolean` | `true` | `true` / `false` | Flash Attention 활성화 (컴퓨트 버퍼 메모리 절감) |
| `kvCacheType` | `String` | `"q8_0"` | `"f16"`, `"q8_0"`, `"q4_0"` | KV 캐시 양자화 타입 |
| `useMlock` | `Boolean` | `false` | `true` / `false` | 모델을 물리 RAM에 고정. 모바일에서는 `false` 권장 |

**KV 캐시 양자화 타입 상세**:

| 타입 | 설명 | 메모리 절감 |
|------|------|-----------|
| `"f16"` | 기본 정밀도 (FP16) | 없음 (기준) |
| `"q8_0"` | 8비트 양자화 | 약 50% 절감 |
| `"q4_0"` | 4비트 양자화 | 약 75% 절감 (품질 저하 있음) |

---

### Companion Object 상수

```kotlin
companion object {
    /** 모든 레이어를 NPU에 오프로드 */
    const val NPU_ALL_LAYERS = 99

    /** KV 캐시 타입: FP16 (기본 정밀도) */
    const val KV_TYPE_F16 = "f16"

    /** KV 캐시 타입: 8비트 양자화 (50% 메모리 절감) */
    const val KV_TYPE_Q8_0 = "q8_0"

    /** KV 캐시 타입: 4비트 양자화 (75% 메모리 절감, 품질 저하) */
    const val KV_TYPE_Q4_0 = "q4_0"
}
```

---

### 메서드

#### `toJson()`

설정을 JSON 문자열로 직렬화합니다. JNI를 통해 네이티브 엔진에 전달할 때 사용됩니다.

```kotlin
/**
 * Serialize to JSON for passing through JNI.
 *
 * @return JSON 문자열. 모든 설정 값이 snake_case 키로 포함됩니다.
 */
fun toJson(): String
```

**반환값**: `String` -- 모든 설정을 포함한 JSON 문자열

**JSON 키 매핑**:

| 프로퍼티 | JSON 키 |
|---------|---------|
| `modelPath` | `model_path` |
| `contextSize` | `context_size` |
| `batchSize` | `batch_size` |
| `nThreads` | `n_threads` |
| `nGpuLayers` | `n_gpu_layers` |
| `maxTokens` | `max_tokens` |
| `topK` | `top_k` |
| `topP` | `top_p` |
| `temperature` | `temperature` |
| `seed` | `seed` |
| `flashAttention` | `flash_attention` |
| `kvCacheType` | `kv_cache_type` |
| `useMlock` | `use_mlock` |

**사용 예시**:

```kotlin
val config = NpuLlmConfig(modelPath = "/data/model.gguf")
val json = config.toJson()
// {"model_path":"/data/model.gguf","context_size":0,"batch_size":0,...}
```

---

#### `validate()`

설정 값의 유효성을 검증합니다. 유효하지 않은 값이 있으면 예외를 발생시킵니다.

```kotlin
/**
 * Validate configuration.
 *
 * @throws IllegalArgumentException 유효하지 않은 값이 있는 경우
 */
fun validate()
```

**반환값**: `Unit`

**예외**: `IllegalArgumentException` -- 다음 조건 중 하나라도 위반 시 발생

| 검증 조건 | 에러 메시지 |
|----------|-----------|
| `modelPath`가 빈 문자열 | `"modelPath must not be blank"` |
| `contextSize < 0` | `"contextSize must be >= 0 (0 = auto)"` |
| `batchSize < 0` | `"batchSize must be >= 0 (0 = auto)"` |
| `nThreads`가 1..16 범위 밖 | `"nThreads must be 1..16"` |
| `nGpuLayers`가 1..99 범위 밖 | `"nGpuLayers must be 1..99"` |
| `maxTokens`가 1..4096 범위 밖 | `"maxTokens must be 1..4096"` |
| `topK`가 1..1000 범위 밖 | `"topK must be 1..1000"` |
| `topP`가 0.0..1.0 범위 밖 | `"topP must be 0.0..1.0"` |
| `temperature`가 0.0..2.0 범위 밖 | `"temperature must be 0.0..2.0"` |
| `kvCacheType`가 허용 값 아님 | `"kvCacheType must be one of: f16, q8_0, q4_0"` |

**사용 예시**:

```kotlin
val config = NpuLlmConfig(
    modelPath = "/data/model.gguf",
    temperature = 3.0f  // 유효 범위 초과
)

try {
    config.validate()
} catch (e: IllegalArgumentException) {
    Log.e("Config", "설정 오류: ${e.message}")
    // 출력: "설정 오류: temperature must be 0.0..2.0"
}
```

---

## 2. NpuLlmEngine

Qualcomm Hexagon NPU 전용 LLM 추론 엔진 클래스입니다.
CPU/GPU로의 폴백 없이 NPU에서만 동작하며, NPU를 지원하지 않는 기기에서는 `UnsupportedOperationException`을 발생시킵니다.

### 클래스 시그니처

```kotlin
/**
 * NPU-only LLM inference engine for Qualcomm Hexagon devices.
 *
 * This engine does NOT fall back to CPU or GPU. If the device does not support
 * Hexagon NPU, [init] will throw [UnsupportedOperationException].
 *
 * Usage:
 * ```
 * val engine = NpuLlmEngine()
 * engine.init(context, config)
 * val result = engine.generate("Hello")
 * engine.release()
 * ```
 */
class NpuLlmEngine
```

---

### Companion Object

#### `initializeNpu(context)`

NPU 백엔드를 초기화합니다. 엔진 사용 전 **반드시 한 번** 호출해야 합니다.
일반적으로 `Application.onCreate()`에서 호출합니다.

```kotlin
companion object {
    /**
     * Initialize NPU backend. Must be called once before any engine use.
     * Typically in Application.onCreate().
     *
     * @param context Android Context (Application Context 권장)
     * @throws UnsupportedOperationException 기기에 Hexagon NPU가 없는 경우
     * @throws IllegalStateException Hexagon NPU 백엔드 초기화에 실패한 경우
     */
    fun initializeNpu(context: Context)
}
```

**파라미터**:

| 파라미터 | 타입 | 설명 |
|---------|------|------|
| `context` | `android.content.Context` | Android Context. Application Context 사용 권장 |

**반환값**: `Unit`

**예외**:
- `UnsupportedOperationException` -- 기기가 Qualcomm Hexagon NPU를 지원하지 않는 경우
- `IllegalStateException` -- Hexagon NPU 백엔드 초기화에 실패한 경우

**동작 상세**:
1. 이미 초기화되었으면 즉시 반환 (멱등성 보장)
2. `NpuInitializer.isHexagonSupported()`로 NPU 지원 여부 확인
3. `NpuInitializer.initialize(context)`로 HTP 라이브러리 추출 및 환경변수 설정
4. `System.loadLibrary("npullmengine")`으로 네이티브 라이브러리 로드

**사용 예시**:

```kotlin
class MyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            NpuLlmEngine.initializeNpu(this)
        } catch (e: UnsupportedOperationException) {
            Log.e("App", "이 기기는 NPU를 지원하지 않습니다: ${e.message}")
        }
    }
}
```

---

### 프로퍼티

#### `isLoaded`

모델이 성공적으로 로드되었는지 여부를 반환합니다.

```kotlin
/**
 * 모델 로드 상태.
 * [init] 성공 후 true, [release] 호출 후 false.
 */
val isLoaded: Boolean
```

**타입**: `Boolean` (읽기 전용)

**사용 예시**:

```kotlin
val engine = NpuLlmEngine()

println(engine.isLoaded) // false

engine.init(context, config)
println(engine.isLoaded) // true

engine.release()
println(engine.isLoaded) // false
```

---

### 메서드

#### `init(context, cfg)`

모델을 지정된 설정으로 로드합니다. 코루틴 내에서 `Dispatchers.IO`에서 실행됩니다.

```kotlin
/**
 * Load model with the given configuration.
 *
 * @param context Android Context
 * @param cfg 엔진 설정 ([NpuLlmConfig] 인스턴스)
 * @return 로드 성공 시 true
 * @throws UnsupportedOperationException NPU가 초기화되지 않은 경우
 * @throws IllegalArgumentException 설정 값이 유효하지 않은 경우 ([NpuLlmConfig.validate] 참조)
 * @throws IllegalStateException 모델 로드에 실패한 경우
 */
suspend fun init(context: Context, cfg: NpuLlmConfig): Boolean
```

**파라미터**:

| 파라미터 | 타입 | 설명 |
|---------|------|------|
| `context` | `android.content.Context` | Android Context |
| `cfg` | `NpuLlmConfig` | 엔진 설정 객체 |

**반환값**: `Boolean` -- 모델 로드 성공 시 `true`

**예외**:
- `UnsupportedOperationException` -- NPU가 초기화되지 않은 상태에서 호출 시 (`initializeNpu()` 미호출)
- `IllegalArgumentException` -- `cfg.validate()` 검증 실패 시
- `IllegalStateException` -- 네이티브 모델 로드 실패 시 (파일 없음 또는 잘못된 GGUF 형식)

**동작 상세**:
1. NPU 미초기화 시 자동으로 `initializeNpu(context)` 호출
2. `cfg.validate()`로 설정 유효성 검증
3. `cfg.toJson()`을 JNI를 통해 네이티브 엔진에 전달하여 모델 로드
4. 네이티브 엔진 포인터가 `0L`이면 `IllegalStateException` 발생

**사용 예시**:

```kotlin
val engine = NpuLlmEngine()
val config = NpuLlmConfig(
    modelPath = "/data/local/tmp/model.gguf",
    contextSize = 2048,
    maxTokens = 512,
    temperature = 0.7f
)

lifecycleScope.launch {
    try {
        engine.init(applicationContext, config)
        Log.i("Engine", "모델 로드 성공")
    } catch (e: IllegalStateException) {
        Log.e("Engine", "모델 로드 실패: ${e.message}")
    }
}
```

---

#### `generate(prompt, maxTokens)`

프롬프트로부터 텍스트를 생성합니다. 코루틴 내에서 `Dispatchers.IO`에서 실행됩니다.

```kotlin
/**
 * Generate text from prompt.
 *
 * @param prompt 입력 프롬프트 텍스트
 * @param maxTokens 최대 생성 토큰 수. 0 = config 기본값 사용
 * @return 생성된 텍스트
 * @throws IllegalStateException 엔진이 초기화되지 않은 경우
 */
suspend fun generate(prompt: String, maxTokens: Int = 0): String
```

**파라미터**:

| 파라미터 | 타입 | 기본값 | 설명 |
|---------|------|-------|------|
| `prompt` | `String` | *(필수)* | 입력 프롬프트 텍스트 |
| `maxTokens` | `Int` | `0` | 최대 생성 토큰 수. `0`이면 `NpuLlmConfig.maxTokens` 값 사용 |

**반환값**: `String` -- 생성된 텍스트. 널 문자(`\u0000`)는 공백으로 치환됩니다.

**예외**: `IllegalStateException` -- `init()`이 호출되지 않았거나 `release()` 이후 호출 시

**동작 상세**:
1. 엔진 포인터 유효성 확인
2. `maxTokens > 0`이면 해당 값 사용, 아니면 config의 `maxTokens` 사용
3. config의 `topK`, `topP`, `temperature`, `seed` 값을 네이티브 함수에 전달
4. 결과 문자열에서 널 문자를 공백으로 치환하여 반환

**사용 예시**:

```kotlin
lifecycleScope.launch {
    // config 기본 maxTokens 사용
    val result1 = engine.generate("Explain quantum computing in simple terms.")

    // maxTokens 오버라이드
    val result2 = engine.generate("Write a haiku about spring.", maxTokens = 64)

    println(result1)
    println(result2)
}
```

---

#### `stop()`

진행 중인 텍스트 생성을 중단 요청합니다.

```kotlin
/**
 * Request the engine to stop ongoing generation.
 * 엔진이 초기화되지 않은 상태에서 호출해도 안전합니다 (no-op).
 */
fun stop()
```

**반환값**: `Unit`

**동작 상세**:
- 엔진 포인터가 유효한 경우에만 네이티브 `nativeStop()` 호출
- 이미 생성이 완료되었거나 엔진이 로드되지 않은 경우 아무 동작 없음 (안전)
- 별도 스레드에서 호출 가능 (생성 중 UI 스레드에서 취소 버튼 등)

**사용 예시**:

```kotlin
// 생성 시작
val job = lifecycleScope.launch {
    val result = engine.generate("Write a long essay about AI.")
    textView.text = result
}

// 사용자가 취소 버튼 클릭
cancelButton.setOnClickListener {
    engine.stop()
    job.cancel()
}
```

---

#### `release()`

모든 네이티브 리소스를 해제합니다.

```kotlin
/**
 * Release all native resources.
 * 호출 후 [isLoaded]는 false가 됩니다.
 * 이미 해제된 상태에서 호출해도 안전합니다 (no-op).
 */
fun release()
```

**반환값**: `Unit`

**동작 상세**:
1. 엔진 포인터가 유효한 경우에만 네이티브 `nativeRelease()` 호출
2. 엔진 포인터를 `0L`로 초기화
3. 내부 config 참조를 `null`로 초기화
4. 이후 `isLoaded`는 `false` 반환

**사용 예시**:

```kotlin
override fun onDestroy() {
    super.onDestroy()
    engine.release()  // 반드시 리소스 해제
}
```

---

#### `getPerf()`

마지막 생성 작업의 성능 지표를 반환합니다.

```kotlin
/**
 * Get performance metrics from the last generation.
 *
 * @return [PerfInfo] 성능 정보. 엔진 미초기화 시 기본값(모두 0)으로 반환.
 */
fun getPerf(): PerfInfo
```

**반환값**: `PerfInfo` -- 성능 정보 데이터 클래스

**동작 상세**:
1. 엔진 포인터가 `0L`이면 기본 `PerfInfo()` 반환 (모든 값 0)
2. 네이티브 함수에서 JSON 문자열을 받아 파싱
3. JSON 파싱 실패 시 기본 `PerfInfo()` 반환 (예외 발생하지 않음)

**네이티브 JSON 키 매핑**:

| JSON 키 | PerfInfo 프로퍼티 |
|---------|-----------------|
| `pp_tok_s` | `ppTokPerSec` |
| `tg_tok_s` | `tgTokPerSec` |
| `n_prompt_tokens` | `nPromptTokens` |
| `n_generated_tokens` | `nGeneratedTokens` |
| `load_time_ms` | `loadTimeMs` |

**사용 예시**:

```kotlin
val result = engine.generate("Hello, world!")
val perf = engine.getPerf()

Log.i("Perf", """
    프롬프트 처리: ${perf.ppTokPerSec} tok/s (${perf.nPromptTokens}개 토큰)
    텍스트 생성:   ${perf.tgTokPerSec} tok/s (${perf.nGeneratedTokens}개 토큰)
    모델 로드 시간: ${perf.loadTimeMs} ms
""".trimIndent())
```

---

## 3. PerfInfo

네이티브 엔진의 성능 정보를 담는 데이터 클래스입니다.

### 클래스 시그니처

```kotlin
/**
 * Performance information from the native engine.
 *
 * 모든 프로퍼티는 기본값 0으로, 엔진 미초기화 또는 파싱 실패 시 안전하게 사용 가능합니다.
 */
data class PerfInfo(
    val ppTokPerSec: Float = 0f,
    val tgTokPerSec: Float = 0f,
    val nPromptTokens: Int = 0,
    val nGeneratedTokens: Int = 0,
    val loadTimeMs: Float = 0f
)
```

### 프로퍼티

| 프로퍼티 | 타입 | 기본값 | 설명 |
|---------|------|-------|------|
| `ppTokPerSec` | `Float` | `0f` | 프롬프트 처리 속도 (tokens/sec). PP = Prompt Processing |
| `tgTokPerSec` | `Float` | `0f` | 텍스트 생성 속도 (tokens/sec). TG = Text Generation |
| `nPromptTokens` | `Int` | `0` | 처리된 프롬프트 토큰 수 |
| `nGeneratedTokens` | `Int` | `0` | 생성된 토큰 수 |
| `loadTimeMs` | `Float` | `0f` | 모델 로드에 소요된 시간 (밀리초) |

**사용 예시**:

```kotlin
val perf = engine.getPerf()

// data class이므로 구조 분해 가능
val (ppSpeed, tgSpeed, promptTokens, genTokens, loadTime) = perf

// 성능 요약 출력
println("프롬프트 처리: $promptTokens 토큰, ${ppSpeed} tok/s")
println("텍스트 생성: $genTokens 토큰, ${tgSpeed} tok/s")
println("모델 로드 시간: ${loadTime}ms")
```

---

## 4. NpuInitializer

Qualcomm Hexagon NPU 백엔드를 초기화하는 싱글턴 객체입니다.
네이티브 라이브러리 로드(`System.loadLibrary`) **이전에** 호출해야 하며,
`ADSP_LIBRARY_PATH` 환경변수를 설정하여 네이티브 정적 초기화자가 HTP 라이브러리를 찾을 수 있도록 합니다.

### 클래스 시그니처

```kotlin
/**
 * Initialises the Qualcomm Hexagon NPU backend.
 *
 * Must be called before System.loadLibrary("npullmengine") so that the
 * ADSP_LIBRARY_PATH environment variable is already in place when the
 * native library's static initialisers run.
 */
object NpuInitializer
```

---

### 메서드

#### `initialize(context)`

HTP 라이브러리를 추출하고 NPU 관련 환경변수를 설정합니다.

```kotlin
/**
 * HTP 라이브러리를 앱 내부 저장소에 추출하고,
 * ADSP_LIBRARY_PATH 및 LM_GGML_HEXAGON_NDEV 환경변수를 설정합니다.
 *
 * @param context Android Context (앱 내부 저장소 접근에 사용)
 * @return 초기화 성공 시 true, 실패 시 false
 */
fun initialize(context: Context): Boolean
```

**파라미터**:

| 파라미터 | 타입 | 설명 |
|---------|------|------|
| `context` | `android.content.Context` | Android Context. 앱 내부 저장소에 HTP 라이브러리 추출에 사용 |

**반환값**: `Boolean` -- 초기화 성공 시 `true`, 실패 시 `false`

**동작 상세**:
1. 이미 초기화되었으면 즉시 `true` 반환 (멱등성 보장)
2. 앱 assets에서 `ggml-hexagon/` 디렉토리의 HTP `.so` 라이브러리를 앱 내부 저장소로 추출
3. 추출 대상 라이브러리:
   - `libggml-htp-v69.so`
   - `libggml-htp-v73.so`
   - `libggml-htp-v75.so`
   - `libggml-htp-v79.so`
   - `libggml-htp-v81.so`
4. 환경변수 설정:
   - `ADSP_LIBRARY_PATH` = 추출 디렉토리 경로
   - `LM_GGML_HEXAGON_NDEV` = `"16"`
5. 추출 실패 또는 환경변수 설정 실패 시 `false` 반환

**사용 예시**:

```kotlin
// 일반적으로 NpuLlmEngine.initializeNpu()를 통해 간접 호출됩니다.
// 직접 호출이 필요한 경우:
val success = NpuInitializer.initialize(applicationContext)
if (!success) {
    Log.e("NPU", "HTP 라이브러리 추출 실패")
}
```

---

#### `isHexagonSupported()`

현재 기기가 Qualcomm Hexagon NPU를 지원하는지 확인합니다.

```kotlin
/**
 * 현재 기기의 Hexagon NPU 지원 여부를 확인합니다.
 *
 * Build 정보를 기반으로 Qualcomm SoC 및 Hexagon 코드네임을 탐지합니다.
 *
 * @return Hexagon NPU 지원 시 true
 */
fun isHexagonSupported(): Boolean
```

**반환값**: `Boolean` -- Hexagon NPU 지원 기기이면 `true`

**동작 상세**:

탐지는 다단계로 이루어집니다:

1. **알려진 SoC 모델 매칭** (API 31+): `Build.SOC_MODEL`이 다음 패턴과 일치하는지 확인
   - `SM8450`, `SM8550`, `SM8635`, `SM8650`, `SM8750`, `SM8845`, `SM8850`

2. **Snapdragon 8 시리즈 패턴 매칭** (API 31+): Qualcomm 기기 힌트가 있으면서 다음 조건 충족
   - SoC 모델이 `SM8xxx` 패턴
   - 또는 SoC 이름에 "SNAPDRAGON 8" 포함

3. **코드네임 기반 탐지**: Qualcomm 힌트가 있으면서 Hardware/Board에 다음 코드네임 포함
   - `taro`, `kalama`, `pineapple`, `sun`, `lanai`

4. **Qualcomm 힌트 탐지 기준**: Build 정보에 다음 키워드 포함 여부
   - `adreno`, `qcom`, `qualcomm`, `snapdragon` 또는 위 코드네임

**사용 예시**:

```kotlin
if (NpuInitializer.isHexagonSupported()) {
    Log.i("NPU", "이 기기는 Hexagon NPU를 지원합니다")
    NpuLlmEngine.initializeNpu(context)
} else {
    Log.w("NPU", "이 기기는 NPU를 지원하지 않습니다")
    // CPU/GPU 기반 대안 엔진 사용
}
```

---

## 5. 예외 처리

### 예외 타입 요약

| 예외 | 발생 위치 | 원인 |
|------|---------|------|
| `UnsupportedOperationException` | `NpuLlmEngine.initializeNpu()` | 기기가 Hexagon NPU를 지원하지 않음 |
| `IllegalStateException` | `NpuLlmEngine.initializeNpu()` | Hexagon NPU 백엔드 초기화 실패 |
| `IllegalStateException` | `NpuLlmEngine.init()` | 모델 파일 로드 실패 (파일 없음 또는 잘못된 형식) |
| `IllegalStateException` | `NpuLlmEngine.generate()` | 엔진 미초기화 상태에서 호출 |
| `IllegalArgumentException` | `NpuLlmConfig.validate()` | 설정 값이 유효 범위를 벗어남 |

### 예외 처리 패턴

```kotlin
val engine = NpuLlmEngine()

lifecycleScope.launch {
    try {
        // 1. NPU 초기화 (기기 미지원 예외)
        NpuLlmEngine.initializeNpu(context)
    } catch (e: UnsupportedOperationException) {
        // NPU 미지원 기기 처리
        Log.e("NPU", "NPU 미지원: ${e.message}")
        showToast("이 기기에서는 NPU 추론을 사용할 수 없습니다")
        return@launch
    } catch (e: IllegalStateException) {
        // NPU 백엔드 초기화 실패
        Log.e("NPU", "NPU 초기화 실패: ${e.message}")
        return@launch
    }

    try {
        // 2. 설정 검증 (잘못된 파라미터 예외)
        val config = NpuLlmConfig(
            modelPath = modelFilePath,
            maxTokens = 512,
            temperature = 0.7f
        )
        config.validate()
    } catch (e: IllegalArgumentException) {
        Log.e("Config", "잘못된 설정: ${e.message}")
        return@launch
    }

    try {
        // 3. 모델 로드 (로드 실패 예외)
        engine.init(context, config)
    } catch (e: IllegalStateException) {
        Log.e("Engine", "모델 로드 실패: ${e.message}")
        return@launch
    }

    try {
        // 4. 텍스트 생성 (엔진 미초기화 예외)
        val result = engine.generate("Hello!")
        textView.text = result
    } catch (e: IllegalStateException) {
        Log.e("Engine", "생성 실패: ${e.message}")
    } finally {
        // 5. 리소스 해제 (항상 안전)
        engine.release()
    }
}
```

---

## 6. 전체 사용 예시

### 기본 사용법

```kotlin
import com.example.npullmengine.NpuLlmConfig
import com.example.npullmengine.NpuLlmEngine

class ChatActivity : AppCompatActivity() {

    private val engine = NpuLlmEngine()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val config = NpuLlmConfig(
            modelPath = "/data/local/tmp/qwen-2.5-1.5b-q4_k_m.gguf",
            contextSize = 2048,
            batchSize = 512,
            nThreads = 4,
            nGpuLayers = NpuLlmConfig.NPU_ALL_LAYERS,
            maxTokens = 256,
            topK = 40,
            topP = 0.9f,
            temperature = 0.8f,
            seed = 42,
            flashAttention = true,
            kvCacheType = NpuLlmConfig.KV_TYPE_Q8_0,
            useMlock = false
        )

        lifecycleScope.launch {
            try {
                engine.init(applicationContext, config)
                val response = engine.generate("안녕하세요, 자기소개를 해주세요.")
                val perf = engine.getPerf()

                Log.i("Chat", "응답: $response")
                Log.i("Chat", "생성 속도: ${perf.tgTokPerSec} tok/s")
            } catch (e: Exception) {
                Log.e("Chat", "오류: ${e.message}", e)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        engine.release()
    }
}
```

### Application에서 NPU 사전 초기화

```kotlin
class MyApplication : Application() {

    companion object {
        var isNpuAvailable = false
            private set
    }

    override fun onCreate() {
        super.onCreate()

        // NPU 지원 여부를 먼저 확인하고 초기화
        if (NpuInitializer.isHexagonSupported()) {
            try {
                NpuLlmEngine.initializeNpu(this)
                isNpuAvailable = true
                Log.i("App", "NPU 초기화 성공")
            } catch (e: Exception) {
                Log.e("App", "NPU 초기화 실패: ${e.message}")
            }
        } else {
            Log.w("App", "이 기기는 NPU를 지원하지 않습니다")
        }
    }
}
```

### 메모리 최적화 설정 예시

```kotlin
// 최대 메모리 절약 (소형 모델용)
val memoryOptimizedConfig = NpuLlmConfig(
    modelPath = "/data/model-small.gguf",
    contextSize = 1024,
    flashAttention = true,           // Flash Attention으로 컴퓨트 버퍼 절약
    kvCacheType = NpuLlmConfig.KV_TYPE_Q4_0,  // 75% KV 캐시 메모리 절감
    useMlock = false                 // 모바일에서는 mlock 비활성화
)

// 품질 우선 설정 (대형 모델용)
val qualityConfig = NpuLlmConfig(
    modelPath = "/data/model-large.gguf",
    contextSize = 4096,
    flashAttention = true,
    kvCacheType = NpuLlmConfig.KV_TYPE_F16,  // 최대 정밀도
    useMlock = false
)
```

### 생성 중단 및 성능 측정

```kotlin
class InferenceViewModel : ViewModel() {
    private val engine = NpuLlmEngine()

    fun generate(prompt: String) {
        viewModelScope.launch {
            val result = engine.generate(prompt, maxTokens = 1024)

            val perf = engine.getPerf()
            _perfState.value = """
                프롬프트: ${perf.nPromptTokens}개 토큰 @ ${perf.ppTokPerSec} tok/s
                생성:     ${perf.nGeneratedTokens}개 토큰 @ ${perf.tgTokPerSec} tok/s
                로드 시간: ${perf.loadTimeMs}ms
            """.trimIndent()

            _resultState.value = result
        }
    }

    fun stopGeneration() {
        engine.stop()
    }

    override fun onCleared() {
        super.onCleared()
        engine.release()
    }
}
```

---

## 라이프사이클 흐름도

```
┌─────────────────────────────────────────────────────────┐
│ Application.onCreate()                                  │
│   └─ NpuLlmEngine.initializeNpu(context)                │
│        ├─ NpuInitializer.isHexagonSupported() ──── false ──→ UnsupportedOperationException
│        ├─ NpuInitializer.initialize(context) ──── false ──→ IllegalStateException
│        └─ System.loadLibrary("npullmengine")            │
└─────────────────────────────────────────────────────────┘
                          │
                          ▼
┌─────────────────────────────────────────────────────────┐
│ Activity/ViewModel                                      │
│   ├─ val engine = NpuLlmEngine()                        │
│   │   └─ isLoaded == false                              │
│   │                                                     │
│   ├─ engine.init(context, config)          ← suspend    │
│   │   ├─ config.validate()  ──── 실패 ──→ IllegalArgumentException
│   │   └─ nativeInit()       ──── 실패 ──→ IllegalStateException
│   │   └─ isLoaded == true                               │
│   │                                                     │
│   ├─ engine.generate(prompt)               ← suspend    │
│   │   └─ 미초기화 시 ──→ IllegalStateException           │
│   │                                                     │
│   ├─ engine.stop()                         ← 안전 호출   │
│   │                                                     │
│   ├─ engine.getPerf()                      → PerfInfo   │
│   │                                                     │
│   └─ engine.release()                      ← 안전 호출   │
│       └─ isLoaded == false                              │
└─────────────────────────────────────────────────────────┘
```
