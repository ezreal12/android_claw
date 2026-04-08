# NPU Engine C++ 이식 가이드

npu-llm-sample/npu-llm-engine의 C++ 코드를 qwen-sandbox-agent/npu-engine으로 이식하는 가이드.

## 1. 디렉토리 구조

### 소스 (읽기 전용)
```
npu-llm-sample/npu-llm-engine/src/main/
├── cpp/
│   ├── CMakeLists.txt          # 빌드 설정
│   ├── llm_engine.h            # 엔진 헤더
│   ├── llm_engine.cpp          # 엔진 구현
│   ├── llm_jni.cpp             # JNI 브릿지
│   └── native_file_log.h       # 네이티브 로깅
├── assets/
│   └── ggml-hexagon/           # HTP 바이너리 (.so)
└── java/
    └── com/example/npullmengine/
        ├── NpuLlmEngine.kt
        ├── NpuLlmConfig.kt
        ├── NpuInitializer.kt
        └── AppLogger.kt
```

### 대상
```
qwen-sandbox-agent/npu-engine/src/main/
├── cpp/
│   ├── CMakeLists.txt          # [복사 + 수정]
│   ├── llm_engine.h            # [복사 + 수정]
│   ├── llm_engine.cpp          # [복사 + 수정]
│   ├── llm_jni.cpp             # [복사 + 대폭 수정]
│   └── native_file_log.h       # [그대로 복사]
├── assets/
│   └── ggml-hexagon/           # [그대로 복사]
└── java/
    └── com/example/qwenagent/npu/
        ├── NpuLlmEngine.kt     # [이미 구현됨]
        └── NpuLlmConfig.kt     # [이미 구현됨]
```

## 2. 파일별 이식 상세

### 2.1 native_file_log.h — 그대로 복사

```bash
cp npu-llm-sample/npu-llm-engine/src/main/cpp/native_file_log.h \
   qwen-sandbox-agent/npu-engine/src/main/cpp/
```

변경 없음.

### 2.2 llm_engine.h — 복사 후 수정

```bash
cp npu-llm-sample/npu-llm-engine/src/main/cpp/llm_engine.h \
   qwen-sandbox-agent/npu-engine/src/main/cpp/
```

#### 변경사항

**EngineConfig 구조체에 repetition_penalty 필드 추가:**
```cpp
struct EngineConfig {
    // ... 기존 필드들 ...
    float repetition_penalty = 1.05f;  // 추가
    // ...
};
```

**LlmEngine 클래스에 메서드 추가:**
```cpp
class LlmEngine {
public:
    // ... 기존 메서드들 ...

    // 추가: generate 시그니처에 repetition_penalty 파라미터 추가
    std::string generate(const std::string& prompt, int max_tokens,
                         int top_k, float top_p, float temperature,
                         float repetition_penalty, int seed,
                         const std::string& grammar = "",
                         std::function<bool(const std::string&)> token_callback = nullptr);

    // 추가: KV 캐시 prefix 보존 클리어
    void clearKvCache(int keep_prefix);

    // ... 기존 멤버들 ...
};
```

### 2.3 llm_engine.cpp — 복사 후 수정

```bash
cp npu-llm-sample/npu-llm-engine/src/main/cpp/llm_engine.cpp \
   qwen-sandbox-agent/npu-engine/src/main/cpp/
```

#### 변경 1: generate() 함수 시그니처 변경

원본 (134행):
```cpp
llama_memory_clear(llama_get_memory(ctx_), true);
```

변경:
```cpp
// 전체 클리어 대신 clearKvCache(0) 호출로 통일
clearKvCache(0);
```

#### 변경 2: generate()에 repetition_penalty 파라미터 추가

원본 sampler 체인 (156-165행):
```cpp
llama_sampler_chain_add(sampler_, llama_sampler_init_top_k(top_k));
llama_sampler_chain_add(sampler_, llama_sampler_init_top_p(top_p, 1));
llama_sampler_chain_add(sampler_, llama_sampler_init_temp(temperature));
llama_sampler_chain_add(sampler_, llama_sampler_init_dist(seed));
```

변경 (repetition_penalty 추가):
```cpp
llama_sampler_chain_add(sampler_, llama_sampler_init_penalties(
    0, 0, repetition_penalty));  // last_n=0, repeat=0, penalty
llama_sampler_chain_add(sampler_, llama_sampler_init_top_k(top_k));
llama_sampler_chain_add(sampler_, llama_sampler_init_top_p(top_p, 1));
llama_sampler_chain_add(sampler_, llama_sampler_init_temp(temperature));
llama_sampler_chain_add(sampler_, llama_sampler_init_dist(seed));
```

> 주의: `llama_sampler_init_penalties`의 정확한 시그니처는 사용 중인 llama.cpp
> 버전에 따라 다를 수 있음. llama-cpp-src/llama-sampling.h 에서 확인 필요.

#### 변경 3: clearKvCache() 메서드 추가

파일 끝 (release() 뒤)에 추가:
```cpp
void LlmEngine::clearKvCache(int keep_prefix) {
    if (!ctx_) return;

    if (keep_prefix <= 0) {
        // 전체 클리어 (기존 동작)
        llama_memory_clear(llama_get_memory(ctx_), true);
        LOGI("clearKvCache: full clear");
    } else {
        // prefix 보존: keep_prefix 이후 토큰만 삭제
        // seq_id=0, pos_start=keep_prefix, pos_end=-1(끝까지)
        llama_kv_cache_seq_rm(ctx_, 0, keep_prefix, -1);
        LOGI("clearKvCache: kept %d prefix tokens", keep_prefix);
    }
}
```

> 주의: `llama_kv_cache_seq_rm`은 구버전 API. 최신 llama.cpp에서는
> `llama_memory` 기반 API를 사용할 수 있음. 사용 중인 llama-cpp-src 버전의
> llama.h를 확인하여 올바른 함수를 선택.

### 2.4 llm_jni.cpp — 복사 후 대폭 수정

```bash
cp npu-llm-sample/npu-llm-engine/src/main/cpp/llm_jni.cpp \
   qwen-sandbox-agent/npu-engine/src/main/cpp/
```

#### 변경 1: JNI 패키지명 변경

모든 JNI 함수의 패키지명을 변경:
```
Java_com_example_npullmengine_NpuLlmEngine_  →  Java_com_example_qwenagent_npu_NpuLlmEngine_
```

#### 변경 2: parseConfig에 repetition_penalty 추가

```cpp
static EngineConfig parseConfig(const std::string& json) {
    EngineConfig c;
    // ... 기존 파싱 ...
    c.repetition_penalty = jsonFloat(json, "repetition_penalty", 1.05f);  // 추가
    return c;
}
```

#### 변경 3: nativeGenerate 시그니처에 repetitionPenalty 추가

원본:
```cpp
JNIEXPORT jstring JNICALL
Java_com_example_npullmengine_NpuLlmEngine_nativeGenerate(
        JNIEnv* env, jobject, jlong ptr, jstring prompt,
        jint maxTokens, jint topK, jfloat topP, jfloat temperature, jint seed,
        jstring grammar)
```

변경:
```cpp
JNIEXPORT jstring JNICALL
Java_com_example_qwenagent_npu_NpuLlmEngine_nativeGenerate(
        JNIEnv* env, jobject, jlong ptr, jstring prompt,
        jint maxTokens, jint topK, jfloat topP, jfloat temperature,
        jfloat repetitionPenalty, jint seed, jstring grammar)
```

generate 호출도 변경:
```cpp
result = engine->generate(p, (int)maxTokens, (int)topK, topP, temperature,
                          repetitionPenalty, (int)seed, g);
```

#### 변경 4: nativeGenerateStreaming JNI 함수 추가

```cpp
JNIEXPORT jstring JNICALL
Java_com_example_qwenagent_npu_NpuLlmEngine_nativeGenerateStreaming(
        JNIEnv* env, jobject, jlong ptr, jstring prompt,
        jint maxTokens, jint topK, jfloat topP, jfloat temperature,
        jfloat repetitionPenalty, jint seed, jstring grammar,
        jobject callback) {

    if (ptr == 0) return env->NewStringUTF("");
    auto* engine = reinterpret_cast<LlmEngine*>(ptr);
    std::string p = jstringToString(env, prompt);
    std::string g = jstringToString(env, grammar);

    // callback을 GlobalRef로 유지
    jobject callbackRef = env->NewGlobalRef(callback);
    jclass cls = env->GetObjectClass(callbackRef);
    jmethodID onTokenMethod = env->GetMethodID(cls, "onToken",
        "(Ljava/lang/String;)Z");

    // JNI는 스레드 바운드이므로 같은 스레드에서 콜백
    auto tokenCb = [&](const std::string& token) -> bool {
        jstring jToken = safeNewStringUTF(env, token.c_str());
        jboolean cont = env->CallBooleanMethod(callbackRef, onTokenMethod, jToken);
        env->DeleteLocalRef(jToken);
        return cont == JNI_TRUE;
    };

    std::string result;
    try {
        result = engine->generate(p, (int)maxTokens, (int)topK, topP,
                                  temperature, repetitionPenalty, (int)seed,
                                  g, tokenCb);
    } catch (const std::exception& e) {
        LOGE("nativeGenerateStreaming: %s", e.what());
        env->DeleteGlobalRef(callbackRef);
        return env->NewStringUTF("[error]");
    } catch (...) {
        env->DeleteGlobalRef(callbackRef);
        return env->NewStringUTF("[error: unknown]");
    }

    env->DeleteGlobalRef(callbackRef);
    return safeNewStringUTF(env, result.c_str());
}
```

#### 변경 5: nativeClearKvCache JNI 함수 추가

```cpp
JNIEXPORT void JNICALL
Java_com_example_qwenagent_npu_NpuLlmEngine_nativeClearKvCache(
        JNIEnv*, jobject, jlong ptr, jint keepPrefix) {
    if (!ptr) return;
    auto* engine = reinterpret_cast<LlmEngine*>(ptr);
    engine->clearKvCache((int)keepPrefix);
}
```

### 2.5 CMakeLists.txt — 복사 후 수정

```bash
cp npu-llm-sample/npu-llm-engine/src/main/cpp/CMakeLists.txt \
   qwen-sandbox-agent/npu-engine/src/main/cpp/
```

#### 변경사항

**프로젝트명 변경:**
```cmake
project("npuengine" LANGUAGES C CXX)  # 기존: npullmengine
```

**라이브러리 이름 변경 (전체 파일에서):**
```
npullmengine → npuengine
```

**llama-cpp-src 경로 확인:**
소스 프로젝트와 동일한 상대 경로에 llama-cpp-src 디렉토리가 필요.
```cmake
set(LLAMA_SRC_DIR ${CMAKE_SOURCE_DIR}/../../../../llama-cpp-src)
```
실제 경로에 맞게 조정 필요.

### 2.6 HTP 바이너리 복사

```bash
mkdir -p qwen-sandbox-agent/npu-engine/src/main/assets/ggml-hexagon/
cp npu-llm-sample/npu-llm-engine/src/main/assets/ggml-hexagon/*.so \
   qwen-sandbox-agent/npu-engine/src/main/assets/ggml-hexagon/
```

## 3. llama-cpp-src 디렉토리 설정

CMakeLists.txt가 참조하는 llama-cpp-src 디렉토리가 필요합니다.

### 옵션 A: 심볼릭 링크
```bash
cd qwen-sandbox-agent
ln -s ../npu-llm-sample/llama-cpp-src llama-cpp-src
```

### 옵션 B: 직접 복사
```bash
cp -r npu-llm-sample/llama-cpp-src qwen-sandbox-agent/
```

### 옵션 C: CMakeLists.txt에서 절대 경로 사용
```cmake
set(LLAMA_SRC_DIR /home/siusiu/sandbox3/npu-llm-sample/llama-cpp-src)
```

## 4. 이식 스크립트

아래 스크립트로 C++ 파일 일괄 복사 가능:

```bash
#!/bin/bash
# migrate-cpp.sh — npu-llm-engine C++ 코드를 npu-engine으로 복사

SRC="npu-llm-sample/npu-llm-engine/src/main"
DST="qwen-sandbox-agent/npu-engine/src/main"

# 1. C++ 소스 복사
mkdir -p "$DST/cpp"
cp "$SRC/cpp/native_file_log.h" "$DST/cpp/"
cp "$SRC/cpp/llm_engine.h"     "$DST/cpp/"
cp "$SRC/cpp/llm_engine.cpp"   "$DST/cpp/"
cp "$SRC/cpp/llm_jni.cpp"      "$DST/cpp/"
cp "$SRC/cpp/CMakeLists.txt"   "$DST/cpp/"

# 2. HTP 바이너리 복사
mkdir -p "$DST/assets/ggml-hexagon"
cp "$SRC/assets/ggml-hexagon/"*.so "$DST/assets/ggml-hexagon/"

echo "C++ files copied. Apply manual changes as documented above."
```

## 5. 이식 후 변경 체크리스트

- [ ] CMakeLists.txt: 프로젝트명 `npullmengine` → `npuengine`
- [ ] CMakeLists.txt: 모든 `npullmengine` 참조를 `npuengine`으로 변경
- [ ] CMakeLists.txt: llama-cpp-src 경로 확인/조정
- [ ] llm_engine.h: `EngineConfig`에 `repetition_penalty` 필드 추가
- [ ] llm_engine.h: `LlmEngine`에 `clearKvCache(int)` 메서드 선언 추가
- [ ] llm_engine.h: `generate()` 시그니처에 `repetition_penalty` 추가
- [ ] llm_engine.cpp: `generate()`에 repetition_penalty 파라미터 + sampler 추가
- [ ] llm_engine.cpp: `clearKvCache()` 메서드 구현 추가
- [ ] llm_jni.cpp: 모든 JNI 패키지명 `npullmengine` → `qwenagent_npu` 변경
- [ ] llm_jni.cpp: `parseConfig`에 `repetition_penalty` 파싱 추가
- [ ] llm_jni.cpp: `nativeGenerate`에 `repetitionPenalty` 파라미터 추가
- [ ] llm_jni.cpp: `nativeGenerateStreaming` JNI 함수 추가
- [ ] llm_jni.cpp: `nativeClearKvCache` JNI 함수 추가
- [ ] NpuLlmEngine.kt의 `System.loadLibrary("npuengine")` 확인
- [ ] llama-cpp-src 디렉토리 연결 확인
- [ ] HTP 바이너리 (.so) 복사 확인

## 6. 3가지 개선사항 요약

### 개선 1: 스트리밍 콜백
- **원본 상태**: C++ `llm_engine.cpp`에 `token_callback` 파라미터가 있으나 JNI에서 미사용
- **변경**: `nativeGenerateStreaming` JNI 함수 추가, Kotlin `StreamingCallback` 인터페이스 연결
- **효과**: 토큰 단위 실시간 UI 업데이트 가능

### 개선 2: KV 캐시 prefix 보존
- **원본 상태**: 매 생성마다 `llama_memory_clear(ctx_, true)` 호출 (전체 클리어)
- **변경**: `clearKvCache(keepPrefix)` 메서드 추가, `keep_prefix > 0`이면 `llama_kv_cache_seq_rm` 사용
- **효과**: 시스템 프롬프트 KV를 보존하여 재계산 방지 (prefill 시간 단축)

### 개선 3: 컨텍스트 8192 + Q8_0 KV
- **원본 상태**: contextSize=0(auto, 실질적으로 512~2048), kvCacheType="q8_0"
- **변경**: NpuLlmConfig 기본값을 contextSize=8192로 설정
- **효과**: Qwen3-4B의 긴 컨텍스트 활용 가능, Q8_0으로 메모리 효율 유지
