# cui-llama.rn Android 플랫폼 통합 코드 심층 분석

## 목차
1. [네이티브 라이브러리 로딩 전체 흐름](#1-네이티브-라이브러리-로딩-전체-흐름)
2. [HTP skel 라이브러리 관리](#2-htp-skel-라이브러리-관리)
3. [JNI 바인딩 구조](#3-jni-바인딩-구조)
4. [React Native 의존성 식별](#4-react-native-의존성-식별)
5. [Gradle 빌드 설정](#5-gradle-빌드-설정)
6. [샘플 앱을 위한 최소 Android 코드 도출](#6-샘플-앱을-위한-최소-android-코드-도출)

---

## 1. 네이티브 라이브러리 로딩 전체 흐름

### 1.1 진입점: `loadNative()` 메서드

**파일**: `/android/src/main/java/com/rnllama/RNLlama.java` (174-268줄)

```java
// 174줄
public static synchronized boolean loadNative(ReactApplicationContext context) {
    if (libsLoaded) return true;

    if (Build.SUPPORTED_64_BIT_ABIS.length == 0) {
      Log.w(TAG, "Only 64-bit architectures are supported");
      return false;
    }

    // Extract HTP libraries from assets before loading native library
    try {
      extractHtpLibrariesFromAssets(context);
    } catch (Exception e) {
      Log.w(TAG, "Failed to extract HTP libraries", e);
    }
    // ... (이하 라이브러리 로딩)
}
```

**핵심 흐름**:
1. `libsLoaded` 플래그로 중복 로딩 방지 (synchronized)
2. 64비트 아키텍처만 지원 확인
3. **HTP 라이브러리 추출** (NPU 지원을 위한 핵심 단계)
4. CPU 기능 감지 (`/proc/cpuinfo` 파싱)
5. GPU/NPU 하드웨어 감지
6. 최적 JNI 라이브러리 선택 및 로딩
7. 메인 `rnllama` 라이브러리 로딩

### 1.2 CPU 기능 감지

**파일**: `/android/src/main/java/com/rnllama/RNLlama.java` (286-301줄)

```java
// 286줄
private static String getCpuFeatures() {
    StringBuilder features = new StringBuilder();
    try (BufferedReader br = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
      String line;
      while ((line = br.readLine()) != null) {
        String lower = line.toLowerCase(Locale.ROOT);
        if (lower.startsWith("features") || lower.startsWith("flags")) {
          int idx = lower.indexOf(':');
          if (idx != -1 && idx + 1 < lower.length()) {
            features.append(lower.substring(idx + 1).trim()).append(" ");
          }
        }
      }
    } catch (IOException ignored) {}
    return features.toString();
}
```

감지 대상 CPU 기능:
- `fp16` / `fphp` → FP16 연산 지원
- `dotprod` / `asimddp` → Dot Product 지원
- `i8mm` → Int8 Matrix Multiply 지원

### 1.3 SoC 감지: `isHexagonSupported()`

**파일**: `/android/src/main/java/com/rnllama/RNLlama.java` (363-381줄)

```java
// 363줄
private static boolean isHexagonSupported() {
    boolean hasQualcommHint = hasQualcommDeviceHint();

    if (Build.VERSION.SDK_INT >= 31) {
      String socModel = upperOrEmpty(Build.SOC_MODEL);
      if (!socModel.isEmpty()) {
        if (KNOWN_HEXAGON_SOC_PATTERN.matcher(socModel).find()) {
          return true;
        }
        if (hasQualcommHint &&
            (SNAPDRAGON_8_SERIES_SOC_PATTERN.matcher(socModel).find() ||
             SNAPDRAGON_8_SERIES_NAME_PATTERN.matcher(socModel).find())) {
          return true;
        }
      }
    }
    return hasQualcommHint && hasHexagonCodenameHint();
}
```

**SoC 감지 상수 정의** (26-41줄):
```java
// 알려진 Hexagon 지원 SoC 패턴
private static final Pattern KNOWN_HEXAGON_SOC_PATTERN =
    Pattern.compile("\\b(SM8450|SM8550|SM8635|SM8650|SM8750|SM8845|SM8850)\\b");

// Snapdragon 8 시리즈 SoC 패턴
private static final Pattern SNAPDRAGON_8_SERIES_SOC_PATTERN =
    Pattern.compile("\\bSM8\\d{3}\\b");

// Snapdragon 8 시리즈 이름 패턴
private static final Pattern SNAPDRAGON_8_SERIES_NAME_PATTERN =
    Pattern.compile("SNAPDRAGON\\s*8");

// Hexagon 코드네임 패턴 (하드웨어/보드 이름에서 탐지)
private static final Pattern HEXAGON_CODENAME_PATTERN =
    Pattern.compile("(taro|kalama|pineapple|sun|lanai)");
```

**감지 계층 구조**:
```
isHexagonSupported()
  ├── API 31+ : Build.SOC_MODEL 직접 확인
  │   ├── KNOWN_HEXAGON_SOC_PATTERN 매칭 → true
  │   └── Qualcomm 힌트 + SM8xxx 패턴 → true
  └── hasQualcommDeviceHint() && hasHexagonCodenameHint()

hasQualcommDeviceHint()
  ├── hasHexagonCodenameHint() (taro/kalama/pineapple/sun/lanai)
  ├── Build.HARDWARE, BOARD, MANUFACTURER, BRAND, MODEL 검사
  └── API 31+ : Build.SOC_MANUFACTURER, SOC_MODEL 검사
      → "adreno|qcom|qualcomm|snapdragon" 패턴 매칭

hasAdrenoGpuHint()  ← OpenCL GPU 감지 (별도 플래그)
  ├── hasQualcommDeviceHint() → true
  └── API 31+ : Build.SOC_MODEL의 SM8xxx 패턴 → true
```

### 1.4 라이브러리 선택 우선순위

**파일**: `/android/src/main/java/com/rnllama/RNLlama.java` (197-261줄)

`System.loadLibrary()` 호출 순서 (arm64-v8a 기준, 최우선순위 → 최저순위):

| 순서 | 라이브러리 이름 | 조건 |
|------|---------------|------|
| 1 | `rnllama_jni_v8_2_dotprod_i8mm_hexagon_opencl` | dotprod + i8mm + hexagon + adreno |
| 2 | `rnllama_jni_v8_2_dotprod_i8mm` | dotprod + i8mm |
| 3 | `rnllama_jni_v8_2_dotprod` | dotprod |
| 4 | `rnllama_jni_v8_2_i8mm` | i8mm |
| 5 | `rnllama_jni_v8_2` | fp16 |
| 6 | `rnllama_jni_v8` | arm64 기본 |
| 7 | `rnllama_jni` | 최종 폴백 |

**NPU 사용을 위한 핵심**: `rnllama_jni_v8_2_dotprod_i8mm_hexagon_opencl` 라이브러리가 선택되어야 함 (순위 1). 이를 위해 4가지 조건이 모두 만족되어야 함:
- `hasDotProd == true`
- `hasI8mm == true`
- `hasHexagon == true` (isHexagonSupported() → Qualcomm SoC 감지)
- `hasAdreno == true` (hasAdrenoGpuHint() → Adreno GPU 감지)

**라이브러리 2단계 로딩** (260-262줄):
```java
System.loadLibrary("rnllama");                    // 메인 rnllama 라이브러리 (llama.cpp 코어)
nativeSetLoadedLibrary(loadedLib);                 // C++에 어떤 JNI 라이브러리가 로딩됐는지 알려줌
libsLoaded = true;
```

`nativeSetLoadedLibrary()`는 JNI를 통해 C++ 전역 변수 `g_android_loaded_library`에 값을 저장하며, 이 정보는 나중에 TypeScript 레이어에 `androidLib` 속성으로 노출됨.

### 1.5 ADSP_LIBRARY_PATH 환경변수 설정

**파일**: `/android/src/main/java/com/rnllama/RNLlama.java` (164-171줄)

```java
// 164줄
try {
    String htpLibPath = htpDir.getAbsolutePath();
    android.system.Os.setenv("ADSP_LIBRARY_PATH", htpLibPath, true);
    android.system.Os.setenv("LM_GGML_HEXAGON_NDEV", "16", true);
    Log.d(NAME, "Set ADSP_LIBRARY_PATH=" + htpLibPath);
} catch (Exception e) {
    Log.w(NAME, "Failed to set ADSP_LIBRARY_PATH", e);
}
```

**핵심**: `android.system.Os.setenv()`를 사용하여 프로세스 레벨에서 환경변수를 설정한다:
- `ADSP_LIBRARY_PATH` → HTP skel 라이브러리가 추출된 디렉터리 경로. Qualcomm FastRPC가 이 경로에서 DSP 라이브러리를 로딩함.
- `LM_GGML_HEXAGON_NDEV` → `"16"` (최대 16개 Hexagon 디바이스/세션). C++ 쪽 `ggml-hexagon.cpp` 3170-3181줄에서 이 값을 `getenv()`로 읽어 `opt_ndev`에 반영함.

---

## 2. HTP skel 라이브러리 관리

### 2.1 assets에서 skel 라이브러리 추출 과정

**파일**: `/android/src/main/java/com/rnllama/RNLlama.java` (150-172줄)

```java
// 150줄
private static void extractHtpLibrariesFromAssets(android.content.Context context) {
    File htpDir = resolveHtpDirectory(context);
    if (htpDir == null) {
      Log.w(NAME, "Could not resolve HTP directory; Hexagon backend will be disabled");
      return;
    }

    Log.d(NAME, "Using " + htpDir.getAbsolutePath() + " for HTP libraries");

    if (!ensureHtpLibraries(context, htpDir)) {
      Log.w(NAME, "Could not install Hexagon libraries; Hexagon backend will be disabled");
      return;
    }

    // 환경변수 설정 (ADSP_LIBRARY_PATH, LM_GGML_HEXAGON_NDEV)
    // ...
}
```

**전체 추출 흐름**:
```
extractHtpLibrariesFromAssets()
  ├── resolveHtpDirectory()     → HTP 라이브러리를 저장할 디렉터리 결정
  ├── ensureHtpLibraries()      → assets에서 .so 파일 복사
  └── setenv()                  → 환경변수 설정
```

### 2.2 HTP 디렉터리 해석

**파일**: `/android/src/main/java/com/rnllama/RNLlama.java` (95-113줄)

```java
// 95줄
private static File resolveHtpDirectory(android.content.Context context) {
    File[] candidates = new File[] {
      getPrivateHtpDir(context),
      new File(context.getFilesDir(), HTP_DIR_NAME),
      context.getCodeCacheDir() != null ? new File(context.getCodeCacheDir(), HTP_DIR_NAME) : null,
      context.getCacheDir() != null ? new File(context.getCacheDir(), HTP_DIR_NAME) : null,
      context.getExternalFilesDir(null) != null ? new File(context.getExternalFilesDir(null), HTP_DIR_NAME) : null
    };

    for (File candidate : candidates) {
      if (candidate == null) continue;
      if (prepareHtpDirectory(candidate, "HTP directory candidate")) {
        return candidate;
      }
    }
    // ...
}
```

**디렉터리 후보 우선순위**:
1. `context.getDir("rnllama-htp", MODE_PRIVATE)` → `/data/data/<pkg>/app_rnllama-htp/`
2. `context.getFilesDir()/rnllama-htp` → `/data/data/<pkg>/files/rnllama-htp/`
3. `context.getCodeCacheDir()/rnllama-htp` → `/data/data/<pkg>/code_cache/rnllama-htp/`
4. `context.getCacheDir()/rnllama-htp` → `/data/data/<pkg>/cache/rnllama-htp/`
5. `context.getExternalFilesDir(null)/rnllama-htp` → `/storage/emulated/0/Android/data/<pkg>/files/rnllama-htp/`

### 2.3 버전별 skel 라이브러리 목록

**파일**: `/android/src/main/java/com/rnllama/RNLlama.java` (26-32줄)

```java
// 26줄
private static final String[] HTP_LIBS = {
    "libggml-htp-v69.so",
    "libggml-htp-v73.so",
    "libggml-htp-v75.so",
    "libggml-htp-v79.so",
    "libggml-htp-v81.so"
};
```

각 버전은 Hexagon DSP 아키텍처 버전에 대응:
- v69: 초기 Hexagon DSP
- v73: SM8450 (Snapdragon 8 Gen 1) 등
- v75: SM8550 (Snapdragon 8 Gen 2) 등
- v79: SM8635/SM8650 (Snapdragon 8 Gen 3) 등
- v81: SM8750/SM8845/SM8850 (최신)

**중요**: 모든 5개 버전이 일괄 추출됨. 특정 버전 선택은 Java 레벨이 아닌 C++ `ggml-hexagon.cpp`에서 자동 감지하여 이루어진다 (`get_hex_arch_ver()` 호출, 3082줄).

### 2.4 라이브러리 추출 및 권한 설정

**파일**: `/android/src/main/java/com/rnllama/RNLlama.java` (125-148줄)

```java
// 125줄
private static boolean ensureHtpLibraries(android.content.Context context, File htpDir) {
    for (String libName : HTP_LIBS) {
      File outFile = new File(htpDir, libName);
      try {
        try (InputStream in = context.getAssets().open("ggml-hexagon/" + libName);
             FileOutputStream out = new FileOutputStream(outFile)) {
          byte[] buffer = new byte[8192];
          int read;
          while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
          }
          out.flush();
        }
        setHtpFilePermissions(outFile);
        Log.d(NAME, "Extracted HTP library: " + libName);
      } catch (Exception e) {
        Log.w(NAME, "Failed to extract HTP library " + libName, e);
        return false;
      }
    }
    return true;
}
```

**에셋 경로**: `assets/ggml-hexagon/libggml-htp-vXX.so`

**권한 설정** (115-123줄):
```java
// 115줄
private static void setHtpFilePermissions(File file) {
    file.setReadable(true, false);    // 모든 사용자 읽기 가능
    file.setExecutable(true, false);  // 모든 사용자 실행 가능
    try {
      android.system.Os.chmod(file.getAbsolutePath(), HTP_FILE_MODE);  // 0755
    } catch (Exception e) {
      Log.w(NAME, "Failed to chmod HTP library " + file.getAbsolutePath(), e);
    }
}
```

**디렉터리 권한 설정** (50-84줄):
```java
// 73줄 (prepareHtpDirectory 내부)
dir.setReadable(true, false);
dir.setExecutable(true, false);
dir.setWritable(true, true);
android.system.Os.chmod(dir.getAbsolutePath(), HTP_DIR_MODE);  // 0755
```

---

## 3. JNI 바인딩 구조

### 3.1 JNI 함수 목록

**파일**: `/android/src/main/RNLlamaJSI.cpp`

전체 JNI 함수 3개:

```cpp
// 10줄 - JSI 바인딩 설치 (RN 전용)
extern "C" JNIEXPORT void JNICALL
Java_com_rnllama_RNLlamaModule_installJSIBindings(
    JNIEnv *env, jobject thiz,
    jlong runtimePtr, jobject callInvokerHolder);

// 39줄 - 로딩된 네이티브 라이브러리 이름 전달 (독립 가능)
extern "C" JNIEXPORT void JNICALL
Java_com_rnllama_RNLlama_nativeSetLoadedLibrary(
    JNIEnv *env, jclass /*clazz*/, jstring name);

// 48줄 - JSI 바인딩 정리 (RN 전용)
extern "C" JNIEXPORT void JNICALL
Java_com_rnllama_RNLlamaModule_cleanupJSIBindings(
    JNIEnv *env, jobject /*thiz*/);
```

### 3.2 JSI vs JNI 구분

**JSI (JavaScript Interface)** — React Native 전용:
- `installJSIBindings`: JSI 런타임에 함수들을 등록. `facebook::jsi::Runtime`과 `CallInvoker` 필요.
- `cleanupJSIBindings`: JSI 리소스 정리.
- 이 두 함수는 React Native의 JSI 인프라에 완전히 의존.

**JNI (Java Native Interface)** — 독립 가능:
- `nativeSetLoadedLibrary`: 순수 JNI 함수. JSI 의존성 없이 C++ 전역 변수에 문자열을 저장할 뿐.

### 3.3 llama.cpp 호출 경로 (JSI 경유)

**파일**: `/cpp/jsi/RNLlamaJSI.cpp` (356줄~)

```
[TypeScript]
  → llamaInitContext() (JSI 글로벌 함수)
    → [C++] rnllama_jsi::installJSIBindings()
      → parseCommonParams()           // JS 파라미터 → common_params
      → llama_backend_init()          // ggml 백엔드 초기화
      → getFilteredDefaultDevices()   // Android: Hexagon 디바이스 필터링
      → rnllama::llama_rn_context::loadModel()  // 모델 로딩
        → llama_init_from_model()     // llama.cpp 코어
```

**Android에서 Hexagon 디바이스 필터링** (59-69줄):

```cpp
// 59줄
static bool shouldExcludeHexagonDevice(lm_ggml_backend_dev_t dev) {
#if defined(LM_GGML_USE_HEXAGON)
    const char *dev_name = lm_ggml_backend_dev_name(dev);
    if (dev_name != nullptr && strncmp(dev_name, "HTP", 3) == 0) {
        return true;  // 기본 디바이스 목록에서 Hexagon 제외
    }
#else
    (void) dev;
#endif
    return false;
}
```

**핵심**: `getFilteredDefaultDevices()`는 기본 디바이스 목록에서 HTP 디바이스를 **제외**한다. 사용자가 명시적으로 `devices: ["HTP0"]` 등을 지정해야만 Hexagon이 사용된다.

### 3.4 빌드 시스템의 라이브러리 구조

**두 단계 라이브러리 구조**:

| 라이브러리 | 역할 | JSI 의존 |
|-----------|------|---------|
| `librnllama.so` (또는 변형들) | llama.cpp 코어 + ggml 백엔드 | 없음 |
| `librnllama_jni.so` (또는 변형들) | JSI 바인딩 + JNI 래퍼 | 있음 (ReactAndroid::jsi, fbjni) |

**CMake 빌드 함수** (`/android/src/main/CMakeLists.txt` 43-142줄):

```cmake
function(build_rnllama_jni jni_name rnllama_name arch cpu_flags)
    # ...
    add_library(${jni_name} SHARED ${JNI_SOURCE_FILES})

    # RN 의존성 링킹
    target_link_libraries(${jni_name} PRIVATE
        ${LOG_LIB} android fbjni::fbjni
        ReactAndroid::jsi ReactAndroid::reactnative
    )

    # rnllama 코어 라이브러리 링킹
    target_link_libraries(${jni_name} PRIVATE ${rnllama_name})
endfunction()
```

---

## 4. React Native 의존성 식별

### 4.1 RN에만 의존하는 코드

| 파일 | RN 의존성 | 제거 필요 |
|------|----------|---------|
| `RNLlamaModule.java` | `NativeRNLlamaSpec`, `ReactApplicationContext`, `CallInvokerHolderImpl`, `Promise` | **전체 제거** |
| `RNLlamaPackage.java` | `TurboReactPackage`, `ReactApplicationContext`, `ReactModuleInfo` | **전체 제거** |
| `RNLlama.java` 43줄 | `ReactApplicationContext reactContext` 필드 | Context로 교체 |
| `RNLlama.java` 174줄 | `loadNative(ReactApplicationContext context)` 시그니처 | `Context`로 교체 |
| `RNLlamaJSI.cpp` | `fbjni.h`, `ReactCommon/CallInvokerHolder.h`, `jsi/RNLlamaJSI.h` | JSI 부분 제거 |
| `CMakeLists.txt` (메인) | `ReactAndroid`, `fbjni` 패키지 | JNI 래퍼 재구성 |

### 4.2 독립적으로 사용 가능한 코드

| 코드 | 독립성 | 비고 |
|------|-------|------|
| `RNLlama.java`의 HTP 추출 로직 (50-172줄) | **독립 가능** | `ReactApplicationContext` → `android.content.Context`로 교체만 필요 |
| `RNLlama.java`의 SoC 감지 (321-381줄) | **완전 독립** | `android.os.Build` API만 사용 |
| `RNLlama.java`의 CPU 기능 감지 (286-301줄) | **완전 독립** | `/proc/cpuinfo` 파싱만 사용 |
| `RNLlama.java`의 라이브러리 선택 (197-261줄) | **독립 가능** | `System.loadLibrary()` 호출 순서만 유지 |
| `rnllama` CMakeLists.txt | **완전 독립** | React Native 의존성 없음 |
| `cpp/ggml-hexagon/` 전체 | **완전 독립** | 순수 C/C++, Hexagon SDK만 필요 |
| `cpp/rn-llama.cpp` | **대부분 독립** | rnllama 네임스페이스, llama.cpp 래퍼 |

### 4.3 RN 제거 대상 상세

**RNLlama.java에서 제거할 RN 코드**:
```java
// 제거: import
import com.facebook.react.bridge.ReactApplicationContext;  // 6줄

// 교체: 필드
private final ReactApplicationContext reactContext;  // 43줄
→ private final android.content.Context appContext;

// 교체: 생성자
public RNLlama(ReactApplicationContext reactContext)  // 45줄
→ public RNLlama(android.content.Context context)

// 교체: loadNative 시그니처
public static synchronized boolean loadNative(ReactApplicationContext context)  // 174줄
→ public static synchronized boolean loadNative(android.content.Context context)
```

---

## 5. Gradle 빌드 설정

### 5.1 네이티브 빌드 통합 방식

**파일**: `/android/build.gradle`

**CMake 통합** (156-161줄, 168-172줄):
```groovy
externalNativeBuild {
    cmake {
        abiFilters (*reactNativeArchitectures())  // ["x86_64", "arm64-v8a"]
        arguments(*cmakeArgs)
    }
}
externalNativeBuild {
    cmake {
        path = file('src/main/CMakeLists.txt')
    }
}
```

**빌드 모드 분기** (20줄, 173-180줄):
```groovy
def isRNLlamaBuildFromSource = (project.findProperty("rnllamaBuildFromSource") ?: "false")
    .toString() == "true"

// 소스 빌드 시 prebuilt jniLibs 제외
if (isRNLlamaBuildFromSource) {
    sourceSets {
        main { jniLibs.srcDirs = [] }
    }
}
```

### 5.2 HTP 에셋 복사 태스크

**파일**: `/android/build.gradle` (19-75줄)

```groovy
// 19줄
def htpLibSourceDir = new File(repoRootDir, "bin/arm64-v8a")

// 29줄 - syncRNLlamaHtpAssets 태스크
def syncTask = applicationProject.tasks.register("syncRNLlamaHtpAssets", Copy) {
    group = "llama.rn"
    description = "Copies llama.rn Hexagon HTP libraries into the host application's assets directory."

    onlyIf {
        if (!htpLibSourceDir.exists()) {
            logger.info("llama.rn: No HTP libraries found at ${htpLibSourceDir.absolutePath}")
            return false
        }
        true
    }

    doFirst {
        // 기존 .so 파일 정리
        ggmlHexagonDir.listFiles({ File dir, String name ->
            name.startsWith("libggml-htp-") && name.endsWith(".so")
        } as FilenameFilter)?.each { File lib -> lib.delete() }
    }

    into(assetsRootDir)
    from(htpLibSourceDir) {
        include "libggml-htp-*.so"
        into "ggml-hexagon"
    }
}

// preBuild에 의존성 추가
applicationProject.tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(syncTask)
}
```

**HTP 에셋 복사 흐름**:
```
빌드 시작
  → preBuild 태스크
    → syncRNLlamaHtpAssets 태스크 실행
      → <repo-root>/bin/arm64-v8a/libggml-htp-*.so
        → <app>/src/main/assets/ggml-hexagon/libggml-htp-*.so
```

### 5.3 Hexagon SDK 감지

**파일**: `/android/build.gradle` (136-154줄)

```groovy
def hexagonSdkRoot = System.getenv('HEXAGON_SDK_ROOT')
    ?: "${homeDir}/.hexagon-sdk/6.4.0.2"
def hexagonToolsRoot = System.getenv('HEXAGON_TOOLS_ROOT')
    ?: "${homeDir}/.hexagon-sdk/6.4.0.2/tools/HEXAGON_Tools/19.0.04"
def hexagonPresent = file(hexagonSdkRoot).exists() && file(hexagonToolsRoot).exists()

def cmakeArgs = [
    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
    "-DRNLLAMA_BUILD_FROM_SOURCE=${rnllamaBuildFromSourceFlag}",
    "-DANDROID_STL=c++_shared",
    "-DREACT_NATIVE_MINOR_VERSION=${REACT_NATIVE_MINOR_VERSION}"
]

if (hexagonPresent) {
    cmakeArgs += [
        "-DHEXAGON_SDK_ROOT=${hexagonSdkRoot}",
        "-DHEXAGON_TOOLS_ROOT=${hexagonToolsRoot}"
    ]
}
```

### 5.4 패키징 옵션

**파일**: `/android/build.gradle` (197-216줄)

```groovy
packagingOptions {
    jniLibs {
        excludes += ["**/libcdsprpc.so"]  // Hexagon SDK 라이브러리 제외 (디바이스에 이미 존재)
    }
    excludes = [
        "**/libc++_shared.so",
        "**/libfbjni.so",
        "**/libjsi.so",
        // ... RN 관련 .so 파일들
    ]
}
```

### 5.5 빌드 변형 (Variants) 구성

**rnllama 코어 라이브러리 변형** (`/android/src/main/rnllama/CMakeLists.txt` 347-363줄):

| 타겟 | 아키텍처 | CPU 플래그 |
|------|---------|-----------|
| `rnllama` | generic | (없음) |
| `rnllama_v8` | arm | `-march=armv8-a` |
| `rnllama_v8_2` | arm | `-march=armv8.2-a` |
| `rnllama_v8_2_dotprod` | arm | `-march=armv8.2-a+dotprod` |
| `rnllama_v8_2_i8mm` | arm | `-march=armv8.2-a+i8mm` |
| `rnllama_v8_2_dotprod_i8mm` | arm | `-march=armv8.2-a+dotprod+i8mm` |
| `rnllama_v8_2_dotprod_i8mm_hexagon_opencl` | arm | `-march=armv8.2-a+dotprod+i8mm` |
| `rnllama_x86_64` | x86 | `-march=x86-64 -msse4.2 -mpopcnt` |

**JNI 래퍼 변형** (`/android/src/main/CMakeLists.txt` 144-168줄) — 위와 1:1 대응.

---

## 6. 샘플 앱을 위한 최소 Android 코드 도출

### 6.1 NPU 초기화에 반드시 필요한 Java 코드

**필수 1: HTP 라이브러리 추출 및 환경변수 설정**

`RNLlama.java`에서 추출해야 할 메서드들:
- `extractHtpLibrariesFromAssets()` (150-172줄) — 핵심 진입점
- `resolveHtpDirectory()` (95-113줄) — 디렉터리 결정
- `getPrivateHtpDir()` (86-93줄) — 프라이빗 디렉터리
- `prepareHtpDirectory()` (50-84줄) — 디렉터리 준비 및 권한
- `ensureHtpLibraries()` (125-148줄) — 에셋에서 .so 추출
- `setHtpFilePermissions()` (115-123줄) — 파일 권한 설정

**필수 2: SoC/하드웨어 감지**
- `isHexagonSupported()` (363-381줄) — Hexagon 지원 여부
- `hasQualcommDeviceHint()` (326-346줄) — Qualcomm 디바이스 힌트
- `hasHexagonCodenameHint()` (321-324줄) — 코드네임 힌트
- `hasAdrenoGpuHint()` (348-361줄) — Adreno GPU 힌트

**필수 3: CPU 기능 감지 및 라이브러리 선택**
- `getCpuFeatures()` (286-301줄)
- `isArm64V8a()` (272-277줄)
- `isX86_64()` (279-284줄)
- `tryLoadLibrary()` (304-311줄)

**필수 4: 상수 정의** (22-41줄 전체)

### 6.2 JNI 바인딩에 필요한 최소 코드

**JSI를 제거한 후 필요한 최소 JNI 구조**:

현재 `RNLlamaJSI.cpp`에는 3개 JNI 함수가 있는데, 샘플 앱에서는:

1. `Java_com_rnllama_RNLlama_nativeSetLoadedLibrary` — **유지 가능** (순수 JNI)
2. `Java_com_rnllama_RNLlamaModule_installJSIBindings` — **제거** (JSI 의존)
3. `Java_com_rnllama_RNLlamaModule_cleanupJSIBindings` — **제거** (JSI 의존)

대신 새로운 JNI 래퍼가 필요:
- 모델 로딩: `llama_model_load_from_file()` → JNI 래퍼
- 컨텍스트 생성: `llama_init_from_model()` → JNI 래퍼
- 추론 실행: `llama_decode()` → JNI 래퍼
- 기타 llama.cpp API → JNI 래퍼

### 6.3 제거 가능한 RN 코드 목록

| 파일 | 조치 | 사유 |
|------|------|------|
| `RNLlamaModule.java` | **전체 삭제** | TurboModule, JSI 바인딩 설치 |
| `RNLlamaPackage.java` | **전체 삭제** | RN 패키지 등록 |
| `NativeRNLlamaSpec` (codegen) | **전체 삭제** | RN codegen 생성물 |
| `RNLlama.java` | **수정 필요** | `ReactApplicationContext` → `Context` 교체 |
| `RNLlamaJSI.cpp` | **전면 재작성** | JSI → 순수 JNI 래퍼로 교체 |
| `CMakeLists.txt` (메인) | **전면 재작성** | `ReactAndroid`, `fbjni` 제거, 순수 JNI로 교체 |
| `build.gradle` | **전면 재작성** | RN 플러그인, codegen, RN 버전 감지 제거 |

### 6.4 샘플 앱 최소 구조 제안

```
sample-app/
├── app/
│   ├── src/main/
│   │   ├── java/com/sample/llama/
│   │   │   ├── LlamaNative.java          ← RNLlama.java에서 추출 (HTP + 라이브러리 로딩)
│   │   │   └── LlamaInference.java       ← 새 JNI 바인딩 래퍼
│   │   ├── assets/
│   │   │   └── ggml-hexagon/             ← HTP skel 라이브러리
│   │   │       ├── libggml-htp-v69.so
│   │   │       ├── libggml-htp-v73.so
│   │   │       ├── libggml-htp-v75.so
│   │   │       ├── libggml-htp-v79.so
│   │   │       └── libggml-htp-v81.so
│   │   ├── jniLibs/arm64-v8a/            ← prebuilt .so 파일
│   │   │   ├── librnllama.so             (또는 변형)
│   │   │   └── librnllama_jni.so         (새 JNI 래퍼)
│   │   └── CMakeLists.txt                ← JNI 래퍼 빌드 (RN 의존성 없음)
│   └── build.gradle                       ← 순수 Android 빌드
└── cpp/
    └── (기존 rnllama 소스)                ← 변경 없음
```

### 6.5 NPU 활성화 조건 요약

Android 앱에서 NPU(Hexagon HTP)를 사용하려면:

1. **빌드 시**: Hexagon SDK가 설치되어 있어야 `_hexagon_opencl` 변형 라이브러리가 빌드됨
2. **에셋 포함**: `assets/ggml-hexagon/libggml-htp-*.so` skel 라이브러리가 APK에 포함되어야 함
3. **런타임 초기화** (Java):
   - `extractHtpLibrariesFromAssets()` 호출 → skel 추출 + `ADSP_LIBRARY_PATH` 설정
   - `loadNative()` 호출 → `rnllama_jni_v8_2_dotprod_i8mm_hexagon_opencl` 로딩
4. **모델 로딩 시** (C++):
   - `devices` 파라미터에 `"HTP0"` 등 Hexagon 디바이스를 명시적으로 지정
   - (기본적으로 `getFilteredDefaultDevices()`가 HTP를 제외하므로 명시 필요)
5. **C++ 백엔드 자동 초기화**:
   - `lm_ggml_backend_hexagon_reg()` → `htpdrv_init()` → DSP 연결
   - `lm_ggml_hexagon_init()` → `LM_GGML_HEXAGON_NDEV` 환경변수 읽기 → 세션 생성
   - `get_hex_arch_ver()` → 실제 DSP 아키텍처 버전 자동 감지

---

## 부록: 핵심 파일 경로 참조

| 파일 | 절대 경로 |
|------|----------|
| RNLlama.java | `/home/siusiu/sandbox3/cui-llama.rn/android/src/main/java/com/rnllama/RNLlama.java` |
| RNLlamaModule.java | `/home/siusiu/sandbox3/cui-llama.rn/android/src/main/java/com/rnllama/RNLlamaModule.java` |
| RNLlamaPackage.java | `/home/siusiu/sandbox3/cui-llama.rn/android/src/main/java/com/rnllama/RNLlamaPackage.java` |
| RNLlamaJSI.cpp (Android JNI) | `/home/siusiu/sandbox3/cui-llama.rn/android/src/main/RNLlamaJSI.cpp` |
| CMakeLists.txt (메인) | `/home/siusiu/sandbox3/cui-llama.rn/android/src/main/CMakeLists.txt` |
| CMakeLists.txt (rnllama) | `/home/siusiu/sandbox3/cui-llama.rn/android/src/main/rnllama/CMakeLists.txt` |
| build.gradle | `/home/siusiu/sandbox3/cui-llama.rn/android/build.gradle` |
| RNLlamaJSI.h (C++) | `/home/siusiu/sandbox3/cui-llama.rn/cpp/jsi/RNLlamaJSI.h` |
| RNLlamaJSI.cpp (C++) | `/home/siusiu/sandbox3/cui-llama.rn/cpp/jsi/RNLlamaJSI.cpp` |
| rn-llama.h | `/home/siusiu/sandbox3/cui-llama.rn/cpp/rn-llama.h` |
| ggml-hexagon.cpp | `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/ggml-hexagon.cpp` |
| htp-drv.h | `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/htp-drv.h` |
| build-hexagon-htp.sh | `/home/siusiu/sandbox3/cui-llama.rn/scripts/build-hexagon-htp.sh` |
