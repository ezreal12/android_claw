# Android 환경 llama-server 실행 가능성 기술 검토

> 분석 일자: 2026-04-07  
> 대상 디바이스: Galaxy S25 Ultra (Snapdragon 8 Elite, 12GB RAM)  
> 분석 대상: llama-server / llama.cpp 라이브러리 모드 / 현재 npu-llm-sample 엔진  
> 분석 목적: llama-server 또는 동등 기능을 Android 앱 내에서 활용할 수 있는지 판정

---

## 목차

1. [검토 항목 1: llama-server NDK 빌드 및 앱 내 실행](#1-llama-server-ndk-빌드-및-앱-내-실행)
2. [검토 항목 2: llama.cpp 라이브러리 직접 사용 (JNI 개선)](#2-llamacpp-라이브러리-직접-사용-jni-개선)
3. [검토 항목 3: Jinja 템플릿 라이브러리 모드 사용 가능성](#3-jinja-템플릿-라이브러리-모드-사용-가능성)
4. [검토 항목 4: 현재 엔진 코드 개선 방안](#4-현재-엔진-코드-개선-방안)
5. [종합 판정 및 권장 방향](#5-종합-판정-및-권장-방향)

---

## 1. llama-server NDK 빌드 및 앱 내 실행

### 1.1 NDK 크로스 컴파일 가능성

**판정: 가능**

llama.cpp는 순수 C/C++ 프로젝트로, Android NDK의 CMake toolchain을 사용한 크로스 컴파일이 공식적으로 지원된다. llama-server도 동일한 빌드 시스템을 사용하므로 기술적으로 arm64-v8a 타겟 빌드가 가능하다.

```bash
# 기본 빌드 명령 예시
cmake -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DBUILD_SHARED_LIBS=OFF \
  llama.cpp
```

**단, llama-server의 추가 의존성**:
- llama-server는 `cpp-httplib` (헤더 온리 HTTP 라이브러리)에 의존
- cpp-httplib는 POSIX 소켓 기반이며 Android에서도 동작
- OpenSSL/HTTPS는 Android에서 별도 빌드 필요 (localhost에서는 불필요)

### 1.2 Android에서 localhost HTTP 서버 실행

**판정: 조건부 가능**

| 항목 | 상태 | 비고 |
|------|------|------|
| 포트 바인딩 (1024+) | 가능 | root 불필요, 8080 등 사용 |
| 포트 바인딩 (1024 미만) | 불가 | root 권한 필요 |
| 앱 내부 프로세스 통신 | 가능 | localhost 루프백은 권한 불필요 |
| 네트워크 퍼미션 | 필요 | `INTERNET` 퍼미션 (localhost 포함) |

Android 앱은 자체 프로세스 내에서 `ServerSocket` 또는 네이티브 `bind()`를 통해 HTTP 서버를 실행할 수 있다. 같은 앱 내에서 HTTP 클라이언트로 `http://127.0.0.1:PORT`에 접근하는 것은 자유롭다.

### 1.3 백그라운드 프로세스 제한 (핵심 문제)

**판정: 심각한 제약 존재**

Android 12+ (API 31+)의 주요 제한:

| 제한 사항 | 영향 | 대응 방안 |
|-----------|------|-----------|
| **Phantom Process Killer** | 앱이 포크한 자식 프로세스를 32개 초과 시 강제 종료 | llama-server를 별도 프로세스가 아닌 앱 내 스레드로 실행 |
| **Background Service 제한** | 앱이 백그라운드로 전환 시 서비스 종료 가능 | Foreground Service + 알림 필수 |
| **Foreground Service 유형 제한** | Android 14+에서 FGS 유형 선언 필수 | `dataSync` 또는 `specialUse` 유형 선언 |
| **App Standby Bucket** | 자주 사용하지 않는 앱의 리소스 제한 | 사용자 인터랙션이 있는 동안만 실행 |
| **배터리 최적화** | Doze 모드에서 네트워크/CPU 제한 | 배터리 최적화 예외 요청 |

**가장 큰 리스크**: llama-server를 `Runtime.exec()`로 별도 프로세스로 실행하면, Android의 Phantom Process Killer가 예고 없이 종료할 수 있다. 이는 모델 로딩에 수십 초가 걸리는 LLM 환경에서 치명적이다.

### 1.4 llama-server 앱 내 실행의 아키텍처적 문제

llama-server를 Android에서 실행하는 방식은 두 가지로 나뉜다:

**방식 A: 별도 바이너리로 실행 (exec)**
```
App Process ──(HTTP)──> llama-server process (포크됨)
```
- 장점: llama-server 코드 수정 불필요
- 단점: Phantom Process Killer 대상, IPC 오버헤드, SELinux 제약 가능

**방식 B: 앱 내 스레드로 HTTP 서버 실행 (JNI)**
```
App Process
  ├── Main Thread (UI)
  ├── LLM Thread (llama.cpp 추론)
  └── HTTP Server Thread (cpp-httplib)
```
- 장점: 프로세스 종료 리스크 없음, 메모리 공유
- 단점: llama-server 코드를 JNI 래퍼로 재구성 필요, 복잡도 증가

**방식 B의 근본적 질문**: HTTP 서버를 앱 내부에 띄울 거면, 왜 HTTP를 거쳐야 하는가? JNI로 직접 호출하는 것이 더 효율적이다.

### 1.5 llama-server 실행 판정

| 방식 | 판정 | 이유 |
|------|------|------|
| 별도 프로세스 (exec) | **불가** | Phantom Process Killer, SELinux, 불안정 |
| 앱 내 스레드 (JNI+HTTP) | **조건부 가능** | 기술적으로 가능하나 비효율적 |
| **라이브러리 직접 사용 (JNI)** | **권장** | 가장 안정적이고 효율적 |

---

## 2. llama.cpp 라이브러리 직접 사용 (JNI 개선)

### 2.1 현재 구현 분석

현재 `npu-llm-sample`은 이미 llama.cpp를 JNI로 통합하여 사용 중이다:

```
LlmEngine.kt (Kotlin)
  → NpuLlmEngine.kt (JNI 브리지)
    → llm_jni.cpp (JNI 네이티브)
      → llm_engine.cpp (C++ 래퍼)
        → llama.cpp API (llama_model, llama_context, llama_sampler)
```

**현재 구현의 주요 한계**:

| 한계 | 현재 상태 | llama-server와의 차이 |
|------|-----------|----------------------|
| KV 캐시 | 매 턴 `llama_memory_clear()` 호출로 전체 초기화 | llama-server는 슬롯 기반으로 KV 캐시 재사용 |
| 스트리밍 | C++에 콜백 있으나 JNI에서 미활용 (전체 결과 일괄 반환) | 토큰별 SSE 스트리밍 |
| 채팅 템플릿 | 수동 문자열 조립 (Kotlin 측) | Jinja 템플릿 엔진 내장 |
| Tool calling 파싱 | GBNF 문법으로 JSON 강제 + Kotlin에서 수동 파싱 | 자동 tool call 감지 및 파싱 |
| 동시 요청 | 단일 요청만 처리 | 슬롯 기반 다중 요청 처리 |

### 2.2 개선 가능 항목별 분석

#### 2.2.1 KV 캐시 재사용

**판정: 구현 가능 (중간 난이도)**

현재 코드 (`llm_engine.cpp:134`):
```cpp
// Clear KV cache from previous generation.
// Our app reconstructs the full prompt each turn, so old cache is invalid.
llama_memory_clear(llama_get_memory(ctx_), true);
```

**개선 방향**:
- 이전 프롬프트와 현재 프롬프트의 공통 접두사(common prefix)를 계산
- 공통 접두사에 해당하는 KV 캐시는 유지하고, 새로운 토큰만 추가 디코딩
- `llama_kv_self_seq_rm()` 또는 `llama_memory_seq_rm()`을 사용하여 부분 캐시 삭제
- llama-server의 `server_slot::cache_tokens` 로직 참고

**예상 효과**: 멀티턴 대화에서 프롬프트 처리(prefill) 시간 50-80% 절감. 시스템 프롬프트 + 이전 대화 히스토리가 캐시에 남으므로 새로운 사용자 메시지 토큰만 처리하면 됨.

**구현 방법**:
```cpp
// 의사 코드
std::vector<llama_token> prev_tokens_;  // 이전 턴의 전체 토큰

std::string generate(const std::string& prompt, ...) {
    auto new_tokens = tokenize(prompt);
    
    // 공통 접두사 길이 계산
    int common_len = 0;
    for (int i = 0; i < std::min(prev_tokens_.size(), new_tokens.size()); i++) {
        if (prev_tokens_[i] != new_tokens[i]) break;
        common_len = i + 1;
    }
    
    if (common_len > 0) {
        // 공통 접두사 이후의 KV 캐시만 삭제
        llama_kv_self_seq_rm(ctx_, 0, common_len, -1);
    } else {
        llama_memory_clear(llama_get_memory(ctx_), true);
    }
    
    // common_len 이후의 토큰만 디코딩
    // ...
    prev_tokens_ = new_tokens;  // + 생성된 토큰
}
```

#### 2.2.2 토큰별 스트리밍 콜백

**판정: 구현 가능 (낮은 난이도)**

C++ 측에는 이미 스트리밍 콜백이 구현되어 있다 (`llm_engine.h:43-46`):
```cpp
std::string generate(const std::string& prompt, int max_tokens,
                     int top_k, float top_p, float temperature, int seed,
                     const std::string& grammar = "",
                     std::function<bool(const std::string&)> token_callback = nullptr);
```

그리고 `llm_engine.cpp:200-201`에서 실제 콜백 호출:
```cpp
if (cb && !cb(piece)) break;  // 콜백이 false 반환 시 생성 중단
```

**문제**: JNI 레이어(`llm_jni.cpp`)에서 이 콜백을 활용하지 않고 전체 결과를 일괄 반환.

**개선 방법**: JNI에서 Java/Kotlin 콜백 인터페이스를 구현:

```cpp
// llm_jni.cpp 개선안
JNIEXPORT void JNICALL
Java_com_example_npullmengine_NpuLlmEngine_nativeGenerateStreaming(
    JNIEnv* env, jobject thiz, jlong ptr, jstring prompt,
    jint maxTokens, jint topK, jfloat topP, jfloat temperature, jint seed,
    jstring grammar, jobject callback) {
    
    auto* engine = reinterpret_cast<LlmEngine*>(ptr);
    
    // Java 콜백 메서드 ID 캐시
    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onToken = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)Z");
    
    // C++ 콜백에서 JNI 콜백 호출
    auto jniCallback = [&](const std::string& token) -> bool {
        jstring jToken = safeNewStringUTF(env, token.c_str());
        jboolean cont = env->CallBooleanMethod(callback, onToken, jToken);
        env->DeleteLocalRef(jToken);
        return cont == JNI_TRUE;
    };
    
    engine->generate(p, maxTokens, topK, topP, temperature, seed, g, jniCallback);
}
```

Kotlin 측:
```kotlin
interface TokenCallback {
    fun onToken(token: String): Boolean  // false 반환 시 생성 중단
}

// Flow로 변환
fun generateStream(prompt: String, config: GenerateConfig): Flow<String> = callbackFlow {
    val callback = object : TokenCallback {
        override fun onToken(token: String): Boolean {
            trySend(token)
            return !isClosedForSend
        }
    }
    engine.nativeGenerateStreaming(ptr, prompt, ..., callback)
    close()
}
```

#### 2.2.3 Jinja Chat Template 사용

**판정: 구현 가능 (아래 섹션 3에서 상세 분석)**

#### 2.2.4 Tool Calling 자동 파싱

**판정: 구현 가능 (중간 난이도)**

llama.cpp의 `common/chat.h`에 tool calling 파싱 기능이 포함되어 있다:

```cpp
struct common_chat_tool_call {
    std::string name;
    std::string arguments;
    std::string id;
};
```

현재 방식 (GBNF 문법 강제):
```
현재: Kotlin에서 GBNF 문법 생성 → C++로 전달 → 문법 제약 생성 → 수동 JSON 파싱
```

개선 방식 (Jinja + 자동 파싱):
```
개선: C++에서 Jinja 템플릿으로 tool 정보 포함한 프롬프트 생성
     → 모델이 자연스럽게 tool call 출력
     → common_chat_msg_parser로 자동 파싱
     → 구조화된 tool_call 객체 반환
```

---

## 3. Jinja 템플릿 라이브러리 모드 사용 가능성

### 3.1 minja (Mini Jinja) 파서

**판정: 사용 가능 (이미 빌드에 포함됨)**

llama.cpp에는 `minja`라는 경량 Jinja2 호환 파서가 내장되어 있다:
- 소스 위치: `common/jinja/` 디렉토리
- 헤더 파일: `common/chat.h` (최신), `common/chat-template.hpp` (레거시)
- 의존성: `nlohmann/json.hpp` (llama.cpp에 번들됨)

**현재 프로젝트의 CMakeLists.txt에서 이미 포함**:
```cmake
# common/jinja/ 디렉토리의 모든 .cpp 파일
file(GLOB JINJA_FILES ${LLAMA_SRC_DIR}/common/jinja/*.cpp)

# 인클루드 경로
target_include_directories(npullmengine PRIVATE
    ${LLAMA_SRC_DIR}/common/jinja
)
```

즉, **빌드 설정 변경 없이 바로 사용 가능**하다.

### 3.2 라이브러리 모드에서의 사용 방법

`--jinja` 플래그는 llama-server/llama-cli의 CLI 옵션일 뿐, 라이브러리 API에서는 직접 C++ 코드로 Jinja 기능을 호출한다:

```cpp
#include "chat.h"  // 또는 "chat-template.h"

// 1. 모델에서 chat template 소스 추출
std::string tmpl_src = llama_model_chat_template(model_, /*name=*/nullptr);
std::string bos = llama_vocab_get_text(vocab, llama_vocab_bos(vocab));
std::string eos = llama_vocab_get_text(vocab, llama_vocab_eos(vocab));

// 2. chat_template 객체 생성
common_chat_template tmpl(tmpl_src, bos, eos);

// 3. 메시지 구성
std::vector<common_chat_msg> messages = {
    {"system", "You are a helpful assistant."},
    {"user", "Hello!"}
};

// 4. 도구 정의 (선택)
std::vector<common_chat_tool> tools = {
    {"shell_exec", "Execute a shell command", /* parameters JSON schema */}
};

// 5. 프롬프트 생성
common_chat_params params;
params.messages = messages;
params.tools = tools;
params.add_generation_prompt = true;

std::string prompt = common_chat_apply_template(tmpl, params);
```

### 3.3 Jinja 기능의 범위

| 기능 | 지원 여부 | 비고 |
|------|-----------|------|
| 기본 변수 치환 | 지원 | `{{ message.content }}` |
| for 루프 | 지원 | `{% for msg in messages %}` |
| 조건문 | 지원 | `{% if msg.role == 'tool' %}` |
| 필터 | 부분 지원 | `tojson`, `trim` 등 기본 필터 |
| 리스트 슬라이싱 | 미지원 | `[::-1]` 역순 슬라이싱 미지원 (Qwen3 이슈) |
| 매크로 | 부분 지원 | 단순 매크로만 |
| tool_call 자동 감지 | 지원 | `chat_template_caps.supports_tool_calls` |

**Qwen2.5 모델과의 호환성**: Qwen2.5의 chat template은 minja에서 정상 동작한다. (Qwen3의 리스트 슬라이싱 이슈는 Qwen2.5에 해당하지 않음)

### 3.4 현재 GBNF 방식 대비 장점

| 비교 항목 | GBNF (현재) | Jinja (개선안) |
|-----------|-------------|---------------|
| 프롬프트 구성 | Kotlin에서 수동 문자열 조립 | 모델 내장 템플릿 자동 적용 |
| 모델 호환성 | 모델마다 Kotlin 코드 수정 필요 | 모델의 tokenizer.chat_template 자동 사용 |
| Tool calling | GBNF로 JSON 형식 강제 | 모델이 자연스럽게 tool call 생성 |
| 출력 품질 | 문법 제약으로 간혹 부자연스러운 출력 | 모델 학습 시 사용된 형식과 동일 |
| 유지보수 | 모델 변경 시 코드 수정 필수 | 모델 교체만으로 자동 적응 |

---

## 4. 현재 엔진 코드 개선 방안

### 4.1 현재 아키텍처 요약

```
┌─────────────────────────────────────────────────────────┐
│  LlmEngine.kt (app-agent)                               │
│  - ModelConfig/GenerateConfig 어댑터                      │
│  - generate() → 전체 결과 String 반환                     │
├─────────────────────────────────────────────────────────┤
│  NpuLlmEngine.kt (npu-llm-engine)                        │
│  - JNI 브리지: nativeInit/nativeGenerate/nativeStop       │
│  - JSON 기반 설정 전달                                    │
├─────────────────────────────────────────────────────────┤
│  llm_jni.cpp + llm_engine.cpp                            │
│  - 단순 래퍼: 프롬프트 → 토큰화 → 디코딩 → 결과 문자열     │
│  - 매 턴 KV 캐시 전체 클리어                               │
│  - 스트리밍 콜백 미활용                                    │
├─────────────────────────────────────────────────────────┤
│  llama.cpp + ggml-hexagon (NPU 가속)                     │
└─────────────────────────────────────────────────────────┘
```

### 4.2 권장 개선 로드맵

#### Phase 1: 스트리밍 콜백 (즉시 적용 가능)

**작업량**: JNI 레이어 수정 (~100줄)  
**효과**: UX 대폭 개선 (토큰별 실시간 표시)

1. `llm_jni.cpp`에 `nativeGenerateStreaming()` 추가
2. Kotlin에서 `TokenCallback` 인터페이스 정의
3. `LlmEngine.kt`에 `generateStream(): Flow<String>` 메서드 추가
4. `AgenticLoop`에서 스트리밍 응답 처리

#### Phase 2: KV 캐시 재사용 (중간 난이도)

**작업량**: C++ 엔진 수정 (~200줄)  
**효과**: 멀티턴 대화 속도 50-80% 향상

1. `LlmEngine` 클래스에 `prev_tokens_` 벡터 추가
2. `generate()` 시작 시 공통 접두사 계산
3. 공통 접두사 이후만 `llama_kv_self_seq_rm()` + 재디코딩
4. 컨텍스트 초과 시 자동 전체 클리어 폴백

#### Phase 3: Jinja 템플릿 통합 (중간 난이도)

**작업량**: C++ 엔진 + Kotlin 수정 (~300줄)  
**효과**: 모델 호환성 향상, GBNF 의존도 감소

1. C++에 `applyChatTemplate()` 메서드 추가
2. 모델 로딩 시 `llama_model_chat_template()` 호출하여 템플릿 캐시
3. JNI를 통해 Kotlin에 템플릿 적용 API 노출
4. `AgenticLoop`의 프롬프트 구성 로직을 Jinja 기반으로 전환

#### Phase 4: Tool Calling 자동 파싱 (높은 난이도)

**작업량**: C++ + Kotlin 대규모 수정 (~500줄)  
**효과**: GBNF 문법 제거, 자연스러운 tool calling

1. `common_chat_msg_parser` 통합
2. 생성 결과에서 tool call 자동 감지 및 파싱
3. 구조화된 `ToolCall` 객체를 JNI를 통해 Kotlin으로 전달
4. 기존 GBNF 기반 도구 호출 시스템을 Jinja 기반으로 마이그레이션

### 4.3 개선 효과 비교

```
현재 (Before):
  User Message → Kotlin 프롬프트 조립 (수동) → C++ generate (KV 클리어)
  → 전체 결과 일괄 반환 → Kotlin JSON 파싱 (수동) → 도구 실행

개선 후 (After):
  User Message → C++ Jinja 템플릿 적용 (자동) → C++ generate (KV 재사용)
  → 토큰별 스트리밍 반환 → C++ tool call 자동 파싱 → 도구 실행
```

| 지표 | 현재 | 개선 후 (예상) |
|------|------|---------------|
| 첫 토큰 표시 시간 (TTFT) | 전체 생성 완료 후 | ~100ms (첫 토큰) |
| 멀티턴 프롬프트 처리 | 매번 전체 재처리 | 새 토큰만 처리 (50-80% 절감) |
| 모델 교체 시 코드 변경 | Kotlin 템플릿 수정 필요 | 코드 변경 없음 |
| Tool calling 안정성 | GBNF 의존 (간혹 실패) | 모델 네이티브 형식 |

---

## 5. 종합 판정 및 권장 방향

### 5.1 최종 판정 요약

| 검토 항목 | 판정 | 근거 |
|-----------|------|------|
| llama-server를 별도 프로세스로 실행 | **불가** | Android 12+ Phantom Process Killer, SELinux 제약 |
| llama-server를 앱 내 스레드로 실행 (HTTP) | **조건부 가능** | 기술적으로 가능하나 불필요한 HTTP 오버헤드 |
| llama.cpp 라이브러리 직접 사용 (JNI 개선) | **가능 (권장)** | 가장 안정적이고 효율적인 방식 |
| Jinja 템플릿 라이브러리 모드 사용 | **가능** | 이미 빌드에 포함, 코드 추가만 필요 |
| KV 캐시 재사용 | **가능** | llama.cpp API로 구현 가능 |
| 토큰별 스트리밍 | **가능** | C++ 콜백 이미 존재, JNI 연결만 필요 |
| Tool calling 자동 파싱 | **가능** | common/chat.h의 파서 활용 |

### 5.2 권장 방향

**llama-server를 Android에서 실행하는 것은 권장하지 않는다.**

대신, **현재 JNI 기반 라이브러리 직접 사용 방식을 개선**하여 llama-server의 핵심 이점을 라이브러리 모드로 구현하는 것을 권장한다.

**이유**:
1. llama-server의 핵심 기능(KV 캐시, 스트리밍, Jinja, tool parsing)은 모두 라이브러리 레벨 API로 사용 가능
2. HTTP 서버 레이어는 Android 앱 내부 통신에서 불필요한 오버헤드
3. 현재 코드베이스에 이미 llama.cpp가 JNI로 통합되어 있어, 점진적 개선이 가능
4. Android 프로세스 관리 정책에 완전히 호환
5. 메모리 효율: HTTP 파싱/직렬화 없이 직접 C++ 객체 전달

**권장 개선 순서**: Phase 1 (스트리밍) → Phase 2 (KV 캐시) → Phase 3 (Jinja) → Phase 4 (Tool parsing)

### 5.3 llama-server가 필요한 유일한 시나리오

만약 **여러 앱이 하나의 LLM 인스턴스를 공유**해야 하는 경우(예: 시스템 레벨 AI 서비스), llama-server를 Foreground Service로 실행하는 것이 유효할 수 있다. 하지만 이 경우에도 Android의 `Bound Service` + AIDL/Messenger 패턴이 HTTP 서버보다 플랫폼 친화적이다.

---

## 부록: 참고 자료

- llama.cpp 공식 Android 빌드 가이드: `docs/backend/OPENCL.md`
- llama-jni (JNI 래퍼 참고): `github.com/shixiangcap/llama-jni`
- minja (Jinja 파서): `common/jinja/` 디렉토리
- common/chat.h (tool calling API): `github.com/ggml-org/llama.cpp/blob/master/common/chat.h`
- Android Background Execution Limits: `developer.android.com/about/versions/oreo/background`
- Android Phantom Process Killer: Android 12+ `activity_manager max_phantom_processes` 설정
