# 로컬 LLM 에이전트 메모리 시스템 아키텍처 종합 조사

## 조사일: 2026-03-30
## 목적: Android 3B LLM 자율 에이전트의 메모리 시스템 설계

---

## 1. 에이전트 메모리 유형 분류 (인간 인지 모델 기반)

### 학술 분류 체계 (arXiv "From Human Memory to AI Memory" 2025 서베이 기반)
- **단기 메모리 (Short-term)**
  - Sensory Memory: 즉각적 입력 (토큰 스트림)
  - Working Memory: 현재 작업 컨텍스트 (LLM 컨텍스트 윈도우)
- **장기 메모리 (Long-term)**
  - Explicit/Declarative:
    - Episodic: 과거 경험/대화/이벤트 기록 (시간 기반)
    - Semantic: 사실/지식/개념 (시간 무관)
  - Implicit:
    - Procedural: 학습된 워크플로우/스킬/패턴

### 3차원 분류 (Object x Form x Time, 2025 서베이)
- Object: Personal(사용자별) vs System(시스템 전역)
- Form: Parametric(가중치) vs Non-Parametric(외부 저장)
- Time: Short-term vs Long-term
- 8가지 조합 쿼드런트로 분류

### 실무적 분류 (Memory in the Age of AI Agents, Dec 2025, 102p 서베이)
- **Forms**: Token-level / Parametric / Latent memory
- **Functions**: Factual / Experiential / Working memory
- **Dynamics**: Formation / Evolution / Retrieval over time

---

## 2. MemGPT/Letta 자기 편집 메모리 아키텍처

### 핵심 철학: "LLM as Operating System"
- LLM = CPU, 컨텍스트 윈도우 = RAM, 외부 저장 = Disk
- Virtual Context Management: OS의 가상 메모리처럼 페이징

### 3계층 메모리 구조
1. **Core Memory (In-Context)**
   - 항상 LLM에 보이는 고우선순위 정보
   - Memory Blocks: persona, human, custom blocks
   - 크기 제한 있음, 에이전트가 직접 편집 가능
2. **Recall Memory (대화 이력)**
   - 과거 대화 메시지 저장 (텍스트/날짜 검색 가능)
3. **Archival Memory (장기 저장)**
   - 벡터 DB 기반, 시맨틱 검색
   - 무제한 용량

### Self-Editing Memory Tools
- core_memory_append / core_memory_replace
- memory_insert / memory_rethink / memory_apply_patch
- memory_create / memory_delete
- 에이전트가 스스로 메모리 편집 결정

### Letta V1 아키텍처 (2025~ 최신)
- MemGPT 스타일에서 진화
- heartbeat, send_message 도구 deprecated
- 네이티브 reasoning + direct assistant message
- 최신 LLM의 agentic 패턴에 최적화

### RAG와의 핵심 차이
- RAG: 수동적 검색 (passive retrieval)
- MemGPT: 능동적 메모리 편집 (active self-editing)
- 에이전트가 "무엇을 기억할지, 무엇을 잊을지, 무엇을 장기 저장으로 옮길지" 자율 결정

---

## 3. OpenClaw/Claude Code 메모리 구현

### OpenClaw 메모리 시스템
- **Bootstrap Files** (8개): AGENTS.md, SOUL.md, USER.md, IDENTITY.md, TOOLS.md, MEMORY.md, HEARTBEAT.md, BOOTSTRAP.md
- **메모리 계층**:
  1. Bootstrap 파일 (영구, 매 세션 리로드)
  2. 일일/세션 파일 (memory/YYYY-MM-DD.md)
  3. LLM 컨텍스트 윈도우 (일시적)
  4. 벡터 검색 (시맨틱 리콜)
- **Compaction**: 요약 기반 퇴출 (컨텍스트 95% 초과 시)
- **HEARTBEAT.md**: 자율 행동 체크리스트 (30분마다 깨어남)
- **Memory Flush**: 압축 전 중요 정보를 memory/ 디렉토리에 저장

### Claude Code 메모리
- CLAUDE.md 파일 기반 프로젝트 메모리
- 계층형: 글로벌 → 프로젝트 → 로컬
- 자동 요약 (auto-compact): 컨텍스트 95% 도달 시

---

## 4. 소형 모델(3B)에서의 메모리 전략

### 컨텍스트 윈도우 관리
- 3B 모델: 보통 4K~32K 토큰 (Qwen2.5-3B: 32K)
- 압축 전략 필수:
  - **요약 기반 압축**: LLM 자체로 요약 생성 후 교체
  - **재귀적/계층적 요약**: 긴 대화를 반복 요약
  - **선택적 프루닝**: 오래된 도구 결과 등 저가치 데이터 제거

### RAG vs 프롬프트 주입
- **프롬프트 주입**: 관련 메모리를 직접 시스템 프롬프트에 삽입
  - 장점: 단순, 검색 오류 없음
  - 단점: 토큰 소비, 확장성 한계
- **RAG**: 벡터 검색으로 관련 정보만 동적 주입
  - 장점: 무제한 메모리, 관련성 높은 정보만
  - 단점: 임베딩 모델 필요, 검색 품질 의존

### 모바일 경량 벡터 DB 옵션
1. **ObjectBox** (최우선 추천)
   - 최초의 온디바이스 벡터 DB (2024.05 출시)
   - Android/iOS/Linux 지원
   - < 1MB 바이너리 크기
   - CRUD 성능 우수 (벤치마크 공개)
   - LangChain 통합 지원
   - HNSW 인덱스 내장

2. **sqlite-vec / SQLite-Vector**
   - SQLite 확장으로 벡터 검색 추가
   - Float32/Float16/Int8/1Bit 지원
   - 30MB 메모리 기본 사용
   - SQL 네이티브 벡터 쿼리
   - 기존 SQLite 인프라 활용 가능
   - 인덱스 빌드 불필요 (즉시 삽입/검색)

3. **EmbeddingGemma** (임베딩 모델)
   - Google DeepMind, 308M 파라미터
   - 768차원 벡터
   - < 200MB RAM (양자화 시)
   - 15ms 미만 추론 (EdgeTPU)
   - 100+ 언어 지원
   - 온디바이스 RAG 파이프라인에 최적

### KV 캐시 최적화
- 시스템 프롬프트 캐싱으로 재처리 방지
- 슬라이딩 윈도우 방식 컨텍스트 관리
- 도구 정의는 최소한으로 (3-5개)

---

## 5. 자율 판단을 위한 메모리 설계

### 하트비트 기반 자율 행동 (OpenClaw 패턴)
- 주기적 깨어남 (cron 기반)
- HEARTBEAT.md 체크리스트 읽기
- 저비용 결정론적 체크 → LLM 호출은 변화 감지 시만
- 할 일 목록 자율 관리

### Proactive Agent (ICLR 2025)
- 사용자 행동 관찰 → 작업 예측
- reward model로 사전행동 품질 평가
- F1-Score 66.47% 달성

### 메모리 기반 자율 의사결정 설계
1. **할 일 목록**: JSON/MD 파일로 관리, 에이전트가 CRUD
2. **사용자 프로파일**: Core Memory Block에 선호도/패턴 저장
3. **경험 학습**: 과거 행동 + 결과를 Episodic Memory에 저장
4. **반영 루프**: 주기적으로 "잘한 점/개선점" 분석 → Procedural Memory 업데이트
5. **ProAgent 패턴**: 과거 상호작용 메모리 기반 선제적 행동

### Self-Evolving 에이전트 메커니즘
- Agent Workflow Memory (ICML 2025): 워크플로우 자체를 메모리로
- Investigate-Consolidate-Exploit: 경험 통합 → 활용
- Confidence Score 기반 절차 메모리 진화

---

## 6. 모바일 환경 제약 및 저장 전략

### 파일 기반 vs SQLite vs 벡터 DB
| 방식 | 장점 | 단점 | 추천 용도 |
|------|------|------|-----------|
| JSON/MD 파일 | 단순, 디버깅 쉬움 | 검색 느림, 확장성 한계 | Core Memory, 설정 |
| SQLite | 안정적, 트랜잭션, 표준 | 벡터 검색 미지원(확장 필요) | 대화 이력, 구조화 데이터 |
| ObjectBox | 벡터 검색 내장, 빠름 | 상대적으로 새로운 기술 | 시맨틱 검색, RAG |
| sqlite-vec | SQLite 호환, 경량 | 대규모 벡터에 한계 | 소규모 벡터 검색 |

### 저장 용량 가이드라인
- Core Memory: < 1KB (핵심 사용자 정보)
- Task Queue: < 10KB (활성 작업 목록)
- Episodic Memory (최근 30일): < 1MB
- Archival/Vector DB: < 50MB (임베딩 포함)
- 전체 메모리 시스템: < 100MB 목표

---

## 7. 추천 아키텍처: 3B LLM + Android

### 최적 설계안
```
┌─────────────────────────────────────┐
│         System Prompt (항상 주입)      │
│  ┌─────────┐ ┌─────────┐ ┌────────┐ │
│  │IDENTITY │ │USER     │ │TASK    │ │
│  │.md      │ │PROFILE  │ │QUEUE   │ │
│  │(성격/규칙)│ │(선호/패턴)│ │(할 일)  │ │
│  └─────────┘ └─────────┘ └────────┘ │
│         [Core Memory ~2K tokens]     │
└──────────────┬──────────────────────┘
               │
┌──────────────▼──────────────────────┐
│      Working Context (대화 버퍼)      │
│  최근 N턴 대화 + 현재 작업 컨텍스트     │
│         [~4K-8K tokens]              │
└──────────────┬──────────────────────┘
               │
┌──────────────▼──────────────────────┐
│     External Memory (필요시 검색)      │
│  ┌──────────┐  ┌───────────────┐    │
│  │SQLite    │  │ObjectBox/     │    │
│  │(대화 이력) │  │sqlite-vec     │    │
│  │(에피소딕)  │  │(시맨틱 검색)   │    │
│  └──────────┘  └───────────────┘    │
│  EmbeddingGemma (308M) 로컬 임베딩   │
└─────────────────────────────────────┘
```

### 하트비트 루프
```
매 3분:
1. Core Memory 로드 (IDENTITY + USER_PROFILE + TASK_QUEUE)
2. 센서/알림 체크 (결정론적, LLM 불필요)
3. 변화 감지 시에만 LLM 호출
4. LLM 응답 → 행동 실행 또는 메모리 업데이트
5. 결과 → Episodic Memory에 기록
```

### 메모리 압축 주기
- 실시간: Working Context 슬라이딩 윈도우
- 매 세션 종료: 대화 요약 → SQLite 저장
- 매일 1회: Episodic Memory 요약/정리
- 매주 1회: 반영 루프 (패턴 학습 → Semantic Memory)

---

*출처: Letta/MemGPT 공식 블로그, arXiv 서베이 다수, Google EmbeddingGemma, ObjectBox 문서, OpenClaw 분석, LangChain Context Engineering 블로그 등*
