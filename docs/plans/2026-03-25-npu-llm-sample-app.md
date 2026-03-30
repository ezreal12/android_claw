# NPU LLM Sample App Implementation Plan

> **For Claude:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** cui-llama.rn의 Hexagon NPU 엔진을 추출하여 Galaxy S25 Ultra에서 NPU로 Llama 3.2 3B를 구동하는 Android 샘플 앱 구축

**Architecture:** cui-llama.rn의 cpp/ 디렉토리에서 llama.cpp 코어 + ggml + ggml-hexagon NPU 백엔드를 추출하여 독립 Android 프로젝트 구성. Kotlin + Jetpack Compose UI에서 JNI를 통해 C++ 추론 엔진을 호출. HTP skel 라이브러리는 Hexagon SDK 6.4.0.2로 빌드.

**Tech Stack:** Kotlin, Jetpack Compose, Android NDK r27, CMake 3.28, C++17, Hexagon SDK 6.4.0.2, llama.cpp (cui-llama.rn fork)

---

## Phase 1: 프로젝트 기반 구축 (병렬 가능)

### Task 1: Android 프로젝트 스캐폴딩

**Files:**
- Create: `app/build.gradle.kts`
- Create: `app/src/main/AndroidManifest.xml`
- Create: `build.gradle.kts` (루트)
- Create: `settings.gradle.kts`
- Create: `gradle.properties`
- Create: `gradle/libs.versions.toml`

**Step 1: 루트 프로젝트 파일 생성**

`settings.gradle.kts`:
```kotlin
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolution {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "npu-llm-sample"
include(":app")
```

`build.gradle.kts` (루트):
```kotlin
plugins {
    id("com.android.application") version "8.7.0" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
}
```

**Step 2: app 모듈 build.gradle.kts 생성**

```kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.example.npullm"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.npullm"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DANDROID_ARM_NEON=TRUE"
                )
                cppFlags += listOf("-std=c++17")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
}
```

**Step 3: AndroidManifest.xml 생성**

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" />
    <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE" />
    <application
        android:name=".NpuLlmApplication"
        android:allowBackup="true"
        android:label="NPU LLM Sample"
        android:supportsRtl="true"
        android:theme="@style/Theme.Material3.DayNight">
        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:theme="@style/Theme.Material3.DayNight">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
```

**Step 4: gradle.properties, gradle wrapper 생성**

---

### Task 2: llama.cpp 소스 추출

**Files:**
- Create: `llama-cpp-src/` (cui-llama.rn/cpp/에서 복사)

**Step 1: bootstrap.sh 실행하여 cpp/ 디렉토리 준비**

cui-llama.rn의 `scripts/bootstrap.sh`가 llama.cpp 서브모듈에서 소스를 복사하고 LM_ 접두사를 적용한다. 이 스크립트가 이미 실행된 상태인지 확인하고, cpp/ 디렉토리의 핵심 파일들을 `llama-cpp-src/`로 복사.

```bash
# 복사 대상:
# cpp/*.c, cpp/*.cpp, cpp/*.h (코어)
# cpp/ggml-cpu/ (CPU 백엔드)
# cpp/ggml-hexagon/ (NPU 백엔드)
# cpp/common/ (유틸리티)
# cpp/models/ (모델 아키텍처)
# cpp/tools/mtmd/ (멀티모달)
```

**Step 2: 불필요한 파일 제거**

```
제거 대상:
- cpp/jsi/ (JSI 바인딩 - RN 전용)
- cpp/ggml-metal/ (iOS Metal 전용)
- cpp/rn-*.cpp/h 중 실제로 사용하지 않는 것 (분석 결과에 따라 결정)
```

**Step 3: 소스 무결성 확인** - 핵심 헤더 (`llama.h`, `ggml.h`, `ggml-hexagon.h`)가 정상인지 확인

---

### Task 3: Hexagon SDK 설치 및 HTP skel 빌드

**Step 1: Hexagon SDK 6.4.0.2 설치**

```bash
# QPM3 설치 (Qualcomm Package Manager)
# Hexagon SDK 6.4.0.2 다운로드 및 설치
# 환경변수 설정:
export HEXAGON_SDK_ROOT=$HOME/.hexagon-sdk/6.4.0.2
export HEXAGON_TOOLS=$HEXAGON_SDK_ROOT/tools/HEXAGON_Tools
```

**Step 2: HTP skel 빌드**

cui-llama.rn의 `scripts/build-hexagon-htp.sh` 참조하여 v75 skel 빌드.
빌드 결과물: `libggml-htp-v75.so` (DSP에서 실행되는 바이너리)

**Step 3: IDL stub 생성 확인**

`htp_iface_stub.c`와 `htp_iface.h`가 빌드 과정에서 생성되었는지 확인.

---

## Phase 2: 네이티브 빌드 시스템 (Task 1, 2 완료 후)

### Task 4: CMake 빌드 설정

**Files:**
- Create: `app/src/main/cpp/CMakeLists.txt`

**Step 1: 메인 CMakeLists.txt 작성**

deep_analysis_build_system.md의 12.2~12.3절 최소 CMake 설정 기반.
핵심 포인트:
- `LM_GGML_USE_CPU` + `LM_GGML_USE_HEXAGON` 정의
- `libcdsprpc.so` 링킹
- Hexagon SDK 인클루드 경로
- arm64-v8a + dotprod + i8mm 아키텍처 플래그

**Step 2: 빌드 테스트 (컴파일만)**

```bash
cd app && ./gradlew assembleDebug
```

---

### Task 5: JNI 바인딩 + C++ 엔진 래퍼

**Files:**
- Create: `app/src/main/cpp/llm_jni.cpp`
- Create: `app/src/main/cpp/llm_engine.cpp`
- Create: `app/src/main/cpp/llm_engine.h`

**Step 1: C++ 엔진 래퍼 (llm_engine.h/cpp)**

deep_analysis_llama_api.md 8.1절의 최소 추론 코드 기반:
- `LlmEngine::loadModel(path, n_gpu_layers)` → `llama_model_load_from_file()`
- `LlmEngine::createContext(n_ctx, n_threads)` → `llama_init_from_model()`
- `LlmEngine::generate(prompt, max_tokens, callback)` → decode + sample 루프
- `LlmEngine::stop()` → 생성 중단
- `LlmEngine::release()` → 리소스 해제

**Step 2: JNI 바인딩 (llm_jni.cpp)**

```cpp
extern "C" {
JNIEXPORT jlong JNICALL Java_com_example_npullm_LlmEngine_nativeLoadModel(
    JNIEnv* env, jobject thiz, jstring modelPath, jint nGpuLayers);
JNIEXPORT jboolean JNICALL Java_com_example_npullm_LlmEngine_nativeCreateContext(
    JNIEnv* env, jobject thiz, jlong enginePtr, jint nCtx, jint nThreads);
JNIEXPORT jstring JNICALL Java_com_example_npullm_LlmEngine_nativeGenerate(
    JNIEnv* env, jobject thiz, jlong enginePtr, jstring prompt, jint maxTokens);
JNIEXPORT void JNICALL Java_com_example_npullm_LlmEngine_nativeStop(
    JNIEnv* env, jobject thiz, jlong enginePtr);
JNIEXPORT void JNICALL Java_com_example_npullm_LlmEngine_nativeRelease(
    JNIEnv* env, jobject thiz, jlong enginePtr);
// 성능 정보
JNIEXPORT jstring JNICALL Java_com_example_npullm_LlmEngine_nativeGetPerf(
    JNIEnv* env, jobject thiz, jlong enginePtr);
}
```

---

### Task 6: Kotlin 래퍼 + NPU 초기화

**Files:**
- Create: `app/src/main/java/com/example/npullm/LlmEngine.kt`
- Create: `app/src/main/java/com/example/npullm/NpuInitializer.kt`
- Create: `app/src/main/java/com/example/npullm/NpuLlmApplication.kt`

**Step 1: NpuInitializer.kt**

deep_analysis_android_integration.md 기반:
- assets/ggml-hexagon/에서 HTP skel 추출
- ADSP_LIBRARY_PATH 환경변수 설정
- `System.loadLibrary("npullm")` 호출

**Step 2: LlmEngine.kt**

JNI 네이티브 메서드 선언 + 코루틴 래퍼:
- `suspend fun loadModel(path: String, useNpu: Boolean)`
- `fun generate(prompt: String, maxTokens: Int, onToken: (String) -> Unit)`
- `fun stop()`
- `fun release()`
- `fun getPerformanceInfo(): PerfInfo`

---

## Phase 3: UI + 통합 (Task 4, 5, 6 완료 후)

### Task 7: Jetpack Compose UI

**Files:**
- Create: `app/src/main/java/com/example/npullm/MainActivity.kt`

최소 기능 UI:
- 모델 경로 입력 (TextField + 기본값 `/data/local/tmp/model.gguf`)
- NPU/CPU 토글 스위치
- 프롬프트 입력 텍스트 필드
- 생성 버튼 + 중지 버튼
- 응답 텍스트 표시 (스크롤)
- 성능 지표 (프리필 tok/s, 생성 tok/s) 실시간 표시
- 상태 표시 (로딩 중, 생성 중, 완료)

---

### Task 8: HTP skel 에셋 패키징 + 빌드 스크립트

**Files:**
- Create: `app/src/main/assets/ggml-hexagon/` (skel 라이브러리 복사)
- Create: `build-scripts/build-htp-skel.sh`
- Create: `build-scripts/setup-env.sh`

**Step 1: HTP skel 라이브러리를 assets에 복사**

Task 3에서 빌드한 `libggml-htp-v75.so`를 `app/src/main/assets/ggml-hexagon/`에 복사.

**Step 2: 빌드 스크립트 작성**

전체 빌드 프로세스를 자동화하는 셸 스크립트.

---

### Task 9: 통합 빌드 + 디바이스 테스트

**Step 1: APK 빌드**

```bash
./gradlew assembleDebug
```

**Step 2: 디바이스 배포**

```bash
adb install app/build/outputs/apk/debug/app-debug.apk
adb push models/Llama-3.2-3B-Q4_0.gguf /data/local/tmp/model.gguf
adb shell setprop vendor.fastrpc.process.unsigned 1
```

**Step 3: NPU 동작 확인**

```bash
adb logcat | grep -E "ggml-hexagon|HTP|NPU|FastRPC"
```
