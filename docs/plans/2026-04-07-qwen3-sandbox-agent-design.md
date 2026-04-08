# Qwen3 리눅스 샌드박스 에이전트 설계 문서

> 작성일: 2026-04-07
> 대상 디바이스: Galaxy S25 Ultra (Snapdragon 8 Elite, 12GB RAM)
> 플랫폼: Android 15, NPU(Hexagon) 전용
> 프로젝트 유형: **새 Android 앱 프로젝트** (npu-llm-sample은 참고용)

---

## 1. 목표

Qwen3 모델을 이용하여 안드로이드 앱 내 리눅스 샌드박스를 사용자 요청에 따라 제어하는 범용 에이전트를 **새로 개발**한다. npu-llm-sample의 소스코드를 일부 응용(NPU 엔진, 샌드박스 등)하되, 에이전트 아키텍처는 새로 설계한다. npu-llm-sample에서 발견된 핵심 제약(1턴 1도구, KV 캐시 낭비, 3B 모델 한계, 정규식 파싱 취약)을 해결한다.

## 2. 핵심 설계 결정

### 2.1 모델 선택

| 항목 | 값 |
|------|-----|
| 1순위 모델 | Qwen3-4B Q4_0 (~2.5GB) |
| 2순위 모델 | Qwen3-1.7B Q4_0 (~1.0GB, 폴백용) |
| 성능 등가 | Qwen3-4B ≈ Qwen2.5-7B (현재 3B 대비 2배+ 성능) |
| NPU 메모리 | 모델 2.5GB + KV 캐시 0.6GB = ~3.1GB (4GB 한도 이내) |
| 양자화 | Q4_0 필수 (ggml-hexagon이 Q4_K_M 미지원) |

### 2.2 아키텍처: Plan-then-Execute

```
사용자 입력
    │
    ▼
[호출 1: 계획 추론] ── PLAN_GRAMMAR 적용
    │  입력: 시스템 프롬프트 + 사용자 요청
    │  출력: JSON 스텝 목록 [{"step":1,"task":"..."}, ...]
    │
    ▼
[스텝 1 실행: 미니 에이전틱 루프] ── ACTION_GRAMMAR 적용
    │  호출 2: 스텝 지시 → 도구 호출
    │  호출 3: 결과 확인 → 추가 도구 호출 (적응형 실행)
    │  호출 4: 완료 판정 → step_done + 요약 생성
    │
    ▼ (결과 요약만 전달)
[스텝 2 실행: 미니 에이전틱 루프]
    │  ...반복...
    │
    ▼
[최종 응답 생성]
```

### 2.3 스텝 내부 동작 규칙

- **적응형 실행**: 스텝 미완료 시, 이전 도구 결과를 상세하게 포함하여 다음 추론
- **결과 요약 전달**: 스텝 완료 시, 모델이 요약을 생성하여 다음 스텝에 전달
- **완료 판정**: 모델이 `step_done` 신호와 함께 요약문을 출력
- **스텝 완료 전 다음 스텝 진행 금지**: LLM 호출 횟수가 늘어나더라도 현재 스텝 완수 필수

### 2.4 컨텍스트 관리 (8192 토큰)

**핵심 발견**: Qwen3-4B는 32K 컨텍스트로 학습됨. 8192로 확장해도 NPU 4GB 이내.

```
컨텍스트 배분 (8192 토큰):

시스템 프롬프트 + 도구 정의:     ~800  (KV 캐시 prefix 보존)
현재 작업 계획 (JSON):          ~200
이전 스텝 요약들:               ~400  (스텝당 ~100자 요약)
현재 스텝 컨텍스트:             ~2800
  ├ 스텝 지시:                    ~100
  ├ 적응형 실행 히스토리:          ~1200 (Observation Masking)
  └ 최신 도구 출력 (truncated):   ~1500 (머리+꼬리 전략)
생성 영역 (출력 예약):          ~2000
안전 마진:                      ~1792
```

**다층 최적화 전략**:
1. 하드웨어: Q8_0 KV 캐시, 컨텍스트 8192 확장
2. 프레임워크: 도구 출력 머리+꼬리 잘라내기 (~1500 토큰 상한)
3. 에이전트: Observation Masking (최근 2-3턴만 상세, 나머지 생략)

### 2.5 출력 형식 (3종류)

```
[계획 출력 - PLAN_GRAMMAR]
<plan>
[{"step": 1, "task": "nginx 패키지 설치"},
 {"step": 2, "task": "설정파일 수정"},
 {"step": 3, "task": "서비스 재시작"}]
</plan>

[도구 호출 - ACTION_GRAMMAR]
<tool_call>
{"name": "shell", "arguments": {"command": "apt install nginx"}}
</tool_call>

[스텝 완료 - STEP_DONE in ACTION_GRAMMAR]
<step_done>nginx 1.24.0 설치 완료, 설정파일 /etc/nginx/nginx.conf</step_done>
```

### 2.6 샌드박스

- **proot 유지** (bubblewrap은 Android SELinux에서 불가)
- 최적화: 바인드 마운트 최소화, 경로 bypass (20-40% 성능 개선)

## 3. NPU 엔진 모듈 (새로 구축, npu-llm-sample 참고)

npu-llm-sample의 npu-llm-engine 모듈에서 핵심 코드를 이식하여 새 모듈 구축. 이식 시 다음 개선 사항을 반영:

| 항목 | npu-llm-sample 상태 | 새 프로젝트에서 변경 |
|------|---------------------|-------------------|
| 스트리밍 | C++에 콜백 존재하나 JNI 미연결 | JNI 콜백 연결하여 토큰 단위 스트리밍 |
| KV 캐시 | 매턴 llama_memory_clear() 전체 클리어 | llama_kv_cache_seq_rm()로 prefix 보존 |
| 컨텍스트 | n_ctx=4096 하드코딩 | n_ctx=8192, cache-type=q8_0 |
| 모델 설정 | Qwen2.5-3B Q4_0 기본 | Qwen3-4B Q4_0 기본 |
| Jinja | 빌드에 포함되나 미사용 | Jinja 템플릿 활성화 |

이식 대상 파일 (npu-llm-sample → 새 프로젝트):
- `llm_engine.cpp` → 수정 이식 (KV 캐시, 스트리밍 개선)
- `llm_jni.cpp` → 수정 이식 (스트리밍 콜백 추가)
- `ggml-hexagon/` → 그대로 이식 (NPU 백엔드)
- `pty_jni.cpp` → 그대로 이식 (PTY 네이티브)

## 4. GBNF Grammar 설계

### PLAN_GRAMMAR
```
root        ::= "<plan>\n" plan-json "\n</plan>"
plan-json   ::= "[" step ("," step)* "]"
step        ::= "{\"step\":" ws number ",\"task\":\"" task-text "\"}"
```

### ACTION_GRAMMAR
```
root        ::= tool-call | step-done
tool-call   ::= "<tool_call>\n" tool-json "\n</tool_call>"
step-done   ::= "<step_done>" summary-text "</step_done>"
tool-json   ::= "{\"name\":\"" tool-name "\",\"arguments\":" arguments "}"
tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep"
```

## 5. 도구 목록 (초기)

| 도구 | 설명 | 출력 제한 |
|------|------|----------|
| shell | proot 샌드박스에서 셸 명령 실행 | 머리500자 + 꼬리1000자 |
| file_read | 파일 내용 읽기 (줄 범위 지정) | 최대 1500자 |
| file_write | 파일 생성/수정 | 성공/실패만 반환 |
| file_info | 파일 메타데이터 (크기, 권한, 줄 수) | ~100자 |
| grep | 파일 내 패턴 검색 | 최대 매칭 10줄 |

## 6. 성능 예측

Qwen3-4B Q4_0, 8192 컨텍스트, KV 캐시 prefix 보존 기준:

| 시나리오 | 예상 시간 |
|---------|----------|
| 계획 추론 (1회) | ~15-20초 |
| 스텝 내 도구 호출 (1회, 캐시 재사용) | ~8-12초 |
| 3스텝 작업 (스텝당 2회 호출) | ~70-100초 |
| 5스텝 작업 (스텝당 2회 호출) | ~110-150초 |
