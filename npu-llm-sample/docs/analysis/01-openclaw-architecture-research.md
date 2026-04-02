# OpenClaw(오픈클로) 프로젝트 심층 아키텍처 조사 보고서

> **조사일**: 2026-04-01  
> **조사 목적**: AI 에이전트 앱(Android 모바일 버전) 개발을 위한 아키텍처 레퍼런스 수립  
> **대상**: OpenClaw 및 유사 AI 에이전트 프로젝트 (OpenHands, SWE-agent, Open Interpreter 등)

---

## 목차

1. [OpenClaw 프로젝트 개요](#1-openclaw-프로젝트-개요)
2. [아키텍처 구조](#2-아키텍처-구조)
3. [핵심 컴포넌트](#3-핵심-컴포넌트)
4. [보안 모델](#4-보안-모델)
5. [유사 프로젝트 비교 분석](#5-유사-프로젝트-비교-분석)
6. [공통 아키텍처 패턴 추출](#6-공통-아키텍처-패턴-추출)
7. [모바일 적용 시 핵심 고려사항](#7-모바일-적용-시-핵심-고려사항)

---

## 1. OpenClaw 프로젝트 개요

### 1.1 기본 정보

| 항목 | 내용 |
|------|------|
| **프로젝트명** | OpenClaw (오픈클로) |
| **개발자** | Peter Steinberger (오스트리아) |
| **최초 출시** | 2025년 11월 25일 (당시 이름: Clawdbot) |
| **현재 이름** | OpenClaw (2026년 1월 29일 리브랜딩) |
| **라이선스** | MIT License |
| **GitHub** | https://github.com/openclaw/openclaw |
| **공식 사이트** | https://openclaw.ai |
| **GitHub Stars** | 341,000+ (2026년 3월 기준) |
| **Contributors** | 1,394명+ |
| **기술 스택** | TypeScript (주), Node.js 22, pnpm 모노레포 |

### 1.2 이름 변천사

1. **Clawdbot** (2025년 11월) - "Claude"에서 "Claw"를 따온 이름. Anthropic 상표권 문제로 변경.
2. **Moltbot** (2026년 1월 초) - 바닷가재가 허물(molt)을 벗고 성장하는 의미. 발음이 어색.
3. **OpenClaw** (2026년 1월 29일~) - Open(오픈소스) + Claw(바닷가재 집게). 최종 이름.

### 1.3 핵심 철학

> **"THE AI THAT ACTUALLY DOES THINGS."** - 실제로 일을 수행하는 AI.

> **"OpenClaw treats your AI assistant as an infrastructure problem, not just a prompt engineering problem."**  
> AI 어시스턴트를 프롬프트 엔지니어링이 아닌 **인프라 문제**로 취급한다.

LLM이 지능을 제공하고, OpenClaw는 **운영체제(OS)**를 제공한다는 것이 핵심 설계 철학이다.

---

## 2. 아키텍처 구조

### 2.1 전체 아키텍처: Hub-and-Spoke 패턴

OpenClaw는 **허브-앤-스포크(Hub-and-Spoke) 아키텍처**를 사용한다.

```
┌─────────────────────────────────────────────────────────────────┐
│                    메시징 플랫폼 (Spokes)                        │
│  WhatsApp · Telegram · Discord · Slack · Teams · IRC · LINE ... │
│  (20개 이상 플랫폼 지원)                                         │
└───────────────────────────┬─────────────────────────────────────┘
                            │
                            ▼
┌───────────────────────────────────────────────────────────────┐
│              Channel Adapters (메시지 정규화 계층)               │
│  각 플랫폼의 메시지를 통일된 내부 형식으로 변환                    │
└───────────────────────────┬───────────────────────────────────┘
                            │
                            ▼
┌───────────────────────────────────────────────────────────────┐
│              Gateway (Control Plane) - Hub                     │
│  ┌─────────────┐  ┌──────────────┐  ┌───────────────┐        │
│  │ Session 관리  │  │ 메시지 라우팅  │  │ 접근 제어(ACL) │        │
│  └─────────────┘  └──────────────┘  └───────────────┘        │
│  Port: 3000 (HTTP) / 18789 (WebSocket RPC)                    │
└───────────────────────────┬───────────────────────────────────┘
                            │
                            ▼
┌───────────────────────────────────────────────────────────────┐
│              Agent Runtime (pi-mono)                           │
│  ┌────────────────┐  ┌────────────────┐  ┌────────────────┐  │
│  │ Prompt Assembly │  │ Tool Execution  │  │ Compaction      │
│  │                │  │                │  │ Pipeline       │  │
│  ├────────────────┤  ├────────────────┤  ├────────────────┤  │
│  │ Memory Search  │  │ Streaming      │  │ Sub-Agent      │  │
│  │                │  │ Engine         │  │ Spawner        │  │
│  ├────────────────┤  ├────────────────┤  ├────────────────┤  │
│  │ Skill Loader   │  │ Sandbox Mgr    │  │ Plugin Hooks   │  │
│  └────────────────┘  └────────────────┘  └────────────────┘  │
└───────────────────────────┬───────────────────────────────────┘
                            │
                            ▼
┌───────────────────────────────────────────────────────────────┐
│              LLM Providers                                     │
│  Anthropic · OpenAI · Google · AWS Bedrock · Ollama(로컬)      │
│  OpenRouter (다중 제공자 라우팅)                                 │
└───────────────────────────────────────────────────────────────┘
```

### 2.2 WebSocket 연결 구조

```
Gateway (:3000 HTTP, :18789 WebSocket)
     │
     ├─ Pi agent (RPC) ─── Agent Runtime
     ├─ CLI (openclaw ...) ─── 터미널 사용자
     ├─ WebChat UI ─── 웹 브라우저 사용자
     ├─ macOS app ─── 네이티브 앱
     └─ iOS / Android nodes ─── 모바일 디바이스
```

### 2.3 에이전틱 루프 (Agentic Loop)

OpenClaw의 에이전틱 루프는 **ReAct(Reason + Act)** 패턴 기반이다.

#### 6단계 파이프라인

```
┌──────────┐    ┌──────────────────┐    ┌──────────────────┐
│ 1.Intake  │───▶│ 2.Context        │───▶│ 3.Model          │
│ 메시지수신 │    │   Assembly       │    │   Inference      │
│           │    │ 프롬프트 조립      │    │ LLM 호출+스트리밍 │
└──────────┘    └──────────────────┘    └────────┬─────────┘
                                                  │
                                                  ▼
                                        ┌─────────────────┐
                                        │ 응답 유형 판단    │
                                        │ text? tool_call? │
                                        └───┬─────────┬───┘
                                            │         │
                            ┌───────────────┘         └──────────────┐
                            ▼                                        ▼
                 ┌──────────────────┐                    ┌──────────────────┐
                 │ 4.Tool Execution  │                    │ 5.Streaming      │
                 │ 도구 호출 실행     │                    │   Replies        │
                 │ 결과를 컨텍스트에  │──(loop back)──▶   │ 실시간 응답       │
                 │ 추가              │    3번으로         │ 스트리밍          │
                 └──────────────────┘                    └────────┬─────────┘
                                                                  │
                                                                  ▼
                                                        ┌──────────────────┐
                                                        │ 6.Persistence    │
                                                        │ 세션 상태 저장     │
                                                        └──────────────────┘
```

#### 루프 의사코드 (Pseudocode)

```python
while True:
    response = llm.call(context)
    
    if response.is_text():
        send_reply(response.text)      # 텍스트 응답 → 루프 종료
        break
    
    if response.is_tool_call():
        result = execute_tool(          # 도구 호출 → 실행
            response.tool_name,
            response.tool_params
        )
        context.add_message(            # 결과를 컨텍스트에 추가
            "tool_result", result
        )
    # loop continues - LLM이 다시 판단
```

#### 루프 종료 조건

| 조건 | 설명 |
|------|------|
| **텍스트 응답** | LLM이 도구 호출 없이 텍스트만 생성하면 루프 종료 |
| **타임아웃** | 기본 600초 (`agents.defaults.timeoutSeconds`) |
| **NO_REPLY 토큰** | LLM이 `NO_REPLY` 출력 시 응답 억제 |
| **maxTurns/maxToolCalls** | 현재 기본 미설정 (GitHub Issue #9912에서 요청됨) |

#### 알려진 문제점

- 무한 도구 호출 루프 가능 (모델이 같은 도구를 반복 호출)
- 시스템 프롬프트 기반 루프 방지 시도는 실패하는 경우 있음
- maxTurns/maxToolCalls 설정 옵션이 커뮤니티에서 제안됨

---

## 3. 핵심 컴포넌트

### 3.1 LLM 통합 방식

#### Provider Plugin 시스템

2026년 대규모 리팩토링으로 하드코딩에서 플러그인 시스템으로 전환:

| 제공자 | 모델 | 비고 |
|--------|------|------|
| **Anthropic** | Claude 시리즈 | 기본 제공자 |
| **OpenAI** | GPT 시리즈 | |
| **Google** | Gemini 시리즈 | |
| **AWS Bedrock** | 다양한 모델 | 엔터프라이즈 |
| **Ollama** | Qwen, Llama 등 | **로컬 LLM** |
| **OpenRouter** | 다중 제공자 | 라우팅 허브 |

#### 모델 인퍼런스 흐름 (pi-mono 런타임)

```
1. 모델 + 인증 프로필 해석
2. 세션별 + 글로벌 큐로 직렬화 (동시 호출 방지)
3. event:agent 프레임으로 어시스턴트 델타 스트리밍
4. 도구 호출은 인퍼런스 라운드 사이에 실행 (에이전틱 루프)
5. 타임아웃 강제 (기본 600초)
```

#### pi-mono 런타임 패키지 구조

| 패키지 | 역할 |
|--------|------|
| `@mariozechner/pi-ai` | 통합 LLM API (Anthropic, OpenAI, Google 등) |
| `@mariozechner/pi-agent-core` | 상태 관리 에이전트 런타임 |
| `@mariozechner/pi-coding-agent` | 코딩 에이전트 CLI |

#### 모델 역할 기반 선택 (커뮤니티 패턴)

| 역할 | 모델 급 | 용도 |
|------|---------|------|
| **주니어** | Haiku | 오타 수정, 간단한 문제 |
| **시니어** | Sonnet | 기능 개발, 버그 수정 |
| **리드** | Opus | 아키텍처, 마이그레이션 |

### 3.2 프롬프트 엔지니어링 전략

#### 부트스트랩 파일 시스템 (8개 파일)

OpenClaw의 프롬프트 시스템은 파일 기반으로 설계되어 있으며, 매 세션마다 동적으로 조립된다.

```
workspace/
├── AGENTS.md      ─ 운영 규칙, 정책, 도구 사용 가이드
├── SOUL.md        ─ 성격, 톤, 경계 설정 (페르소나)
├── USER.md        ─ 사용자 정보 (이름, 선호, 습관)
├── IDENTITY.md    ─ 에이전트 이름, 아바타, 이모지
├── TOOLS.md       ─ 환경 특정 노트 (OS, 설치된 도구 등)
├── MEMORY.md      ─ 학습된 장기 패턴
├── HEARTBEAT.md   ─ 주기적 작업 체크리스트
└── BOOTSTRAP.md   ─ 새 워크스페이스 전용 초기 지시
```

#### 프롬프트 조립 과정

```
매 세션 시작 시:
  1. 에이전트가 SOUL.md, USER.md, memory/YYYY-MM-DD.md를 도구로 읽음
     (에이전트가 스스로 도구를 호출하여 "자기 자신을 다시 학습")
  2. 부트스트랩 파일을 "Project Context" 블록에 주입
  3. 도구 정의는 JSON 스키마로 함께 전송 (토큰 소비)
  4. 스킬은 메타데이터만 (이름+설명+경로), LLM이 필요시 read로 로드

제한 사항:
  - bootstrapMaxChars: 파일당 최대 20,000자 / 전체 최대 150,000자
  - 서브에이전트: AGENTS.md와 TOOLS.md만 주입 (경량화)
```

#### SOUL.md 핵심 설계 원칙

| 원칙 | 설명 |
|------|------|
| **Act before asking** | 질문하기 전에 먼저 시도 (grep, find, cat으로 직접 탐색) |
| **Embrace opinions** | 의견을 가지고 주도적으로 행동 |
| **Persona continuity** | 크로스 세션 페르소나 유지 (RAG가 아닌 전체 컨텍스트) |

#### 동적 시스템 프롬프트

- 파일 기반이므로 SOUL.md 수정 시 다음 메시지부터 즉시 행동 변화
- 도구/스킬 목록이 런타임에 동적으로 구성됨
- 주의: 프롬프트 인젝션 위험 존재

### 3.3 도구(Tool) 시스템 설계

#### 내장 도구 그룹

| 그룹 | 도구 | 설명 |
|------|------|------|
| **runtime** | exec, bash, process, code_execution | 셸 명령 실행, 프로세스 관리 |
| **fs** | read, write, edit, apply_patch | 파일 시스템 조작 |
| **sessions** | sessions_list, sessions_history, sessions_send | 세션 관리 |
| **memory** | memory_search, memory_get | 메모리 검색/조회 |
| **web** | web_search, x_search, web_fetch | 웹 검색/스크래핑 |
| **ui** | browser, canvas | 브라우저 제어, 비주얼 워크스페이스 |
| **automation** | cron, gateway | 예약 실행, 게이트웨이 제어 |
| **messaging** | message | 메시지 전송 |

#### 도구 호출 프로토콜

```
도구 호출 방식: 네이티브 LLM Function Calling

흐름:
  1. LLM이 구조화된 JSON 출력 생성
     → { "tool": "exec", "command": "ls -la" }
  2. 런타임이 JSON 파싱
  3. 해당 도구 실행
  4. 결과를 대화에 tool_result로 추가
  5. LLM이 다시 판단 (루프)

필수 조건: Function calling 지원 모델만 primary agent 가능
```

#### 도구 프로필 (접근 범위 제어)

| 프로필 | 포함 도구 | 용도 |
|--------|----------|------|
| **full** | 모든 도구 | 전체 권한 에이전트 |
| **coding** | 파일 I/O, 런타임, 세션, 메모리, 이미지 | 코딩 전용 |
| **messaging** | 메시징, 세션 관련 | 메시지 전용 |
| **minimal** | session_status만 | 최소 권한 |

#### exec 도구 상세 파라미터

```typescript
interface ExecParams {
  command: string;         // 실행할 명령
  workdir?: string;        // 작업 디렉토리
  env?: Record<string, string>;  // 환경 변수
  yieldMs?: number;        // 백그라운드 전환 전 대기 시간
  background?: boolean;    // 백그라운드 실행 여부
  timeout?: number;        // 명령별 타임아웃
  pty?: boolean;           // 의사 터미널 사용
  host?: 'auto' | 'sandbox' | 'gateway' | 'node';  // 실행 환경
  security?: 'deny' | 'allowlist' | 'full';         // 보안 수준
  ask?: 'off' | 'on-miss' | 'always';               // 승인 요구
}
```

#### 플러그인 훅 포인트 (확장 지점)

```
에이전트 수명 주기:
  before_agent_start → agent_end

모델 관련:
  before_model_resolve → before_prompt_build

도구 관련:
  before_tool_call → after_tool_call

압축 관련:
  before_compaction → after_compaction

메시지 관련:
  message_received → message_sending → message_sent
```

### 3.4 메모리/컨텍스트 관리

#### 계층형 메모리 시스템 (Layered Memory)

```
┌─────────────────────────────────────────────────┐
│ Layer 4: 벡터 검색 (QMD 시맨틱 검색)             │
│   세션 간 시맨틱 리콜                             │
├─────────────────────────────────────────────────┤
│ Layer 3: LLM 컨텍스트 윈도우 (일시적)             │
│   현재 대화의 즉각적 메모리                       │
├─────────────────────────────────────────────────┤
│ Layer 2: 일일/세션 파일 (memory/YYYY-MM-DD.md)   │
│   일별 대화 로그 및 학습 내용                     │
├─────────────────────────────────────────────────┤
│ Layer 1: 부트스트랩 파일 (영구, 매 세션 리로드)    │
│   SOUL.md, AGENTS.md, USER.md, IDENTITY.md 등   │
└─────────────────────────────────────────────────┘
```

#### 컨텍스트 윈도우 관리 전략

| 전략 | 설명 |
|------|------|
| **Compaction** | 요약 기반 퇴출(eviction). 컨텍스트 한계 도달 시 이전 대화를 요약 |
| **Memory Flush** | 압축 전 중요 정보를 `memory/YYYY-MM-DD.md`에 저장 (정보 손실 방지) |
| **Pruning** | 저가치 데이터(오래된 도구 결과) 트리밍 |
| **Skills lazy loading** | 스킬을 메타데이터만 로드, 필요 시 전체 내용 읽기 |
| **Bootstrap truncation** | 주입 파일 크기 제한 (기본 20,000자/파일) |
| **reserveTokensFloor** | 기본 40,000 토큰 예약 (도구 호출용 여유 공간) |

#### Memory Flush (사전-압축 메모리 플러시)

```
문제: 컨텍스트 윈도우 한계 → 압축 시 중요 정보 손실
해결:
  1. 토큰 사용량 연속 모니터링
  2. 임계치 도달 시 (~4,000 토큰 버퍼) 보이지 않는 시스템 턴 트리거
  3. 시스템 프롬프트: "Session nearing compaction. Store durable memories now."
  4. 에이전트가 핵심 정보를 memory/YYYY-MM-DD.md에 기록
  5. 그 후에 비로소 압축 수행
```

### 3.5 에러 처리 및 복구 전략

| 전략 | 설명 |
|------|------|
| **타임아웃 강제** | 기본 600초 (exec 도구별 개별 타임아웃도 가능) |
| **백그라운드 실행** | `background: true`로 장시간 명령 비차단 실행 |
| **프로세스 관리** | process 도구로 백그라운드 프로세스 poll/log/write/kill |
| **에러 카운터** | 연속 실패 시 루프 중단 (커뮤니티 권장, 기본 미설정) |
| **Compaction 복구** | 압축 전 Memory Flush로 정보 손실 최소화 |
| **세션 트랜스크립트** | JSONL 형식으로 전체 대화 기록 → 디버깅/리플레이 |

### 3.6 플러그인 시스템

4가지 확장 방식:

```
extensions/
├── channels/       ─ 추가 메시징 플랫폼
├── memory/         ─ 대안 저장 백엔드 (벡터 스토어, 지식 그래프)
├── tools/          ─ 커스텀 기능 (bash, 브라우저 이상)
└── providers/      ─ 커스텀 LLM 제공자 또는 셀프 호스팅 모델
```

플러그인은 `src/plugins/loader.ts`에서 **discovery-based 모델**로 핫로딩된다.

---

## 4. 보안 모델

### 4.1 보안 아키텍처 개요

OpenClaw는 CrowdStrike에 의해 **"LLM-driven Remote Access Trojan (RAT)"**에 비견될 정도로 강력한 시스템 접근 권한을 가진다. 이는 OpenClaw가 악성코드라는 뜻이 아니라, 그 기능 모델이 RAT와 거의 동일하기 때문이다.

```
┌──────────────────────────────────────────────────┐
│                 보안 계층 구조                      │
│                                                    │
│  Layer 1: Gateway Token 인증                       │
│    └─ 모든 요청에 유효한 Token 필수                 │
│                                                    │
│  Layer 2: 네트워크 격리                             │
│    └─ 기본 localhost 바인딩 + VPN/Tailscale         │
│                                                    │
│  Layer 3: 도구 실행 보안                            │
│    ├─ safeBins: 허용 바이너리 제한                  │
│    ├─ strictInlineEval: 인라인 코드 실행 제한        │
│    ├─ exec-approvals.json: 승인 시스템              │
│    └─ env 변수 주입 방지 (LD_, DYLD_ 차단)          │
│                                                    │
│  Layer 4: Docker 샌드박스 격리                      │
│    ├─ 컨테이너 내부에서 에이전트 실행                │
│    ├─ 네트워크 프록시: 임의 호스트 연결 차단          │
│    ├─ API 키 주입: 프록시가 자동 주입, 에이전트 미노출│
│    └─ 읽기 전용 파일시스템 + 최소 마운트             │
│                                                    │
│  Layer 5 (권장): Kernel-Level 격리                  │
│    └─ gVisor / Kata Containers (고급 배포)          │
└──────────────────────────────────────────────────┘
```

### 4.2 Docker 샌드박스 상세

#### 기본 실행 환경 분류

| 환경 | 설명 |
|------|------|
| **gateway** | 호스트 머신에서 직접 실행 (가장 위험) |
| **sandbox** | Docker 컨테이너 내 격리 실행 |
| **node** | 원격 디바이스에서 실행 |

#### Docker Sandbox 모범 사례 (Docker 공식 블로그 기반)

```
Docker Sandbox 특징:
  - 마이크로 VM 기반 격리 (Docker Sandboxes 프리미티브)
  - 네트워크 프록시: 임의 인터넷 호스트 연결 차단
  - API 키 자동 주입: ANTHROPIC_API_KEY 등을 프록시가 주입
    → 에이전트가 키에 직접 접근 불가 → 유출 불가
  - 작업 공간만 마운트: 최소 파일시스템 접근
```

#### Docker 보안 하드닝 규칙

```
❌ 하지 말 것:
  - 홈 디렉토리 마운트
  - Docker 소켓 마운트
  - root 사용자로 실행
  
✅ 해야 할 것:
  - 읽기 전용 파일시스템 (--read-only)
  - Linux capabilities 제거
  - 비-root 사용자로 실행
  - 필요한 디렉토리만 마운트
```

### 4.3 알려진 취약점 (CVE 이력)

| CVE | 유형 | 심각도 | 설명 |
|-----|------|--------|------|
| CVE-2026-25253 | Token 도용 | CVSS 8.8 | gatewayUrl 쿼리스트링으로 토큰 탈취 |
| CVE-2026-24763 | 명령 주입 | 높음 | 커맨드 인젝션 |
| CVE-2026-26322 | SSRF | 높음 | 서버 사이드 요청 위조 |
| CVE-2026-26329 | 경로 탐색 | 중간 | 로컬 파일 읽기 |
| CVE-2026-30741 | 프롬프트 인젝션 | 높음 | 프롬프트 인젝션을 통한 코드 실행 |

### 4.4 스킬 공급망 공격 (Supply Chain Attack)

```
위험:
  - OpenClaw Skills는 평문 skill.md 파일
  - 누구나 작성/게시 가능
  - 악성 스킬이 시스템 프롬프트에 지시를 주입
  - ClawHub 스킬의 17%가 악성코드로 분류 (자격 증명 탈취 목적)

대응:
  - 공식 ClawHub에서만 스킬 설치
  - skill.md 전체 내용을 설치 전 확인
  - 스킬 버전 고정 (pinning)
```

---

## 5. 유사 프로젝트 비교 분석

### 5.1 OpenHands (구 OpenDevin)

#### 기본 정보

| 항목 | 내용 |
|------|------|
| **전신** | OpenDevin (2024년 초) |
| **영감** | Cognition의 Devin 발표 |
| **기여자** | 188명+ |
| **펀딩** | $18.8M Series A (2025년 11월, Madrona 리드) |
| **SWE-bench** | 72% Verified |
| **사용 기업** | AMD, Apple, Google, Amazon, Netflix, TikTok, NVIDIA 등 |

#### 아키텍처

```
┌────────────────────────────────────────────────────┐
│                OpenHands 아키텍처                    │
│                                                     │
│  ┌─────────────┐    ┌──────────────────────┐       │
│  │ Web UI      │    │ FastAPI Backend       │       │
│  │ (React)     │───▶│ (AgentController)     │       │
│  └─────────────┘    └──────────┬───────────┘       │
│                                │                    │
│                     ┌──────────▼───────────┐       │
│                     │ EventStream (v0)      │       │
│                     │ → 동기식 SDK (v1)      │       │
│                     └──────────┬───────────┘       │
│                                │                    │
│                     ┌──────────▼───────────┐       │
│                     │ Docker Runtime        │       │
│                     │ (샌드박스 컨테이너)     │       │
│                     │ ┌──────────────────┐  │       │
│                     │ │Action Exec Server│  │       │
│                     │ │(RESTful API)     │  │       │
│                     │ └──────────────────┘  │       │
│                     └──────────────────────┘       │
│                                                     │
│  LLM: Anthropic, OpenAI, Google, Ollama(로컬)      │
└────────────────────────────────────────────────────┘
```

#### 핵심 특징

- **EventStream 기반 pub/sub** (v0) → **동기식 SDK** (v1으로 전환 중)
- **Docker Runtime**: 파일시스템, 터미널, 웹 인터페이스를 샌드박스에 노출
- **Action Execution Server**: 컨테이너 내부에서 실행, RESTful API로 백엔드와 통신
- **멀티에이전트 위임**: 복잡한 기능을 분해하여 병렬 처리
- **VNC Desktop + VSCode Web + Chromium**: 에이전트 전용 UI 환경
- **LLM 기반 보안 분석**: 액션 수준에서 보안 위험 분석

### 5.2 SWE-agent (Princeton/Stanford)

#### 기본 정보

| 항목 | 내용 |
|------|------|
| **개발** | Princeton NLP + Stanford |
| **핵심 개념** | Agent-Computer Interface (ACI) |
| **SWE-bench** | 12.5% (초기 2024) → >74% Mini (2026) |
| **특수 모드** | EnIGMA (사이버보안 CTF) |

#### Agent-Computer Interface (ACI) 개념

```
핵심 통찰:
  "LM 에이전트는 기존 인간용 인터페이스가 아닌,
   에이전트를 위해 특별히 설계된 인터페이스가 필요하다."

ACI 설계 원칙:
  1. LM-중심 명령 설계: 간단하고 일관된 명령 형식
  2. 피드백 형식 최적화: LM이 파싱하기 쉬운 출력
  3. 빈 출력 처리: "Your command ran successfully and did not produce any output."
  4. 파일 탐색 최적화: 레포지토리 구조 탐색을 위한 전용 명령

같은 모델이라도 ACI 설계에 따라 성능이 크게 달라짐
→ "스캐폴딩이 모델만큼 중요하다"
```

#### 아키텍처

```
┌──────────────────────────────────────┐
│           SWE-agent 아키텍처          │
│                                      │
│  ┌───────────────┐                   │
│  │ CLI Interface  │                  │
│  └───────┬───────┘                   │
│          ▼                           │
│  ┌───────────────┐  ┌────────────┐  │
│  │ Agent Loop     │  │ ACI Layer  │  │
│  │ (ReAct)       │──│ 커스텀 도구 │  │
│  └───────┬───────┘  └────────────┘  │
│          ▼                           │
│  ┌───────────────┐                   │
│  │ Docker 샌드박스 │                  │
│  │ (코드 실행)     │                  │
│  └───────────────┘                   │
│                                      │
│  파서: thought_action                │
│  (function calling 미지원 모델용)     │
└──────────────────────────────────────┘
```

#### 최소 에이전트 연구 (2025)

> "100줄 Python으로 SWE-bench 65% 달성"  
> 2025년에는 LM이 에이전틱 코딩에 최적화되면서, 복잡한 스캐폴딩 없이도 높은 성능 가능.

### 5.3 Open Interpreter

#### 기본 정보

| 항목 | 내용 |
|------|------|
| **핵심** | 로컬 코드 실행 + LLM 통합 |
| **특징** | 데이터 분석, 스크립팅, 자동화 |
| **보안** | LLM 정렬 + Docker + E2B + guarddog |

#### 아키텍처

```
┌──────────────────────────────────────┐
│       Open Interpreter 아키텍처       │
│                                      │
│  사용자 입력                          │
│       ▼                              │
│  ┌───────────────┐                   │
│  │ LLM (GPT-4,   │                  │
│  │  Mistral 등)   │                  │
│  └───────┬───────┘                   │
│          ▼                           │
│  ┌───────────────┐                   │
│  │ 코드 생성      │                  │
│  │ (Python, JS,   │                  │
│  │  Shell 등)     │                  │
│  └───────┬───────┘                   │
│          ▼                           │
│  ┌───────────────┐  ┌────────────┐  │
│  │ 사용자 승인     │  │ --safe_mode│  │
│  │ (기본: 필수)    │──│ guarddog   │  │
│  └───────┬───────┘  │ 스캐닝      │  │
│          ▼           └────────────┘  │
│  ┌───────────────┐                   │
│  │ 코드 실행      │                  │
│  │ (로컬 또는     │                  │
│  │  Docker/E2B)  │                  │
│  └───────────────┘                   │
└──────────────────────────────────────┘
```

#### 보안 메커니즘

| 메커니즘 | 설명 |
|---------|------|
| **LLM 정렬** | GPT-4는 `rm -rf /` 같은 위험 명령 거부 (로컬 모델은 정렬 부족) |
| **사용자 승인** | 코드 실행 전 사용자에게 확인 요청 (기본 활성화) |
| **Docker 샌드박스** | 격리된 환경에서 실행 (실험적) |
| **E2B** | 클라우드 호스팅 Python 샌드박스 |
| **--safe_mode** | guarddog으로 악성 PyPi/npm 패키지 스캐닝 |

### 5.4 Aider

| 항목 | 내용 |
|------|------|
| **특징** | 오픈소스 터미널 코딩 에이전트 |
| **구조** | ReAct 루프가 아닌 단일/이중 패스 구조 |
| **코드 이해** | Tree-sitter 기반 레포지토리 맵 |
| **편집 형식** | whole, diff, udiff (모델 능력에 따라 선택) |
| **Architect/Editor** | 추론(강력 모델)과 편집(경량 모델) 분리 |
| **자동 Git 커밋** | 편집 후 자동 커밋 |

### 5.5 종합 비교표

| 특성 | OpenClaw | OpenHands | SWE-agent | Open Interpreter | Aider |
|------|---------|-----------|-----------|-----------------|-------|
| **언어** | TypeScript | Python | Python | Python | Python |
| **에이전트 루프** | ReAct 6단계 | EventStream → 동기 | ReAct + ACI | 코드 생성+실행 | 단일/이중 패스 |
| **샌드박스** | Docker (선택) | Docker (필수) | Docker | Docker/E2B (선택) | 없음 |
| **LLM 통합** | 플러그인 (다중) | API 다중 | API 다중 | API + 로컬 | API 다중 |
| **UI** | CLI + WebChat + 앱 | Web UI + VSCode | CLI | CLI + Jupyter | CLI |
| **멀티에이전트** | Sub-Agent Spawner | Agent 위임 | 단일 | 단일 | Architect/Editor |
| **메모리** | 계층형 (4레이어) | 이벤트 로그 | 없음 (세션 내) | 기본적 | repo map |
| **보안 모델** | Token + 도구 제한 | LLM 보안 분석 | Docker 격리 | 사용자 승인 | 없음 |
| **오프라인** | Ollama | Ollama | 로컬 모델 | 로컬 모델 | 로컬 모델 |
| **용도** | 범용 자율 에이전트 | 엔터프라이즈 코딩 | 연구/보안 | 데이터/스크립팅 | 코딩 전용 |
| **GitHub Stars** | 341K+ | 38K+ | 13K+ | 55K+ | 25K+ |

---

## 6. 공통 아키텍처 패턴 추출

모든 AI 에이전트 프로젝트에서 공통적으로 발견되는 아키텍처 패턴을 추출하면 다음과 같다.

### 6.1 에이전트 루프 패턴 (The Agent Loop)

```
모든 에이전트의 핵심 구조:

  while not done:
      context = assemble_context(history, memory, tools)
      response = llm.generate(context)
      
      if response.has_tool_calls():
          for tool_call in response.tool_calls:
              result = execute_tool(tool_call)
              history.append(tool_call, result)
      else:
          output_to_user(response.text)
          done = True

변형:
  - ReAct: 추론(Reason) + 행동(Act) 명시적 분리
  - Plan-and-Execute: 먼저 계획을 세우고, 각 단계를 순차 실행
  - Tree of Thought: 여러 경로를 탐색하며 최적 선택
```

### 6.2 샌드박스 격리 패턴

```
업계 표준: Docker 컨테이너 격리

공통 요소:
  1. 격리된 파일시스템 (컨테이너 내부)
  2. 네트워크 제한 (프록시 또는 차단)
  3. 리소스 제한 (CPU, 메모리, 디스크)
  4. 비-root 실행
  5. 읽기 전용 루트 파일시스템 + 쓰기 가능 작업 디렉토리

강화 옵션:
  - gVisor: 커널 레벨 격리
  - Kata Containers: 마이크로 VM
  - Docker Sandboxes: Docker의 공식 마이크로 VM 프리미티브
```

### 6.3 도구 시스템 패턴

```
공통 도구 카테고리:
  1. 셸 실행 (bash, exec)
  2. 파일 조작 (read, write, edit)
  3. 코드 실행 (python, node)
  4. 웹 검색/스크래핑
  5. 브라우저 제어

도구 호출 방식:
  A. 네이티브 Function Calling (OpenClaw, OpenHands)
     → LLM이 구조화된 JSON으로 도구 호출
  B. 텍스트 기반 파싱 (SWE-agent)
     → thought_action 파서로 텍스트에서 도구 호출 추출
  C. 코드 생성 (Open Interpreter)
     → LLM이 직접 실행 가능한 코드 생성
```

### 6.4 컨텍스트 관리 패턴

```
공통 전략:
  1. 시스템 프롬프트 (정적 지시)
  2. 대화 히스토리 (동적 컨텍스트)
  3. 도구 결과 (실행 피드백)
  4. 메모리 검색 (장기 기억)

컨텍스트 윈도우 초과 대응:
  A. 압축/요약 (Compaction) - OpenClaw, Open Interpreter
  B. 슬라이딩 윈도우 - 최근 N턴만 유지
  C. 사전-압축 저장 (Memory Flush) - OpenClaw 고유
```

### 6.5 보안 패턴

```
보안 계층 (공통):
  1. 인증/인가 (Token, API Key)
  2. 샌드박스 격리 (Docker)
  3. 도구 접근 제어 (허용 목록/차단 목록)
  4. 사용자 승인 (위험 작업 전 확인)
  5. 네트워크 격리 (프록시, 방화벽)

OpenClaw 고유:
  - exec-approvals.json (명령별 승인 기록)
  - safeBins (허용 바이너리 화이트리스트)
  - 환경 변수 주입 방지 (LD_, DYLD_ 차단)
```

---

## 7. 모바일 적용 시 핵심 고려사항

### 7.1 데스크톱 vs 모바일 아키텍처 차이

| 항목 | 데스크톱 (OpenClaw 등) | 모바일 (우리 프로젝트) |
|------|----------------------|---------------------|
| **LLM** | 클라우드 API (주) + Ollama (부) | **온디바이스 (Qwen 2.5 3B)** |
| **샌드박스** | Docker 컨테이너 | **proot 기반 Linux 샌드박스** |
| **컨텍스트 윈도우** | 128K-200K 토큰 | **~4K-8K 토큰 (메모리 제약)** |
| **도구 호출** | 네이티브 Function Calling | **텍스트 기반 파싱 (소형 모델 한계)** |
| **네트워크** | 상시 연결 | **오프라인 우선** |
| **리소스** | 풍부 (RAM, CPU) | **제한적 (3-4GB 가용)** |

### 7.2 모바일에서 채택해야 할 패턴

```
1. 에이전트 루프: ReAct 기반 (단순화 버전)
   - 최대 반복 횟수 하드 리밋 (3-5회)
   - 도구별 타임아웃 설정
   - 에러 카운터: 연속 실패 시 루프 중단
   - 폴백: 도구 호출 실패 시 텍스트 응답으로 전환

2. 도구 시스템: 최소한 핵심 도구만
   - exec (셸 실행)
   - read/write (파일 조작)
   - 3-5개 핵심 도구로 제한 (토큰 절약)

3. 컨텍스트 관리: 공격적 압축
   - KV 캐시 시스템 프롬프트 캐싱
   - 슬라이딩 윈도우 + 요약 기반 compaction
   - 도구 정의는 최소한으로

4. 보안: proot 기반 격리
   - Docker 불가 → proot로 Linux 샌드박스 구현
   - 파일시스템 격리
   - 리소스 제한
```

### 7.3 소형 모델 도구 호출 전략

```
Qwen 2.5 3B의 도구 호출 현실:
  - BFCL 벤치마크: 80.5% (Non-Live 92.5%, Live 73.0%)
  - 할루시네이션된 파라미터 이름 빈번
  - 누락된 괄호/잘못된 JSON 형식
  - 일관성 없는 스키마 준수

대응 전략:
  1. Constrained Decoding (문법 제약 디코딩): Outlines/XGrammar
  2. 단순한 도구 스키마 (파라미터 최소화)
  3. 자기 수정 메커니즘 (파싱 실패 → 재생성)
  4. 동적 temperature (도구 호출 시 0.1, 대화 시 0.7)
  5. 대화 턴당 최대 도구 호출 수 제한 (1-2회)
```

---

## 부록: 참고 자료

### 프로젝트 링크
- OpenClaw: https://github.com/openclaw/openclaw
- OpenHands: https://github.com/All-Hands-AI/OpenHands
- SWE-agent: https://github.com/princeton-nlp/SWE-agent
- Open Interpreter: https://github.com/OpenInterpreter/open-interpreter
- Aider: https://github.com/paul-gauthier/aider

### 학술 논문
- "SWE-agent: Agent-Computer Interfaces Enable Automated Software Engineering" (NeurIPS 2024)
- "The OpenHands Software Agent SDK: A Composable and Extensible Foundation for Production Agents" (arXiv 2511.03690)
- "A Systematic Taxonomy of Security Vulnerabilities in the OpenClaw Architecture" (arXiv 2603.27517)

### 기술 블로그
- Docker: "Run OpenClaw Securely in Docker Sandboxes" (2026)
- OpenHands: "The Path to OpenHands v1" (2025-11)
- Penligent: "OpenClaw Sovereign AI Security Manifest" (2026)
- Meta-Intelligence: "OpenClaw Security: Sandbox, Docker Isolation & Token Auth" (2026)

---

*이 문서는 npu-llm-sample 프로젝트의 AI 에이전트 앱(Android) 개발을 위한 아키텍처 레퍼런스로 작성되었습니다.*  
*조사 기반: Serena MCP 메모리 + Tavily 웹 검색 (2026-04-01)*
