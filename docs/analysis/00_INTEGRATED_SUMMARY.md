# Qwen3 리눅스 샌드박스 에이전트 - 통합 분석 요약

> 작성일: 2026-04-07
> 목적: npu-llm-sample의 제약을 분석하고, Qwen3 기반 리눅스 샌드박스 제어 앱의 설계 방향을 도출

---

## 1. npu-llm-sample 핵심 제약 요약

5개 심층 분석 보고서에서 도출된 핵심 제약을 **심각도순**으로 정리한다.

### 1.1 치명적 제약 (Critical) - 새 앱에서 반드시 해결

| # | 제약 | 원인 | 영향 | 해결 방향 |
|---|------|------|------|----------|
| C1 | **1턴 1도구 제한** | `totalToolCalls==0`이면 ACTION, 아니면 REPORT 강제 | 다단계 추론 불가, 복잡한 작업 처리 불가 | ReAct 패턴 다단계 루프 |
| C2 | **KV 캐시 매턴 클리어** | C++ `llama_memory_clear(ctx_, true)` 매 호출 | Prefill 반복 (~15초 낭비), 연속 대화 불가 | llama-server의 KV 캐시 재사용 |
| C3 | **3B 모델 tool calling 한계** | Q4_0 양자화된 3B 모델의 추론 능력 부족 | JSON 도구 호출 실패, 환각 | Qwen3-8B Q8_0으로 업그레이드 |
| C4 | **정규식 기반 파싱 취약** | non-greedy `.*?`로 중첩 JSON 실패, 단일 매칭만 | 셸 명령에 중괄호 포함 시 파싱 실패 | llama-server의 네이티브 tool call 파서 |
| C5 | **스트리밍 미지원** | 동기 JNI 호출로 전체 생성 완료까지 대기 | 사용자 피드백 부재, 중간 취소 불가 | SSE 스트리밍 (llama-server) |
| C6 | **proot 성능 오버헤드** | ptrace 기반 시스콜 인터셉트 | I/O 3~10배 저하, Docker/systemd 사용 불가 | 네이티브 리눅스 + bubblewrap |

### 1.2 높은 제약 (High)

| # | 제약 | 해결 방향 |
|---|------|----------|
| H1 | 컨텍스트 윈도우 실질 ~2000 토큰 (6000자 하드코딩) | 토크나이저 기반 관리 + 32K 컨텍스트 |
| H2 | GBNF 도구 이름 하드코딩 | llama-server의 동적 도구 정의 |
| H3 | 단일 PTY 세션 (동시 명령 불가) | 멀티 세션 + 비동기 실행 |
| H4 | NPU 전용 (CPU/GPU 폴백 없음) | llama.cpp GPU/CPU 자동 분기 |
| H5 | 유니코드 이스케이프 미지원 (한국어 JSON) | Hermes-style XML 태그 형식 |
| H6 | 병렬 도구 호출 불가 (find() 단일 매칭) | Qwen3 네이티브 parallel function calls |

### 1.3 중간 제약 (Medium) - Android 환경 특유

| 제약 | 리눅스 전환 시 |
|------|-------------|
| JNI 기반 PTY 관리 복잡성 | Python subprocess/pexpect로 대체 |
| SELinux/seccomp 앱 보안 정책 | 사용자 권한으로 자유 실행 |
| 12GB RAM 제한 | 서버 환경 수십~수백 GB |
| NDK 이중 크로스 컴파일 | 네이티브 빌드 |
| DSP skel 서명 / HTP 추출 | 해당 없음 |
| 배터리/열 관리 | 상시 전원 |

---

## 2. npu-llm-sample에서 재사용할 성공 패턴

| 패턴 | 설명 | 재사용 방법 |
|------|------|-----------|
| **GBNF 문법 제약** | 소형 LLM 출력을 구조적으로 강제 | Validation Feedback Loop으로 진화 |
| **마커 기반 명령 완료 감지** | UUID 마커 + 개행으로 출력 종료 판별 | PTY 세션에서 그대로 재사용 |
| **3계층 메모리** | Core/Episodic/Procedural 구조 | SQLite 기반 동일 구조 적용 |
| **ChatML 프롬프트 빌드** | Qwen의 학습 형식과 일치 | Qwen3도 동일 ChatML 형식 |
| **EventBus 이벤트 구독** | 느슨한 컴포넌트 결합 | Python asyncio 이벤트 패턴 |
| **동적 타임아웃** | 명령 유형별 타임아웃 조정 | 확장하여 적용 |

---

## 3. Qwen3 핵심 발견사항

### 3.1 모델 선택: Qwen3-8B Q8_0 (최적)

```
성능 등가 관계:
  Qwen3-4B  ≈ Qwen2.5-7B   (현재 3B 대비 2배+ 성능)
  Qwen3-8B  ≈ Qwen2.5-14B  (현재 3B 대비 4배+ 성능)
  
양자화 영향:
  Q8_0: 거의 무손실 (강력 권장)
  Q4_K_M: 소폭 하락 (조건부)
  Q4_0 이하: tool calling 정확도 큰 하락 (비권장)

VRAM 요구: Qwen3-8B Q8_0 ≈ 9GB
```

### 3.2 Tool Calling 프로토콜

**Hermes-style XML 태그** (Qwen3 네이티브):
```xml
<tool_call>
<function=execute_shell>
<parameter=command>
ls -la /workspace
</parameter>
</function>
</tool_call>
```

- llama-server에서 `--jinja` 플래그로 자동 파싱 지원
- Parallel Function Calls 네이티브 지원
- tool calling 시 `enable_thinking=False` 권장

### 3.3 llama.cpp 서버 모드 이점

```bash
./llama-server \
  -hf Qwen/Qwen3-8B-GGUF:Q8_0 \
  --jinja \
  --port 8080 \
  --ctx-size 32768 \
  -ngl 99 -fa \
  --temp 0.7 --top-p 0.8 --repeat-penalty 1.05
```

| 항목 | 현재 (npu-llm-sample) | llama-server |
|------|---------------------|-------------|
| KV 캐시 | 매턴 클리어 | 자동 재사용 |
| 스트리밍 | 없음 | SSE 스트리밍 |
| Tool calling | 커스텀 파싱 | 네이티브 지원 |
| API | JNI 직접 호출 | OpenAI 호환 REST |
| 동시성 | 단일 요청 | 멀티 슬롯 |
| 컨텍스트 | ~2000 토큰 | 32K+ |

---

## 4. 새 앱 설계 핵심 방향

### 4.1 아키텍처 (리눅스 네이티브)

```
+------------------+     OpenAI API      +-------------------+
|  Agent Core      |<------------------->|  llama-server      |
|  (Python)        |     /v1/chat/...    |  Qwen3-8B Q8_0    |
|                  |                     |  --jinja --ctx 32K |
|  - ReAct 루프     |                     +-------------------+
|  - 도구 관리      |
|  - 대화 관리      |
|  - 메모리 관리    |
+--------+---------+
         |
         v
+------------------+
|  샌드박스 실행     |
|  - bubblewrap    |
|  - 네트워크 격리   |
|  - 출력 캡처      |
|  - 타임아웃 관리   |
+------------------+
```

### 4.2 핵심 해결 매핑

| npu-llm-sample 제약 | 새 앱 해결책 |
|---------------------|------------|
| 1턴 1도구 | ReAct 다단계 루프 (max 10 iterations) |
| KV 캐시 클리어 | llama-server 자동 KV 캐시 관리 |
| 3B Q4_0 모델 | Qwen3-8B Q8_0 (4배+ 성능) |
| 정규식 파싱 | llama-server 네이티브 tool call 파서 |
| 스트리밍 없음 | SSE 스트리밍 + 실시간 UI |
| proot 오버헤드 | bubblewrap 네이티브 격리 |
| 단일 PTY 세션 | subprocess 다중 세션 |
| GBNF 하드코딩 | 동적 도구 정의 (JSON Schema) |
| 유니코드 미지원 | Hermes-style XML 형식 |
| 컨텍스트 2K | 32K 컨텍스트 윈도우 |

### 4.3 안전성 설계

```
보안 3중 방어:
  1층: 명령어 화이트리스트/블랙리스트 + 패턴 검사
  2층: bubblewrap 격리 (네트워크/PID/파일시스템)
  3층: 타임아웃 + 출력 크기 제한 + 리소스 제한
```

### 4.4 Tool Calling 정확도 보강

```
Validation Feedback Loop:
  1. LLM → tool call 생성
  2. JSON Schema 검증
  3. 실패 시 → 구조화된 피드백 + 재시도 (최대 3-5회)
  4. 성공 시 → 도구 실행

효과: 소형 모델에서도 100% 정확도 달성 가능
```

---

## 5. 상세 보고서 목록

| 파일 | 내용 | 분량 |
|------|------|------|
| [01_tool_calling_system_analysis.md](./01_tool_calling_system_analysis.md) | 에이전틱 루프, 파싱, 도구 라우팅의 제약 분석 | 30KB |
| [02_sandbox_shell_system_analysis.md](./02_sandbox_shell_system_analysis.md) | proot, PTY, Shell 도구의 한계 분석 | 34KB |
| [03_llm_engine_model_analysis.md](./03_llm_engine_model_analysis.md) | LLM 엔진 아키텍처, Qwen 통합, 성능 분석 | 43KB |
| [04_existing_analysis_review.md](./04_existing_analysis_review.md) | 26개 기존 문서 통합 리뷰 | 27KB |
| [05_qwen3_tool_calling_research.md](./05_qwen3_tool_calling_research.md) | Qwen3 프로토콜, llama.cpp, 프레임워크 | 14KB |
| [05_qwen3_tool_calling_research_part2.md](./05_qwen3_tool_calling_research_part2.md) | 소형 모델 극복, 리눅스 설계 가이드 | 12KB |

**총 분석량: ~160KB, 6개 보고서**

---

## 6. 다음 단계 (구현 시 권장 순서)

1. **llama-server 환경 구축** - Qwen3-8B GGUF 다운로드 + 서버 실행
2. **에이전트 코어 구현** - ReAct 루프 + OpenAI API 클라이언트
3. **샌드박스 구현** - bubblewrap 기반 격리 실행 환경
4. **도구 정의** - shell, file_read, file_write 등 기본 도구
5. **Validation Feedback Loop** - JSON Schema 검증 + 재시도 로직
6. **메모리 시스템** - SQLite 기반 3계층 메모리
7. **UI/UX** - CLI/TUI 인터페이스
8. **보안 강화** - 명령어 필터링 + 리소스 제한
