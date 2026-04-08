# Android 환경에서 bubblewrap과 ReAct 루프의 실현 가능성 검토

**작성일**: 2026-04-07
**대상 디바이스**: Galaxy S25 Ultra (Android 15, Snapdragon 8 Elite, Hexagon V79 NPU)
**프로젝트**: npu-llm-sample / app-agent

---

## 목차

1. [Part 1: bubblewrap 안드로이드 실현 가능성](#part-1-bubblewrap-안드로이드-실현-가능성)
2. [Part 2: ReAct 루프 안드로이드 실현 가능성](#part-2-react-루프-안드로이드-실현-가능성)
3. [종합 판정 요약](#종합-판정-요약)
4. [권장 액션 플랜](#권장-액션-플랜)

---

## Part 1: bubblewrap 안드로이드 실현 가능성

### 1.1 bubblewrap이 Android에서 동작 가능한지

#### 판정: 불가능

bubblewrap(bwrap)은 Linux 커널의 namespace 기능을 직접 사용하는 샌드박스 도구이다. 구체적으로 다음 syscall/flag를 요구한다:

| 요구 사항 | syscall/flag | Android 상태 | 차단 계층 |
|-----------|-------------|-------------|----------|
| User namespace | `CLONE_NEWUSER` | **차단** | 커널 설정 + SELinux |
| Mount namespace | `CLONE_NEWNS` | **차단** | seccomp-bpf + SELinux |
| PID namespace | `CLONE_NEWPID` | **차단** | seccomp-bpf + SELinux |
| Network namespace | `CLONE_NEWNET` | **차단** | seccomp-bpf + SELinux |
| UTS namespace | `CLONE_NEWUTS` | **차단** | seccomp-bpf + SELinux |

#### 차단 메커니즘 상세 분석

**1. SELinux untrusted_app 도메인 (1차 차단)**

Android의 SELinux 정책은 `system/sepolicy`에 정의되며, 일반 앱은 `untrusted_app` 도메인에서 실행된다. 이 도메인은 **화이트리스트 방식**으로 작동한다:
- 명시적으로 `allow` 규칙이 있는 작업만 허용
- namespace 생성에 필요한 `cap_userns` 등의 capability는 `untrusted_app`에 부여되지 않음
- `/sys/fs/selinux/policy`에서 실제 정책을 추출하여 확인 가능

```
# untrusted_app에서 허용되는 것의 예시 (GPU 접근)
allow untrusted_app gpu_device:chr_file { open read write ioctl map };

# namespace 관련 allow 규칙은 존재하지 않음
```

**2. seccomp-bpf 필터 (2차 차단)**

Android O(8.0)부터 seccomp-bpf 필터가 zygote 프로세스에 설치된다:
- zygote에서 fork된 모든 앱 프로세스에 자동 상속
- arm64 기준 271개 syscall 중 17개를 명시적 차단
- `unshare()` syscall은 `CAP_SYS_ADMIN` 없이는 사실상 차단
- `clone()` 호출 시 namespace 관련 flag 사용이 제한됨
- 위반 시 앱이 즉시 크래시 (SIGKILL)

**3. 커널 설정 (3차 차단)**

Android 커널은 보안을 위해 다음 설정을 적용한다:
- `kernel.unprivileged_userns_clone=0`: 비특권 사용자의 user namespace 생성 차단
- 이 설정은 bubblewrap의 핵심 기능인 unprivileged user namespace를 원천적으로 차단
- 일반 Linux 배포판에서도 이 설정을 둘러싼 보안 논쟁이 활발 (CVE-2016-3135 등)

**결론**: SELinux + seccomp-bpf + 커널 설정의 **3중 차단**으로 인해, bubblewrap은 Android에서 root 권한 없이 **절대 동작할 수 없다**. 이는 Android의 의도적인 보안 설계이며, 우회할 수 없는 구조적 제약이다.

---

### 1.2 대안 분석

#### 1.2.1 proot 유지 (현재 방식) - 권장

| 항목 | 상태 |
|------|------|
| 현재 구현 | `SandboxManager.kt`에서 proot + Ubuntu rootfs 사용 |
| 동작 원리 | ptrace 기반 syscall 인터셉트 (커널 namespace 불필요) |
| root 필요 여부 | 불필요 |
| Android 호환성 | 완전 호환 (Termux, UserLAnd 등에서 검증됨) |
| 보안 격리 수준 | 중간 (파일시스템 격리, 프로세스 격리 없음) |

현재 `SandboxManager.kt`의 proot 설정:
```kotlin
// proot 실행 인자 (SandboxManager.kt 57-67행)
cmd = getProotPath()  // nativeLibDir/libproot.so
args = arrayOf(
    "-r", rootfsDir.absolutePath,  // Ubuntu rootfs를 루트로
    "-0",                          // fake root (UID 0 에뮬레이션)
    "-b", "/dev",                  // 디바이스 바인드
    "-b", "/proc",                 // proc 바인드
    "-b", "/sys",                  // sys 바인드
    "-w", "/root",                 // 작업 디렉토리
    "--link2symlink",              // 하드링크를 심볼릭링크로 변환
    "--kill-on-exit",              // 종료 시 자식 프로세스 정리
    "/bin/bash", "--login"
)
```

**판정**: proot 유지가 Android에서 유일한 현실적 선택이다.

#### 1.2.2 다른 Android 호환 격리 방법

| 방법 | 설명 | root 필요 | 격리 수준 | 실용성 |
|------|------|----------|----------|--------|
| **proot** (현재) | ptrace 기반 syscall 인터셉트 | 불필요 | 중간 | **높음** |
| **Android 앱 샌드박스** | OS 내장 격리 (uid 분리) | 불필요 | 높음 | 이미 적용됨 |
| **Linux Deploy** | chroot 기반 | **필요** | 높음 | 불가 (비루팅) |
| **QEMU 사용자 모드** | 전체 에뮬레이션 | 불필요 | 높음 | 성능 극히 낮음 |
| **Termux 네이티브** | Android bionic 직접 사용 | 불필요 | 없음 | 도구 제한적 |
| **seccomp_unotify** | seccomp 사용자 알림 | 불필요 | 낮음 | 실험적 단계 |

#### 1.2.3 Termux/UserLAnd 접근 방식 참고

Termux와 UserLAnd 모두 proot을 사용하여 Linux 배포판을 실행한다:
- **Termux**: 자체 패키지 관리자(pkg)로 proot 설치, Android bionic 위에서 동작
- **UserLAnd**: Termux의 오래된 포크, proot으로 다양한 Linux 배포판 지원
- **AnLinux**: Termux에 proot 기반 Linux 설치를 가이드하는 앱

이들의 공통점: **모두 proot를 사용하며, 커널 namespace는 사용하지 않는다.**

---

### 1.3 proot 유지 시 최적화 방안

#### 판정: 조건부 가능 (성능 향상 20-40% 예상)

proot의 핵심 성능 병목은 **ptrace 기반 syscall 인터셉트 오버헤드**이다. 각 syscall마다 최소 4회의 context switch가 발생한다 (syscall-enter-stop, syscall-exit-stop).

#### 1.3.1 syscall 캐싱

```
최적화 영역: proot가 인터셉트하는 경로 변환 결과를 캐싱

현재: 매 open("/usr/lib/...") 호출마다 경로 변환 수행
최적화: 동일 경로에 대한 변환 결과를 LRU 캐시에 저장
예상 효과: 반복적 파일 접근 시 10-20% 속도 향상
구현 난이도: 중 (proot 소스 수정 필요)
```

#### 1.3.2 바인드 마운트 최소화

현재 설정에서 `/dev`, `/proc`, `/sys`를 모두 바인드한다. 에이전트 사용 시나리오에서 필요한 최소 바인드:

```
필수:   -b /dev/null -b /dev/urandom   (최소 디바이스)
선택적: -b /proc/self                    (자기 프로세스 정보만)
제거:   -b /sys 전체 제거 가능            (에이전트에 불필요)
```

예상 효과: 경로 해석 대상 감소로 5-10% 속도 향상

#### 1.3.3 특정 경로에 대한 bypass 설정

proot의 `PROOT_DONT_POLLUTE_ROOTFS` 환경변수와 `-b` 옵션을 활용:
- 에이전트가 주로 사용하는 `/root`, `/tmp` 경로는 호스트 파일시스템에 직접 매핑
- syscall 인터셉트가 필요 없는 경로에 대해 bypass 설정
- 예상 효과: 도구 실행(shell, file_read 등) 속도 10-15% 향상

#### 1.3.4 proot 대안: rootfs 없이 Android 네이티브 사용

가장 급진적이지만 효과적인 최적화:
- proot + Ubuntu rootfs 전체를 제거하고 Android 네이티브 셸(`/system/bin/sh`) 사용
- 에이전트가 사용하는 도구(ls, cat, grep 등)를 busybox 또는 toybox로 대체
- proot 오버헤드 완전 제거 (ptrace 없음)
- **단점**: apt, python 등 Ubuntu 전용 도구 사용 불가
- **적합한 경우**: 에이전트가 기본 셸 명령만 사용하는 경우

---

## Part 2: ReAct 루프 안드로이드 실현 가능성

### 2.1 ReAct 패턴 자체의 구현 가능성

#### 판정: 가능

ReAct(Reasoning + Acting) 패턴은 순수 소프트웨어 패턴이다:

```
Thought → Action → Observation → Thought → Action → Observation → ... → Final Answer
```

이 패턴의 구현에 필요한 것:
1. LLM 추론 엔진 (이미 있음: llama.cpp + NPU)
2. 도구 실행 인프라 (이미 있음: ToolRouter)
3. 대화 컨텍스트 관리 (이미 있음: conversationHistory)
4. 루프 제어 로직 (수정 필요: AgenticLoop.kt)

**플랫폼 의존성은 전혀 없다.** Android든 iOS든 서버든, LLM을 실행할 수 있으면 ReAct를 구현할 수 있다.

### 2.2 현재 AgenticLoop.kt의 1턴 1도구 제한 분석

#### 2.2.1 제한의 정확한 코드 위치

```kotlin
// AgenticLoop.kt 97행 - 핵심 제한 지점
val grammar = if (totalToolCalls == 0) ACTION_GRAMMAR.trim() else REPORT_GRAMMAR.trim()
```

이 한 줄이 전체 동작을 결정한다:
- `totalToolCalls == 0` (도구를 아직 호출하지 않음) → **ACTION_GRAMMAR**: 도구 호출 허용
- `totalToolCalls > 0` (도구를 1회 이상 호출함) → **REPORT_GRAMMAR**: `notify_user`만 허용 (강제 보고)

즉, 첫 번째 도구 호출이 완료되면 즉시 REPORT 모드로 전환되어 **추가 도구 호출이 문법적으로 불가능**해진다.

#### 2.2.2 GBNF Grammar의 Phase 전환 로직

```
Phase 1 (ACTION_GRAMMAR):
  root → tool-call | no-action
  action-name → "shell" | "file_read" | "file_write" | ... (notify_user 제외)

Phase 2 (REPORT_GRAMMAR):
  root → "<tool_call>..." (notify_user만 허용)
```

이 2-Phase 구조는 의도적 설계이다:
- 3B 모델의 한계를 고려하여 복잡한 다단계 추론을 회피
- 1회 도구 호출 + 결과 보고라는 단순한 패턴으로 안정성 확보
- 컨텍스트 윈도우 부족 문제 회피

#### 2.2.3 다단계로 변경하는 데 필요한 수정 범위

다단계 ReAct를 구현하려면 다음 수정이 필요하다:

**수정 1: grammar 전환 로직 변경 (핵심)**

```kotlin
// 현재 (1도구 제한)
val grammar = if (totalToolCalls == 0) ACTION_GRAMMAR.trim() else REPORT_GRAMMAR.trim()

// 수정안 (다단계 허용)
val grammar = ACTION_PLUS_REPORT_GRAMMAR.trim()  // 항상 도구+보고 모두 허용
```

새로운 Grammar 정의가 필요하다:

```bnf
root        ::= tool-call | no-action
tool-call   ::= "<tool_call>\n" tool-json "\n</tool_call>"
no-action   ::= "NO_ACTION"
tool-json   ::= "{\"name\": \"" all-names "\", \"arguments\": " arguments "}"
all-names   ::= "shell" | "file_read" | "file_write" | "notify_user" | ...
```

**수정 2: notify_user 판별 로직은 유지**

```kotlin
// AgenticLoop.kt 162-166행 - 이 부분은 그대로 유지
if (toolCall.name == "notify_user") {
    finalResponse = toolCall.arguments.optString("message", result.output)
    if (!isHeartbeat) memory.onChatMessage("assistant", finalResponse)
    break  // notify_user가 호출되면 루프 종료
}
```

**수정 3: MAX_TURNS / MAX_TOOL_CALLS 조정**

현재 설정:
```kotlin
const val MAX_TURNS = 5      // 최대 루프 반복 횟수
const val MAX_TOOL_CALLS = 10 // 최대 도구 호출 횟수
```

다단계 ReAct에서는 실질적으로 사용 가능한 값:
- `MAX_TURNS = 3` (컨텍스트 윈도우 제약)
- `MAX_TOOL_CALLS = 3` (시간 제약)

**수정 4: 타임아웃 조정**

```kotlin
// 현재: 900초 (15분)
private val timeoutMs: Long = 900_000L

// 다단계 ReAct에서는 충분하지만, UX 관점에서 단계별 진행 표시 필요
```

**총 수정 범위**: AgenticLoop.kt 1개 파일, 약 10-20줄 수정으로 구현 가능.

---

### 2.3 성능 현실성 검토

#### 2.3.1 기본 성능 데이터 (Galaxy S25 Ultra, Qwen2.5 3B, NPU)

| 지표 | 값 | 출처 |
|------|-----|------|
| Prefill 속도 | 37.9 tok/s | BENCHMARK_RESULTS.md |
| Decode 속도 | 9.3 tok/s | BENCHMARK_RESULTS.md |
| 모델 로딩 | 1,757ms (1회) | BENCHMARK_RESULTS.md |
| 모델 크기 | 1,820MB (Q4_0) | BENCHMARK_RESULTS.md |
| n_ctx 기본값 | 4,096 토큰 | ModelConfig.kt |
| KV 캐시 타입 | q8_0 | ModelConfig.kt |

#### 2.3.2 ReAct 5단계 수행 시 예상 시간 계산

**시나리오**: "프로젝트 디렉토리의 파일을 분석하고 README를 작성해줘"

각 단계의 토큰 예산과 시간을 계산한다.

**KV 캐시 클리어 없이 (누적 방식) - 현재 구현:**

| 단계 | 작업 | 누적 프롬프트 토큰 | Prefill 시간 | 생성 토큰 | Decode 시간 | 도구 실행 | 소계 |
|------|------|-------------------|-------------|----------|------------|----------|------|
| 1 | Thought + `ls` 호출 | ~900 | 23.7초 | ~80 | 8.6초 | 0.1초 | **32.4초** |
| 2 | Thought + `cat` 호출 | ~1,300 | 34.3초 | ~80 | 8.6초 | 0.1초 | **43.0초** |
| 3 | Thought + `file_write` 호출 | ~1,800 | 47.5초 | ~120 | 12.9초 | 0.1초 | **60.5초** |
| 4 | Thought + 확인 `cat` | ~2,400 | 63.3초 | ~80 | 8.6초 | 0.1초 | **72.0초** |
| 5 | `notify_user` 보고 | ~2,800 | 73.9초 | ~150 | 16.1초 | - | **90.0초** |
| **합계** | | | | | | | **~298초 (약 5분)** |

**KV 캐시 재사용 시 (증분 prefill만):**

llama.cpp의 `cache_prompt=true` 기능을 활용하면, 이전 턴에서 이미 처리된 프롬프트 prefix의 KV 캐시를 재사용할 수 있다:

| 단계 | 신규 prefill 토큰 | Prefill 시간 | Decode 시간 | 도구 실행 | 소계 |
|------|------------------|-------------|------------|----------|------|
| 1 | ~900 (전체) | 23.7초 | 8.6초 | 0.1초 | **32.4초** |
| 2 | ~400 (증분) | 10.6초 | 8.6초 | 0.1초 | **19.3초** |
| 3 | ~500 (증분) | 13.2초 | 12.9초 | 0.1초 | **26.2초** |
| 4 | ~600 (증분) | 15.8초 | 8.6초 | 0.1초 | **24.5초** |
| 5 | ~400 (증분) | 10.6초 | 16.1초 | - | **26.7초** |
| **합계** | | | | | **~129초 (약 2.2분)** |

**KV 캐시 재사용은 총 시간을 약 57% 절감한다.** 이는 현실적으로 가장 중요한 최적화이다.

#### 2.3.3 모델별 ReAct 2단계 예상 시간 비교

| 모델 | Decode 속도 | 2단계 예상 시간 | UX 평가 |
|------|-----------|---------------|---------|
| Qwen2.5 0.5B | 29.0 tok/s | ~28초 | 양호 (품질 부족) |
| Gemma 3 1B | 20.6 tok/s | ~40초 | 보통 |
| Qwen2.5 1.5B | 15.5 tok/s | ~53초 | 보통 |
| **Qwen2.5 3B** | **9.3 tok/s** | **~91초** | **느림** |
| Llama 3.2 3B | 8.6 tok/s | ~98초 | 느림 |
| Phi-4 Mini 3.8B | 8.5 tok/s | ~99초 | 느림 |

---

### 2.4 다단계 루프의 현실적 제약

#### 2.4.1 컨텍스트 윈도우 누적 문제

#### 판정: 2-3단계가 현실적 한계

현재 `n_ctx=4096` 토큰 기준으로 컨텍스트 사용량을 추적한다:

```
고정 비용 (매 턴 동일):
  - 시스템 프롬프트:           ~400 토큰
  - 도구 정의 (10개 도구):     ~500 토큰
  - 예시 + 규칙:              ~100 토큰
  ─────────────────────────────────────
  소계:                       ~1,000 토큰 (전체의 24%)

가변 비용 (턴마다 누적):
  - 사용자 메시지:             ~50 토큰
  - 어시스턴트 도구 호출:      ~80 토큰/턴
  - 도구 결과 (절삭 후):       ~300 토큰/턴 (MAX_TOOL_OUTPUT_CHARS=2000자 ≈ 600토큰, 절반으로 절삭)
  ─────────────────────────────────────
  턴당 증가:                  ~380 토큰/턴
```

| 턴 수 | 누적 토큰 | n_ctx 대비 | 판정 |
|-------|----------|-----------|------|
| 1턴 | ~1,430 | 35% | 여유 |
| 2턴 | ~1,810 | 44% | 여유 |
| 3턴 | ~2,190 | 53% | 보통 |
| 4턴 | ~2,570 | 63% | 빠듯 |
| 5턴 | ~2,950 | 72% | 위험 |
| 6턴 | ~3,330 | 81% | 한계 |
| 7턴+ | ~3,710+ | 90%+ | **불가** |

그러나 현재 `buildPrompt()`의 `MAX_PROMPT_CHARS = 6000` (~2000 토큰) 제한이 있다:
- 이 제한에 의해 실질적으로 **3턴 이상이면 오래된 히스토리가 잘림**
- 슬라이딩 윈도우 방식으로 최신 히스토리만 유지

**결론**: 물리적으로는 5-6턴 가능하지만, `MAX_PROMPT_CHARS` 제한과 모델 품질 저하를 고려하면 **실질적으로 2-3턴(2-3단계 ReAct)이 현실적 한계**이다.

#### 2.4.2 컨텍스트 요약/압축 전략

다단계 ReAct를 3턴 이상으로 확장하려면 다음 전략이 필요하다:

**전략 1: 도구 결과 공격적 요약**

```kotlin
// 현재: 2000자 제한 후 앞/뒤 1000자 유지
val MAX_TOOL_OUTPUT_CHARS = 2000

// 개선안: 턴이 진행될수록 더 공격적으로 요약
val maxChars = when {
    totalToolCalls <= 1 -> 2000   // 첫 도구: 상세 결과
    totalToolCalls <= 3 -> 1000   // 중간: 요약된 결과
    else -> 500                    // 후반: 핵심만
}
```

**전략 2: 이전 턴 히스토리 압축**

```kotlin
// 3턴 이전의 히스토리는 1줄 요약으로 대체
// "턴 1에서 shell(ls /root)을 실행하여 파일 목록을 확인함" 수준으로 압축
```

**전략 3: 시스템 프롬프트 동적 축소**

```kotlin
// 다단계 진행 시 도구 정의를 이미 사용한 도구만 포함
// 또는 도구 정의를 첫 턴에만 포함하고 이후 제거
```

**전략 4: MAX_PROMPT_CHARS 동적 확장**

```kotlin
// n_ctx=4096일 때 MAX_PROMPT_CHARS를 10000 (≈3300 토큰)으로 확장
// KV 캐시 타입 q8_0 사용 시 메모리 여유 있음
val MAX_PROMPT_CHARS = (nCtx * 2.5).toInt()  // 토큰 * ~3자/토큰 * 안전계수
```

---

### 2.5 현재 AgenticLoop.kt 구조 분석 요약

| 항목 | 현재 값 | ReAct 변경안 | 비고 |
|------|--------|------------|------|
| MAX_TURNS | 5 | 3-4 | 시간 제약 |
| MAX_TOOL_CALLS | 10 | 3-4 | 컨텍스트 제약 |
| Grammar 전환 | `totalToolCalls == 0` 기준 | 항상 ACTION+REPORT | 핵심 변경 |
| MAX_PROMPT_CHARS | 6,000 | 8,000-10,000 | n_ctx에 비례 |
| MAX_TOOL_OUTPUT_CHARS | 2,000 | 턴별 동적 조절 | 1,000-2,000 |
| 타임아웃 | 900,000ms (15분) | 유지 | 충분 |
| AGENT maxTokens | 1,024 | 유지 | 충분 |
| 루프 종료 조건 | notify_user 호출 | 유지 | 적절 |

---

## 종합 판정 요약

| 항목 | 판정 | 근거 |
|------|------|------|
| **bubblewrap Android 동작** | **불가능** | SELinux + seccomp + 커널 3중 차단 |
| **proot 유지** | **필수 (유일한 선택)** | root 불필요, Android 호환 검증됨 |
| **proot 최적화** | **조건부 가능** | 바인드 마운트 최소화 + 경로 bypass로 20-40% 개선 |
| **ReAct 패턴 구현** | **가능** | 순수 소프트웨어 패턴, 플랫폼 무관 |
| **AgenticLoop 다단계 변경** | **가능** | Grammar 전환 로직 1줄 + 10-20줄 수정 |
| **5단계 ReAct 실행** | **조건부 가능** | KV 캐시 재사용 시 ~129초, 미사용 시 ~298초 |
| **실질적 ReAct 단계** | **2-3단계 한계** | 4096 토큰 컨텍스트 제약 |
| **KV 캐시 재사용** | **강력 권장** | prefill 시간 57% 절감 |
| **3B 모델 도구 호출 정확도** | **중간 (60-66%)** | xLAM-2-3b 65.74%, Qwen3-4B 62.04% |
| **UX 수용 가능성** | **조건부** | KV 캐시 재사용 + 2단계 제한 시 ~60초로 보통 수준 |

---

## 권장 액션 플랜

### 단기 (즉시 적용 가능)

1. **AgenticLoop.kt grammar 전환 로직 수정**
   - `totalToolCalls == 0` 조건을 제거하고, 항상 도구 호출 + notify_user 가능한 grammar 사용
   - 수정 범위: 1줄 핵심 변경 + 10줄 지원 코드
   - 위험도: 낮음 (기존 1도구 시나리오도 정상 동작)

2. **MAX_TURNS와 MAX_TOOL_CALLS를 3으로 제한**
   - 시간과 컨텍스트의 현실적 제약 반영
   - 3단계 이상은 품질 저하가 심하므로 불필요

3. **도구 결과 턴별 동적 절삭**
   - 초기 턴: 2000자, 후속 턴: 1000자
   - 컨텍스트 윈도우를 효율적으로 사용

### 중기 (KV 캐시 최적화)

4. **KV 캐시 재사용 구현**
   - llama.cpp의 KV 캐시 prefix 재사용 기능 활용
   - 시스템 프롬프트 + 도구 정의 부분의 KV 캐시를 턴간 공유
   - 예상 효과: 2턴 기준 prefill 시간 40-60% 절감

5. **시스템 프롬프트 동적 축소**
   - 2턴 이후부터는 도구 정의를 축약하여 컨텍스트 절약
   - 이미 사용한 도구의 정의만 유지

### 장기 (모델 업그레이드)

6. **Function Calling 특화 모델 검토**
   - xLAM-2-3b-fc-r: 도구 호출 정확도 65.74% (현재 Qwen2.5 3B 대비 상당한 개선 예상)
   - Qwen3-4B: 도구 호출 62.04% + 다국어 지원
   - NPU 호환성 확인 필요

7. **proot 최적화 또는 네이티브 전환 검토**
   - 에이전트 사용 패턴 분석 후 proot 바인드 마운트 최소화
   - 기본 셸 명령만 사용하는 경우 proot 제거 + busybox 도입 검토

---

## 부록: 주요 참조 파일

| 파일 | 역할 |
|------|------|
| `app-agent/src/main/java/com/example/npuagent/agent/AgenticLoop.kt` | 에이전틱 루프 핵심 (306줄) |
| `app-agent/src/main/java/com/example/npuagent/sandbox/SandboxManager.kt` | proot 샌드박스 관리 (113줄) |
| `app-agent/src/main/java/com/example/npuagent/engine/ModelConfig.kt` | 모델 설정 (n_ctx=4096 기본) |
| `app-agent/src/main/java/com/example/npuagent/engine/GenerateConfig.kt` | 생성 설정 (AGENT: maxTokens=1024) |
| `app-agent/src/main/java/com/example/npuagent/engine/LlmEngine.kt` | LLM 엔진 래퍼 |
| `benchmarks/BENCHMARK_RESULTS.md` | 성능 벤치마크 (Qwen2.5 3B: 9.3 tok/s) |
