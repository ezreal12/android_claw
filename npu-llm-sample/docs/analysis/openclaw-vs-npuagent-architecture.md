# OpenClaw vs NPU Agent APP: 아키텍처 심층 비교 분석

> **전제**: NPU Agent APP은 OpenClaw 프로젝트의 모바일 버전을 지향한다.
> **분석일**: 2026-04-01
> **대상**: OpenClaw (GitHub Stars 341K+, TypeScript) vs NPU Agent APP (Android/Kotlin, Qwen 2.5 3B on-device)

---

## 목차

1. [에이전틱 루프 비교](#1-에이전틱-루프-비교)
2. [도구 시스템 비교](#2-도구-시스템-비교)
3. [컨텍스트 관리 비교](#3-컨텍스트-관리-비교)
4. [이벤트/메시징 시스템 비교](#4-이벤트메시징-시스템-비교)
5. [보안 모델 비교](#5-보안-모델-비교)
6. [Critical Gaps: 결정적으로 부족한 기능](#6-critical-gaps-결정적으로-부족한-기능)
7. [종합 평가 및 로드맵 제안](#7-종합-평가-및-로드맵-제안)

---

## 1. 에이전틱 루프 비교

### 1.1 OpenClaw의 6단계 파이프라인

OpenClaw의 에이전틱 루프는 ReAct(Reason + Act) 패턴 기반으로, 6단계 파이프라인을 따른다:

```
Intake → Context Assembly → Model Inference → Tool Execution → Streaming Replies → Persistence
```

| 단계 | 설명 | 구현 수준 |
|------|------|----------|
| **Intake** | Gateway에서 사용자 메시지 수신, 세션 라우팅 | 완전 |
| **Context Assembly** | AGENTS.md, SOUL.md, TOOLS.md, 스킬, 메모리 검색으로 시스템 프롬프트 조립 | 완전 (8개 부트스트랩 파일) |
| **Model Inference** | pi-mono 런타임에서 LLM 호출 + 스트리밍 | 완전 (다중 provider 지원) |
| **Tool Execution** | 도구 호출 인터셉트 → 실행 → 결과 피드백 | 완전 (4개 프로필) |
| **Streaming Replies** | `event:agent` 프레임으로 실시간 스트리밍 | 완전 |
| **Persistence** | 세션 상태 JSONL 저장, 메모리 플러시 | 완전 |

### 1.2 NPU Agent APP의 루프 (`AgenticLoop.run()`)

우리 앱의 루프는 OpenClaw에 비해 **대폭 단순화**되어 있다:

```kotlin
// AgenticLoop.kt - 핵심 루프
while (turns < MAX_TURNS && totalToolCalls < MAX_TOOL_CALLS) {
    val fullPrompt = buildPrompt(systemPrompt, conversationHistory)
    val llmOutput = engine.generate(fullPrompt, config)
    val (textResponse, toolCall) = ToolCallParser.parse(llmOutput)

    if (textResponse != null && toolCall == null) break   // 텍스트 응답 → 루프 종료
    if (toolCall != null) {
        val result = toolRouter.execute(toolCall)
        conversationHistory.add("assistant" to llmOutput)
        conversationHistory.add("tool" to result.output)
    }
}
```

**OpenClaw 6단계 vs 우리 앱의 매핑:**

| OpenClaw 단계 | 우리 앱 구현 | 상태 |
|--------------|------------|------|
| Intake | `EventBus.events.collect` → `handleUserChat()` | **부분 구현** (단일 채널만) |
| Context Assembly | `buildSystemPrompt()` + `memory.buildContextBlock()` | **최소 구현** (2개 파일: IDENTITY.md, USER_PROFILE.md) |
| Model Inference | `engine.generate(fullPrompt, config)` | **구현됨** (스트리밍 없음, 동기 생성) |
| Tool Execution | `toolRouter.execute(toolCall)` | **구현됨** (8개 도구) |
| Streaming Replies | **미구현** | **완전 누락** |
| Persistence | `EpisodicMemory` SQLite 저장 | **부분 구현** (세션 개념 없음) |

### 1.3 루프 종료 조건 비교

| 조건 | OpenClaw | NPU Agent APP | 분석 |
|------|---------|---------------|------|
| 텍스트 응답 (도구 없음) | 루프 종료 | 루프 종료 | **동일** |
| 타임아웃 | 600초 (기본) | 120초 (`TOTAL_TIMEOUT_MS`) | 우리 앱이 5배 짧음 |
| 최대 턴 수 | 제한 없음 (기본) | 5턴 (`MAX_TURNS`) | **제약적** |
| 최대 도구 호출 | 제한 없음 (기본) | 10회 (`MAX_TOOL_CALLS`) | **제약적** |
| NO_REPLY / NO_ACTION | `NO_REPLY` 토큰 → 응답 억제 | `NO_ACTION` → 빈 응답 반환 | **유사** |
| 연속 파싱 에러 | 해당 없음 (네이티브 FC) | 2회 연속 실패 → 루프 종료 | 3B 모델 안정성 보완 |

### 1.4 제한값 적정성 분석 (3B 모델 기준)

```
MAX_TURNS = 5      → 적절. 3B 모델은 5턴 이상에서 컨텍스트 오버플로우 위험이 급증.
                     각 턴마다 시스템 프롬프트 + 전체 히스토리를 재전송하므로
                     n_ctx=4096에서 5턴은 사실상 한계.

MAX_TOOL_CALLS = 10 → 과도. 현실적으로 4096 토큰 윈도우에서 10회 도구 호출의
                      결과를 모두 컨텍스트에 유지하는 것은 불가능.
                      실제 가용 토큰을 고려하면 3-5회가 현실적 한계.

TOTAL_TIMEOUT = 120s → 적절. 3B Q4_0 모델의 생성 속도가 ~11 tok/s이므로
                       턴당 최대 ~250 토큰 생성 × 5턴 = ~1250 토큰
                       → ~114초. 약간의 여유를 더하면 120초는 합리적.
```

**핵심 문제**: `MAX_TOOL_CALLS=10`은 컨텍스트 윈도우를 고려하지 않은 값이다. 실제로 3-4회 도구 호출 이후에는 프롬프트가 4096 토큰을 초과할 가능성이 높으며, 이 경우 모델의 출력 품질이 급격히 저하된다.

---

## 2. 도구 시스템 비교

### 2.1 도구 목록 비교

| 카테고리 | OpenClaw 도구 | NPU Agent 도구 | 격차 |
|---------|-------------|---------------|------|
| **런타임** | `exec`, `bash`, `process`, `code_execution` | `shell` (proot 기반) | 백그라운드 프로세스 관리 없음 |
| **파일 I/O** | `read`, `write`, `edit`, `apply_patch` | `file_read`, `file_write` | `edit`, `apply_patch` 없음 |
| **세션** | `sessions_list`, `sessions_history`, `sessions_send` 등 | 없음 | **완전 누락** |
| **메모리** | `memory_search`, `memory_get` (벡터 검색 포함) | `memory_read`, `memory_update` | 시맨틱 검색 없음 |
| **웹** | `web_search`, `x_search`, `web_fetch` | 없음 | **완전 누락** |
| **UI** | `browser`, `canvas` | 없음 | **완전 누락** |
| **자동화** | `cron`, `gateway` | `task_add`, `task_complete` (단순 CRUD) | 스케줄링 없음 |
| **메시징** | `message` (다중 플랫폼) | `notify_user` (앱 내 알림만) | 외부 메시징 없음 |

**도구 수**: OpenClaw ~20+ 도구 vs NPU Agent 8 도구

### 2.2 도구 호출 프로토콜 비교

**OpenClaw**: 네이티브 Function Calling (LLM provider API 레벨)
```json
// LLM이 구조화된 JSON을 직접 출력
{ "tool": "exec", "command": "ls -la" }
```
- provider API가 JSON 스키마를 강제
- 파싱 실패율이 극히 낮음
- Claude, GPT-4 등 대형 모델에서 신뢰성 높음

**NPU Agent**: 텍스트 기반 XML 태그 파싱
```xml
<tool_call>{"name": "shell", "arguments": {"command": "ls -la"}}</tool_call>
```
- 3B 모델이 텍스트로 XML + JSON을 생성해야 함
- 정규식 파싱: `<tool_call>\s*(\{.*?\})\s*</tool_call>`
- 할루시네이션된 파라미터, 잘못된 JSON, 닫히지 않은 태그 등 실패 가능성 높음

### 2.3 도구 결과 처리 비교

**OpenClaw**:
- 도구 결과를 `tool_result` 역할로 대화 히스토리에 추가
- 결과 크기 제한/요약 기능
- 프로세스 도구로 장시간 실행 명령의 출력 관리 (poll/log/write/kill)

**NPU Agent**:
```kotlin
// ToolRouter.kt - 결과를 단순 문자열로 반환
ToolResult(success: Boolean, output: String)

// AgenticLoop.kt - user 역할로 삽입 (tool 역할이 아닌 user 역할의 <tool_response>)
conversationHistory.add("tool" to "[도구 결과: ${toolCall.name}]\n${result.output}")
```
- 도구 결과 크기 제한이 도구별로 하드코딩 (`ShellTool`: 4000자, `FileReadTool`: 8000자)
- 결과 요약 기능 없음
- 대용량 출력 시 컨텍스트 윈도우를 즉시 소진

### 2.4 누락된 핵심 도구

1. **`edit` / `apply_patch`**: 파일의 특정 부분만 수정하는 기능이 없다. `file_write`는 전체 파일 덮어쓰기만 가능하여, 큰 파일 수정 시 전체 내용을 생성해야 하므로 3B 모델에게는 사실상 불가능한 작업이 된다.

2. **`web_search` / `web_fetch`**: 외부 정보 접근이 완전히 차단되어 있다. 에이전트가 학습 데이터 이후의 정보를 전혀 얻을 수 없다.

3. **`process` (백그라운드 프로세스 관리)**: 장시간 실행 명령(서버 시작, 빌드 등)을 백그라운드로 실행하고 출력을 poll하는 기능이 없다. `ShellTool`의 30초 타임아웃은 모든 명령을 단기 실행으로 제한한다.

4. **`browser` (웹 브라우징)**: CDP 기반 브라우저 제어가 없어, 웹 스크래핑이나 자동화가 불가능하다.

---

## 3. 컨텍스트 관리 비교

### 3.1 OpenClaw의 컨텍스트 관리

```
컨텍스트 윈도우 (200K 토큰 기준)
├── 시스템 프롬프트 (부트스트랩 8파일, 파일당 최대 20,000자, 전체 최대 150,000자)
├── 도구 정의 (JSON 스키마)
├── 스킬 메타데이터 (이름+설명+경로만, 필요시 lazy load)
├── 대화 히스토리
├── 도구 결과
└── reserveTokensFloor: 40,000 토큰 예약 (생성용)
```

**Compaction 파이프라인**:
1. 컨텍스트 한계 근접 → 요약 기반 퇴출 (eviction)
2. `memoryFlush`: 압축 전 중요 정보를 `memory/YYYY-MM-DD.md`에 영구 저장
3. 저가치 데이터 pruning (오래된 도구 결과 트리밍)
4. `reserveTokensFloor` 기본 40,000 토큰을 항상 생성용으로 확보

### 3.2 NPU Agent APP의 컨텍스트 관리

```
컨텍스트 윈도우 (n_ctx=4096 토큰)
├── 시스템 프롬프트 (IDENTITY.md + USER_PROFILE.md + 할 일 목록)
├── 도구 정의 (8개 도구의 전체 스키마)
├── 메모리 컨텍스트 블록 (최근 하트비트 + 최근 에피소드)
├── 대화 히스토리 (전체 누적, 제한 없음)
└── 생성용 예약: 없음 (maxTokens=512 또는 1024이지만 강제 예약 아님)
```

**Compaction**: **완전 미구현**. 대화 히스토리가 무한히 누적되며, 4096 토큰을 초과하면 모델이 잘린 프롬프트를 받거나 오류가 발생한다.

### 3.3 토큰 예산 분석

Qwen 2.5 3B (n_ctx=4096)에서의 실제 토큰 배분을 추정한다:

```
[시스템 프롬프트 구성 요소별 토큰 추정]

1. ChatML 오버헤드 (특수 토큰)           ~  20 토큰
2. IDENTITY.md (기본 ~150자)            ~  80 토큰
3. USER_PROFILE.md (기본 ~60자)         ~  40 토큰
4. 할 일 목록 (빈 목록)                  ~  20 토큰
5. 도구 정의 (8개 도구 JSON 스키마)       ~ 600 토큰 ← 가장 큰 고정 비용
6. 하트비트 모드 추가 프롬프트             ~  50 토큰

시스템 프롬프트 합계:                     ~ 810 토큰 (최소)
```

```
[턴별 토큰 소비 추정]

Turn 1:
  - 시스템 프롬프트:     ~ 810 토큰
  - 사용자 메시지:       ~ 50-200 토큰
  - 메모리 컨텍스트:     ~ 200-500 토큰 (에피소드 10개 기준)
  → 소계:              ~ 1060-1510 토큰
  → 생성 가용:         ~ 2586-3036 토큰 ✅ 충분

Turn 2 (도구 호출 후):
  - Turn 1 전체:        ~ 1060-1510 토큰
  - LLM 출력 (Turn 1):  ~ 100-300 토큰
  - 도구 결과:          ~ 200-4000 토큰 (ShellTool 최대 4000자)
  → 소계:              ~ 1360-5810 토큰
  → 생성 가용:         ~ -1714 ~ 2736 토큰 ⚠️ 도구 결과가 크면 즉시 초과

Turn 3:
  → 거의 확실히 4096 토큰 초과 ❌
```

**결론**: 현재 구현에서는 **실질적으로 1-2턴의 도구 호출만 가능**하다. `MAX_TURNS=5`와 `MAX_TOOL_CALLS=10`은 이론적 한계이며, 실제로는 도달할 수 없다. 컨텍스트 윈도우 초과 시 동작이 정의되어 있지 않다 (silent truncation? 에러? 모델 의존적).

### 3.4 OpenClaw vs NPU Agent 컨텍스트 관리 요약

| 항목 | OpenClaw | NPU Agent | 격차 |
|------|---------|-----------|------|
| 컨텍스트 윈도우 | 200K 토큰 | 4,096 토큰 | **49배 차이** |
| 부트스트랩 파일 | 8개 (AGENTS, SOUL, USER, IDENTITY, TOOLS, MEMORY, HEARTBEAT, BOOTSTRAP) | 2개 (IDENTITY, USER_PROFILE) | 6개 누락 |
| 파일당 크기 제한 | 20,000자 | 제한 없음 (그러나 전체가 4K 토큰) | - |
| Compaction | 요약 기반 퇴출 + memoryFlush | **없음** | **치명적 격차** |
| 토큰 예약 | 40,000 토큰 (생성용) | 없음 | **치명적 격차** |
| 스킬 lazy loading | 메타데이터만 → 필요시 로드 | 해당 없음 | - |
| 벡터 검색 (시맨틱) | QMD 시맨틱 검색 | 없음 (키워드 LIKE 검색만) | 큰 격차 |

---

## 4. 이벤트/메시징 시스템 비교

### 4.1 OpenClaw: Gateway → Agent Runtime

```
Gateway (:3000)
     │
ws://127.0.0.1:18789
     │
     ├─ Pi agent (RPC)
     ├─ CLI
     ├─ WebChat UI
     ├─ macOS app
     └─ iOS / Android nodes
```

- **WebSocket** 기반 양방향 통신
- **20+ 채널 어댑터** (WhatsApp, Telegram, Discord, Slack, Teams 등)
- **세션 관리**: 세션별 격리, 히스토리 리플레이, 상태 복원
- **글로벌 큐**: 세션별 + 글로벌 큐로 인퍼런스 직렬화
- **스트리밍**: `event:agent` 프레임으로 실시간 델타 전송

### 4.2 NPU Agent APP: EventBus SharedFlow

```kotlin
// EventBus.kt
object EventBus {
    private val _events = MutableSharedFlow<AgentEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<AgentEvent> = _events
}

sealed class AgentEvent {
    data class UserChat(val message: String) : AgentEvent()
    data class ShellOutput(val output: String) : AgentEvent()
    data class ShellProcessExit(val exitCode: Int) : AgentEvent()
    data class FileChanged(val path: String) : AgentEvent()
    data class ScheduledTask(val taskId: String) : AgentEvent()
    object Heartbeat : AgentEvent()
    object Stop : AgentEvent()
}
```

- **앱 내 SharedFlow** 기반 단방향 이벤트 버스
- **단일 채널**: 앱 UI에서만 입력 가능
- **세션 관리 없음**: 앱 재시작 시 상태 완전 소실
- **버퍼 크기 64**: 버스트 이벤트 시 드롭 가능

### 4.3 실패 모드 분석

| 실패 시나리오 | OpenClaw 대응 | NPU Agent 대응 |
|-------------|-------------|---------------|
| 이벤트 버퍼 오버플로우 | WebSocket backpressure | `tryEmit()` → false 반환, **이벤트 소실** |
| 에이전트 처리 중 새 메시지 | 큐에 적재 → 순차 처리 | `loopMutex`로 블록 → 사용자 대기, 타임아웃 시 이벤트 소실 |
| 하트비트 vs 사용자 메시지 충돌 | 세션 분리 | `if (loopMutex.isLocked) return` → **하트비트 무조건 스킵** |
| 앱 크래시/재시작 | 세션 상태 복원 (JSONL) | **모든 상태 소실** (EpisodicMemory DB는 남지만 대화 상태 소실) |
| 네트워크 끊김 | Gateway 재연결 로직 | 해당 없음 (온디바이스) |

**가장 심각한 문제**: 하트비트와 사용자 메시지가 동시에 발생하면, 하트비트가 무조건 스킵된다. 이는 자율 행동의 신뢰성을 저하시킨다. 또한 `ShellOutput` 이벤트가 발생해도 `loopMutex`가 잠겨있으면 mutex 대기 중 블록되며, 이 동안 다른 이벤트 처리가 불가능하다.

---

## 5. 보안 모델 비교

### 5.1 OpenClaw의 보안 모델

OpenClaw는 다층 보안을 구현한다:

| 보안 계층 | 메커니즘 | 설명 |
|---------|---------|------|
| **바이너리 허용 목록** | `safeBins` / `safeBinTrustedDirs` | 실행 가능한 바이너리를 명시적으로 제한 |
| **인라인 코드 실행 제한** | `strictInlineEval` | `python -c`, `node -e` 등 차단 |
| **승인 시스템** | `exec-approvals.json` | 위험한 명령은 사용자 승인 필요 |
| **환경 변수 보호** | `LD_`, `DYLD_` 접두사 차단 | 라이브러리 인젝션 방지 |
| **샌드박스** | Docker 컨테이너 격리 | 호스트 시스템과 완전 분리 |
| **접근 제어** | Gateway 기반 ACL | 사용자별 권한 관리 |
| **도구 프로필** | `full`, `coding`, `messaging`, `minimal` | 상황별 도구 노출 범위 제한 |
| **보안 레벨** | `deny`, `allowlist`, `full` | 명령 실행 보안 수준 선택 |

### 5.2 NPU Agent APP의 보안 모델

우리 앱의 보안 현황:

| 보안 항목 | 구현 상태 | 상세 |
|---------|---------|------|
| 바이너리 허용 목록 | **없음** | `ShellTool`이 모든 명령 실행 허용 |
| 인라인 코드 실행 제한 | **없음** | - |
| 승인 시스템 | **없음** | 모든 도구 호출이 자동 승인됨 |
| 환경 변수 보호 | **없음** | proot 환경에서 환경 변수 자유롭게 설정 |
| 샌드박스 | **부분** | proot 기반 (root 시뮬레이션, 그러나 진정한 격리는 아님) |
| 접근 제어 | **없음** | 단일 사용자, 로컬 전용 |
| 도구 프로필 | **없음** | 모든 도구가 항상 노출 |

### 5.3 구체적 보안 취약점

#### 5.3.1 Path Traversal in FileTools

```kotlin
// FileReadTool.kt
val file = File(baseDir, path)  // path = "../../etc/passwd" → baseDir 탈출 가능!
return if (file.exists() && file.isFile) {
    val content = file.readText().take(8000)  // 읽기 성공
    ToolResult(true, content)
}
```

`File(baseDir, path)`는 `..`을 통한 경로 탈출을 막지 않는다. 3B 모델이 할루시네이션으로 `../../sensitive/file`을 요청하면, `baseDir` 바깥의 파일을 읽거나 쓸 수 있다.

**필요한 수정**:
```kotlin
val resolved = File(baseDir, path).canonicalFile
if (!resolved.path.startsWith(baseDir.canonicalPath)) {
    return ToolResult(false, "접근 거부: 허용된 디렉토리 밖의 경로")
}
```

#### 5.3.2 Shell 명령 무제한 실행

```kotlin
// ShellTool.kt
val output = session.executeCommand(command, timeoutMs = 30000)
```

어떤 명령이든 제한 없이 실행된다. `rm -rf /`, 네트워크 도구 사용, 악성 스크립트 다운로드 등이 모두 가능하다. proot 환경이 일부 보호를 제공하지만:
- proot는 보안 도구가 아닌 호환성 도구이다
- `/dev`, `/proc`, `/sys`가 바인드 마운트되어 있어 호스트 정보 접근 가능
- proot의 `ptrace` 기반 시스템콜 에뮬레이션은 우회 가능한 경우가 있음

#### 5.3.3 하트비트 기반 자율 행동의 보안 위험

```kotlin
// HeartbeatScheduler.kt - 3분마다 자동 실행
delay(intervalMs)  // 180,000ms = 3분
EventBus.emit(AgentEvent.Heartbeat)
```

3B 모델이 하트비트에서 도구 호출을 결정할 때, 사용자 승인 없이 셸 명령이 자동 실행된다. 모델의 할루시네이션이나 프롬프트 인젝션에 의해 위험한 명령이 자율적으로 실행될 수 있다.

---

## 6. Critical Gaps: 결정적으로 부족한 기능

### 6.1 완전 누락 기능 (OpenClaw에 있고 NPU Agent에 없는 것)

| # | 기능 | OpenClaw 구현 | 영향도 | 설명 |
|---|------|-------------|-------|------|
| 1 | **Streaming** | `event:agent` 실시간 스트리밍 | **높음** | 사용자가 3B 모델의 느린 생성을 기다리는 동안 아무 피드백도 없음. 11 tok/s에서 512 토큰 생성 시 ~46초 무응답 상태 |
| 2 | **Compaction** | 요약 기반 퇴출 + memoryFlush | **치명적** | 4096 토큰 윈도우에서 compaction 없이는 2-3턴 이후 컨텍스트 오버플로우 |
| 3 | **Sub-Agent** | 서브에이전트 스폰 (병렬 작업) | **중간** | 단일 에이전트만 가능, 복잡한 작업 분해 불가 |
| 4 | **세션 관리** | 세션별 격리, 히스토리 리플레이 | **높음** | 앱 재시작 시 대화 상태 완전 소실. 장기 프로젝트 추적 불가 |
| 5 | **웹 접근** | `web_search`, `web_fetch` | **높음** | 외부 정보 접근 완전 차단. 학습 데이터 이후 정보 획득 불가 |
| 6 | **플러그인 시스템** | 4종 플러그인 (채널, 메모리, 도구, provider) | **중간** | 확장 불가. 도구 추가 시 코드 수정 필요 |
| 7 | **다중 LLM Provider** | Anthropic, OpenAI, Google, Ollama 등 | **낮음** | 온디바이스 전용이므로 단일 모델은 합리적 선택 |
| 8 | **프롬프트 인젝션 방어** | 부분적 (strictInlineEval 등) | **높음** | 3B 모델은 인젝션에 더 취약하며, 방어 메커니즘이 전무 |
| 9 | **도구 승인 시스템** | `exec-approvals.json`, ask 파라미터 | **높음** | 위험한 도구 호출에 대한 사용자 확인 절차 없음 |
| 10 | **백그라운드 프로세스** | `process` 도구 (poll/log/write/kill) | **중간** | 장시간 명령 실행 불가 (30초 타임아웃 하드코딩) |
| 11 | **KV 캐시 관리** | 해당 없음 (서버 사이드) | **높음** | 시스템 프롬프트 캐싱이 없어 매 턴마다 전체 재처리 (성능 낭비) |
| 12 | **Constrained Decoding** | 해당 없음 (네이티브 FC) | **높음** | 3B 모델의 도구 호출 신뢰성을 위한 문법 제약 디코딩이 없음 |

### 6.2 부분 구현 기능 (있지만 불완전한 것)

| # | 기능 | OpenClaw | NPU Agent | 격차 |
|---|------|---------|-----------|------|
| 1 | 메모리 시스템 | 4계층 (부트스트랩, 세션, 컨텍스트, 벡터) | 3계층 (Core, Episodic, Procedural) | Procedural이 시스템 프롬프트에 미반영 |
| 2 | 파일 도구 | read/write/edit/apply_patch | read/write만 | edit 없이 대형 파일 수정 불가 |
| 3 | 에러 처리 | 플러그인 훅으로 세밀한 에러 핸들링 | try-catch + 로그만 | 에러 복구 전략 없음 |
| 4 | GenerateConfig | 모델/상황별 동적 설정 | CHAT/TOOL_CALLING 2가지만 | 동적 temperature 조절 미비 |

### 6.3 ProceduralMemory의 미활용 문제

```kotlin
// ProceduralMemory.kt - 구현되어 있지만...
class ProceduralMemory(private val baseDir: File) {
    fun getProcedure(name: String): Procedure?
    fun saveProcedure(procedure: Procedure)
    fun recordSuccess(name: String)
    fun recordFailure(name: String, reason: String)
}
```

`ProceduralMemory`는 절차적 학습(성공/실패 기록, 학습된 수정)을 위해 구현되어 있으나:
- **시스템 프롬프트에 반영되지 않음** (`MemoryManager.buildSystemPrompt()`는 `core.toPromptBlock()`만 호출)
- **도구로 노출되지 않음** (에이전트가 직접 접근/수정 불가)
- **자동 학습 로직이 없음** (성공/실패 기록을 호출하는 코드가 없음)

사실상 죽은 코드(dead code)로, OpenClaw의 MEMORY.md (학습된 패턴) 대응물이 될 수 있었으나 완전히 방치된 상태이다.

---

## 7. 종합 평가 및 로드맵 제안

### 7.1 아키텍처 성숙도 비교

```
OpenClaw 아키텍처 성숙도:  ████████████████████ (프로덕션 레벨)
NPU Agent 아키텍처 성숙도: ████░░░░░░░░░░░░░░░░ (프로토타입 레벨)

구현 완성도: 약 20%
```

### 7.2 정직한 현실 인식

NPU Agent APP은 OpenClaw의 **핵심 개념**은 올바르게 차용했다:
- ReAct 루프 패턴
- 파일 기반 메모리 (IDENTITY.md, USER_PROFILE.md)
- 도구 시스템 (Tool 인터페이스 + ToolRouter)
- 하트비트 기반 자율 행동
- 샌드박스 실행 환경 (proot)

그러나 **3B 모델 + 4096 토큰**이라는 극단적 제약 환경에서의 필수 최적화가 대부분 누락되어 있다. OpenClaw는 200K 토큰 컨텍스트 윈도우와 고성능 모델을 전제로 설계되었기 때문에, 단순히 기능을 축소하는 것만으로는 부족하다. **근본적으로 다른 전략**이 필요하다.

### 7.3 우선순위별 로드맵 제안

#### P0 (즉시 수정 필요 - 현재 동작 불안정의 원인)

| # | 항목 | 작업 내용 | 예상 효과 |
|---|------|---------|---------|
| 1 | **컨텍스트 오버플로우 방지** | 프롬프트 빌드 시 토큰 수 추정 → 초과 시 오래된 히스토리 제거 (슬라이딩 윈도우) | 2턴 이상에서의 크래시/품질 저하 방지 |
| 2 | **Streaming 응답** | `engine.generate()`를 콜백 기반으로 변경, 토큰 단위 UI 업데이트 | 46초 무응답 → 실시간 피드백 |
| 3 | **Path Traversal 수정** | `FileReadTool`/`FileWriteTool`에 canonical path 검증 추가 | 보안 취약점 차단 |
| 4 | **도구 결과 크기 제한 통합** | 도구 결과를 토큰 예산에 포함, 초과 시 자동 잘라내기 | 컨텍스트 소진 방지 |

#### P1 (단기 개선 - 1-2주)

| # | 항목 | 작업 내용 | 예상 효과 |
|---|------|---------|---------|
| 5 | **KV 캐시 시스템 프롬프트 캐싱** | 시스템 프롬프트 부분을 KV 캐시에 보존, 매 턴 재처리 방지 | 2턴째부터 ~810 토큰 처리 시간 절약 (~74초 → ~0초) |
| 6 | **MAX_TOOL_CALLS 현실화** | 10 → 4로 변경, 토큰 예산 기반 동적 조절 | 무의미한 반복 방지 |
| 7 | **ProceduralMemory 활성화** | 시스템 프롬프트에 고빈도 절차 포함, 도구 호출 성공/실패 자동 기록 | 학습 기반 도구 호출 개선 |
| 8 | **셸 명령 허용 목록** | 위험 명령 차단 (`rm -rf`, `dd`, `mkfs` 등), 하트비트 시 도구 제한 | 자율 행동 안전성 확보 |

#### P2 (중기 개선 - 1-2개월)

| # | 항목 | 작업 내용 | 예상 효과 |
|---|------|---------|---------|
| 9 | **Compaction (요약 기반 퇴출)** | 3턴 이상 시 이전 대화를 LLM으로 요약 → 압축 삽입 | 다턴 대화 가능 |
| 10 | **File Edit 도구** | 특정 행 범위만 수정하는 `file_edit` 도구 추가 | 대형 파일 수정 가능 |
| 11 | **세션 관리** | 대화 세션 저장/복원, 앱 재시작 후 상태 복구 | 장기 프로젝트 추적 |
| 12 | **Constrained Decoding** | XGrammar 또는 Outlines 모바일 포팅, 도구 호출 JSON 형식 강제 | 도구 호출 신뢰성 대폭 향상 |

#### P3 (장기 개선 - 3개월+)

| # | 항목 | 작업 내용 | 예상 효과 |
|---|------|---------|---------|
| 13 | **웹 검색 도구** | 경량 HTTP 클라이언트 + 웹 검색 API 연동 | 외부 정보 접근 |
| 14 | **백그라운드 프로세스** | process 도구 구현 (poll/kill), 장시간 명령 지원 | 빌드, 서버 등 지원 |
| 15 | **벡터 검색 메모리** | SQLite FTS5 또는 경량 임베딩 기반 시맨틱 검색 | 장기 기억 활용 |
| 16 | **플러그인 시스템** | 도구 동적 등록/해제 인터페이스 | 확장성 확보 |

### 7.4 3B 모델 특화 전략 (OpenClaw에 없는 우리만의 과제)

OpenClaw는 고성능 모델을 전제하므로 고려하지 않지만, 우리는 반드시 구현해야 하는 것들:

1. **도구 정의 최소화**: 8개 도구의 JSON 스키마가 ~600 토큰을 소비한다. 상황에 따라 관련 도구만 노출하는 동적 도구 프로필이 필요하다 (OpenClaw의 도구 프로필 개념 차용).

2. **동적 Temperature**: 현재 `CHAT`(0.8)과 `TOOL_CALLING`(0.1) 두 가지만 있다. 도구 호출 파싱 실패 시 temperature를 더 낮추거나 (0.01), 연속 성공 시 점진적으로 올리는 적응형 전략이 필요하다.

3. **도구 호출 검증 레이어**: 3B 모델의 할루시네이션 대응으로, 도구 호출 전 파라미터 유효성 검증(파일 경로 존재 여부, 명령 구문 검사 등)을 수행하는 레이어가 필요하다.

4. **Fallback 전략**: 도구 호출 2회 연속 실패 시 현재는 raw output을 그대로 반환한다. 대신 "도구 없이 텍스트로 답변하세요"라는 피드백을 주어 graceful degradation을 유도해야 한다.

---

## 부록: 파일 매핑 참조

| 기능 | OpenClaw 위치 (추정) | NPU Agent 위치 |
|------|---------------------|---------------|
| 에이전틱 루프 | `pi-agent-core` | `AgenticLoop.kt` (190줄) |
| 도구 라우팅 | `pi-agent-core/tools` | `ToolRouter.kt` (47줄) |
| 도구 파싱 | 네이티브 FC (provider 레벨) | `ToolCallParser.kt` (54줄) |
| 이벤트 시스템 | Gateway WebSocket | `EventBus.kt` (32줄) |
| 컨트롤러 | Gateway + Agent Runtime | `AgentController.kt` (185줄) |
| 하트비트 | HEARTBEAT.md + cron 도구 | `HeartbeatScheduler.kt` (32줄) |
| 메모리 | 4계층 (파일 + 세션 + 컨텍스트 + 벡터) | `CoreMemory.kt` + `EpisodicMemory.kt` + `ProceduralMemory.kt` |
| 샌드박스 | Docker 컨테이너 | `SandboxManager.kt` (proot 기반) |
| 셸 도구 | exec 도구 (safeBins, 승인 시스템) | `ShellTool.kt` (39줄) |
| 파일 도구 | fs 그룹 (read/write/edit/patch) | `FileTools.kt` (55줄, read/write만) |
| 모델 설정 | 다중 provider + 역할별 모델 선택 | `ModelConfig.kt` + `AgentModelRegistry.kt` |
| 생성 설정 | 동적 (모델/상황별) | `GenerateConfig.kt` (CHAT/TOOL_CALLING 2종) |
