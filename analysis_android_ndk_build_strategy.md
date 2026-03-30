# Android NDK 기반 네이티브 LLM 샘플 앱 빌드 전략 보고서

> **목표**: cui-llama.rn의 NPU 엔진을 이식하여 Galaxy S25 Ultra에서 NPU로 LLM을 구동하는 순수 Android 네이티브 샘플 앱의 빌드 전략 조사

---

## 목차

1. [앱 아키텍처 옵션](#1-앱-아키텍처-옵션)
2. [빌드 시스템](#2-빌드-시스템)
3. [모델 배포 전략](#3-모델-배포-전략)
4. [QNN 런타임 배포](#4-qnn-런타임-배포)
5. [기존 유사 프로젝트 참조](#5-기존-유사-프로젝트-참조)
6. [디바이스 테스트 방법](#6-디바이스-테스트-방법)
7. [권장 접근 방식](#7-권장-접근-방식)

---

## 1. 앱 아키텍처 옵션

### 1.1 옵션 A: 순수 C++ 콘솔 앱 (adb shell 실행)

llama.cpp를 Android NDK로 크로스 컴파일하여 CLI 바이너리를 생성하고, `adb push` 후 `adb shell`에서 직접 실행하는 방식이다.

**장점**:
- 가장 빠르게 프로토타입 가능 (JNI, Java/Kotlin 불필요)
- llama.cpp의 `llama-cli`, `llama-bench` 등 기존 도구를 그대로 활용
- UI 없이 순수 추론 성능만 측정 가능
- 빌드 설정이 단순함 (CMake + NDK 툴체인만 필요)

**단점**:
- UI 없음 (터미널에서만 사용 가능)
- 일반 사용자에게 배포 불가
- Android 앱 생태계(권한, 저장소 등)와 분리됨
- 백그라운드 실행 시 시스템에 의해 종료될 수 있음

**적합한 경우**: NPU 엔진 이식 초기 단계, 성능 벤치마크, 개발/디버깅

### 1.2 옵션 B: Android APK 앱 (JNI를 통한 Java/Kotlin + C++ 하이브리드)

Android Studio에서 Java/Kotlin으로 UI를 구성하고, JNI를 통해 llama.cpp C++ 라이브러리를 호출하는 방식이다.

**장점**:
- 완전한 Android 앱으로 배포 가능
- UI를 통한 인터랙티브 사용 (채팅 인터페이스 등)
- Android 권한 시스템 활용 (저장소, 네트워크 등)
- 앱 데이터 디렉토리를 통한 안전한 모델 관리
- Google Play 등을 통한 배포 가능

**단점**:
- JNI 바인딩 코드 작성 필요
- 빌드 복잡도 증가 (Gradle + CMake 연동)
- JNI 오버헤드 (미미하지만 존재)
- 디버깅이 상대적으로 복잡함

**적합한 경우**: 최종 제품, 사용자 대상 앱, UI가 필요한 경우

### 1.3 옵션 C: Android NativeActivity (순수 C++ APK)

Android NDK의 `NativeActivity`를 사용하여 Java 코드 없이 순수 C++로 APK를 빌드하는 방식이다.

**장점**:
- Java/Kotlin 코드 불필요
- APK 형태로 배포 가능
- C++ 코드만으로 전체 앱 구현

**단점**:
- UI 구현이 극히 제한적
- Android API 접근이 제한적
- 유지보수 어려움
- 실질적 이점이 옵션 A 대비 크지 않음

**적합한 경우**: 특수한 경우에만 권장 (일반적으로 비추천)

### 1.4 아키텍처 비교 요약

| 항목 | 옵션 A (콘솔) | 옵션 B (JNI APK) | 옵션 C (NativeActivity) |
|------|:---:|:---:|:---:|
| 개발 속도 | 빠름 | 보통 | 느림 |
| UI 지원 | 없음 | 완전 | 제한적 |
| 배포 편의성 | adb만 | APK 설치 | APK 설치 |
| NPU 성능 측정 | 용이 | 용이 | 용이 |
| 프로덕션 적합도 | 낮음 | 높음 | 낮음 |
| **권장도** | **1단계 추천** | **2단계 추천** | 비추천 |

---

## 2. 빌드 시스템

### 2.1 Android NDK + CMake 기본 설정

#### 2.1.1 필수 도구

```bash
# Android NDK 설치 (r27 이상 권장, r28도 검증됨)
# 방법 1: Android Studio SDK Manager에서 설치
# 방법 2: 커맨드라인으로 설치
sdkmanager "ndk;27.2.12479018"

# 환경 변수 설정
export ANDROID_NDK=$ANDROID_HOME/ndk/27.2.12479018
export ANDROID_SDK=$ANDROID_HOME
```

#### 2.1.2 llama.cpp를 Android용으로 크로스 컴파일 (콘솔 앱)

```bash
# llama.cpp 클론
git clone https://github.com/ggml-org/llama.cpp.git
cd llama.cpp

# 빌드 디렉토리 생성
mkdir build-android && cd build-android

# CMake 설정 (기본 CPU 빌드)
cmake .. \
  -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DCMAKE_BUILD_TYPE=Release \
  -DBUILD_SHARED_LIBS=OFF \
  -DGGML_OPENMP=OFF

# 빌드 (병렬)
cmake --build . --config Release -j$(nproc)
```

**빌드 산출물**:
- `bin/llama-cli` - CLI 추론 실행기
- `bin/llama-bench` - 벤치마크 도구
- `bin/llama-simple` - 간단한 추론 예제
- `bin/llama-server` - HTTP 서버 (선택적)

#### 2.1.3 QNN 백엔드를 포함한 빌드

```bash
# QNN SDK 경로 설정 (Qualcomm AI Engine Direct SDK)
export QNN_SDK_ROOT=/path/to/qairt/<version>

# QNN 백엔드 활성화 빌드
cmake .. \
  -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DCMAKE_BUILD_TYPE=Release \
  -DBUILD_SHARED_LIBS=OFF \
  -DGGML_QNN=ON \
  -DQNN_SDK_PATH=$QNN_SDK_ROOT
```

> **주의**: llama.cpp의 공식 QNN 백엔드(`ggml-qnn`)는 아직 개발 중(PR #12326 등)이며, 안정적인 사용을 위해서는 아래의 서드파티 프로젝트(chraac/llama-cpp-qnn-builder, ggml-hexagon 등)를 활용하는 것이 현실적이다.

### 2.2 llama.cpp를 Android 라이브러리(SO)로 빌드

JNI APK 앱에서 사용하려면 llama.cpp를 공유 라이브러리(.so)로 빌드해야 한다.

```bash
# 공유 라이브러리 빌드
cmake .. \
  -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DCMAKE_BUILD_TYPE=Release \
  -DBUILD_SHARED_LIBS=ON \
  -DANDROID_STL=c++_shared
```

**Android Studio 프로젝트에서 CMake 연동** (`app/build.gradle.kts`):

```kotlin
android {
    // ...
    defaultConfig {
        // ...
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DBUILD_SHARED_LIBS=ON"
                )
            }
        }
        ndk {
            abiFilters += listOf("arm64-v8a")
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

**JNI 래퍼 CMakeLists.txt 예시** (`app/src/main/cpp/CMakeLists.txt`):

```cmake
cmake_minimum_required(VERSION 3.22.1)
project("llm-npu-sample")

# llama.cpp를 서브디렉토리로 추가
add_subdirectory(${CMAKE_SOURCE_DIR}/../../../../llama.cpp
                 ${CMAKE_BINARY_DIR}/llama.cpp)

# JNI 래퍼 라이브러리
add_library(llm-jni SHARED
    llm_jni.cpp
)

target_link_libraries(llm-jni
    llama
    ggml
    common
    log        # Android 로깅
)

target_include_directories(llm-jni PRIVATE
    ${CMAKE_SOURCE_DIR}/../../../../llama.cpp/include
    ${CMAKE_SOURCE_DIR}/../../../../llama.cpp/common
)
```

### 2.3 QNN SDK 라이브러리를 앱에 포함시키는 방법

#### 2.3.1 QNN SDK 라이브러리 구조

```
qairt/<version>/
├── lib/
│   ├── aarch64-android/        # Android ARM64용 라이브러리
│   │   ├── libQnnHtp.so        # HTP (NPU) 백엔드
│   │   ├── libQnnHtpPrepare.so # HTP 그래프 준비
│   │   ├── libQnnHtpV75Stub.so # V75 (8 Elite) 스텁
│   │   ├── libQnnCpu.so        # CPU 백엔드
│   │   ├── libQnnGpu.so        # GPU 백엔드
│   │   └── libQnnSystem.so     # 시스템 유틸리티
│   └── hexagon-v75/unsigned/   # Hexagon DSP 스켈레톤
│       └── libQnnHtpV75Skel.so # V75 NPU 스켈레톤
├── include/
│   └── QNN/                    # QNN API 헤더
└── examples/                   # 예제 코드
```

#### 2.3.2 콘솔 앱에서 QNN 라이브러리 사용

```bash
# QNN 라이브러리를 디바이스에 푸시
adb push $QNN_SDK_ROOT/lib/aarch64-android/libQnnHtp.so /data/local/tmp/
adb push $QNN_SDK_ROOT/lib/aarch64-android/libQnnHtpPrepare.so /data/local/tmp/
adb push $QNN_SDK_ROOT/lib/aarch64-android/libQnnSystem.so /data/local/tmp/
adb push $QNN_SDK_ROOT/lib/hexagon-v75/unsigned/libQnnHtpV75Skel.so /data/local/tmp/

# 실행 시 라이브러리 경로 지정
adb shell "cd /data/local/tmp && \
  export LD_LIBRARY_PATH=/data/local/tmp:\$LD_LIBRARY_PATH && \
  export ADSP_LIBRARY_PATH=/data/local/tmp && \
  ./llama-cli -m model.gguf -ngl 99 --qnn-backend htp"
```

#### 2.3.3 APK 앱에서 QNN 라이브러리 포함

```
app/src/main/
├── jniLibs/
│   └── arm64-v8a/
│       ├── libQnnHtp.so
│       ├── libQnnHtpPrepare.so
│       ├── libQnnHtpV75Stub.so
│       ├── libQnnSystem.so
│       └── libQnnHtpV75Skel.so  # DSP 스켈레톤
```

**런타임 환경 설정** (Kotlin):

```kotlin
private fun setupQnnEnvironment() {
    val nativeLibDir = applicationInfo.nativeLibraryDir
    // DSP 라이브러리 경로 설정
    System.setProperty("ADSP_LIBRARY_PATH", "$nativeLibDir:/dsp")
    // 공유 라이브러리 경로 설정
    System.setProperty("LD_LIBRARY_PATH",
        "$nativeLibDir:${System.getenv("LD_LIBRARY_PATH")}")
    Log.d(TAG, "QNN environment configured: $nativeLibDir")
}
```

### 2.4 Cross-Compilation 설정 요약

| 항목 | 값 |
|------|-----|
| Target ABI | `arm64-v8a` |
| Target Platform | `android-28` 이상 (API 28+) |
| NDK 버전 | r27 이상 (r28 권장) |
| CMake 버전 | 3.22.1 이상 |
| C++ STL | `c++_shared` (공유 라이브러리) / `c++_static` (콘솔 앱) |
| 빌드 타입 | `Release` |
| Galaxy S25 Ultra SoC | Snapdragon 8 Elite (SM8750-AB) |
| Hexagon 아키텍처 | V75 |

---

## 3. 모델 배포 전략

### 3.1 GGUF 모델 포맷

llama.cpp는 GGUF(GPT-Generated Unified Format) 포맷을 사용한다. GGUF의 장점:
- **메모리 매핑(mmap)** 지원: 모델 전체를 RAM에 로드하지 않고 필요한 부분만 로드
- **양자화** 내장: Q4_K_M, Q4_0, Q8_0 등 다양한 양자화 지원
- **자체 포함**: 모델 가중치 + 메타데이터가 단일 파일에 포함

### 3.2 모델 크기 참고

| 모델 | 양자화 | 크기 | 최소 RAM |
|------|--------|------|---------|
| Llama 3.2 1B | Q4_K_M | ~700MB | 4GB |
| Llama 3.2 3B | Q4_K_M | ~2GB | 6GB |
| Phi-4 Mini 3.8B | Q4_K_M | ~2.5GB | 6GB |
| Llama 3.1 8B | Q4_K_M | ~4.5GB | 8GB |
| Qwen2.5 7B | Q4_K_M | ~4.2GB | 8GB |

Galaxy S25 Ultra는 12GB RAM을 탑재하므로, 3B~8B 모델까지 구동 가능하다.

### 3.3 배포 방법

#### 방법 1: adb push (개발/테스트용) -- 권장

```bash
# 콘솔 앱 경로
adb push model.gguf /data/local/tmp/

# APK 앱의 앱 데이터 디렉토리
adb push model.gguf /storage/emulated/0/Android/data/<패키지명>/files/

# 또는 외부 저장소 Download 폴더
adb push model.gguf /storage/emulated/0/Download/
```

#### 방법 2: 앱 내 다운로드 (프로덕션용)

```kotlin
// Hugging Face 등에서 모델 다운로드
val modelUrl = "https://huggingface.co/.../model-Q4_K_M.gguf"
val outputFile = File(context.filesDir, "model.gguf")

// OkHttp 등으로 다운로드 구현
// 진행률 표시, 재개 다운로드 지원 필요
```

### 3.4 모델 저장 경로

| 경로 | 용도 | 특징 |
|------|------|------|
| `/data/local/tmp/` | 콘솔 앱 테스트 | root 불필요, adb shell에서 접근 |
| `/data/data/<pkg>/files/` | 앱 내부 저장소 | 앱 전용, 다른 앱 접근 불가 |
| `/storage/emulated/0/Android/data/<pkg>/files/` | 앱 외부 저장소 | adb push로 접근 용이 |
| `/storage/emulated/0/Download/` | 공용 다운로드 | 파일 관리자에서 접근 가능 |

**권장**: 개발 단계에서는 `/data/local/tmp/` (콘솔 앱) 또는 앱 외부 저장소 (APK 앱) 사용

---

## 4. QNN 런타임 배포

### 4.1 QNN SDK 공유 라이브러리 구성

Galaxy S25 Ultra (Snapdragon 8 Elite, Hexagon V75)에 필요한 라이브러리:

| 라이브러리 | 용도 | 위치 (QNN SDK) |
|-----------|------|---------------|
| `libQnnHtp.so` | HTP(NPU) 백엔드 메인 | `lib/aarch64-android/` |
| `libQnnHtpPrepare.so` | HTP 그래프 준비/컴파일 | `lib/aarch64-android/` |
| `libQnnHtpV75Stub.so` | V75 HTP 스텁 | `lib/aarch64-android/` |
| `libQnnSystem.so` | 시스템 유틸리티 | `lib/aarch64-android/` |
| `libQnnHtpV75Skel.so` | Hexagon DSP 스켈레톤 | `lib/hexagon-v75/unsigned/` |

### 4.2 QNN SDK 획득 방법

```
1. Qualcomm Developer Network(https://developer.qualcomm.com/) 계정 생성
2. Qualcomm Package Manager (QPM3) 설치
3. QPM3에서 "Qualcomm AI Engine Direct SDK" (QNN SDK) 검색 및 설치
   - 최신 안정 버전: v2.33.0 이상 권장
4. 환경 설정:
   export QNN_SDK_ROOT=~/qairt/<version>
```

### 4.3 Hexagon SDK (cDSP 직접 접근 시 필요)

QNN SDK를 우회하고 Hexagon NPU에 직접 접근하려면 Hexagon SDK도 필요하다.

```
1. QPM3에서 "Hexagon SDK" 검색 및 설치 (v5.4.0 이상)
2. Hexagon Tools (LLVM 툴체인) 별도 설치
3. 환경 설정:
   export HEXAGON_SDK_ROOT=~/Qualcomm/Hexagon_SDK/5.4.0
   export HEXAGON_TOOLS_ROOT=$HEXAGON_SDK_ROOT/tools/HEXAGON_Tools/8.7.03
```

### 4.4 디바이스에서의 QNN 런타임

Galaxy S25 Ultra에는 시스템 레벨에서 다음 라이브러리가 이미 존재한다:

- **`libcdsprpc.so`**: CPU-DSP 간 FastRPC 통신 라이브러리 (vendor 파티션)
- **Hexagon DSP 드라이버**: `/dev/adsprpc-smd` 등 디바이스 노드

**중요 사항**:
- `libcdsprpc.so`는 Android 시스템에 내장되어 있어 별도 배포 불필요
- QNN SDK의 `.so` 파일들은 앱과 함께 배포해야 함
- **unsigned PD** 모드: 개발/테스트 시 서명되지 않은 DSP 실행 허용 필요
  ```bash
  adb shell setprop vendor.fastrpc.process.unsigned 1
  # 또는 (디바이스에 따라)
  adb shell "echo 0x1 > /sys/kernel/boot_adsp/unsigned_pd"
  ```
- **Signed PD**: 프로덕션에서는 Qualcomm에 DSP 바이너리 서명 요청 필요

### 4.5 NPU 접근 권한

| 접근 방식 | 권한 요구 | 비고 |
|----------|----------|------|
| QNN SDK (HTP 백엔드) | 일반 앱 권한 | unsigned PD 설정 필요 (개발) |
| FastRPC (cDSP 직접) | 일반 앱 권한 + unsigned PD | Hexagon SDK 필요 |
| `/data/local/tmp/` 실행 | adb shell 접근 | root 불필요 |

---

## 5. 기존 유사 프로젝트 참조

### 5.1 llama.cpp 공식 Android 예제

**위치**: `examples/llama.android/`

- **구조**: Kotlin + JNI + C++ (Android Studio 프로젝트)
- **기능**: Hugging Face에서 모델 다운로드, 채팅 인터페이스
- **빌드**: Android Studio에서 직접 빌드 가능
- **제한**: NPU 백엔드 미포함 (CPU만 사용)
- **URL**: https://github.com/ggml-org/llama.cpp/tree/master/examples/llama.android

### 5.2 chraac/llama-cpp-qnn-builder (핵심 참조 프로젝트)

**URL**: https://github.com/chraac/llama-cpp-qnn-builder

llama.cpp에 QNN 및 Hexagon NPU 백엔드를 통합한 가장 완성도 높은 빌드 시스템이다.

**주요 특징**:
- **다중 백엔드**: QNN SDK, Hexagon NPU FastRPC, ggml-hexagon, OpenCL
- **Docker 기반 빌드**: 재현 가능한 빌드 환경
- **양자화 지원**: Q4_0, Q8_0, Q4_K
- **HVX 인트린직**: Hexagon NPU 직접 접근
- **4-스레드 병렬 실행**: NPU 하드웨어 활용
- **VTCM 최적화**: Vector TCAM 메모리 활용

**프로젝트 구조**:
```
llama-cpp-qnn-builder/
├── llama.cpp/                    # Git 서브모듈 (llama.cpp 포크)
│   └── ggml/src/ggml-qnn/       # QNN 백엔드 구현
│       ├── npu/                  # Hexagon NPU FastRPC 백엔드
│       │   ├── host/             # 호스트 측 (CPU) 구현
│       │   ├── device/           # 디바이스 측 (NPU) 구현
│       │   └── idl/              # 인터페이스 정의 언어
│       └── shared/               # 공유 QNN 유틸리티
├── docker/                       # Docker 빌드 설정
├── scripts/                      # 테스트 및 유틸리티 스크립트
├── models/                       # 사전 변환된 GGUF 모델
└── build_qnn_<target>/           # 빌드 출력 디렉토리
```

**빌드 명령**:
```bash
# 기본 빌드 (Release 모드, ggml-hexagon + QNN 백엔드)
./build.sh
# 출력: build_qnn_arm64-v8a/bin/

# QNN만 빌드
./build.sh --qnn-only

# Hexagon NPU만 빌드
./build.sh --hexagon-npu-only

# 양자화 텐서 지원 활성화
./build.sh --enable-dequant
```

### 5.3 jeffzhou2000/ggml-hexagon

**URL**: https://github.com/jeffzhou2000/ggml-hexagon

llama.cpp의 공식 Hexagon NPU 백엔드 구현 참조이다.

**주요 특징**:
- **두 가지 하드웨어 가속 방식**:
  - `HWACCEL_QNN` (값 0): QNN SDK를 통한 NPU 접근
  - `HWACCEL_CDSP` (값 3): cDSP에 직접 접근 (FastRPC)
- **지원 SoC**: SM8450, SM8550, SM8650, SM8750-AB (Galaxy S25 Ultra)
- **자동 SDK 다운로드**: build-run-android.sh가 Android NDK와 QNN SDK 자동 다운로드
- **성능 프로파일링**: 시각화 도구 포함

**빌드 및 실행**:
```bash
git clone https://github.com/jeffzhou2000/ggml-hexagon.git
cd ggml-hexagon
git checkout <적절한 브랜치>

# 빌드 및 실행 (스크립트가 NDK, QNN SDK 자동 다운로드)
./scripts/build-run-android.sh run_llamacli

# 벤치마크 실행
./scripts/build-run-android.sh run_testop MUL_MAT
```

### 5.4 kantv-ai/kantv

**URL**: https://github.com/kantv-ai/kantv

ggml-hexagon 기반 완전한 Android 앱이다.

**특징**:
- llama.cpp + whisper.cpp + Stable Diffusion 통합
- ggml-hexagon NPU 백엔드 포함
- 실제 Android 앱 구조 참조 가능

### 5.5 cui-llama.rn (원본 프로젝트)

**URL**: https://github.com/Vali-98/cui-llama.rn

React Native 기반 llama.cpp 바인딩으로, Hexagon NPU 지원이 실험적으로 포함되어 있다.

**NPU 관련 기능**:
- Hexagon NPU (Android, 실험적) 가속
- 멀티모달 지원 (vision/audio)
- 병렬 디코딩 (슬롯 기반)

### 5.6 기타 참고 프로젝트

| 프로젝트 | 특징 | URL |
|---------|------|-----|
| **Qualcomm AI Hub** | 모델 최적화 및 배포 플랫폼 | https://aihub.qualcomm.com |
| **ExecuTorch + QNN** | PyTorch 모델을 QNN 백엔드로 실행 | pytorch.org/executorch |
| **Qualcomm Genie** | Gen AI 추론 확장 (LLM 전용) | Qualcomm Developer Network |
| **MLC LLM** | TVM 기반 범용 LLM 배포 | https://mlc.ai |
| **llm.npu (논문)** | Hexagon NPU에서 LLM 추론 학술 연구 | arXiv:2509.23324 |
| **SmolChat-Android** | GGUF 모델 Android 채팅 앱 | github.com/shubham0204 |
| **llama-bro** | Android SDK for GGUF 추론 | github.com/whyisitworking |

### 5.7 llm.npu 논문 (핵심 기술 참조)

"Scaling LLM Test-Time Compute with Mobile NPU on Smartphones" (arXiv:2509.23324)

이 논문은 Hexagon NPU에서 llama.cpp 기반 LLM 추론의 가장 상세한 기술 구현을 설명한다:

**아키텍처**:
- **CPU 측 모듈**: llama.cpp와 통합, FastRPC를 통해 NPU에 연산 요청
- **NPU 측 모듈**: 독립 Hexagon DSP 공유 오브젝트, 연산 커널/전력/리소스 관리

**핵심 기술**:
- `rpcmem` 공유 메모리: CPU-NPU 간 물리 메모리 공유 (dmabuf 기반)
- `libcdsprpc.so`: Android 시스템 vendor 라이브러리, 할당/해제/매핑 인터페이스
- FastRPC: 공유 메모리를 통한 저지연 통신
- QNN 비의존: 정적 고정 크기 계산 그래프를 피하기 위해 QNN 미사용

**구현 규모**:
- llama.cpp 위에 약 7K 줄의 C/C++ 및 인라인 어셈블리
- Hexagon SDK (v6.0.0.2) LLVM 툴체인 사용

**성능 결과**:
- llama.cpp-CPU 대비 **7.9~12.5배** 빠른 프리필
- MLC-LLM-GPU 대비 **15.0~32.8배** 빠른 프리필
- 에너지 소비 **35.6~59.5배** 절감 (CPU 대비)

---

## 6. 디바이스 테스트 방법

### 6.1 사전 준비

```bash
# 1. USB 디버깅 활성화
#    설정 > 개발자 옵션 > USB 디버깅 ON

# 2. adb 연결 확인
adb devices
# 디바이스 시리얼 번호가 표시되어야 함

# 3. 디바이스 정보 확인
adb shell getprop ro.product.model    # Galaxy S25 Ultra
adb shell getprop ro.board.platform   # pineapple (SM8750)
adb shell cat /proc/cpuinfo           # CPU 정보
```

### 6.2 콘솔 앱 배포 및 실행

```bash
# 1. 바이너리 푸시
adb push build-android/bin/llama-cli /data/local/tmp/
adb push build-android/bin/llama-bench /data/local/tmp/
adb shell chmod 755 /data/local/tmp/llama-cli
adb shell chmod 755 /data/local/tmp/llama-bench

# 2. 모델 푸시
adb push models/model-Q4_K_M.gguf /data/local/tmp/

# 3. QNN 라이브러리 푸시 (NPU 사용 시)
adb push $QNN_SDK_ROOT/lib/aarch64-android/*.so /data/local/tmp/
adb push $QNN_SDK_ROOT/lib/hexagon-v75/unsigned/*.so /data/local/tmp/

# 4. unsigned PD 활성화 (NPU 사용 시)
adb shell setprop vendor.fastrpc.process.unsigned 1

# 5. CPU 추론 실행
adb shell "cd /data/local/tmp && \
  ./llama-cli \
    -m model-Q4_K_M.gguf \
    -p 'Hello, how are you?' \
    -n 128 \
    -t 4"

# 6. NPU 추론 실행 (QNN 백엔드)
adb shell "cd /data/local/tmp && \
  export LD_LIBRARY_PATH=/data/local/tmp:\$LD_LIBRARY_PATH && \
  export ADSP_LIBRARY_PATH=/data/local/tmp && \
  ./llama-cli \
    -m model-Q4_K_M.gguf \
    -p 'Hello, how are you?' \
    -n 128 \
    -ngl 99"
```

### 6.3 벤치마크 실행

```bash
# CPU 벤치마크
adb shell "cd /data/local/tmp && \
  ./llama-bench \
    -m model-Q4_K_M.gguf \
    -p 512 \
    -n 128 \
    -t 4"

# 출력 예시:
# | model          | size    | params | backend | threads | test  | t/s    |
# | llama 3B Q4_K_M| 2.0 GiB | 3.2B  | CPU     | 4       | pp512 | 45.21  |
# | llama 3B Q4_K_M| 2.0 GiB | 3.2B  | CPU     | 4       | tg128 | 12.34  |
```

### 6.4 NPU 사용 확인 방법

#### 6.4.1 로그 기반 확인

```bash
# ggml-hexagon 로그 확인
adb logcat | grep -E "ggml-hexagon|ggml-qnn|QNN|NPU|HTP"

# FastRPC 통신 확인
adb logcat | grep -E "fastrpc|cdsprpc|adsprpc"

# 연산 오프로딩 확인 (어떤 연산이 NPU로 갔는지)
adb logcat | grep -E "offload|backend"
```

#### 6.4.2 프로파일링

```bash
# ggml-hexagon 프로파일링 데이터 수집
# (ggml-hexagon 프로젝트의 스크립트 활용)
./scripts/build-run-android.sh run_llamacli
adb pull /data/local/tmp/hexagon_perf_cdsp.dat .

# Qualcomm Profiler 사용 (Snapdragon Profiler)
# 1. Qualcomm Developer에서 Snapdragon Profiler 설치
# 2. USB 연결 후 프로파일링 세션 시작
# 3. NPU 활용률, 전력 소비, 메모리 대역폭 모니터링

# simpleperf (Android 내장 프로파일러)
adb shell simpleperf stat -p <pid>
```

#### 6.4.3 성능 측정 핵심 지표

| 지표 | 설명 | 측정 방법 |
|------|------|---------|
| **pp (Prompt Processing)** | 프롬프트 처리 속도 (tok/s) | `llama-bench -p 512` |
| **tg (Token Generation)** | 토큰 생성 속도 (tok/s) | `llama-bench -n 128` |
| **TTFT (Time to First Token)** | 첫 토큰까지 시간 | llama-cli 로그 |
| **메모리 사용량** | RSS/VSS | `adb shell cat /proc/<pid>/status` |
| **전력 소비** | NPU vs CPU 비교 | Snapdragon Profiler |

---

## 7. 권장 접근 방식

### 7.1 가장 빠르게 NPU LLM을 구동할 수 있는 접근 방식

cui-llama.rn의 NPU 엔진을 Galaxy S25 Ultra에서 구동하기 위한 가장 현실적이고 빠른 접근 방식을 단계별로 제안한다.

#### 핵심 전략: chraac/llama-cpp-qnn-builder 기반 접근

이유:
1. llama.cpp + QNN/Hexagon NPU 통합이 가장 완성도 높음
2. Docker 기반 빌드로 재현성 확보
3. Galaxy S25 Ultra의 Snapdragon 8 Elite (V75) 지원
4. cui-llama.rn이 내부적으로 llama.cpp를 사용하므로 NPU 백엔드 이식이 자연스러움

### 7.2 단계별 구현 로드맵

```
Phase 1: 환경 구축 및 CPU 기반 검증 (1~2일)
├── 1.1 개발 환경 설정
│   ├── Android NDK r27+ 설치
│   ├── CMake 3.22+ 설치
│   └── adb 연결 확인 (Galaxy S25 Ultra)
├── 1.2 llama.cpp CPU 빌드 및 테스트
│   ├── Android arm64-v8a 크로스 컴파일
│   ├── adb push로 바이너리 + 모델 배포
│   └── llama-bench로 CPU 기준 성능 측정
└── 1.3 결과 기록
    └── CPU 기준 pp/tg 성능 (비교 기준)

Phase 2: QNN SDK 통합 빌드 (2~3일)
├── 2.1 QNN SDK 획득 및 설정
│   ├── Qualcomm Developer 계정 생성
│   ├── QPM3로 QNN SDK 설치 (v2.33+)
│   └── 환경 변수 설정
├── 2.2 chraac/llama-cpp-qnn-builder 클론 및 빌드
│   ├── Docker 빌드 환경 구축 (권장)
│   ├── 또는 로컬 빌드 스크립트 실행
│   └── QNN 백엔드 활성화 빌드
├── 2.3 QNN NPU 테스트
│   ├── QNN 라이브러리 + 바이너리 디바이스 배포
│   ├── unsigned PD 설정
│   ├── NPU 백엔드로 추론 실행
│   └── 성능 측정 (CPU vs NPU 비교)
└── 2.4 결과 분석
    ├── NPU 오프로딩 연산 확인
    └── 성능 병목 분석

Phase 3: Hexagon NPU 직접 접근 (선택, 3~5일)
├── 3.1 Hexagon SDK 획득 및 설정
│   ├── QPM3로 Hexagon SDK 설치 (v5.4+)
│   └── Hexagon Tools (LLVM) 설치
├── 3.2 FastRPC 기반 NPU 백엔드 빌드
│   ├── ggml-hexagon 또는 llama-cpp-qnn-builder의 FastRPC 백엔드
│   ├── cDSP 직접 접근 구현
│   └── 양자화 텐서 지원 (Q4_0, Q8_0)
├── 3.3 성능 최적화
│   ├── VTCM 메모리 최적화
│   ├── HVX 인트린직 활용
│   └── 4-스레드 NPU 병렬 실행
└── 3.4 성능 비교
    └── QNN vs cDSP 직접 접근 성능 비교

Phase 4: Android APK 앱 구축 (3~5일)
├── 4.1 Android Studio 프로젝트 생성
│   ├── llama.android 예제 참조
│   ├── JNI 바인딩 구현
│   └── CMake 통합 (llama.cpp + QNN 백엔드)
├── 4.2 UI 구현
│   ├── 채팅 인터페이스 (Jetpack Compose)
│   ├── 모델 선택 및 로딩
│   └── NPU/CPU 백엔드 전환
├── 4.3 QNN 라이브러리 패키징
│   ├── jniLibs에 QNN .so 파일 포함
│   ├── 런타임 환경 설정
│   └── DSP 스켈레톤 라이브러리 포함
└── 4.4 테스트 및 최적화
    ├── APK 빌드 및 설치
    ├── NPU 추론 동작 확인
    └── 메모리/성능 프로파일링

Phase 5: 통합 및 최적화 (2~3일)
├── 5.1 cui-llama.rn NPU 엔진 이식
│   ├── cui-llama.rn의 NPU 관련 코드 분석
│   ├── 네이티브 앱에 통합
│   └── API 호환성 확인
├── 5.2 최종 성능 최적화
│   ├── 모델 양자화 최적화 (Q4_K_M vs Q4_0)
│   ├── KV 캐시 메모리 관리
│   └── 배치 처리 최적화
└── 5.3 최종 검증
    ├── 안정성 테스트 (장시간 추론)
    ├── 메모리 누수 확인
    └── 전력 소비 프로파일링
```

### 7.3 핵심 결정 사항 요약

| 결정 항목 | 권장 | 이유 |
|----------|------|------|
| **1단계 앱 형태** | C++ 콘솔 앱 | 가장 빠른 프로토타이핑 |
| **2단계 앱 형태** | JNI APK 앱 | 프로덕션 배포 |
| **기반 프로젝트** | chraac/llama-cpp-qnn-builder | 가장 완성도 높은 QNN 통합 |
| **NPU 접근 방식** | QNN SDK (1차) + cDSP (2차) | QNN이 더 쉬움, cDSP가 더 빠름 |
| **모델 포맷** | GGUF (Q4_K_M 양자화) | llama.cpp 네이티브 지원 |
| **초기 테스트 모델** | Llama 3.2 3B Q4_K_M | 크기/성능 균형 |
| **NDK 버전** | r27 이상 | 최신 안정 버전 |
| **빌드 시스템** | CMake + NDK 툴체인 | llama.cpp 표준 빌드 |

### 7.4 위험 요소 및 대응

| 위험 요소 | 확률 | 대응 |
|----------|------|------|
| QNN SDK 접근 제한 | 중 | Qualcomm Developer 계정 사전 등록 |
| unsigned PD 설정 불가 | 중 | 삼성 특화 설정 확인 (Knox 등) |
| NPU 연산 오프로딩 제한 | 높음 | MUL_MAT 등 핵심 연산만 집중 |
| 메모리 부족 (8B 모델) | 낮음 | 3B 모델부터 시작, 점진적 확대 |
| 빌드 환경 문제 | 중 | Docker 기반 빌드 활용 |
| DSP 스켈레톤 서명 | 중 | 개발 단계에서는 unsigned PD 사용 |

---

## 부록

### A. 주요 참고 링크

| 리소스 | URL |
|--------|-----|
| llama.cpp | https://github.com/ggml-org/llama.cpp |
| llama-cpp-qnn-builder | https://github.com/chraac/llama-cpp-qnn-builder |
| ggml-hexagon | https://github.com/jeffzhou2000/ggml-hexagon |
| kantv (Android 앱) | https://github.com/kantv-ai/kantv |
| cui-llama.rn | https://github.com/Vali-98/cui-llama.rn |
| llm.npu 논문 | https://arxiv.org/abs/2509.23324 |
| QNN SDK 문서 | https://docs.qualcomm.com (AI Engine Direct) |
| Android NDK | https://developer.android.com/ndk |
| Qualcomm AI Hub | https://aihub.qualcomm.com |
| Qualcomm Genie | https://developer.qualcomm.com |

### B. Galaxy S25 Ultra 하드웨어 사양 (AI 관련)

| 항목 | 사양 |
|------|------|
| SoC | Qualcomm Snapdragon 8 Elite (SM8750-AB) |
| NPU | Hexagon NPU (듀얼 AI 코어) |
| Hexagon 아키텍처 | V75 |
| VTCM | 15MB |
| NPU 성능 | ~75 TOPS (INT8) |
| RAM | 12GB LPDDR5X |
| CPU | Oryon (커스텀, 2+6 코어) |
| GPU | Adreno 830 |
| Android 버전 | Android 15 (One UI 7) |

### C. 용어 정리

| 용어 | 설명 |
|------|------|
| **QNN** | Qualcomm AI Engine Direct (구 SNPE). Qualcomm의 DNN 추론 프레임워크 |
| **HTP** | Hexagon Tensor Processor. Qualcomm NPU의 텐서 연산 유닛 |
| **cDSP** | compute DSP. Hexagon NPU의 연산 전용 DSP 코어 |
| **FastRPC** | Fast Remote Procedure Call. CPU와 DSP 간 고속 통신 메커니즘 |
| **rpcmem** | RPC Memory. CPU-NPU 간 공유 물리 메모리 (dmabuf 기반) |
| **VTCM** | Vector Tightly Coupled Memory. NPU 내 고속 로컬 메모리 |
| **HVX** | Hexagon Vector eXtensions. DSP의 벡터 확장 명령어 |
| **GGUF** | GPT-Generated Unified Format. llama.cpp의 모델 파일 포맷 |
| **unsigned PD** | Unsigned Protection Domain. 서명 없이 DSP 코드를 실행하는 개발 모드 |
| **GENIE** | Qualcomm Gen AI Inference Extensions. LLM/LVM 전용 추론 확장 |
