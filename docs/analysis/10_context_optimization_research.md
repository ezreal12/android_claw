# 소형 LLM 에이전트의 컨텍스트 윈도우 최적화 기법 연구

> **대상 환경**: Android Galaxy S25 Ultra, Qualcomm Hexagon NPU, llama.cpp (ggml-hexagon 백엔드), GGUF 모델
> **모델**: Qwen3-4B (3-4B 파라미터 클래스)
> **기본 컨텍스트**: 4,096 토큰 (에이전트 루프 운용 시)
> **작성일**: 2026-04-07

---

## 목차

1. [KV 캐시 최적화 기법](#1-kv-캐시-최적화-기법)
2. [컨텍스트 윈도우 확장 기법 (RoPE Scaling)](#2-컨텍스트-윈도우-확장-기법-rope-scaling)
3. [에이전트 컨텍스트 압축 기법](#3-에이전트-컨텍스트-압축-기법)
4. [도구 출력 최적화](#4-도구-출력-최적화)
5. [llama.cpp 세션 관리 API](#5-llamacpp-세션-관리-api)
6. [Qwen3-4B 모델의 컨텍스트 관련 특성](#6-qwen3-4b-모델의-컨텍스트-관련-특성)
7. [Android+NPU 환경 종합 적용 전략](#7-androidnpu-환경-종합-적용-전략)
8. [권장 구현 우선순위](#8-권장-구현-우선순위)

---

## 1. KV 캐시 최적화 기법

### 1.1 개요

KV 캐시는 트랜스포머 모델 추론 시 이전에 계산한 Key-Value 텐서를 저장하는 메모리 구조이다. 다단계 에이전트 루프에서 동일한 시스템 프롬프트와 대화 prefix를 반복 처리하는 것은 큰 낭비이므로, KV 캐시를 효율적으로 관리하면 prefill 비용을 대폭 절감할 수 있다.

### 1.2 llama.cpp의 KV 캐시 관리 API

| API 함수 | 기능 | 용도 |
|----------|------|------|
| `llama_kv_cache_seq_rm(ctx, seq_id, p0, p1)` | 특정 시퀀스의 [p0, p1) 범위 KV 캐시 삭제 | 공통 prefix 보존, 뒤쪽(새 턴) 제거 |
| `llama_kv_cache_seq_cp(ctx, seq_src, seq_dst, p0, p1)` | 시퀀스 간 KV 캐시 복사 | 분기 대화, 체크포인트 생성 |
| `llama_kv_cache_seq_keep(ctx, seq_id)` | 특정 시퀀스만 유지, 나머지 전체 삭제 | 불필요한 시퀀스 정리 |
| `llama_kv_cache_seq_add(ctx, seq_id, p0, p1, delta)` | 위치 오프셋 이동 (KV shifting) | 컨텍스트 슬라이딩 |
| `llama_kv_cache_defrag(ctx)` | KV 캐시 조각 모음 | 메모리 효율화 |

### 1.3 공통 Prefix 보존 전략

에이전트 루프에서 시스템 프롬프트 + 도구 정의는 매 턴마다 동일하다. 이를 활용한 전략:

```
[시스템 프롬프트 | 도구 정의 | 대화 히스토리 | 현재 턴]
      ← 공통 prefix (보존) →   ← 변경 부분 (교체) →
```

**구현 방법**:
1. 첫 턴에서 시스템 프롬프트를 처리하면 KV 캐시가 생성됨
2. 후속 턴에서 `llama_kv_cache_seq_rm(ctx, 0, prefix_len, -1)`로 변경 부분만 삭제
3. 새로운 메시지만 추가 평가 (prefill 절약)

**llama-server 사용 시**:
- `cache_prompt=true` (기본값): 자동으로 공통 prefix의 KV 캐시 재사용
- 동일 prefix를 가진 연속 요청에서 suffix만 새로 처리

### 1.4 슬롯 저장/복원

llama-server의 `--slot-save-path` 옵션으로 KV 캐시를 디스크에 영구 저장:

```bash
# 서버 시작 시
llama-server --slot-save-path /data/kv_cache/ ...

# REST API로 저장/복원
POST /slots/0/save   {"filename": "session_001.bin"}
POST /slots/0/restore {"filename": "session_001.bin"}
```

**벤치마크 결과** (RTX 3090, Qwen 27B, 100k 컨텍스트):

| 항목 | slot restore 미사용 | slot restore 사용 |
|------|---------------------|-------------------|
| 턴당 prefill | > 1분 | ~0.2초 |
| 토큰 생성 속도 | ~30 tok/s | ~30 tok/s (동일) |
| 프롬프트 재처리 | 매 턴 | 없음 (캐시 재사용) |

### 1.5 Android+NPU 환경 적용 판정

| 항목 | 적용 가능 여부 | 비고 |
|------|---------------|------|
| 공통 prefix 보존 | **적용 가능** | C API 수준에서 직접 제어. ggml-hexagon에서도 KV 캐시 관리 API 사용 가능 |
| cache_prompt | **적용 가능** | llama-server 사용 시 기본 활성화 |
| 슬롯 디스크 저장 | **조건부 가능** | 4096 컨텍스트 기준 슬롯 파일 수십~수백 MB. 내장 스토리지 속도에 의존 |
| KV 캐시 메모리 | **주의 필요** | Hexagon NPU는 ~4GB 메모리 제한. Qwen3-4B Q4 기준 모델 ~2.5GB + KV 캐시 할당 고려 |

**핵심 권장 사항**: 4096 컨텍스트에서 시스템 프롬프트(~500-1000 토큰)의 KV 캐시를 보존하는 것만으로 매 턴 20-25%의 prefill 비용 절감 가능.

---

## 2. 컨텍스트 윈도우 확장 기법 (RoPE Scaling)

### 2.1 RoPE (Rotary Position Embedding) 기초

RoPE는 위치 정보를 임베딩 벡터의 회전으로 인코딩하는 방식이다. 각 차원 쌍 `(2i, 2i+1)`에 대해 주파수 `θ_i = base^(-2i/d)`로 회전을 적용한다. 학습 시 본 최대 위치를 넘으면 외삽(extrapolation) 문제가 발생한다.

### 2.2 주요 스케일링 기법 비교

| 기법 | 원리 | 학습 필요 | 확장 배수 | 품질 | 오버헤드 |
|------|------|----------|----------|------|---------|
| **Position Interpolation (PI)** | 모든 차원을 균등하게 s로 보간 | 소량 fine-tuning 권장 | 2-4x | 고주파 정보 손실 | 없음 |
| **NTK-Aware** | base frequency를 `b^(d/(d-2))`로 변경 | 불필요 | 2-8x | PI보다 우수 | 없음 |
| **Dynamic NTK** | 시퀀스 길이에 따라 동적 scale 조정 | 불필요 | 2-8x | 짧은 입력 성능 유지 | 무시 가능 |
| **YaRN** | NTK-by-parts + attention scaling | 불필요 (소량 권장) | 4-16x | 가장 우수 | 무시 가능 |

### 2.3 YaRN 상세

YaRN(Yet another RoPE extensioN)은 현재 가장 효과적인 RoPE 확장 기법이다:

1. **NTK-by-parts 보간**: 차원을 고주파/중간/저주파로 구분하여 차등 보간
2. **Attention scaling**: `sqrt(1/t)` 스케일링으로 어텐션 분포 보정
3. **구현 오버헤드 없음**: RoPE 임베딩을 사전 생성하여 재사용

```bash
# llama.cpp에서 YaRN 사용
llama-server \
  --rope-scaling yarn \
  --rope-scale 4 \
  --yarn-orig-ctx 32768 \
  -c 8192  # 또는 원하는 컨텍스트 크기
```

### 2.4 소형 모델에서의 확장 한계

- **확장 배수 제한**: NTK-aware 기법은 8x-16x 이상에서 효과 급감
- **소형 모델 특성**: 파라미터 수가 적을수록 확장 시 품질 저하가 더 큼
- 직접 fine-tuning으로도 7B 모델이 8192 타겟 중 ~2560 유효 컨텍스트만 달성 (10,000 step)
- **실용적 한계**: 3-4B 모델에서 4096 -> 8192 (2x) 확장이 품질 유지 가능한 현실적 상한

### 2.5 Android+NPU 환경 적용 판정

| 항목 | 적용 가능 여부 | 비고 |
|------|---------------|------|
| YaRN 4096->8192 (2x) | **적용 가능, 권장** | Qwen3-4B가 YaRN 공식 지원. llama.cpp 명령줄 옵션으로 활성화 |
| YaRN 4096->16384 (4x) | **조건부 가능** | 품질 저하 가능성 있으나 Qwen3의 32K 학습 기반으로 상대적 안정 |
| YaRN 4096->32768 (8x) | **비권장** | 소형 모델에서 품질 저하 심각. 짧은 입력에서도 성능 하락 |
| NPU 메모리 영향 | **주의 필요** | 컨텍스트 2배 = KV 캐시 메모리 2배. 4GB NPU 한도 고려 |

**핵심 메모**: Qwen3-4B는 기본 32K 컨텍스트로 학습되었으므로, 4096은 이미 학습 범위 내이다. 따라서 "확장"이 아니라 `-c` 옵션으로 할당 컨텍스트 크기를 늘리는 것이 우선이다. 단, NPU 메모리 제한으로 실제 사용 가능한 최대 컨텍스트는 메모리 프로파일링이 필요하다.

---

## 3. 에이전트 컨텍스트 압축 기법

### 3.1 기법 분류

에이전트 컨텍스트 관리 기법은 크게 세 가지로 나뉜다:

```
┌─────────────────────────────────────────┐
│         컨텍스트 관리 기법 분류           │
├─────────────┬────────────┬──────────────┤
│ Observation │ LLM        │ 에이전트      │
│ Masking     │ Summarize  │ 자율 관리     │
├─────────────┼────────────┼──────────────┤
│ SWE-agent   │ OpenHands  │ MemGPT       │
│ 롤링 윈도우  │ 별도 모델   │ Focus        │
│ 단순/빠름    │ 품질 높음   │ 가장 지능적   │
│ 정보 손실   │ 비용 높음   │ 구현 복잡     │
└─────────────┴────────────┴──────────────┘
```

### 3.2 MemGPT (가상 컨텍스트 관리)

MemGPT는 OS의 가상 메모리 개념을 LLM에 적용한 시스템이다:

**메모리 계층**:

| 계층 | 역할 | 특성 |
|------|------|------|
| **System Prompt** | 절차, 페르소나 정의 | 항상 컨텍스트에 존재 |
| **Core Memory** | 핵심 사실 (편집 가능) | 에이전트가 직접 수정 |
| **Recall Storage** | 최근 대화 | 자동으로 디스크에 페이징 |
| **Archival Memory** | 검색 가능한 벡터 DB | 장기 저장소 |

**메모리 관리 도구**:
- `archival_memory_insert()`: 컨텍스트 -> 디스크 페이징
- `archival_memory_search()`: 디스크에서 관련 내용 검색
- `core_memory_replace()`: 핵심 사실 업데이트

**소형 LLM 적용 시 문제점**:
- 메모리 관리 자체가 추가 추론을 요구 (도구 호출)
- 3-4B 모델은 복잡한 메모리 관리 결정 능력 부족
- 메모리 검색 결과를 컨텍스트에 삽입하면 추가 토큰 소비

### 3.3 Focus (능동 컨텍스트 압축)

Focus는 에이전트가 자체적으로 히스토리를 정리하는 아키텍처이다:

**동작 루프**:
1. `start_focus`: 에이전트가 현재 조사 내용 선언 (체크포인트)
2. **탐색**: 표준 도구로 작업 수행
3. `complete_focus`: 하위 작업 완료 시 요약 생성
   - 시도한 것, 학습한 것(사실, 파일 경로, 버그), 결과
4. **철수**: 요약을 Knowledge 블록에 추가, 체크포인트~현재 간 메시지 삭제

**컨텍스트 패턴**: 톱니파(Sawtooth) 형태
- 탐색 중: 컨텍스트 증가
- 통합 시: 컨텍스트 급감 (Knowledge 블록만 유지)

### 3.4 Observation Masking (관찰 마스킹)

SWE-agent 스타일의 단순한 접근법:

```
턴 1: [추론] [액션] [관찰 결과: 500 토큰]  ← 유지
턴 2: [추론] [액션] [관찰 결과: 300 토큰]  ← 유지
턴 3: [추론] [액션] [관찰 결과: 800 토큰]  ← 유지
...
턴 N-2: [추론] [액션] [← 상세 생략됨 →]   ← 마스킹
턴 N-1: [추론] [액션] [관찰 결과: 200 토큰] ← 유지
턴 N:   [추론] [액션] [관찰 결과: 150 토큰] ← 유지
```

- 오래된 관찰을 placeholder로 교체
- 에이전트의 추론/액션은 유지
- 구현이 단순하고 별도 모델 불필요

### 3.5 Compaction (압축) 전략

에이전트 루프에서 컨텍스트가 임계값(예: 80%)에 도달하면 압축:

```python
while not done:
    if context_exceeds_budget(messages):  # 80% 초과 시
        messages = compact(messages)      # 압축 실행
    response = call_llm(messages)
    # ... 도구 실행, 결과 추가
```

**압축 방식**:
- **Head-Tail**: 앞 20% (작업 정의) + 뒤 80% (최근 작업) 유지
- **Sliding Window**: 시스템 메시지 + 최근 N개 메시지만 유지
- **LLM 요약**: 별도 LLM으로 이전 내용 요약 (비용 발생)

### 3.6 Android+NPU 환경 적용 판정

| 기법 | 적용 가능 여부 | 비고 |
|------|---------------|------|
| Observation Masking | **강력 권장** | 구현 단순, 추가 추론 불필요, 소형 모델에 최적 |
| Head-Tail Compaction | **적용 가능** | 규칙 기반으로 추가 추론 불필요 |
| Sliding Window | **적용 가능** | 가장 단순. 오래된 컨텍스트 완전 폐기 |
| Focus (능동 압축) | **제한적** | 3-4B 모델이 메타인지적 결정을 내리기 어려움 |
| MemGPT | **비권장** | 메모리 관리 도구 호출이 추가 컨텍스트 소비. 소형 모델 능력 부족 |
| LLM 요약 | **비권장** | 별도 요약 모델 실행 비용. NPU에서 동시 2모델 운영 비현실적 |

**소형 모델 최적 전략**: Observation Masking + Head-Tail Compaction 결합
- 시스템 프롬프트(head) 고정
- 최근 2-3턴의 관찰 결과만 유지
- 나머지는 `[이전 도구 출력 생략]`으로 교체

---

## 4. 도구 출력 최적화

### 4.1 문제 정의

에이전트가 도구(셸 명령, 파일 읽기 등)를 실행하면 출력이 수백~수천 토큰이 될 수 있다. 4096 컨텍스트에서 한 번의 도구 출력이 전체 용량의 25-50%를 차지할 수 있다.

### 4.2 도구 출력 압축 전략

#### 전략 1: 사전 제한 (Pre-truncation)

도구 실행 결과를 LLM에 전달하기 전에 제한:

```python
def truncate_tool_output(output: str, max_tokens: int = 500) -> str:
    tokens = tokenize(output)
    if len(tokens) <= max_tokens:
        return output
    
    # 앞부분 + ... + 뒷부분 전략
    head = detokenize(tokens[:max_tokens // 2])
    tail = detokenize(tokens[-max_tokens // 2:])
    return f"{head}\n... [{len(tokens) - max_tokens} tokens truncated] ...\n{tail}"
```

#### 전략 2: 구조 보존 압축

JSON이나 구조화된 출력의 경우, 구조는 유지하고 값만 압축:

```json
// 원본: 85,000 토큰
{"experiment_id": "a1b2c3", "data": [{"field1": "...", ...}, ...]}

// 압축: 980 토큰 (구조 미리보기)
{
  "json_id": "experiment_a1b2c3",
  "partial_data": {"field1": "sample_value", "...": "..."},
  "is_truncated": true,
  "total_tokens": 85000,
  "note": "Use query tool to access specific fields"
}
```

#### 전략 3: 스트리밍 + 선택적 포함

셸 출력을 스트리밍으로 받되, 에러/중요 라인만 필터링:

```python
def filter_shell_output(output: str) -> str:
    lines = output.split('\n')
    important_lines = []
    
    for line in lines:
        # 에러, 경고, 상태 변화만 포함
        if any(kw in line.lower() for kw in ['error', 'warning', 'fail', 'success', 'done']):
            important_lines.append(line)
    
    if not important_lines:
        return f"[Command completed. {len(lines)} lines of output. No errors detected.]"
    
    return '\n'.join(important_lines)
```

#### 전략 4: Unix 스타일 도구 설계

도구를 작고 조합 가능하게 설계:

```
잘못된 방식: read_file(path) -> 전체 파일 내용 (수천 줄)
올바른 방식: 
  - read_file(path, start=10, end=20) -> 특정 범위만
  - grep_file(path, pattern) -> 매칭 라인만
  - file_info(path) -> 메타데이터만 (크기, 줄 수, 수정일)
```

### 4.3 토큰 예산 관리

```
총 컨텍스트: 4096 토큰
- 시스템 프롬프트: ~600 토큰 (고정)
- 도구 정의: ~400 토큰 (고정)
- 대화 히스토리: ~1000 토큰 (관리 필요)
- 현재 턴 입력: ~200 토큰
- 출력 예약: ~800 토큰
─────────────────────────
도구 출력 가용: ~1096 토큰
```

### 4.4 Android+NPU 환경 적용 판정

| 전략 | 적용 가능 여부 | 비고 |
|------|---------------|------|
| 사전 제한 (Pre-truncation) | **강력 권장** | 구현 단순, 즉시 적용 가능. 도구 실행 레이어에서 처리 |
| 구조 보존 압축 | **적용 가능** | JSON 도구 출력에 효과적 |
| 셸 출력 필터링 | **강력 권장** | 에러/중요 라인만 추출. 대부분의 출력 90% 이상 절약 |
| Unix 스타일 도구 | **강력 권장** | 도구 설계 단계에서 적용. 가장 근본적인 해결책 |
| 메모리 포인터 | **조건부 가능** | 서버 사이드 상태 관리 필요. 복잡도 증가 |

---

## 5. llama.cpp 세션 관리 API

### 5.1 API 개요

llama.cpp는 추론 상태를 저장/복원하는 다양한 API를 제공한다:

#### 전체 상태 관리

| API | 설명 |
|-----|------|
| `llama_state_get_size(ctx)` | 상태 데이터 크기 반환 |
| `llama_state_get_data(ctx, buf, size)` | 전체 상태를 메모리 버퍼에 저장 |
| `llama_state_set_data(ctx, buf, size)` | 메모리 버퍼에서 상태 복원 |
| `llama_state_save_file(ctx, path, tokens, n_tokens)` | 상태를 파일로 저장 (토큰 목록 포함) |
| `llama_state_load_file(ctx, path, tokens, n_tokens, max)` | 파일에서 상태 복원 |

#### 시퀀스별 상태 관리

| API | 설명 |
|-----|------|
| `llama_state_seq_get_size(ctx, seq_id)` | 시퀀스별 상태 크기 |
| `llama_state_seq_get_data(ctx, buf, size, seq_id)` | 시퀀스별 상태 저장 |
| `llama_state_seq_set_data(ctx, buf, size, seq_id)` | 시퀀스별 상태 복원 |
| `llama_state_seq_save_file(ctx, path, seq_id, tokens, n)` | 시퀀스별 파일 저장 |
| `llama_state_seq_load_file(ctx, path, seq_id, tokens, n, max)` | 시퀀스별 파일 복원 |

### 5.2 에이전트 루프에서의 활용

#### 시스템 프롬프트 캐싱

```
1. 첫 실행 시:
   - 시스템 프롬프트 + 도구 정의 처리 (prefill)
   - llama_state_seq_save_file(ctx, "system_cache.bin", 0, tokens, n)
   
2. 후속 실행 시:
   - llama_state_seq_load_file(ctx, "system_cache.bin", 0, ...)
   - 시스템 프롬프트 prefill 완전 건너뜀
   - 대화 내용부터 바로 추가 처리
```

#### 체크포인트 기반 분기

```
턴 3까지 처리 후 체크포인트 저장:
  llama_state_save_file(ctx, "checkpoint_turn3.bin", ...)

도구 실행 결과가 실패 시:
  llama_state_load_file(ctx, "checkpoint_turn3.bin", ...)
  → 다른 도구로 재시도
```

### 5.3 llama-cpp-python의 캐시 시스템

```python
from llama_cpp import Llama

llm = Llama(model_path="qwen3-4b.gguf", n_ctx=4096)

# save_state() / load_state() 래퍼
state = llm.save_state()  # 현재 상태 캡처

# ... 추론 수행 ...

llm.load_state(state)  # 이전 상태로 복원

# 캐시 자동화: longest_token_prefix로 공통 prefix 감지
# 캐시의 prefix가 현재 입력의 prefix보다 길면 자동 복원
```

### 5.4 Android+NPU 환경 적용 판정

| 항목 | 적용 가능 여부 | 비고 |
|------|---------------|------|
| 시스템 프롬프트 캐싱 | **강력 권장** | Qwen3-4B Q4_K_M 기준 시스템 상태 파일 ~50-100MB. 내장 스토리지 충분 |
| 체크포인트 저장/복원 | **적용 가능** | 에이전트 루프에서 롤백 지원. I/O 지연 수십 ms |
| 메모리 버퍼 상태 관리 | **적용 가능** | 디스크 I/O 없이 RAM에서 처리. 더 빠름 |
| 시퀀스별 관리 | **적용 가능** | 멀티턴 대화 관리에 유용 |
| NPU 호환성 | **확인 필요** | ggml-hexagon에서 상태 저장/복원 API 지원 여부 테스트 필요 |

---

## 6. Qwen3-4B 모델의 컨텍스트 관련 특성

### 6.1 아키텍처

| 속성 | 값 |
|------|-----|
| 파라미터 | ~4B |
| 레이어 수 | 36 |
| Q 헤드 | 32 |
| KV 헤드 | 8 (GQA) |
| Tie Embedding | Yes |
| 기본 컨텍스트 | 32,768 토큰 |
| max_position_embeddings | 40,960 |
| RoPE base frequency | 1,000,000 (ABF 적용) |

### 6.2 컨텍스트 길이 정보

**공식 데이터** (Qwen3 Technical Report + HuggingFace 모델 카드):
- **기본 학습 컨텍스트**: 32,768 토큰 (32K)
- **YaRN 검증**: 131,072 토큰 (128K)까지 검증됨
- **참고**: arxiv Technical Report의 일부 테이블에서 Qwen3-4B를 128K로 기재한 버전도 있으나, 블로그와 HuggingFace에서는 32K로 명시

**Pre-training 단계**:
1. **Stage 1**: 4,096 토큰, 30T+ 토큰 학습 (기본 언어 능력)
2. **Stage 2**: 4,096 토큰, 5T 토큰 추가 (STEM, 코딩 강화)
3. **Stage 3**: 32,768 토큰, 장문맥 데이터로 컨텍스트 확장
   - 75%: 16K-32K 길이 텍스트
   - 25%: 4K-16K 길이 텍스트
   - RoPE base: 10,000 -> 1,000,000 (ABF)

### 6.3 RoPE 스케일링 적용

Qwen3-4B에서 YaRN 사용:

```json
// config.json에 추가
{
  "rope_scaling": {
    "rope_type": "yarn",
    "factor": 4.0,
    "original_max_position_embeddings": 32768
  }
}
```

```bash
# llama-server CLI
llama-server \
  --rope-scaling yarn \
  --rope-scale 4 \
  --yarn-orig-ctx 32768 \
  -c 131072
```

**주의사항**:
- 평균 컨텍스트 32K 이하 시 YaRN 미사용 권장 (성능 저하 가능)
- 커뮤니티 보고: YaRN factor=4일 때 가변 입력 길이에서 성능 불안정
- 권장: 일관된 입력 길이에서 사용, factor는 실제 필요에 맞춤

### 6.4 에이전트 루프 관점에서의 시사점

Qwen3-4B는 **기본적으로 32K 컨텍스트를 지원**하므로, 4096으로 제한하는 것은 성능 제한이다:

```
현재: -c 4096 (인위적 제한)
가능: -c 8192 또는 -c 16384 (모델 학습 범위 내)
최대: -c 32768 (기본 학습 컨텍스트)
확장: -c 65536 (YaRN factor=2, 안전 범위)
```

**핵심 질문**: 4096 제한은 NPU 메모리 제약 때문인가?

### 6.5 KV 캐시 메모리 추정 (Qwen3-4B)

```
KV 캐시 크기 = 2 * n_layers * n_kv_heads * head_dim * context_length * bytes_per_element

Qwen3-4B 파라미터:
- n_layers = 36
- n_kv_heads = 8 (GQA)
- head_dim = 128 (hidden_size 4096 / n_heads 32)
- bytes = 2 (FP16) 또는 1 (Q8_0 KV cache)

FP16 KV 캐시:
- 4K ctx:  36 * 8 * 128 * 4096 * 2 * 2 = ~604 MB
- 8K ctx:  36 * 8 * 128 * 8192 * 2 * 2 = ~1,208 MB (~1.2 GB)
- 16K ctx: 36 * 8 * 128 * 16384 * 2 * 2 = ~2,415 MB (~2.4 GB)
- 32K ctx: 36 * 8 * 128 * 32768 * 2 * 2 = ~4,831 MB (~4.7 GB)

Q8_0 KV 캐시 (절반):
- 4K ctx:  ~302 MB
- 8K ctx:  ~604 MB
- 16K ctx: ~1,208 MB
- 32K ctx: ~2,415 MB
```

### 6.6 Android+NPU 환경 적용 판정

| 항목 | 판정 | 비고 |
|------|------|------|
| 4096 컨텍스트 사용 | **가능** | KV 캐시 ~302-604MB. NPU 4GB 한도 내 |
| 8192 컨텍스트 확장 | **권장 검토** | KV 캐시 ~604MB-1.2GB. 모델 ~2.5GB + KV = ~3.1-3.7GB. NPU 한도 근접 |
| 16384+ 확장 | **NPU 단독 불가** | KV 캐시만 1.2GB+. CPU/NPU 혼합 필요 |
| Q8_0 KV 캐시 | **강력 권장** | KV 캐시 크기 절반. 품질 영향 미미 |

---

## 7. Android+NPU 환경 종합 적용 전략

### 7.1 메모리 예산 분석

```
Galaxy S25 Ultra RAM: 12GB (시스템 사용 ~4-5GB 제외 = ~7-8GB 가용)
Hexagon NPU 접근 가능: ~4GB

모델 (Q4_K_M): ~2.5 GB
KV 캐시 (FP16, 4K): ~0.6 GB
KV 캐시 (Q8_0, 4K): ~0.3 GB
KV 캐시 (Q8_0, 8K): ~0.6 GB
────────────────────────
총계 (Q8_0, 8K): ~3.1 GB → NPU 4GB 한도 내
총계 (FP16, 8K): ~3.7 GB → NPU 4GB 한도 근접
```

### 7.2 권장 컨텍스트 설정

```
기본 설정: -c 8192 --cache-type q8_0
  - 모델 2.5GB + KV 0.6GB = ~3.1GB
  - NPU 4GB 한도 내
  - 4096 대비 2배 컨텍스트로 에이전트 루프 여유 확보
  - YaRN 불필요 (32K 학습 범위 내)

보수적 설정: -c 4096 --cache-type q8_0
  - 모델 2.5GB + KV 0.3GB = ~2.8GB
  - NPU 메모리 여유 충분
  - 에이전트 컨텍스트 관리 기법으로 보완 필요
```

### 7.3 다층 최적화 전략

```
Layer 1: 하드웨어 수준
  ├─ Q8_0 KV 캐시로 메모리 절약
  ├─ KV 캐시 공통 prefix 보존
  └─ 시스템 프롬프트 상태 파일 캐싱

Layer 2: 프레임워크 수준
  ├─ 도구 출력 사전 제한 (max 500 토큰)
  ├─ 셸 출력 필터링 (에러/상태만)
  └─ Unix 스타일 도구 설계 (작은 단위)

Layer 3: 에이전트 수준
  ├─ Observation Masking (최근 2-3턴만 상세)
  ├─ Head-Tail Compaction (시스템 고정 + 최근 유지)
  └─ 토큰 예산 관리 (각 영역별 할당)
```

### 7.4 에이전트 루프 컨텍스트 레이아웃 (8192 토큰 기준)

```
┌─────────────────────────────────────┐
│ 시스템 프롬프트 + 도구 정의          │ ~800 토큰 (고정, KV 캐시)
├─────────────────────────────────────┤
│ 핵심 상태 요약                      │ ~200 토큰 (현재 작업, 진행 상태)
├─────────────────────────────────────┤
│ 대화 히스토리 (마스킹 적용)          │ ~2000 토큰
│  - 턴 N-4: [추론][액션][← 생략 →]   │
│  - 턴 N-3: [추론][액션][← 생략 →]   │
│  - 턴 N-2: [추론][액션][관찰: 상세]  │
│  - 턴 N-1: [추론][액션][관찰: 상세]  │
├─────────────────────────────────────┤
│ 현재 턴                             │ ~1200 토큰
│  - 사용자/도구 입력                  │
│  - 도구 출력 (제한 적용)             │
├─────────────────────────────────────┤
│ 생성 영역 (출력 예약)                │ ~2000 토큰
│  - thinking + 도구 호출/응답         │
└─────────────────────────────────────┘
남은 버퍼: ~1992 토큰 (안전 마진)
```

---

## 8. 권장 구현 우선순위

### Phase 1: 즉시 적용 (노력 최소, 효과 최대)

| 순위 | 기법 | 예상 효과 | 구현 난이도 |
|------|------|----------|------------|
| 1 | 컨텍스트 4096 -> 8192 확장 | 에이전트 턴 수 2배 | `-c 8192` 옵션만 변경 |
| 2 | Q8_0 KV 캐시 | KV 메모리 50% 절감 | `--cache-type q8_0` 옵션 |
| 3 | 도구 출력 사전 제한 | 도구 출력 토큰 80% 절감 | truncation 로직 추가 |
| 4 | cache_prompt 활성화 | 시스템 프롬프트 재처리 제거 | 기본 활성화 확인 |

### Phase 2: 핵심 구현 (중간 노력, 높은 효과)

| 순위 | 기법 | 예상 효과 | 구현 난이도 |
|------|------|----------|------------|
| 5 | Observation Masking | 대화 히스토리 50% 절감 | 메시지 관리 로직 구현 |
| 6 | 시스템 프롬프트 상태 캐싱 | 첫 턴 prefill 제거 | save/load API 통합 |
| 7 | Unix 스타일 도구 재설계 | 도구당 토큰 소비 대폭 절감 | 도구 인터페이스 리팩토링 |
| 8 | 토큰 예산 매니저 | 각 영역별 할당 관리 | 예산 추적/강제 로직 |

### Phase 3: 고급 최적화 (높은 노력, 추가 효과)

| 순위 | 기법 | 예상 효과 | 구현 난이도 |
|------|------|----------|------------|
| 9 | Head-Tail Compaction | 장기 대화 지원 | 압축 로직 + 상태 관리 |
| 10 | KV 캐시 시퀀스 관리 | 분기/롤백 지원 | C API 직접 사용 |
| 11 | 체크포인트 기반 분기 | 도구 실패 시 롤백 | 상태 파일 관리 시스템 |

### Phase 4: 미래 검토 (현재는 불필요)

| 순위 | 기법 | 판단 |
|------|------|------|
| - | YaRN 적용 | 32K 기본 학습이므로 8K에서는 불필요 |
| - | MemGPT 적용 | 소형 모델 능력 부족으로 비효율 |
| - | LLM 요약 | 별도 모델 필요, NPU 자원 부족 |
| - | Dynamic NTK | YaRN과 마찬가지로 현재 불필요 |

---

## 참고 자료

### KV 캐시 최적화
- [llama.cpp KV cache reuse tutorial](https://github.com/ggml-org/llama.cpp/discussions/13606)
- [Persistent KV cache per session](https://github.com/ggml-org/llama.cpp/discussions/20572)
- [llama.cpp server README](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md)

### RoPE Scaling
- [Extending LLMs' Context Window with 100 Samples](https://arxiv.org/html/2401.07004v1)
- [Understanding YaRN](https://medium.com/@rcrajatchawla/understanding-yarn-extending-context-window-of-llms-3f21e3522465)
- [NTK-aware Scaling Interactive Guide](https://mbrenndoerfer.com/writing/ntk-aware-scaling-context-extension)

### 에이전트 컨텍스트 관리
- [MemGPT: Towards LLMs as Operating Systems](https://arxiv.org/pdf/2310.08560)
- [Active Context Compression (Focus)](https://arxiv.org/html/2601.07190v1)
- [Efficient Context Management (JetBrains)](https://blog.jetbrains.com/research/2025/12/efficient-context-management/)
- [Effective Context Engineering (Anthropic)](https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents)
- [Context Engineering 101](https://newsletter.victordibia.com/p/context-engineering-101-how-agents)

### 도구 출력 최적화
- [Solving Context Window Overflow in AI Agents](https://arxiv.org/html/2511.22729v1)
- [AI Agent Debugging: Lessons from Alyx (Arize)](https://arize.com/blog/ai-agent-debugging-four-lessons-from-shipping-alyx-to-production/)

### Qwen3 모델
- [Qwen3 Technical Report](https://arxiv.org/html/2505.09388v1)
- [Qwen3-4B HuggingFace](https://huggingface.co/Qwen/Qwen3-4B)
- [Qwen3 공식 블로그](https://qwenlm.github.io/blog/qwen3/)

### NPU/모바일 추론
- [Fast On-device LLM Inference with NPUs (ASPLOS'25)](https://xumengwei.github.io/files/ASPLOS25-NPU.pdf)
- [Qualcomm GGUF on HTP](https://docs.qualcomm.com/bundle/publicresource/topics/80-87189-2/gguf_builder.html)
- [LLM Benchmarking on Mobile Platforms](https://arxiv.org/html/2410.03613v1)
