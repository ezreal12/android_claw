# NPU LLM Engine 개발 가이드

## 목차

1. [개요](#1-개요)
2. [요구사항](#2-요구사항)
3. [프로젝트에 통합하는 방법](#3-프로젝트에-통합하는-방법)
4. [Application 클래스에서 NPU 초기화](#4-application-클래스에서-npu-초기화)
5. [기본 사용법](#5-기본-사용법)
6. [모델별 추천 설정](#6-모델별-추천-설정)
7. [메모리 최적화 가이드](#7-메모리-최적화-가이드)
8. [에러 처리](#8-에러-처리)
9. [ProGuard/R8 설정](#9-proguardr8-설정)
10. [제한사항 및 알려진 이슈](#10-제한사항-및-알려진-이슈)

---

## 1. 개요

### NPU 전용 LLM 엔진이란?

`npu-llm-engine`은 Qualcomm Hexagon NPU(Neural Processing Unit)에서 **전용으로** LLM(Large Language Model) 추론을 수행하는 Android 라이브러리입니다.

기존 모바일 LLM 추론은 CPU 또는 GPU를 사용하지만, 이 엔진은 Hexagon NPU의 전용 하드웨어 가속을 활용하여 다음과 같은 이점을 제공합니다:

- **전력 효율**: NPU는 동일 연산량 대비 CPU/GPU보다 전력 소모가 크게 낮습니다
- **전용 처리**: CPU/GPU를 LLM 추론에서 해방시켜 다른 앱 작업에 활용 가능
- **최적화된 양자화 추론**: Hexagon NPU에 최적화된 양자화 모델(GGUF)을 사용하여 메모리 절약과 속도를 동시에 달성

### 왜 NPU 전용인가?

이 엔진은 **CPU/GPU 폴백을 의도적으로 제공하지 않습니다**. NPU가 지원되지 않는 디바이스에서는 `UnsupportedOperationException`을 발생시킵니다. 이는 다음 설계 철학에 기반합니다:

- NPU 미지원 디바이스에서 CPU 폴백은 사용자 경험을 크게 저하시킴
- 명시적 실패가 암묵적 성능 저하보다 나은 선택
- 앱 개발자가 디바이스 호환성을 사전에 판단할 수 있도록 지원

### 아키텍처

```
┌──────────────────────────────────────────────┐
│  App Layer (Kotlin/Compose)                  │
│    NpuLlmConfig  -->  NpuLlmEngine           │
│         │                    │                │
│         │     ┌──────────────┘                │
│         v     v                               │
│  ┌────────────────────┐                       │
│  │    JNI Bridge      │  (llm_jni.cpp)       │
│  └─────────┬──────────┘                       │
│            v                                  │
│  ┌────────────────────┐                       │
│  │  llama.cpp Core    │  (rn-llama.cpp 등)   │
│  └─────────┬──────────┘                       │
│            v                                  │
│  ┌────────────────────┐                       │
│  │ GGML Hexagon NPU   │  (ggml-hexagon.cpp)  │
│  │    Backend          │                      │
│  └─────────┬──────────┘                       │
│            v                                  │
│  ┌────────────────────┐                       │
│  │ Qualcomm HTP/DSP   │  (libcdsprpc.so)     │
│  └────────────────────┘                       │
└──────────────────────────────────────────────┘
```

---

## 2. 요구사항

### 하드웨어

| 항목 | 요구사항 |
|------|---------|
| **SoC** | Qualcomm Snapdragon 8 시리즈 (Hexagon NPU 탑재) |
| **지원 SoC** | SM8450, SM8550, SM8635, SM8650, SM8750, SM8845, SM8850 |
| **아키텍처** | arm64-v8a (64비트 ARM만 지원) |
| **RAM** | 최소 8GB (3B 모델 기준), 12GB 이상 권장 (6B 모델) |

> **참고**: `NpuInitializer.isHexagonSupported()`가 SoC 모델명, 하드웨어 코드네임(taro, kalama, pineapple, sun, lanai), Qualcomm 힌트 등을 종합 판단하여 NPU 지원 여부를 결정합니다.

### 소프트웨어

| 항목 | 버전 | 비고 |
|------|------|------|
| **Android SDK** | compileSdk 35, minSdk 28 | Android 9.0 (Pie) 이상 |
| **Android NDK** | 최신 LTS (r26 이상 권장) | arm64-v8a 빌드 필수 |
| **CMake** | 3.22.1 이상 | NDK 번들 CMake 사용 가능 |
| **Hexagon SDK** | 6.4.0.2 | HTP skel 라이브러리 빌드에 필요 |
| **JDK** | 17 | Kotlin/Java 컴파일 대상 |
| **Kotlin** | 프로젝트 설정에 따름 | Android Kotlin 플러그인 필요 |
| **C++ 표준** | C++17 | CMake에서 자동 설정 |

---

## 3. 프로젝트에 통합하는 방법

### 3.1 settings.gradle.kts에 모듈 추가

프로젝트 루트의 `settings.gradle.kts`에 `npu-llm-engine` 모듈을 포함시킵니다:

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "my-npu-app"
include(":app")
include(":npu-llm-engine")  // <-- 이 줄 추가
```

### 3.2 build.gradle.kts에 의존성 추가

앱 모듈의 `build.gradle.kts`에서 `npu-llm-engine`을 의존성으로 추가합니다:

```kotlin
// app/build.gradle.kts
dependencies {
    implementation(project(":npu-llm-engine"))
    // ... 기타 의존성
}
```

또한 앱 모듈의 `defaultConfig`에 ABI 필터를 설정하여 arm64-v8a만 포함시킵니다:

```kotlin
// app/build.gradle.kts
android {
    defaultConfig {
        ndk {
            abiFilters += "arm64-v8a"
        }
    }
}
```

### 3.3 llama-cpp-src 디렉토리 배치

이 엔진은 llama.cpp 소스코드를 직접 빌드합니다. 프로젝트 루트에 `llama-cpp-src/` 디렉토리를 배치해야 합니다:

```
프로젝트 루트/
├── app/
├── npu-llm-engine/
│   └── src/main/cpp/
│       ├── CMakeLists.txt      # llama-cpp-src를 참조
│       ├── llm_engine.cpp
│       └── llm_jni.cpp
├── llama-cpp-src/              # <-- 여기에 배치
│   ├── ggml.c
│   ├── ggml-hexagon/
│   │   ├── ggml-hexagon.cpp
│   │   ├── htp-drv.cpp
│   │   └── htp/v73/
│   │       ├── htp_iface_stub.c   # build-htp-skel.sh로 생성
│   │       └── htp_iface.h
│   ├── rn-llama.cpp
│   ├── common/
│   ├── models/
│   └── ...
└── settings.gradle.kts
```

`CMakeLists.txt`에서 경로를 다음과 같이 참조합니다:

```cmake
set(LLAMA_SRC_DIR ${CMAKE_SOURCE_DIR}/../../../../llama-cpp-src)
```

> **주의**: `llama-cpp-src/ggml.c`가 존재하지 않으면 CMake 구성 단계에서 `FATAL_ERROR`가 발생합니다.

### 3.4 HTP skel 라이브러리 빌드 방법

Hexagon NPU 백엔드를 사용하려면 HTP IDL stub 파일을 사전에 생성해야 합니다.

```bash
# 1. Hexagon SDK 설치 확인
ls ~/.hexagon-sdk/6.4.0.2/

# 2. HTP skel 빌드 스크립트 실행
./build-scripts/build-htp-skel.sh

# 3. 생성된 파일 확인
ls llama-cpp-src/ggml-hexagon/htp/v73/htp_iface_stub.c
ls llama-cpp-src/ggml-hexagon/htp/v73/htp_iface.h
```

빌드 스크립트가 생성하는 파일:
- `htp_iface_stub.c` - HTP IDL 스텁 (FastRPC 통신용)
- `htp_iface.h` - HTP 인터페이스 헤더

> **주의**: `htp_iface_stub.c`가 없으면 CMake에서 `FATAL_ERROR`가 발생합니다.

### 3.5 HEXAGON_SDK_ROOT 환경변수 설정

Hexagon SDK 경로를 환경변수로 설정합니다. 이 값은 CMake 빌드 시 Hexagon 관련 헤더 및 라이브러리 경로를 결정합니다.

```bash
# 방법 1: 환경변수 설정 (권장)
export HEXAGON_SDK_ROOT=~/.hexagon-sdk/6.4.0.2

# 방법 2: ~/.bashrc 또는 ~/.zshrc에 영구 설정
echo 'export HEXAGON_SDK_ROOT=~/.hexagon-sdk/6.4.0.2' >> ~/.bashrc
source ~/.bashrc

# 방법 3: local.properties에 설정 (Android Studio 프로젝트)
# local.properties
hexagon.sdk.root=/home/username/.hexagon-sdk/6.4.0.2
```

`build.gradle.kts`에서는 환경변수를 다음과 같이 참조합니다:

```kotlin
// npu-llm-engine/build.gradle.kts
externalNativeBuild {
    cmake {
        val hexagonSdk = System.getenv("HEXAGON_SDK_ROOT")
            ?: "${System.getProperty("user.home")}/.hexagon-sdk/6.4.0.2"
        arguments += listOf(
            "-DANDROID_STL=c++_shared",
            "-DANDROID_ARM_NEON=TRUE",
            "-DHEXAGON_SDK_ROOT=$hexagonSdk"
        )
        cppFlags += "-std=c++17"
    }
}
```

> **기본 경로**: 환경변수가 설정되지 않으면 `~/.hexagon-sdk/6.4.0.2`를 기본 경로로 사용합니다.

---

## 4. Application 클래스에서 NPU 초기화

### 4.1 initializeNpu() 호출 위치와 방법

NPU 백엔드는 엔진 사용 전에 **반드시 한 번** 초기화해야 합니다. 가장 권장되는 위치는 `Application.onCreate()`입니다.

```kotlin
import android.app.Application
import android.util.Log
import com.example.npullmengine.NpuLlmEngine

class MyApplication : Application() {

    var isNpuAvailable: Boolean = false
        private set

    override fun onCreate() {
        super.onCreate()
        initializeNpuBackend()
    }

    private fun initializeNpuBackend() {
        try {
            NpuLlmEngine.initializeNpu(this)
            isNpuAvailable = true
            Log.i("MyApp", "NPU 백엔드 초기화 성공")
        } catch (e: UnsupportedOperationException) {
            // NPU 미지원 디바이스
            isNpuAvailable = false
            Log.w("MyApp", "NPU 미지원 디바이스: ${e.message}")
        } catch (e: IllegalStateException) {
            // NPU 초기화 실패 (HTP 라이브러리 추출 실패 등)
            isNpuAvailable = false
            Log.e("MyApp", "NPU 초기화 실패: ${e.message}")
        }
    }
}
```

`AndroidManifest.xml`에 Application 클래스를 등록합니다:

```xml
<application
    android:name=".MyApplication"
    ...>
</application>
```

### 4.2 NPU 초기화 내부 동작

`initializeNpu()` 호출 시 내부적으로 다음 작업이 순차적으로 수행됩니다:

1. **NPU 지원 여부 확인** (`NpuInitializer.isHexagonSupported()`)
   - SoC 모델 확인 (SM8450, SM8550, SM8635, SM8650, SM8750, SM8845, SM8850)
   - Qualcomm 디바이스 힌트 확인 (adreno, qcom, qualcomm, snapdragon)
   - Hexagon 코드네임 확인 (taro, kalama, pineapple, sun, lanai)

2. **HTP 라이브러리 추출** (`NpuInitializer.initialize()`)
   - APK assets의 `ggml-hexagon/` 디렉토리에서 `.so` 파일 추출
   - 추출 대상: `libggml-htp-v69.so`, `libggml-htp-v73.so`, `libggml-htp-v75.so`, `libggml-htp-v79.so`, `libggml-htp-v81.so`
   - `ADSP_LIBRARY_PATH` 환경변수 설정 (HTP 라이브러리 경로)
   - `LM_GGML_HEXAGON_NDEV` 환경변수 설정 (16)

3. **네이티브 라이브러리 로드** (`System.loadLibrary("npullmengine")`)

### 4.3 NPU 미지원 디바이스 예외 처리

NPU를 지원하지 않는 디바이스에서는 기능을 비활성화하거나 대안 UI를 제공합니다:

```kotlin
// Activity 또는 ViewModel에서
class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MyApplication

    fun checkNpuSupport(): NpuStatus {
        return if (app.isNpuAvailable) {
            NpuStatus.Available
        } else {
            NpuStatus.Unavailable(
                message = "이 디바이스는 NPU를 지원하지 않습니다.\n" +
                    "Snapdragon 8 시리즈 디바이스가 필요합니다."
            )
        }
    }
}

sealed class NpuStatus {
    object Available : NpuStatus()
    data class Unavailable(val message: String) : NpuStatus()
}
```

---

## 5. 기본 사용법

### 5.1 NpuLlmConfig 생성

#### 기본값으로 생성

```kotlin
val config = NpuLlmConfig(
    modelPath = "/data/local/tmp/models/qwen2.5-3b-q4_k_m.gguf"
)
```

#### 추천 설정으로 생성

```kotlin
val config = NpuLlmConfig(
    modelPath = "/sdcard/Download/models/qwen2.5-3b-q4_k_m.gguf",
    contextSize = 2048,          // 컨텍스트 크기 (토큰 수)
    batchSize = 512,             // 프롬프트 처리 배치 크기
    nThreads = 4,                // CPU 디코드 스레드 수
    nGpuLayers = 99,             // NPU에 오프로드할 레이어 수 (99 = 전체)
    maxTokens = 256,             // 최대 생성 토큰 수
    topK = 40,                   // Top-K 샘플링
    topP = 0.9f,                 // Top-P (nucleus) 샘플링
    temperature = 0.8f,          // 샘플링 온도
    seed = 42,                   // 재현성을 위한 시드
    flashAttention = true,       // Flash Attention 활성화
    kvCacheType = "q8_0",        // KV 캐시 양자화 타입
    useMlock = false             // 메모리 고정 (모바일에서는 false 권장)
)
```

#### 각 파라미터의 기본값

| 파라미터 | 기본값 | 범위 | 설명 |
|---------|--------|------|------|
| `contextSize` | `0` (자동) | 0 이상 | 0이면 모델 파일 크기로 자동 결정 |
| `batchSize` | `0` (자동) | 0 이상 | 0이면 컨텍스트 크기에 맞춰 자동 결정 |
| `nThreads` | `4` | 1~16 | CPU 디코드 스레드 수 |
| `nGpuLayers` | `99` (전체) | 1~99 | NPU 오프로드 레이어 수 |
| `maxTokens` | `256` | 1~4096 | 호출당 최대 생성 토큰 |
| `topK` | `40` | 1~1000 | Top-K 샘플링 |
| `topP` | `0.9f` | 0.0~1.0 | Top-P 샘플링 |
| `temperature` | `0.8f` | 0.0~2.0 | 샘플링 온도 |
| `seed` | `42` | 정수 | 난수 시드 |
| `flashAttention` | `true` | boolean | Flash Attention 활성화 |
| `kvCacheType` | `"q8_0"` | `"f16"`, `"q8_0"`, `"q4_0"` | KV 캐시 양자화 타입 |
| `useMlock` | `false` | boolean | 물리 RAM 고정 |

### 5.2 NpuLlmEngine 초기화 -> generate -> release 흐름

```kotlin
import com.example.npullmengine.NpuLlmConfig
import com.example.npullmengine.NpuLlmEngine

// 1. 엔진 인스턴스 생성
val engine = NpuLlmEngine()

// 2. 설정 생성
val config = NpuLlmConfig(
    modelPath = "/sdcard/Download/models/qwen2.5-3b-q4_k_m.gguf"
)

// 3. 엔진 초기화 (suspend 함수 - 코루틴 내에서 호출)
engine.init(context, config)

// 4. 텍스트 생성 (suspend 함수)
val result = engine.generate("안녕하세요, 자기소개를 해주세요.")

// 5. 성능 정보 확인
val perf = engine.getPerf()
println("프롬프트 처리: ${perf.ppTokPerSec} tok/s")
println("텍스트 생성: ${perf.tgTokPerSec} tok/s")
println("생성 토큰 수: ${perf.nGeneratedTokens}")

// 6. 리소스 해제 (반드시 호출!)
engine.release()
```

### 5.3 코루틴 사용 예시

#### ViewModel에서 사용

```kotlin
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class LlmViewModel : ViewModel() {

    private val engine = NpuLlmEngine()

    private val _uiState = MutableStateFlow<LlmUiState>(LlmUiState.Idle)
    val uiState: StateFlow<LlmUiState> = _uiState

    fun loadModel(context: android.content.Context, modelPath: String) {
        viewModelScope.launch {
            _uiState.value = LlmUiState.Loading

            try {
                val config = NpuLlmConfig(
                    modelPath = modelPath,
                    contextSize = 2048,
                    flashAttention = true,
                    kvCacheType = NpuLlmConfig.KV_TYPE_Q8_0
                )
                engine.init(context, config)
                _uiState.value = LlmUiState.Ready
            } catch (e: Exception) {
                _uiState.value = LlmUiState.Error(e.message ?: "모델 로드 실패")
            }
        }
    }

    fun generate(prompt: String) {
        viewModelScope.launch {
            _uiState.value = LlmUiState.Generating

            try {
                val result = engine.generate(prompt)
                val perf = engine.getPerf()
                _uiState.value = LlmUiState.Result(
                    text = result,
                    tokensPerSec = perf.tgTokPerSec
                )
            } catch (e: Exception) {
                _uiState.value = LlmUiState.Error(e.message ?: "생성 실패")
            }
        }
    }

    fun stopGeneration() {
        engine.stop()
    }

    override fun onCleared() {
        super.onCleared()
        engine.release()  // ViewModel 소멸 시 반드시 해제
    }
}

sealed class LlmUiState {
    object Idle : LlmUiState()
    object Loading : LlmUiState()
    object Ready : LlmUiState()
    object Generating : LlmUiState()
    data class Result(val text: String, val tokensPerSec: Float) : LlmUiState()
    data class Error(val message: String) : LlmUiState()
}
```

#### 생성 중단(stop) 사용 예시

```kotlin
// 생성 시작
val generateJob = viewModelScope.launch {
    val result = engine.generate(prompt, maxTokens = 1024)
    // 결과 처리
}

// 사용자가 중단 버튼을 누른 경우
fun onStopClicked() {
    engine.stop()  // 네이티브 엔진에 중단 요청
}
```

#### maxTokens 오버라이드 예시

```kotlin
// 설정의 기본 maxTokens(256)을 무시하고 512 토큰 생성
val longResult = engine.generate(
    prompt = "이 주제에 대해 자세히 설명해주세요: ...",
    maxTokens = 512
)

// 짧은 응답이 필요한 경우
val shortResult = engine.generate(
    prompt = "이것을 한 문장으로 요약해주세요: ...",
    maxTokens = 64
)
```

---

## 6. 모델별 추천 설정

### 6.1 Yi-1.5 6B (메모리 최적화 필수)

6B 파라미터 모델은 메모리 사용량이 크므로 적극적인 최적화가 필요합니다.

```kotlin
val yi6bConfig = NpuLlmConfig(
    modelPath = "/sdcard/Download/models/yi-1.5-6b-chat-q4_k_m.gguf",
    contextSize = 512,               // !! 반드시 512 이하로 제한
    batchSize = 256,                 // 배치 크기도 축소
    nThreads = 4,
    nGpuLayers = NpuLlmConfig.NPU_ALL_LAYERS,
    maxTokens = 256,
    topK = 40,
    topP = 0.9f,
    temperature = 0.7f,
    seed = 42,
    flashAttention = true,           // 필수: 메모리 절약
    kvCacheType = NpuLlmConfig.KV_TYPE_Q4_0,  // 필수: 75% KV 캐시 절약
    useMlock = false                 // 필수: false (메모리 경쟁 방지)
)
```

> **핵심 포인트**:
> - `contextSize = 512`가 가장 중요합니다. 이 값을 높이면 OOM이 발생할 수 있습니다.
> - `kvCacheType = "q4_0"`으로 KV 캐시 메모리를 75% 절약합니다.
> - `flashAttention = true`로 계산 버퍼 메모리를 추가 절약합니다.
> - 8GB RAM 디바이스에서는 OOM 위험이 있으며, 12GB 이상을 강력히 권장합니다.

### 6.2 Qwen2.5 3B (기본 설정으로 안정)

3B 파라미터 모델은 기본 설정으로도 안정적으로 동작합니다.

```kotlin
val qwen3bConfig = NpuLlmConfig(
    modelPath = "/sdcard/Download/models/qwen2.5-3b-instruct-q4_k_m.gguf",
    contextSize = 2048,              // 넉넉한 컨텍스트
    batchSize = 512,
    nThreads = 4,
    nGpuLayers = NpuLlmConfig.NPU_ALL_LAYERS,
    maxTokens = 256,
    topK = 40,
    topP = 0.9f,
    temperature = 0.8f,
    seed = 42,
    flashAttention = true,
    kvCacheType = NpuLlmConfig.KV_TYPE_Q8_0,  // 균형 잡힌 선택
    useMlock = false
)
```

> **핵심 포인트**:
> - 8GB RAM 디바이스에서도 안정적으로 동작합니다.
> - `contextSize = 2048`로 충분한 대화 컨텍스트를 확보할 수 있습니다.
> - 가장 무난하고 권장되는 모델-설정 조합입니다.

### 6.3 Phi-4 Mini 3.8B (추론 강점)

Microsoft Phi-4 Mini는 추론(reasoning) 능력이 뛰어난 소형 모델입니다.

```kotlin
val phi4Config = NpuLlmConfig(
    modelPath = "/sdcard/Download/models/phi-4-mini-instruct-q4_k_m.gguf",
    contextSize = 2048,
    batchSize = 512,
    nThreads = 4,
    nGpuLayers = NpuLlmConfig.NPU_ALL_LAYERS,
    maxTokens = 512,                 // 추론 과정에 더 긴 응답 허용
    topK = 40,
    topP = 0.9f,
    temperature = 0.6f,              // 추론 품질을 위해 낮은 temperature
    seed = 42,
    flashAttention = true,
    kvCacheType = NpuLlmConfig.KV_TYPE_Q8_0,
    useMlock = false
)
```

> **핵심 포인트**:
> - 수학, 코딩, 논리적 추론에서 동급 모델 대비 우수한 성능을 보입니다.
> - `temperature = 0.6f`로 낮추면 추론 일관성이 향상됩니다.
> - `maxTokens = 512`로 설정하여 긴 추론 체인을 허용합니다.
> - 3.8B 파라미터로 3B와 유사한 메모리를 사용하면서 더 높은 품질을 제공합니다.

### 모델별 설정 요약표

| 모델 | contextSize | kvCacheType | flashAttention | 최소 RAM |
|------|-------------|-------------|----------------|---------|
| **Yi-1.5 6B** | 512 | q4_0 | true | 12GB |
| **Qwen2.5 3B** | 2048 | q8_0 | true | 8GB |
| **Phi-4 Mini 3.8B** | 2048 | q8_0 | true | 8GB |

---

## 7. 메모리 최적화 가이드

### 7.1 contextSize와 KV 캐시 메모리 관계

`contextSize`는 LLM이 한 번에 처리할 수 있는 토큰 수를 결정하며, **KV 캐시 메모리**에 직접적인 영향을 미칩니다.

```
KV 캐시 메모리 = contextSize * 레이어 수 * 임베딩 차원 * 2(K+V) * 데이터 크기
```

| contextSize | 3B 모델 KV 캐시 (f16) | 3B 모델 KV 캐시 (q8_0) | 3B 모델 KV 캐시 (q4_0) |
|-------------|---------------------|----------------------|----------------------|
| 512 | ~256MB | ~128MB | ~64MB |
| 1024 | ~512MB | ~256MB | ~128MB |
| 2048 | ~1GB | ~512MB | ~256MB |
| 4096 | ~2GB | ~1GB | ~512MB |

> **중요**: contextSize를 2배로 늘리면 KV 캐시 메모리도 2배로 증가합니다. 모바일 디바이스에서는 필요한 최소한의 contextSize를 설정하세요.

**contextSize = 0 (자동 모드)**:

기본값 `0`은 모델 파일 크기를 기반으로 자동 결정합니다. 그러나 모바일 환경에서는 명시적으로 값을 지정하는 것을 권장합니다.

```kotlin
// 권장: 명시적 지정
val config = NpuLlmConfig(
    modelPath = modelPath,
    contextSize = 2048  // 필요한 만큼만 지정
)

// 비권장: 자동 (OOM 위험)
val config = NpuLlmConfig(
    modelPath = modelPath,
    contextSize = 0  // 모델에 따라 과도한 메모리 할당 가능
)
```

### 7.2 flashAttention 효과

Flash Attention은 어텐션 연산 시 중간 계산 버퍼의 메모리 사용량을 크게 줄이는 최적화 기법입니다.

```kotlin
// 항상 true 권장 (기본값)
val config = NpuLlmConfig(
    modelPath = modelPath,
    flashAttention = true  // 계산 버퍼 메모리 절약
)
```

**Flash Attention 활성화 효과**:
- 계산 버퍼(compute buffer) 메모리 사용량 감소
- 특히 긴 컨텍스트(1024+)에서 효과가 큼
- 추론 속도에는 큰 영향 없음 (메모리 절약이 주 목적)
- 모바일 환경에서는 **항상 활성화**를 권장

### 7.3 kvCacheType별 메모리/품질 트레이드오프

KV 캐시 양자화 타입은 메모리 절약과 출력 품질 사이의 트레이드오프를 결정합니다.

| 타입 | 상수 | 메모리 절약 | 품질 영향 | 권장 용도 |
|------|------|-----------|----------|----------|
| **f16** | `NpuLlmConfig.KV_TYPE_F16` | 기준 (0%) | 없음 (최고 품질) | RAM이 충분한 경우, 품질 최우선 |
| **q8_0** | `NpuLlmConfig.KV_TYPE_Q8_0` | ~50% 절약 | 거의 없음 | 대부분의 사용 사례 (기본값, 가장 권장) |
| **q4_0** | `NpuLlmConfig.KV_TYPE_Q4_0` | ~75% 절약 | 약간의 품질 저하 | 메모리 부족 디바이스, 큰 모델(6B+) |

```kotlin
// 균형 잡힌 선택 (기본값, 권장)
kvCacheType = NpuLlmConfig.KV_TYPE_Q8_0

// 메모리가 매우 부족한 경우
kvCacheType = NpuLlmConfig.KV_TYPE_Q4_0

// 품질 최우선 (RAM 충분한 경우만)
kvCacheType = NpuLlmConfig.KV_TYPE_F16
```

### 7.4 useMlock 설정

`useMlock`은 모델 데이터를 물리 RAM에 고정(lock)하여 스왑되지 않도록 합니다.

```kotlin
// 모바일에서는 false 권장 (기본값)
val config = NpuLlmConfig(
    modelPath = modelPath,
    useMlock = false  // 다른 앱과 메모리 경쟁 방지
)
```

**useMlock = true의 영향**:
- 모델 전체가 물리 RAM에 고정되어 페이지 아웃되지 않음
- 추론 지연시간(latency)이 일정해지는 장점
- 그러나 모바일에서는 시스템 전체 메모리 압박을 가중시킴
- Android가 다른 앱을 강제 종료(LMK)하게 될 수 있음
- **모바일 환경에서는 거의 항상 `false`를 권장**

### 메모리 최적화 조합 추천

| 시나리오 | contextSize | kvCacheType | flashAttention | useMlock |
|---------|-------------|-------------|----------------|----------|
| **8GB + 3B 모델** | 2048 | q8_0 | true | false |
| **8GB + 6B 모델** | 512 | q4_0 | true | false |
| **12GB + 3B 모델** | 4096 | q8_0 | true | false |
| **12GB + 6B 모델** | 1024 | q8_0 | true | false |
| **16GB + 3B 모델** | 4096 | f16 | true | false |
| **16GB + 6B 모델** | 2048 | q8_0 | true | false |

---

## 8. 에러 처리

### 8.1 NPU 미지원 예외

```kotlin
try {
    NpuLlmEngine.initializeNpu(context)
} catch (e: UnsupportedOperationException) {
    // "This device does not support Qualcomm Hexagon NPU.
    //  NpuLlmEngine is NPU-only and does not fall back to CPU/GPU."
    Log.w(TAG, "NPU 미지원: ${e.message}")

    // 사용자에게 안내
    showDialog(
        title = "NPU 미지원",
        message = "이 디바이스에서는 NPU LLM 기능을 사용할 수 없습니다.\n" +
            "Snapdragon 8 시리즈 디바이스가 필요합니다."
    )
}
```

### 8.2 모델 로딩 실패

```kotlin
try {
    engine.init(context, config)
} catch (e: IllegalArgumentException) {
    // NpuLlmConfig.validate()에서 발생
    // 잘못된 파라미터 값 (예: nThreads = 20, topP = 1.5f 등)
    Log.e(TAG, "설정 값 오류: ${e.message}")
} catch (e: IllegalStateException) {
    // 모델 파일 관련 오류
    // "Failed to load model: /path/to/model.gguf.
    //  Ensure the file exists and is a valid GGUF model."
    Log.e(TAG, "모델 로딩 실패: ${e.message}")

    // 가능한 원인:
    // 1. 모델 파일이 존재하지 않음
    // 2. GGUF 형식이 아닌 파일
    // 3. 손상된 모델 파일
    // 4. 메모리 부족 (OOM)
} catch (e: UnsupportedOperationException) {
    // NPU 미초기화 상태에서 init() 호출
    Log.e(TAG, "NPU 미초기화: ${e.message}")
}
```

### 8.3 OOM 방지

OOM(Out of Memory)은 모델 로딩 또는 추론 시 발생할 수 있습니다. 사전에 방지하는 것이 중요합니다.

```kotlin
import android.app.ActivityManager

fun getAvailableMemoryMB(context: Context): Long {
    val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val memInfo = ActivityManager.MemoryInfo()
    activityManager.getMemoryInfo(memInfo)
    return memInfo.availMem / (1024 * 1024)
}

fun createSafeConfig(
    context: Context,
    modelPath: String,
    modelSizeB: Float  // 모델 파라미터 크기 (예: 3.0f, 6.0f)
): NpuLlmConfig {
    val availableMB = getAvailableMemoryMB(context)

    // 모델 크기에 따른 안전한 설정 계산
    val (safeContextSize, safeKvType) = when {
        // 6B 모델: 보수적 설정
        modelSizeB >= 5.0f -> when {
            availableMB > 6000 -> Pair(1024, NpuLlmConfig.KV_TYPE_Q8_0)
            availableMB > 4000 -> Pair(512, NpuLlmConfig.KV_TYPE_Q4_0)
            else -> throw IllegalStateException(
                "가용 메모리(${availableMB}MB)가 부족합니다. " +
                    "최소 4GB 이상의 가용 메모리가 필요합니다."
            )
        }
        // 3~4B 모델: 일반 설정
        else -> when {
            availableMB > 4000 -> Pair(2048, NpuLlmConfig.KV_TYPE_Q8_0)
            availableMB > 2000 -> Pair(1024, NpuLlmConfig.KV_TYPE_Q4_0)
            else -> throw IllegalStateException(
                "가용 메모리(${availableMB}MB)가 부족합니다. " +
                    "최소 2GB 이상의 가용 메모리가 필요합니다."
            )
        }
    }

    return NpuLlmConfig(
        modelPath = modelPath,
        contextSize = safeContextSize,
        kvCacheType = safeKvType,
        flashAttention = true,
        useMlock = false
    )
}
```

### 8.4 엔진 상태 확인

```kotlin
// 엔진이 로드된 상태인지 확인
if (engine.isLoaded) {
    val result = engine.generate(prompt)
} else {
    Log.w(TAG, "엔진이 초기화되지 않았습니다")
}

// 안전한 해제 패턴
fun safeRelease() {
    try {
        engine.release()
    } catch (e: Exception) {
        Log.e(TAG, "엔진 해제 중 오류: ${e.message}")
    }
}
```

---

## 9. ProGuard/R8 설정

### consumer-rules.pro (라이브러리 자동 적용)

`npu-llm-engine` 모듈에는 `consumer-rules.pro`가 포함되어 있어 앱에서 자동으로 적용됩니다:

```proguard
# Keep NPU LLM Engine public API
-keep class com.example.npullmengine.NpuLlmEngine { *; }
-keep class com.example.npullmengine.NpuLlmConfig { *; }
-keep class com.example.npullmengine.PerfInfo { *; }
-keep class com.example.npullmengine.NpuInitializer { *; }
```

### proguard-rules.pro (JNI 메서드 보호)

JNI 네이티브 메서드가 난독화되면 네이티브 코드에서 찾을 수 없으므로 보호해야 합니다:

```proguard
# NPU LLM Engine - keep JNI methods
-keepclasseswithmembernames class * { native <methods>; }
```

### 앱 모듈에서 추가 설정이 필요한 경우

일반적으로 `consumer-rules.pro`가 자동 적용되므로 추가 설정이 필요 없습니다. 그러나 문제가 발생하면 앱의 `proguard-rules.pro`에 다음을 추가합니다:

```proguard
# npu-llm-engine 전체 패키지 보호 (문제 발생 시)
-keep class com.example.npullmengine.** { *; }
-keepclasseswithmembernames class com.example.npullmengine.** {
    native <methods>;
}
```

---

## 10. 제한사항 및 알려진 이슈

### 하드웨어 제한

- **NPU 전용**: CPU/GPU 폴백 없음. Hexagon NPU 미지원 디바이스에서는 동작하지 않음
- **arm64-v8a 전용**: 32비트 ARM(armeabi-v7a) 및 x86/x86_64 미지원
- **Qualcomm 전용**: MediaTek, Samsung Exynos, Google Tensor 등 타사 NPU 미지원

### 소프트웨어 제한

- **Android API 28 이상**: Android 9.0 (Pie) 미만에서는 동작하지 않음
- **단일 엔진 인스턴스 권장**: 여러 엔진을 동시에 초기화하면 NPU 리소스 경합이 발생할 수 있음
- **GGUF 형식만 지원**: ONNX, TFLite, CoreML 등 타 모델 형식 미지원
- **스트리밍 미지원**: `generate()` 함수는 전체 생성 결과를 한 번에 반환 (토큰 단위 스트리밍 콜백 없음)

### 모델 제한

- **양자화 모델 권장**: GGUF Q4_K_M, Q4_0, Q8_0 등 양자화 모델 사용 권장
- **6B 이상 모델**: 8GB RAM 디바이스에서는 OOM 위험이 높음 (12GB+ 권장)
- **최대 컨텍스트**: 디바이스 메모리에 따라 제한. 모바일에서 4096 이상은 비권장

### 알려진 이슈

| 이슈 | 설명 | 해결/대안 |
|------|------|----------|
| **HTP 라이브러리 추출 실패** | APK assets에 `ggml-hexagon/*.so` 파일이 없는 경우 | 빌드 시 assets 디렉토리에 HTP skel `.so` 파일 포함 확인 |
| **ADSP_LIBRARY_PATH 설정 실패** | 일부 디바이스에서 `Os.setenv()` 실패 | 시스템 앱 또는 루트 권한 필요한 경우 있음 |
| **NPU 지원 판별 오류** | 신규 Snapdragon SoC가 패턴에 미포함 | `NpuInitializer`의 SoC 패턴 업데이트 필요 |
| **모델 로드 시 ANR** | 큰 모델 로드가 메인 스레드에서 실행된 경우 | `engine.init()`은 반드시 코루틴(IO Dispatcher)에서 호출 (`suspend fun`이므로 자동 적용) |
| **`\u0000` 문자 포함** | 네이티브 엔진이 null 문자를 반환하는 경우 | 엔진 내부에서 공백으로 치환됨 (`result.replace('\u0000', ' ')`) |
| **libcdsprpc.so 링킹 이슈** | 디바이스 벤더 라이브러리 접근 제한 | `htp-drv.cpp`에서 `dlopen()`으로 런타임 동적 로드하여 해결 |

### 디버깅 팁

```kotlin
// 1. 엔진 초기화 상태 확인
Log.d(TAG, "엔진 로드 상태: ${engine.isLoaded}")

// 2. 성능 정보로 동작 확인
val perf = engine.getPerf()
Log.d(TAG, """
    프롬프트 처리 속도: ${perf.ppTokPerSec} tok/s
    텍스트 생성 속도: ${perf.tgTokPerSec} tok/s
    프롬프트 토큰 수: ${perf.nPromptTokens}
    생성 토큰 수: ${perf.nGeneratedTokens}
    모델 로드 시간: ${perf.loadTimeMs}ms
""".trimIndent())

// 3. NpuInitializer 로그 확인 (Logcat 필터)
// TAG: "NpuInitializer"
// "ADSP_LIBRARY_PATH set to: ..."
// "NPU initialisation complete"
// "Failed to extract HTP libraries: ..."
```
