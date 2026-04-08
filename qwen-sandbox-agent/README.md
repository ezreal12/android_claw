# Qwen Sandbox Agent

Qwen3-4B NPU 기반 Linux 샌드박스 에이전트 앱 (Galaxy S25 Ultra)

## Architecture

**Plan-then-Execute** 3단계 에이전트 루프:

```
Phase 0: Environment Prefetch (pwd + ls + whoami)
Phase 1: Plan Generation (PLAN_GRAMMAR → JSON steps)
Phase 2: Step Execution (ACTION_GRAMMAR → tool_call / step_done)
Phase 3: Final Response (free text)
```

## Key Design Decisions

### 1. Environment Prefetch (Phase 0)

계획 생성 전에 `pwd && ls -la && whoami`를 자동 실행하여 환경 정보를 수집합니다.
이 정보는 계획 프롬프트의 `[Environment]` 섹션에 삽입되어 모델이 실제 파일시스템을 참조하도록 합니다.

**Why**: Qwen3-4B가 학습 데이터의 placeholder 경로(`/path/to/directory`)를 생성하는 문제를 방지합니다.
LLM 호출 없이 셸 1회 실행(~50ms)으로 완료되므로 성능 영향이 거의 없습니다.

### 2. Goal-based Planning

계획의 `task` 필드는 **목표(WHAT)만 기술**하며, 도구명이나 구체적 경로를 포함하지 않습니다.

```
GOOD: "List files in the home directory"
BAD:  "file_info: /path/to/directory"
```

**Why**: 구체적 도구/경로가 계획에 포함되면 실행 단계가 해당 경로만 고수하여
에러 발생 시 적응적 행동이 불가능합니다.

### 3. App-level Error Recovery

도구 결과가 ERROR(예: "No such file")일 때 앱이 자동으로:
1. 에러 메시지에서 경로를 추출
2. 부모 디렉토리에 대해 `ls -la` 실행
3. 결과를 `[Auto-Recovery]` 섹션으로 다음 프롬프트에 삽입

**Why**: 4B 모델은 에러를 받고도 동일 호출을 반복하는 경향이 있습니다.
앱이 실제 파일시스템 정보를 직접 제공하여 모델의 적응을 돕습니다.

### 4. ContextManager Integration

`PlanExecuteLoop`는 `ContextManager`를 통해 프롬프트를 빌드합니다:
- **Observation Masking**: 최근 2턴만 상세 유지, 나머지는 `[previous tool output omitted]`
- **Token Budget**: 8192 토큰 내에서 시스템(800) + 계획(200) + 요약(400) + 현재(2800) + 생성(2000) 배분
- **Auto Trim**: 예산 초과 시 오래된 턴부터 자동 제거

**Why**: 스텝 내 시도가 반복되면 대화 히스토리가 누적되어
Prefill 시간이 4.3s → 60.4s로 14배 증가하는 문제를 해결합니다.

### 5. English-only Prompts

Qwen에 전달되는 **모든 프롬프트, 시스템 메시지, 에러 피드백은 영어**로 작성됩니다.
UI 표시용 한국어 메시지와 코드 주석은 한국어를 유지합니다.

**Why**: Qwen3-4B는 영어 프롬프트에서 더 높은 instruction following 성능을 보입니다.

### 6. Think Tag Stripping

Qwen3의 thinking mode 토큰(`<think>...</think>`)은 `LlmEngine.generate()` 레벨에서
자동 제거됩니다. 모든 phase의 출력에 일괄 적용됩니다.

## 4-Layer Defense (step_done)

Qwen3-4B가 `<step_done>`을 생성하지 않는 문제에 대한 4중 방어:

| Layer | Trigger | Action |
|-------|---------|--------|
| 1 | 항상 | 프롬프트 few-shot 예시로 tool_call → result → step_done 패턴 학습 |
| 2 | 3회+ 시도 | `[System] You have called tools N times...` 힌트 삽입 |
| 3 | 동일 호출 2회 연속 | 반복 감지 → 자동 step_done |
| 4 | 5회+ 시도 | Grammar를 step_done 전용으로 강제 전환 |

## Tools

| Tool | Purpose | When to Use |
|------|---------|-------------|
| `shell` | General-purpose command execution | 파일 탐색, 패키지 설치, 스크립트 실행 등 (가장 범용) |
| `file_read` | Read file contents | 특정 파일 내용을 읽어야 할 때만 |
| `file_write` | Create/overwrite file | 파일에 내용을 써야 할 때만 |
| `file_info` | File metadata | 이미 알고 있는 파일의 메타데이터가 필요할 때만 |
| `grep` | Pattern search | 특정 텍스트 패턴을 찾아야 할 때만 |

## Tech Stack

- **Model**: Qwen3-4B Q4_0 (~2.5GB)
- **Runtime**: ggml-hexagon (Qualcomm Hexagon NPU, cDSP)
- **Context**: 8192 tokens, KV cache Q8_0
- **Sandbox**: proot (Android SELinux 호환)
- **UI**: Jetpack Compose
- **Language**: Kotlin + C++ (JNI)

## Build

```bash
./gradlew assembleDebug
```

## Model Setup

```bash
adb push qwen3-4b-q4_0.gguf /data/local/tmp/models/
```
