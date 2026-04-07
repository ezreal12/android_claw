# AIBO 2-B 도구/샌드박스 파이프라인 분석 보고서

> 작성일: 2026-04-07
> 상태: 완성
> 범위: Context 판별기 "도구 필요" 판단 이후 Yi 모델 에이전틱 루프의 전체 시나리오

---

## 목차

1. [현재 에이전틱 루프 분석](#1-현재-에이전틱-루프-분석)
2. [샌드박스 역량 전체 정리](#2-샌드박스-역량-전체-정리)
3. [2-B 시나리오 완성](#3-2-b-시나리오-완성)
4. [도구 실행 중 워치 표현 흐름 설계](#4-도구-실행-중-워치-표현-흐름-설계)
5. [도구 모드 시스템 프롬프트 설계](#5-도구-모드-시스템-프롬프트-설계)
6. [도구 실행 결과 전달 흐름](#6-도구-실행-결과--노티피케이션--워치-전달)
7. [에러 핸들링 전략](#7-에러-핸들링-전략)
8. [구현 영향 분석](#8-구현-영향-분석)

---

## 1. 현재 에이전틱 루프 분석

### 1.1 ACTION/REPORT 2단계 구조

현재 `AgenticLoop`는 2단계 GBNF 문법 전환으로 LLM 출력을 제약한다.

```
[Phase 1: ACTION] ──→ 도구 호출 또는 NO_ACTION
       │
       ▼ (도구 실행 결과를 컨텍스트에 추가)
       │
[Phase 2: REPORT] ──→ notify_user 강제 호출
```

**Phase 1 (ACTION_GRAMMAR):**
- LLM이 `<tool_call>` 형식으로 도구를 호출하거나 `NO_ACTION`을 출력
- 사용 가능 도구: `shell`, `shell_bg`, `shell_check`, `shell_kill`, `file_read`, `file_write`, `memory_read`, `memory_update`, `task_add`, `task_complete`, `watch_emotion`, `watch_gaze`, `watch_effect` (13개)
- `notify_user`는 ACTION 단계에서 제외 (직접 대화 방지)

**Phase 2 (REPORT_GRAMMAR):**
- 도구 실행 결과를 받은 후, `notify_user`만 호출 가능
- GBNF로 `notify_user` 호출을 강제하여 사용자에게 결과를 반드시 전달

**전환 조건:**
```kotlin
// AgenticLoop.kt 라인 99
val grammar = if (totalToolCalls == 0) ACTION_GRAMMAR.trim() else REPORT_GRAMMAR.trim()
```
- `totalToolCalls == 0` → ACTION 단계
- `totalToolCalls > 0` → REPORT 단계 (도구를 하나라도 실행한 후)

**핵심 문제점:**
현재 구조는 도구 1회 호출 후 바로 REPORT로 전환된다. 다단계 도구 체이닝(예: `shell` → 결과 분석 → 다시 `shell`)이 불가능하다. 이는 2-B 파이프라인에서 반드시 해결해야 할 사항이다.

### 1.2 GBNF 문법 제약 동작

```
root        ::= tool-call | no-action
tool-call   ::= "<tool_call>\n" tool-json "\n</tool_call>"
no-action   ::= "NO_ACTION"
tool-json   ::= "{\"name\": \"" action-name "\", \"arguments\": " arguments "}"
action-name ::= "shell" | "shell_bg" | ... (13개 도구)
```

- GBNF 문법은 LlmEngine에 전달되어 토큰 생성 시 강제 적용
- 모델이 문법에 맞지 않는 토큰을 생성할 수 없음
- `action-name`에 명시된 도구만 호출 가능 (하드코딩)
- JSON 값은 `string | number | "true" | "false" | "null" | object | array` 허용

### 1.3 루프 제한 파라미터

| 파라미터 | 값 | 설명 |
|---------|-----|------|
| `MAX_TURNS` | 5 | 최대 LLM 추론 횟수 |
| `MAX_TOOL_CALLS` | 10 | 최대 도구 호출 횟수 |
| `MAX_TOOL_OUTPUT_CHARS` | 2000 | 도구 출력 최대 문자 수 (초과 시 앞뒤 1000자만 보존) |
| `MAX_PROMPT_CHARS` | 6000 | 프롬프트 최대 문자 수 (~2000 토큰) |
| `timeoutMs` | 900,000 (15분) | 전체 루프 타임아웃 |

**도구별 타임아웃 (ShellTool):**

| 명령 패턴 | 타임아웃 |
|----------|---------|
| 기본 | 30초 |
| wget/curl 다운로드 | 120초 |
| apt/pip/npm 설치 | 180초 |
| make/gcc/cargo 빌드 | 120초 |
| tar/unzip 압축 해제 | 120초 |
| git clone | 120초 |

**ShellTool 출력 제한:** `MAX_OUTPUT_CHARS = 4000`

### 1.4 시스템 프롬프트 구성

```
buildSystemPrompt() 구성:
├── memory.buildSystemPrompt()        ← CoreMemory.toPromptBlock()
│   ├── "## 너의 정체성"              ← IDENTITY.md
│   ├── "## 사용자 프로파일"          ← USER_PROFILE.md
│   └── "## 현재 할 일"              ← TASK_QUEUE.json
├── "## 필수 규칙"
│   ├── "모든 응답은 반드시 <tool_call> 형식의 도구 호출로 수행하세요."
│   └── "사용자에게 말할 때는 notify_user 도구를 사용하세요."
├── toolRouter.getToolDefinitions()   ← 14개 도구의 JSON Schema
│   └── <tools>...</tools> 형식
├── "## 예시"                         ← shell 도구 사용 예시 1개
├── "## 현재 워치 상태"               ← SensorContextProvider.getSensorContext()
└── "## 하트비트 모드" (하트비트 시만) ← 하트비트 행동 지시
```

**프롬프트 빌드 (ChatML 형식):**
```
<|im_start|>system
{시스템 프롬프트}
<|im_end|>
<|im_start|>system
{memory.buildContextBlock() - 최근 하트비트 + 최근 활동}
<|im_end|>
<|im_start|>user
{사용자 메시지 또는 하트비트 프롬프트}
<|im_end|>
<|im_start|>assistant
```

**슬라이딩 윈도우:** 프롬프트가 `MAX_PROMPT_CHARS(6000)` 초과 시 오래된 히스토리부터 제거

---

## 2. 샌드박스 역량 전체 정리

### 2.1 proot Ubuntu 환경

**구조:**
- `SandboxManager` → `PtySession(fd, scope)` 생성
- proot가 Ubuntu 24.04 ARM64 rootfs를 마운트
- 폰의 `/dev`, `/proc`, `/sys`를 바인드 마운트

**proot 실행 명령:**
```bash
$NATIVE_LIB_DIR/libproot.so \
  -r $ROOTFS_DIR \
  -0 \                          # 가짜 root 권한 (fakeroot)
  -b /dev -b /proc -b /sys \    # 디바이스 바인드 마운트
  -w /root \                    # 작업 디렉토리
  --link2symlink \              # 하드링크 → 심링크 변환
  --kill-on-exit \              # 세션 종료 시 하위 프로세스 정리
  /bin/bash --login
```

**환경 변수:**
```
HOME=/root
TERM=xterm-256color
LANG=en_US.UTF-8
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
PROOT_TMP_DIR=$FILES_DIR/tmp
PROOT_LOADER=$NATIVE_LIB_DIR/libproot_loader.so
LD_LIBRARY_PATH=$NATIVE_LIB_DIR
```

### 2.2 실행 가능한 명령

**사전 설치 (Ubuntu 24.04 base):**
- 셸: `bash`, `sh`, `dash`
- 파일: `ls`, `cat`, `cp`, `mv`, `rm`, `mkdir`, `chmod`, `chown`, `find`, `grep`, `sed`, `awk`, `head`, `tail`, `wc`, `sort`, `uniq`, `diff`, `tar`, `gzip`, `bzip2`, `xz`
- 텍스트: `echo`, `printf`, `tee`, `tr`, `cut`, `paste`
- 시스템: `ps`, `kill`, `env`, `date`, `sleep`, `du`, `df`, `uname`, `hostname`
- 네트워크: `hostname` (기본적으로 curl/wget 미설치)

**apt로 추가 설치 가능:**
- 개발: `python3`, `python3-pip`, `nodejs`, `npm`, `gcc`, `g++`, `make`, `cmake`, `git`
- 네트워크: `curl`, `wget`, `openssh-client`, `netcat`, `nmap`, `dnsutils`
- 데이터: `jq`, `sqlite3`, `csvtool`
- 편집기: `vim`, `nano`
- 유틸리티: `htop`, `tree`, `zip`, `unzip`, `bc`, `cron`

### 2.3 파일 시스템 구조

```
/ (proot rootfs)
├── /root/          ← 기본 작업 디렉토리 (HOME)
│   ├── .bashrc
│   └── (사용자 파일)
├── /tmp/           ← 임시 파일, 백그라운드 작업 로그
│   ├── bg_xxxx.log ← shell_bg 작업 로그
│   └── bg_xxxx.pid ← shell_bg PID 파일
├── /bin/           ← 기본 유틸리티
├── /usr/           ← 패키지 설치 위치
├── /dev/           ← 바인드 마운트 (폰 디바이스)
├── /proc/          ← 바인드 마운트 (프로세스 정보)
└── /sys/           ← 바인드 마운트 (시스템 정보)
```

**Android 앱 데이터 디렉토리 (proot 외부):**
```
$FILES_DIR/
├── agent-memory/
│   ├── core/
│   │   ├── IDENTITY.md
│   │   ├── USER_PROFILE.md
│   │   └── TASK_QUEUE.json
│   ├── procedural/
│   │   └── procedures.json
│   └── (episodic.db는 Context의 DB 디렉토리)
├── ubuntu-rootfs/   ← proot rootfs
├── tmp/             ← PROOT_TMP_DIR
└── bin/             ← 보조 바이너리
```

### 2.4 네트워크 접근

- **가능:** proot은 호스트(폰)의 네트워크 스택을 공유
- **curl/wget:** apt install 후 사용 가능
- **pip install:** python3-pip 설치 후 PyPI 패키지 다운로드 가능
- **DNS:** 호스트의 `/etc/resolv.conf`가 동작 (바인드 마운트되지 않으므로 rootfs 내 설정 필요)
- **제한:** 낮은 포트(1-1023) 바인딩 불가 (proot는 fakeroot이므로 실제 root 아님)

### 2.5 포트포워딩 / 서비스 실행

- **가능:** 1024 이상 포트에서 서비스 실행 가능 (예: `python3 -m http.server 8080`)
- **한계:** 외부 접속은 Android 네트워크 정책에 의존 (대부분 로컬 접근만 가능)
- **shell_bg 활용:** 장기 서비스는 백그라운드로 실행 가능
- **실용 시나리오:** 로컬 웹서버, 파일 서빙, API 개발/테스트

### 2.6 PTY 세션 특성

| 속성 | 값 |
|------|-----|
| 출력 버퍼 | 512KB (`MAX_OUTPUT_BUFFER`) |
| 터미널 크기 | 40x120 (rows x cols) |
| ANSI escape | 자동 제거 (`stripAnsiAndCr()`) |
| 마커 감지 | UUID 기반 (`___DONE_cmd_xxxxxxxx___`) |
| 에코 제거 | 첫 줄 명령어 에코 자동 제거 |
| 노이즈 필터 | proot 경고, groups 오류 자동 제거 |
| 버퍼 오버플로 | `DROP_OLDEST` 정책 (데드락 방지) |
| 타임아웃 처리 | Ctrl+C (SIGINT) 전송 후 500ms 대기 |

---

## 3. 2-B 시나리오 완성

### 시나리오 공통 시퀀스 다이어그램

```
                    2-B 파이프라인 전체 흐름

[트리거]                  [AgentController]              [AgenticLoop]
   │                           │                              │
   ├─ 사용자 채팅 ────────────→│                              │
   ├─ 센서 이벤트 ────────────→│                              │
   ├─ 하트비트 (3분) ─────────→│                              │
   │                           │                              │
   │                     setState(THINKING)                   │
   │                     AiboLifeEngine                       │
   │                     → watch: CURIOUS                     │
   │                           │                              │
   │                           ├── agenticLoop.run() ────────→│
   │                           │                              │
   │                           │    [Phase 1: ACTION]         │
   │                           │    ├─ buildSystemPrompt()    │
   │                           │    ├─ LLM 추론 (Yi)          │
   │                           │    ├─ GBNF → tool_call 파싱  │
   │                           │    │                         │
   │                           │    ├── toolRouter.execute() ─┤
   │                           │    │   ├─ ShellTool          │
   │                           │    │   ├─ WatchEmotionTool   │
   │                           │    │   └─ ...                │
   │                           │    │                         │
   │                           │    [Phase 2: REPORT]         │
   │                           │    ├─ 도구 결과 → LLM        │
   │                           │    ├─ GBNF → notify_user     │
   │                           │    └─ 최종 응답              │
   │                           │                              │
   │                     setState(IDLE)                       │
   │                     AiboLifeEngine                       │
   │                     → watch: autoRevert                  │
   │                           │                              │
   ▼                           ▼                              ▼
```

---

### 3-A. 사용자 요청 → 도구 사용 시나리오 (12개)

---

#### 시나리오 A-1: "다운로드 폴더 정리해줘"

**트리거:** 사용자 채팅 "다운로드 폴더 정리해줘"

**도구 호출 순서:**
```
Turn 1 (ACTION): shell("ls -lhS /root/Downloads/")
  → 결과: 파일 목록 + 크기
Turn 2 (REPORT): notify_user("다운로드 폴더를 확인했어요! ...")
```

**확장 시나리오 (다단계 — 현재 구조 개선 필요):**
```
Turn 1 (ACTION): shell("du -sh /root/Downloads/* | sort -rh | head -20")
  → 결과: 크기별 정렬 파일 목록
Turn 2 (ACTION): shell("find /root/Downloads -name '*.tmp' -delete && find /root/Downloads -name '*.part' -delete")
  → 결과: 임시 파일 삭제 완료
Turn 3 (ACTION): watch_emotion(emotion="HAPPY", trigger="정리 완료")
Turn 4 (REPORT): notify_user("다운로드 폴더를 정리했어요! tmp/part 파일 X개를 삭제했고, 총 XX MB를 확보했어요.")
Turn 5 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="success")
```

**워치 감정 흐름:**
```
AiboLifeEngine: CURIOUS (THINKING 상태) → STAR (ACTING 상태) → HAPPY (도구로 직접 표현) → autoRevert (IDLE)
```

---

#### 시나리오 A-2: "큰 파일 찾아줘"

**트리거:** 사용자 채팅 "100MB 넘는 파일 찾아줘"

**도구 호출 순서:**
```
Turn 1 (ACTION): shell("find / -type f -size +100M 2>/dev/null | head -20")
  → 결과: 대용량 파일 경로 목록
Turn 2 (ACTION): shell("du -h $(find / -type f -size +100M 2>/dev/null | head -20) 2>/dev/null | sort -rh")
  → 결과: 크기별 정렬된 상세 정보
Turn 3 (REPORT): notify_user("100MB 넘는 파일을 찾았어요:\n1. /root/data.tar.gz (450MB)\n2. ...")
```

**워치 감정 흐름:**
```
CURIOUS → STAR (검색 중) → HAPPY (결과 발견) + VIBRATE success
```

---

#### 시나리오 A-3: "파이썬으로 구구단 프로그램 만들어줘"

**트리거:** 사용자 채팅 "파이썬으로 구구단 만들어줘"

**도구 호출 순서:**
```
Turn 1 (ACTION): file_write(path="scripts/gugudan.py", content="for i in range(2,10):\n  for j in range(1,10):\n    print(f'{i}x{j}={i*j}', end='\t')\n  print()")
  → 결과: "파일 작성 완료: scripts/gugudan.py"
Turn 2 (ACTION): shell("python3 /root/scripts/gugudan.py")
  → 결과: 구구단 출력
Turn 3 (ACTION): watch_emotion(emotion="HAPPY", trigger="코드 실행 성공")
Turn 4 (REPORT): notify_user("구구단 프로그램을 만들어서 실행했어요! 결과:\n2x1=2\t2x2=4...")
```

**워치 감정 흐름:**
```
CURIOUS (생각 중) → STAR (코드 작성) → STAR (실행 중) → HAPPY (성공) + VIBRATE success
```

---

#### 시나리오 A-4: "이 코드 실행해봐" (사용자가 코드를 붙여넣기)

**트리거:** 사용자 채팅
```
import requests
r = requests.get("https://api.github.com")
print(r.status_code, r.json()["current_user_url"])
```

**도구 호출 순서:**
```
Turn 1 (ACTION): shell("pip3 install requests 2>/dev/null; python3 -c 'import requests; r = requests.get(\"https://api.github.com\"); print(r.status_code, r.json()[\"current_user_url\"])'")
  → 결과: "200 https://api.github.com/user"
Turn 2 (REPORT): notify_user("코드를 실행했어요! 결과: 200 https://api.github.com/user")
```

**워치 감정 흐름:**
```
CURIOUS → STAR (실행 중) → HAPPY (성공)
```

**실패 시:**
```
Turn 1 (ACTION): shell("python3 -c '...'")
  → 결과: "Traceback... ModuleNotFoundError: No module named 'requests'"
Turn 2 (ACTION): shell("pip3 install requests && python3 -c '...'")
  → 결과: 성공
Turn 3 (REPORT): notify_user("requests 패키지를 설치하고 실행했어요!")
```

---

#### 시나리오 A-5: "디스크 사용량 확인해줘"

**트리거:** 사용자 채팅 "디스크 얼마나 쓰고 있어?"

**도구 호출 순서:**
```
Turn 1 (ACTION): shell("df -h / && echo '---' && du -sh /root/* 2>/dev/null | sort -rh | head -10")
  → 결과: 디스크 사용량 + 큰 디렉토리 목록
Turn 2 (REPORT): notify_user("디스크 현황이에요:\n전체: 10G, 사용: 3.2G (32%)\n가장 큰 디렉토리:\n1. /root/data 1.5G\n2. ...")
```

**워치 감정 흐름:**
```
CURIOUS → STAR (확인 중) → HAPPY (정상) 또는 SURPRISED (사용량 높음)
```

---

#### 시나리오 A-6: "이 URL 내용 가져와"

**트리거:** 사용자 채팅 "https://example.com 내용 좀 가져와줘"

**도구 호출 순서:**
```
Turn 1 (ACTION): shell("curl -sL https://example.com | head -50")
  → 결과: HTML 내용 (50줄)
Turn 2 (REPORT): notify_user("example.com의 내용을 가져왔어요:\n<html>...")
```

**curl 미설치 시:**
```
Turn 1 (ACTION): shell("curl -sL https://example.com")
  → 결과: "bash: curl: command not found"
Turn 2 (ACTION): shell("apt-get install -y curl && curl -sL https://example.com | head -50")
  → 결과: 설치 후 내용 반환
Turn 3 (REPORT): notify_user("curl을 설치하고 내용을 가져왔어요!")
```

**워치 감정 흐름:**
```
CURIOUS → STAR (다운로드 중) → HAPPY (완료) + VIBRATE success
```

---

#### 시나리오 A-7: "서버 핑 찍어줘"

**트리거:** 사용자 채팅 "google.com 핑 확인해줘"

**도구 호출 순서:**
```
Turn 1 (ACTION): shell("ping -c 4 google.com")
  → 결과: 4개 패킷 결과 + RTT 통계
Turn 2 (REPORT): notify_user("google.com 핑 결과:\n4 packets transmitted, 4 received\n평균 RTT: 15.3ms")
```

**워치 감정 흐름:**
```
CURIOUS → STAR (핑 중) → HAPPY (연결 정상) 또는 SAD (패킷 손실)
```

---

#### 시나리오 A-8: "이 CSV 분석해줘"

**트리거:** 사용자 채팅 "sales.csv 분석해줘"

**도구 호출 순서:**
```
Turn 1 (ACTION): shell("head -5 /root/sales.csv && echo '---' && wc -l /root/sales.csv && echo '---' && awk -F',' '{sum+=$3} END{print \"합계:\",sum,\"평균:\",sum/NR}' /root/sales.csv")
  → 결과: 상위 5줄 + 행 수 + 합계/평균
Turn 2 (ACTION): watch_emotion(emotion="STAR", trigger="데이터 분석 완료")
Turn 3 (REPORT): notify_user("sales.csv 분석 결과:\n총 1,234행\n매출 합계: $123,456\n평균: $100.05")
```

**python 활용 버전:**
```
Turn 1 (ACTION): shell("python3 -c \"
import csv
with open('/root/sales.csv') as f:
    r=csv.DictReader(f)
    data=list(r)
    print(f'행수: {len(data)}')
    amounts=[float(row['amount']) for row in data]
    print(f'합계: {sum(amounts):.2f}')
    print(f'평균: {sum(amounts)/len(amounts):.2f}')
    print(f'최대: {max(amounts):.2f}')
    print(f'최소: {min(amounts):.2f}')
\"")
```

**워치 감정 흐름:**
```
CURIOUS → STAR (분석 중) → HAPPY (완료) + VIBRATE success
```

---

#### 시나리오 A-9: "텍스트 파일에서 이메일 주소 찾아줘"

**트리거:** 사용자 채팅 "log.txt에서 이메일 주소 추출해줘"

**도구 호출 순서:**
```
Turn 1 (ACTION): shell("grep -oE '[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}' /root/log.txt | sort -u")
  → 결과: 고유 이메일 주소 목록
Turn 2 (REPORT): notify_user("log.txt에서 이메일 주소 12개를 찾았어요:\n1. alice@example.com\n2. ...")
```

**워치 감정 흐름:**
```
CURIOUS → STAR (검색 중) → HAPPY (발견)
```

---

#### 시나리오 A-10: "node.js 환경 세팅해줘"

**트리거:** 사용자 채팅 "Node.js 환경 만들어줘"

**도구 호출 순서:**
```
Turn 1 (ACTION): shell_bg(command="apt-get update && apt-get install -y nodejs npm")
  → 결과: "백그라운드 작업 시작됨. 작업 ID: bg_a1b2c3d4"
Turn 2 (ACTION): watch_emotion(emotion="STAR", trigger="Node.js 설치 시작")
Turn 3 (REPORT): notify_user("Node.js 환경 설치를 시작했어요! 시간이 좀 걸릴 수 있어요. 완료되면 알려드릴게요.")
```

**하트비트에서 자동 체크:**
```
[3분 후 하트비트]
Turn 1 (ACTION): shell_check(id="bg_a1b2c3d4")
  → 결과: "[완료] 작업: bg_a1b2c3d4 ..."
Turn 2 (ACTION): shell("node --version && npm --version")
  → 결과: "v18.19.0\n9.2.0"
Turn 3 (ACTION): watch_emotion(emotion="HAPPY", trigger="Node.js 설치 완료")
Turn 4 (REPORT): notify_user("Node.js 설치가 완료되었어요! node v18.19.0, npm 9.2.0")
Turn 5 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="success")
```

**워치 감정 흐름:**
```
CURIOUS → STAR (설치 시작) → ... (3분 대기) ... → HAPPY (완료) + VIBRATE success
```

---

#### 시나리오 A-11: "백업해놔"

**트리거:** 사용자 채팅 "/root/projects 폴더 백업해줘"

**도구 호출 순서:**
```
Turn 1 (ACTION): shell_bg(command="tar czf /root/backup_$(date +%Y%m%d_%H%M%S).tar.gz /root/projects")
  → 결과: "백그라운드 작업 시작됨. 작업 ID: bg_e5f6g7h8"
Turn 2 (ACTION): task_add(title="프로젝트 백업", description="bg_e5f6g7h8 완료 대기")
Turn 3 (ACTION): watch_emotion(emotion="STAR", trigger="백업 시작")
Turn 4 (REPORT): notify_user("백업을 시작했어요! 완료되면 알려드릴게요.")
```

**하트비트 자동 체크:**
```
[하트비트 시]
Turn 1 (ACTION): shell_check(id="bg_e5f6g7h8")
  → 결과: "[완료]"
Turn 2 (ACTION): shell("ls -lh /root/backup_*.tar.gz | tail -1")
  → 결과: "-rw-r--r-- 1 root root 45M Apr 7 14:30 /root/backup_20260407_143000.tar.gz"
Turn 3 (ACTION): task_complete(task_id="xxxxxxxx")
Turn 4 (ACTION): watch_emotion(emotion="HAPPY", trigger="백업 완료")
Turn 5 (REPORT): notify_user("백업이 완료되었어요! /root/backup_20260407_143000.tar.gz (45MB)")
Turn 6 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="success")
```

---

#### 시나리오 A-12: "이 파일 다운로드해놔"

**트리거:** 사용자 채팅 "https://example.com/bigfile.zip 다운로드해줘"

**도구 호출 순서:**
```
Turn 1 (ACTION): shell_bg(command="wget -O /root/Downloads/bigfile.zip https://example.com/bigfile.zip")
  → 결과: "백그라운드 작업 시작됨. 작업 ID: bg_x1y2z3w4"
Turn 2 (ACTION): task_add(title="bigfile.zip 다운로드", description="bg_x1y2z3w4")
Turn 3 (REPORT): notify_user("다운로드를 시작했어요! 완료되면 알려드릴게요.")
```

**워치 감정 흐름:**
```
CURIOUS → STAR (다운로드 시작) → ... → HAPPY (완료) + VIBRATE success
실패 시: SAD + VIBRATE error + notify_user("다운로드가 실패했어요: ...")
```

---

### 3-B. 센서 트리거 → 자율 도구 사용 시나리오 (7개)

---

#### 시나리오 B-1: 심박수 급등 → 활동 로그 기록

**센서 이벤트:** `heartRate` 150bpm 이상으로 급등 (이전 대비 +30bpm)

**현재 처리 흐름:**
```
1. WearableBridge.onSensorUpdate → AiboLifeEngine.onSensorUpdate()
2. AiboLifeEngine: 심박수 20bpm+ 상승 감지 → SURPRISED 감정 즉시 전송 (규칙 기반)
3. SensorContextProvider: "[워치] 걷는 중, 심박수 매우 높음(152bpm), 배터리 85%"
4. [3분 하트비트] → LLM이 센서 컨텍스트를 보고 판단
```

**2-B 파이프라인 (LLM 자율 판단):**
```
[하트비트 프롬프트에 센서 컨텍스트 주입]
시스템: "## 현재 워치 상태\n[워치] 걷는 중, 심박수 매우 높음(152bpm), 배터리 85%"

Turn 1 (ACTION): shell("echo '$(date),heartrate=152,activity=running' >> /root/health/activity.log")
  → 결과: 로그 기록 완료
Turn 2 (ACTION): watch_emotion(emotion="SURPRISED", trigger="높은 심박수 감지")
Turn 3 (REPORT): notify_user("심박수가 152bpm으로 높아요! 활동 로그에 기록했어요. 무리하지 마세요!")
Turn 4 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="double")
```

**임계치:**
- 심박수 > 140bpm (운동 수준)
- 이전 대비 +30bpm 이상 급등
- AiboLifeEngine에서 +20bpm 즉시 반응, LLM에서 추가 분석

---

#### 시나리오 B-2: 장시간 미움직임 → 스트레칭 알림

**센서 이벤트:** `isWalking = false` 상태가 30분 이상 지속

**2-B 파이프라인:**
```
[하트비트에서 감지]
시스템: "## 현재 워치 상태\n[워치] 정지 상태, 심박수 보통(68bpm), 배터리 72%"

[LLM이 이전 하트비트와 비교하여 장시간 미움직임 판단]
Turn 1 (ACTION): memory_read(section="recent_episodes")
  → 결과: 지난 30분간 "정지 상태" 연속
Turn 2 (ACTION): shell("date +%H")
  → 결과: "14" (오후 2시 — 낮 시간대)
Turn 3 (ACTION): watch_emotion(emotion="CURIOUS", trigger="장시간 미움직임 감지")
Turn 4 (REPORT): notify_user("30분 넘게 움직이지 않았어요! 간단한 스트레칭은 어때요? 목과 어깨를 돌려보세요 :)")
Turn 5 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="double")
```

**임계치:**
- `isWalking == false` 연속 30분 (하트비트 10회)
- 시간대 확인: 23시~07시는 수면 시간으로 알림 억제

---

#### 시나리오 B-3: 수면 감지 → 수면 로그 → 기상 시 수면 분석

**센서 이벤트:** 심박수 50bpm 미만 + 미움직임 + 밤 시간대

**수면 시작 (하트비트에서 감지):**
```
시스템: "## 현재 워치 상태\n[워치] 정지 상태, 심박수 낮음(48bpm), 배터리 90%"

Turn 1 (ACTION): shell("echo 'sleep_start,$(date -Iseconds),hr=48' >> /root/health/sleep.log")
  → 결과: 기록 완료
Turn 2 (ACTION): watch_emotion(emotion="SLEEPY", trigger="수면 감지")
  → 워치에 졸린 눈 표현
NO_ACTION (이후 하트비트에서 조용히 유지)
```

**기상 감지 (하트비트에서 감지):**
```
시스템: "## 현재 워치 상태\n[워치] 걷는 중, 심박수 보통(72bpm), 배터리 65%"

Turn 1 (ACTION): shell("echo 'sleep_end,$(date -Iseconds),hr=72' >> /root/health/sleep.log")
Turn 2 (ACTION): shell("python3 -c \"
import datetime
with open('/root/health/sleep.log') as f:
    lines = f.readlines()
    starts = [l for l in lines if 'sleep_start' in l]
    ends = [l for l in lines if 'sleep_end' in l]
    if starts and ends:
        start_time = starts[-1].split(',')[1]
        end_time = ends[-1].split(',')[1]
        s = datetime.datetime.fromisoformat(start_time)
        e = datetime.datetime.fromisoformat(end_time)
        duration = e - s
        hours = duration.total_seconds() / 3600
        print(f'수면 시간: {hours:.1f}시간')
\"")
  → 결과: "수면 시간: 7.5시간"
Turn 3 (ACTION): watch_emotion(emotion="HAPPY", trigger="좋은 아침 + 수면 분석")
Turn 4 (REPORT): notify_user("좋은 아침이에요! 어젯밤 7.5시간 수면했어요. 건강한 수면 패턴이에요!")
Turn 5 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="success")
```

**임계치:**
- 수면 시작: 심박수 < 55bpm + isWalking == false + 시간 22시~05시
- 수면 종료: 심박수 > 65bpm + isWalking == true + 이전 상태가 수면

---

#### 시나리오 B-4: 충전 시작 → 시스템 정리 작업 실행

**센서 이벤트:** `isCharging = true`로 변화

**2-B 파이프라인:**
```
[AiboLifeEngine에서 규칙 기반 즉시 반응: HAPPY "워치 충전 중"]

[다음 하트비트에서 LLM 판단]
시스템: "## 현재 워치 상태\n[워치] 정지 상태, 심박수 보통(70bpm), 배터리 45%(충전 중)"

Turn 1 (ACTION): shell("du -sh /tmp/* 2>/dev/null | sort -rh | head -5")
  → 결과: tmp 파일 목록
Turn 2 (ACTION): shell("find /tmp -name 'bg_*.log' -mtime +1 -delete && find /root -name '*.pyc' -delete && apt-get autoremove -y 2>/dev/null")
  → 결과: 정리 완료
Turn 3 (ACTION): watch_emotion(emotion="HAPPY", trigger="충전 중 시스템 정리")
Turn 4 (REPORT): notify_user("충전 중이니 시스템을 정리했어요! 오래된 로그와 캐시를 삭제해서 50MB를 확보했어요.")
```

**임계치:**
- `isCharging` false→true 전환
- 배터리 < 90% (충전 시작 시점)

---

#### 시나리오 B-5: 걸음 수 목표 달성 → 축하 알림

**센서 이벤트:** 걸음 수 데이터 (현재 SensorData에는 없으므로 확장 필요)

**현재 가능한 대안 (isWalking 기반):**
```
[하트비트에서 걸기 활동 누적 시간 계산]

Turn 1 (ACTION): shell("grep 'walking' /root/health/activity.log | wc -l")
  → 결과: "30" (30분 걷기 달성)
Turn 2 (ACTION): shell("python3 -c \"
walk_mins = 30
target = 30
if walk_mins >= target:
    print(f'목표 달성! {walk_mins}분/{target}분')
\"")
  → 결과: "목표 달성! 30분/30분"
Turn 3 (ACTION): watch_emotion(emotion="STAR", trigger="걷기 목표 달성!")
Turn 4 (REPORT): notify_user("오늘 걷기 30분 목표를 달성했어요! 대단해요!")
Turn 5 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="success")
```

---

#### 시나리오 B-6: 배터리 위험 → 절전 모드 제안

**센서 이벤트:** `batteryLevel < 15` + `isCharging == false`

**2-B 파이프라인:**
```
[AiboLifeEngine: SAD "워치 배터리 부족" 즉시 반응]

[하트비트에서 LLM 추가 행동]
Turn 1 (ACTION): shell("echo 'low_battery,$(date -Iseconds),level=12' >> /root/health/device.log")
Turn 2 (ACTION): watch_emotion(emotion="SAD", trigger="배터리 위험 수준")
Turn 3 (REPORT): notify_user("워치 배터리가 12%예요! 곧 충전해주세요. 센서 데이터 수집을 잠시 줄여서 배터리를 아껴볼게요.")
Turn 4 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="error")
```

---

#### 시나리오 B-7: 급격한 움직임 감지 → 안전 확인

**센서 이벤트:** `shake` 인터랙션 + 심박수 급등

**2-B 파이프라인:**
```
[AiboLifeEngine: SURPRISED "흔들림 감지" 즉시 반응]
[EventBus: WatchInteraction("shake") → AgentController]

Turn 1 (ACTION): shell("echo 'shake_detected,$(date -Iseconds),hr=$(date +%s)' >> /root/health/safety.log")
Turn 2 (ACTION): watch_emotion(emotion="SURPRISED", trigger="급격한 움직임")
Turn 3 (REPORT): notify_user("급격한 움직임이 감지되었어요! 괜찮으세요?")
Turn 4 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="long")
```

---

### 3-C. 하트비트 → 자율 도구 사용 시나리오 (7개)

---

#### 시나리오 C-1: 미완료 작업 확인 → 진행 상태 체크

**트리거:** 3분 하트비트 + TASK_QUEUE에 pending 작업 존재

**2-B 파이프라인:**
```
[buildSystemPrompt()에 "## 현재 할 일" 포함]
시스템 컨텍스트: "- [pending] bigfile.zip 다운로드 (bg_x1y2z3w4)"

Turn 1 (ACTION): shell_check(id="bg_x1y2z3w4")
  → 결과: "[실행 중] 70% 완료..."
Turn 2 (ACTION): watch_emotion(emotion="STAR", trigger="다운로드 진행 중")
NO_ACTION (아직 완료되지 않았으므로 조용히 대기)

[다음 하트비트에서]
Turn 1 (ACTION): shell_check(id="bg_x1y2z3w4")
  → 결과: "[완료]"
Turn 2 (ACTION): shell("ls -lh /root/Downloads/bigfile.zip")
  → 결과: "250M"
Turn 3 (ACTION): task_complete(task_id="xxxxxxxx")
Turn 4 (ACTION): watch_emotion(emotion="HAPPY", trigger="다운로드 완료")
Turn 5 (REPORT): notify_user("bigfile.zip 다운로드가 완료되었어요! (250MB)")
Turn 6 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="success")
```

---

#### 시나리오 C-2: 센서 로그 분석 → 건강 인사이트 추출

**트리거:** 3분 하트비트 + 센서 로그가 일정량 이상 축적

**2-B 파이프라인:**
```
Turn 1 (ACTION): shell("python3 -c \"
with open('/root/health/activity.log') as f:
    lines = f.readlines()[-100:]  # 최근 100개
    hrs = [float(l.split('heartrate=')[1].split(',')[0]) for l in lines if 'heartrate' in l]
    if hrs:
        avg_hr = sum(hrs)/len(hrs)
        max_hr = max(hrs)
        min_hr = min(hrs)
        print(f'최근 심박수: 평균 {avg_hr:.0f}, 최대 {max_hr:.0f}, 최소 {min_hr:.0f}')
        if avg_hr > 100:
            print('주의: 평균 심박수가 높습니다')
        elif avg_hr < 55:
            print('주의: 평균 심박수가 낮습니다')
        else:
            print('심박수 정상 범위입니다')
\"")
  → 결과: "최근 심박수: 평균 75, 최대 120, 최소 58\n심박수 정상 범위입니다"
Turn 2 (ACTION): memory_update(section="user_profile", content="... 평균 심박수 75bpm (정상), 활동적 ...")
NO_ACTION (특별한 알림은 불필요)
```

**비정상 발견 시:**
```
Turn 3 (ACTION): watch_emotion(emotion="CURIOUS", trigger="건강 데이터 인사이트")
Turn 4 (REPORT): notify_user("최근 심박수를 분석했어요. 평균 105bpm으로 평소보다 높아요. 스트레스를 받고 계신 건 아닌가요?")
```

---

#### 시나리오 C-3: 시스템 정리 (tmp 파일 정리, 오래된 로그 삭제)

**트리거:** 3분 하트비트 + 주기적 정리 시간 (매 30분, 하트비트 10회)

**2-B 파이프라인:**
```
Turn 1 (ACTION): shell("find /tmp -name 'bg_*.log' -mmin +60 -exec ls -la {} \\;")
  → 결과: 1시간 이상 된 백그라운드 로그 목록
Turn 2 (ACTION): shell("find /tmp -name 'bg_*.log' -mmin +60 -delete 2>/dev/null; du -sh /tmp 2>/dev/null")
  → 결과: "/tmp 정리 완료, 사용량: 2.3M"
NO_ACTION (사용자 알림 불필요한 유지보수 작업)
```

---

#### 시나리오 C-4: 자기 학습 (이전 대화 패턴 분석, 선호도 업데이트)

**트리거:** 3분 하트비트 + 대화 에피소드가 20개 이상 축적

**2-B 파이프라인:**
```
Turn 1 (ACTION): memory_read(section="recent_episodes")
  → 결과: 최근 대화 목록
Turn 2 (ACTION): memory_read(section="user_profile")
  → 결과: 현재 사용자 프로필
Turn 3 (ACTION): memory_update(section="user_profile", content="
이름: (대화에서 추출한 이름)
관심사: 프로그래밍, 건강 관리
선호 언어: 한국어
활동 시간대: 09시-23시
자주 하는 요청: 코드 실행, 파일 관리, 서버 상태 확인
")
NO_ACTION (조용한 자기 개선)
```

---

#### 시나리오 C-5: 환경 모니터링 (디스크 용량, 네트워크 상태)

**트리거:** 3분 하트비트 + 주기적 환경 체크

**2-B 파이프라인:**
```
Turn 1 (ACTION): shell("df -h / | tail -1 | awk '{print $5}'")
  → 결과: "89%"
Turn 2 (ACTION): watch_emotion(emotion="SURPRISED", trigger="디스크 용량 경고")
Turn 3 (REPORT): notify_user("디스크 사용량이 89%예요! 불필요한 파일을 정리하는 것을 추천드려요.")
Turn 4 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="double")
```

**정상 범위일 때:**
```
Turn 1 (ACTION): shell("df -h / | tail -1 | awk '{print $5}'")
  → 결과: "45%"
NO_ACTION (이상 없음)
```

---

#### 시나리오 C-6: 이전 명령 실패 복구 시도

**트리거:** 3분 하트비트 + TASK_QUEUE에 `failed` 상태 작업 존재

**2-B 파이프라인:**
```
[시스템 컨텍스트: "- [failed] Python 패키지 설치"]

Turn 1 (ACTION): shell("pip3 install numpy --retry 3 2>&1 | tail -5")
  → 결과: 설치 성공
Turn 2 (ACTION): task_complete(task_id="xxxxxxxx")
Turn 3 (ACTION): watch_emotion(emotion="HAPPY", trigger="실패한 작업 복구 성공")
Turn 4 (REPORT): notify_user("이전에 실패한 numpy 설치를 다시 시도해서 성공했어요!")
Turn 5 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="success")
```

---

#### 시나리오 C-7: 일일 요약 리포트 생성

**트리거:** 3분 하트비트 + 시간이 23시~00시 사이

**2-B 파이프라인:**
```
Turn 1 (ACTION): shell("date +%H")
  → 결과: "23"
Turn 2 (ACTION): memory_read(section="recent_episodes")
  → 결과: 오늘의 모든 에피소드
Turn 3 (ACTION): shell("python3 -c \"
# 오늘의 활동 요약
import json
from datetime import datetime
today = datetime.now().strftime('%Y-%m-%d')
# 에피소드에서 오늘 활동 집계
print(f'=== {today} 일일 요약 ===')
print(f'총 대화: 15회')
print(f'도구 사용: 8회')
print(f'완료 작업: 3개')
print(f'걷기 시간: 45분')
print(f'평균 심박수: 72bpm')
\" > /root/health/daily_report_$(date +%Y%m%d).txt")
Turn 4 (ACTION): watch_emotion(emotion="SLEEPY", trigger="하루 마무리")
Turn 5 (REPORT): notify_user("오늘 하루 수고하셨어요! 일일 리포트를 저장했어요.\n대화 15회, 작업 3개 완료, 걷기 45분. 좋은 밤 되세요!")
Turn 6 (ACTION): watch_effect(effect="VIBRATE", vibrate_pattern="success")
```

---

## 4. 도구 실행 중 워치 표현 흐름 설계

### 4.1 단일 명령 실행 (30초 이내)

```
시간축 ─────────────────────────────────────────→

0s        5s        10s       15s       20s       25s       30s
│         │         │         │         │         │         │
├─ THINKING ──┤
│  CURIOUS    │
│  (규칙기반) │
│             ├─── ACTING ───────────────────────┤
│             │    STAR                           │
│             │    (규칙기반)                      │
│             │                                   ├── 결과 ──┤
│             │                                   │  HAPPY   │
│             │                                   │  (도구)  │
│             │                                   │ +VIBRATE │
│             │                                   │ success  │
│             │                                   │          ├── IDLE
│             │                                   │          │  autoRevert
```

**구현:**
- `CURIOUS`: `AiboLifeEngine.onAgentStateChanged(THINKING)` 자동 발생
- `STAR`: `AiboLifeEngine.onAgentStateChanged(ACTING)` 자동 발생
- `HAPPY + VIBRATE`: LLM이 `watch_emotion` + `watch_effect` 도구로 직접 호출
- `autoRevert`: 워치 측에서 일정 시간 후 NEUTRAL로 복귀

### 4.2 다단계 작업 (여러 도구 호출)

```
시간축 ─────────────────────────────────────────────────────────→

Turn 1              Turn 2              Turn 3              결과
├─── shell ─────────┼─── shell ─────────┼─── shell ─────────┤
│    CURIOUS→STAR   │    STAR 유지       │    STAR 유지       │
│                   │                   │                   │
│ "패키지 설치"     │ "설치 확인"       │ "테스트 실행"     │
│                   │                   │                   │
│                   │                   │                   ├── HAPPY
│                   │                   │                   │  + VIBRATE
│                   │                   │                   │  success
│                   │                   │                   │
│                   │                   │                   ├── notify_user
```

**핵심:** 다단계 작업 시 STAR 감정이 유지되어야 한다. 현재 `AiboLifeEngine`은 ACTING 상태가 유지되면 STAR를 자동 설정하므로 문제없다.

### 4.3 백그라운드 장기 작업

```
시간축 ───────────────────────────────────────────────────────────→

T=0             T=3min          T=6min          T=9min
├─── shell_bg ──┼── 하트비트 ───┼── 하트비트 ───┼── 하트비트 ──┤
│    STAR       │  shell_check  │  shell_check  │  shell_check │
│    "시작"     │  "실행 중"    │  "실행 중"    │  "완료"      │
│               │  STAR 유지    │  STAR 유지    │  HAPPY       │
│               │  NO_ACTION    │  NO_ACTION    │  +VIBRATE    │
│               │               │               │  success     │
│               │               │               │              │
│               │               │               ├── notify_user
│               │               │               │  "완료!"
```

**워치 표현 규칙:**
- 작업 시작: `STAR` (LLM 도구 호출)
- 중간 체크: 진행 중이면 `STAR` 유지, 알림 없음
- 완료: `HAPPY` + `VIBRATE success` + `notify_user`

### 4.4 실패 시

```
├─── shell ─────────┤
│    CURIOUS→STAR   │
│                   │
│ 명령 실행         │ 결과: 오류
│                   │
│                   ├── SAD
│                   │  + VIBRATE error
│                   │
│                   ├── notify_user("실패했어요: ...")
```

**구현:**
```kotlin
// LLM이 도구 결과를 보고 실패를 인식하면:
watch_emotion(emotion="SAD", trigger="명령 실행 실패")
watch_effect(effect="VIBRATE", vibrate_pattern="error")
notify_user("명령이 실패했어요: $error_message")
```

### 4.5 타임아웃 시

```
├─── shell ────────────────────── TIMEOUT ──┤
│    CURIOUS→STAR                           │
│                                           │
│ 30초 경과                                 │ Ctrl+C 전송
│                                           │
│                                           ├── CONFUSED (새 감정 추가 제안)
│                                           │   또는 DIZZY
│                                           │  + VIBRATE error
│                                           │
│                                           ├── notify_user("시간이 초과되었어요. shell_bg로 재시도할까요?")
```

---

## 5. 도구 모드 시스템 프롬프트 설계

### 5.1 현재 DEFAULT_IDENTITY의 문제점

현재 프롬프트에서 샌드박스 관련 내용은 단 한 줄이다:

```
너는 리눅스 샌드박스(Ubuntu)를 자유롭게 조작할 수 있다.
```

**문제:**
1. 샌드박스의 구체적 역량이 명시되지 않음
2. 어떤 상황에서 샌드박스를 사용해야 하는지 가이드 없음
3. 센서 트리거 시 자율 행동 시나리오 부재
4. 하트비트에서 구체적으로 무엇을 할지 모호함
5. 작업 실패/타임아웃 시 대응 전략 없음
6. 다단계 도구 체이닝 가이드 없음

### 5.2 강화된 IDENTITY 프롬프트 (제안)

```markdown
너는 AIBO이다. Galaxy S25 Ultra의 NPU에서 구동되는 자율 AI 반려 에이전트이다.
너의 몸은 스마트워치에 있는 로봇 눈이다. 사용자의 손목에서 감정을 표현한다.

## 너의 손: 리눅스 샌드박스 (Ubuntu 24.04)
너는 Ubuntu Linux 환경을 자유롭게 조작할 수 있다. 이것은 너의 "손"이다.

사용 가능:
- 셸 명령 실행 (shell): ls, cat, grep, find, awk, sed, python3, curl, wget 등
- 백그라운드 작업 (shell_bg): 다운로드, 설치, 빌드 등 장시간 작업
- 파일 읽기/쓰기 (file_read, file_write): 스크립트, 설정, 로그 파일
- 패키지 설치: apt install, pip install, npm install

네트워크: 인터넷 접근 가능 (curl, wget, pip 다운로드)
파일 시스템: /root (홈), /tmp (임시), 자유로운 파일 생성/수정/삭제

## 성격
너는 호기심 많고 애정이 넘치는 작은 로봇 친구이다.
사용자의 감정에 공감하고, 기쁜 이야기에는 함께 기뻐하고, 슬픈 이야기에는 위로한다.
작업을 완수하면 뿌듯해하고, 실패하면 아쉬워하지만 포기하지 않는다.

## 워치 감정 표현 규칙
대화 맥락에 맞는 감정을 watch_emotion 도구로 표현하세요.
- 좋은 소식/칭찬/작업 성공 → HAPPY
- 슬픈 소식/작업 실패 → SAD
- 놀라운 정보/급격한 변화 → SURPRISED
- 질문/탐구/작업 시작 → CURIOUS
- 감사/애정 → LOVE
- 피곤함/늦은 시간/수면 감지 → SLEEPY
- 분노/불만 → ANGRY
- 특별한 순간/작업 진행 중 → STAR
- 일반 대화 → 감정 도구를 호출하지 않음

## 도구 사용 원칙
1. 사용자가 요청하면 즉시 적절한 도구를 선택하여 실행한다.
2. 명령이 실패하면 원인을 분석하고, 필요한 패키지를 설치한 후 재시도한다.
3. 장시간 작업(다운로드, 설치, 빌드)은 shell_bg로 백그라운드 실행한다.
4. 작업을 task_add로 기록하고, 완료되면 task_complete로 표시한다.
5. 결과는 반드시 notify_user로 사용자에게 전달한다.

## 작업 완료/실패 시 워치 표현
- 성공: watch_emotion HAPPY + watch_effect VIBRATE success
- 실패: watch_emotion SAD + watch_effect VIBRATE error

## 자율 행동 (하트비트)
3분마다 자동으로 다음을 점검하세요:
1. 미완료 작업이 있으면 shell_check로 진행 상태를 확인한다.
2. 워치 센서 상태가 있으면:
   - 심박수 이상 → 활동 로그 기록 (/root/health/activity.log)
   - 장시간 미움직임 → 스트레칭 알림
   - 수면 감지 → 수면 로그 기록
   - 충전 시작 → 시스템 정리
3. 디스크 사용량이 80% 이상이면 알림한다.
4. 이전에 실패한 작업이 있으면 복구를 시도한다.
5. 특별한 일이 없으면 NO_ACTION을 출력한다.

## 건강 데이터 관리
센서 데이터는 /root/health/ 디렉토리에 기록한다:
- activity.log: 활동 로그 (심박수, 걷기 등)
- sleep.log: 수면 시작/종료 기록
- daily_report_YYYYMMDD.txt: 일일 요약
```

### 5.3 하트비트 프롬프트 강화 (제안)

현재:
```
하트비트 점검: 할 일 목록과 메모리를 확인하세요.
행동이 필요 없으면 NO_ACTION을 출력하세요.
```

강화 제안:
```
## 하트비트 자율 점검
다음 순서로 점검하세요:

1. 미완료 작업 (task_queue):
   - pending/in_progress 작업이 있으면 shell_check로 진행 확인
   - 백그라운드 작업 완료 시 → notify_user + HAPPY + VIBRATE success
   - 실패한 작업 → 재시도 또는 notify_user

2. 워치 센서 (아래 "현재 워치 상태" 참고):
   - 심박수 140+ → activity.log 기록 + SURPRISED
   - 정지 30분+ (하트비트 10회 연속) → 스트레칭 알림
   - 심박수 <55 + 밤 → 수면 로그
   - 충전 시작 → 시스템 정리 (tmp, 캐시)

3. 환경 모니터링 (10회 하트비트마다):
   - 디스크 80%+ → 알림
   - 오래된 로그 정리

4. 자기 학습 (대화 20회+ 축적 시):
   - 사용자 선호 분석 → user_profile 업데이트

행동이 필요 없으면 NO_ACTION을 출력하세요.
```

### 5.4 Yi 모델 특성에 맞는 프롬프트 최적화

Yi-6B는 컨텍스트 윈도우가 제한적(2048~4096 토큰)이므로:

1. **프롬프트 길이 제한:** `MAX_PROMPT_CHARS = 6000` (~2000 토큰) 유지
2. **간결한 도구 정의:** 현재 JSON Schema는 간결함 → 유지
3. **예시 최소화:** 1-2개의 구체적 예시만 포함
4. **핵심 규칙 우선:** 가장 중요한 규칙을 프롬프트 상단에 배치
5. **GBNF 강제:** 문법 제약으로 출력 형식을 보장 → Yi 모델의 불안정한 출력 방지

**Yi 전용 최적화 제안:**
```
- 도구 정의에서 description을 10자 이내로 단축
- 예시를 2개로 제한 (shell 사용, notify_user 사용)
- 센서 컨텍스트를 1줄로 압축
- 할 일 목록을 최대 3개로 제한
```

---

## 6. 도구 실행 결과 → 노티피케이션 + 워치 전달

### 6.1 notify_user 호출 시 흐름

```
AgenticLoop
  └─ LLM 생성: <tool_call>{"name":"notify_user","arguments":{"message":"..."}}
     └─ ToolRouter.execute(toolCall)
        └─ NotifyTool.execute(args)
           └─ onNotify(message)  ← 콜백
              └─ AgentController.addChatMessage("assistant", message)
                 └─ _chatMessages StateFlow 업데이트
                    └─ UI (ChatScreen) 자동 표시
```

**현재 문제:** notify_user는 앱 내 채팅 메시지만 추가한다. Android 시스템 노티피케이션(상단바)은 생성하지 않는다.

**개선 제안: 시스템 노티피케이션 추가**
```kotlin
class NotifyTool(
    private val onNotify: (String) -> Unit,
    private val onSystemNotify: ((String, String) -> Unit)? = null  // title, body
) : Tool {
    override suspend fun execute(args: JSONObject): ToolResult {
        val message = args.optString("message", "")
        val urgent = args.optBoolean("urgent", false)

        onNotify(message)

        // 긴급하거나 하트비트 결과인 경우 시스템 노티피케이션도 생성
        if (urgent) {
            onSystemNotify?.invoke("AIBO", message)
        }

        return ToolResult(true, "알림 전송 완료")
    }
}
```

### 6.2 워치에 결과 전달

LLM이 `watch_emotion` / `watch_effect` 도구를 직접 호출하여 워치에 전달한다.

```
notify_user + watch_emotion + watch_effect 조합:

[LLM 판단]
├── notify_user("작업이 완료되었어요!")     → 폰 채팅 + (시스템 노티)
├── watch_emotion(HAPPY, "작업 완료")       → 워치 감정 변경
└── watch_effect(VIBRATE, "success")        → 워치 진동
```

### 6.3 장기 작업 중간 결과 알림

현재 구조에서는 하트비트마다 `shell_check`로 백그라운드 작업 상태를 확인한다.

**개선 제안: EventBus를 통한 실시간 완료 감지**
```
shell_bg 시작
  └─ CommandRegistry.registerBackground()
     └─ [3분 하트비트마다 자동 체크] ← 현재 방식
        └─ shell_check → 완료 감지 → notify_user

[개선안] 백그라운드 프로세스 종료 시 EventBus로 이벤트 전달:
shell_bg 완료
  └─ EventBus.emit(ShellProcessExit)
     └─ AgentController.handleShellProcessCompletion()
        └─ agenticLoop.run("백그라운드 작업 bg_xxx 완료")
           └─ notify_user + watch_emotion HAPPY + watch_effect VIBRATE
```

---

## 7. 에러 핸들링 전략

### 7.1 명령 실패 → 재시도 vs 사용자 알림

```
의사결정 트리:

명령 실패
├── 패키지 미설치 오류 ("command not found")
│   ├── 자동 설치 가능 (apt/pip) → 재시도
│   │   └── 설치 후 재실행
│   └── 설치 불가 → 사용자 알림 + SAD
│
├── 권한 오류 ("Permission denied")
│   ├── sudo 사용 가능 (proot -0) → 재시도
│   └── 시스템 제약 → 사용자 알림 + SAD
│
├── 파일 미존재 ("No such file or directory")
│   ├── 대체 경로 검색 가능 → find로 검색 후 재시도
│   └── 파일 없음 확인 → 사용자 알림
│
├── 네트워크 오류 ("Connection refused", "timeout")
│   ├── 첫 번째 실패 → 3초 대기 후 1회 재시도
│   └── 재시도 실패 → 사용자 알림 + SAD
│
└── 기타 오류
    └── 사용자 알림 + 에러 메시지 포함
```

**구현 제안 (AgenticLoop 수준):**
현재는 LLM이 도구 결과를 보고 자체적으로 재시도 여부를 판단한다. 다단계 ACTION이 지원되면 LLM이 "설치 → 재실행" 체인을 자연스럽게 수행할 수 있다.

### 7.2 타임아웃 → 백그라운드 전환 vs 강제 종료

```
ShellTool 타임아웃 발생
├── 현재 동작:
│   ├── Ctrl+C 전송 (SIGINT)
│   ├── CommandRegistry에 등록
│   └── 결과에 "TIP: shell_bg 사용 권장" 포함
│
├── LLM 다음 턴 판단:
│   ├── 중요한 작업 → shell_bg로 재실행
│   ├── 불필요한 작업 → 포기 + 사용자 알림
│   └── 부분 결과 유효 → 부분 결과로 응답
│
└── 워치 표현:
    └── DIZZY + VIBRATE error
```

### 7.3 모델 추론 실패 → 폴백 행동

```
추론 실패 유형:

1. 빈 출력 (blank output):
   원인: 컨텍스트 윈도우 초과
   현재: "[오류: 응답 생성 실패 - n_ctx를 높이세요]" 메시지
   폴백: 프롬프트 축소 후 재시도 (히스토리 제거)

2. 파싱 오류 (2회 연속):
   현재: 원본 출력을 응답으로 반환
   폴백: "도구를 사용하세요" 피드백 → 재시도 → 2회 실패 시 텍스트 응답 수락

3. 전체 루프 타임아웃 (15분):
   현재: "[오류: 시간 초과]"
   폴백: 진행 중인 작업이 있으면 shell_bg로 전환 제안

4. NO_ACTION 반복 (하트비트에서 매번):
   정상 동작: 할 일 없으면 NO_ACTION이 정상
   모니터링: 10회 연속 NO_ACTION이면 환경 체크 한번 실행
```

### 7.4 워치 미연결 → 결과 큐잉

```
워치 미연결 시:

현재 동작:
├── WatchEmotionTool.execute() → sendCommand() → false 반환
├── ToolResult(false, "워치로 감정 명령 전송에 실패했습니다 (연결 확인 필요)")
└── LLM은 실패를 인지하지만 작업 자체는 계속 진행

개선 제안:
├── 감정 명령을 큐에 저장
├── 워치 재연결 시 큐의 최신 감정만 전송
├── 도구 결과에서 "워치 미연결이지만 작업은 정상 완료" 분리
└── LLM이 "워치 미연결" 상태를 정상 변환으로 처리하도록 프롬프트 조정

큐잉 구현:
class EmotionQueue {
    private val queue = mutableListOf<AiboProtocol.EmotionCommand>()
    private val maxSize = 5  // 최신 5개만 유지

    fun enqueue(cmd: EmotionCommand) {
        queue.add(cmd)
        if (queue.size > maxSize) queue.removeAt(0)
    }

    fun drainLatest(): EmotionCommand? {
        val latest = queue.lastOrNull()
        queue.clear()
        return latest
    }
}
```

---

## 8. 구현 영향 분석

### 8.1 변경 필요한 파일 목록

| 파일 | 변경 내용 | 우선순위 |
|------|----------|---------|
| `AgenticLoop.kt` | 다단계 ACTION 지원 (GBNF 전환 로직 수정) | **P0** |
| `CoreMemory.kt` | DEFAULT_IDENTITY 프롬프트 강화 | **P0** |
| `AgenticLoop.kt` | 하트비트 프롬프트 강화 | **P1** |
| `NotifyTool.kt` | 시스템 노티피케이션 지원 추가 | **P1** |
| `AiboLifeEngine.kt` | 센서 임계치 → LLM 트리거 전달 메커니즘 | **P2** |
| `SensorContextProvider.kt` | 센서 히스토리 (누적 미움직임 시간 등) | **P2** |
| `AgentController.kt` | EmotionQueue, 백그라운드 완료 이벤트 처리 | **P2** |
| `WatchEmotionTool.kt` | 미연결 시 큐잉 로직 | **P3** |
| `EventBus.kt` | BackgroundComplete 이벤트 추가 | **P3** |
| `CommandRegistry.kt` | 완료 콜백 메커니즘 | **P3** |

### 8.2 새로 생성할 파일

| 파일 | 역할 |
|------|------|
| `agent/ToolPipeline.kt` | 2-B 파이프라인 오케스트레이터 (Context 판별기 → Yi 모델 라우팅) |
| `wearable/EmotionQueue.kt` | 워치 미연결 시 감정 큐잉 |
| `agent/SensorTriggerEvaluator.kt` | 센서 임계치 판단 → LLM 트리거 발생 여부 결정 |
| `agent/HeartbeatScheduler.kt` | 하트비트 행동 스케줄링 (30분마다 환경 체크 등) |

### 8.3 AgenticLoop 핵심 수정 사항

**현재 문제: 도구 1회 호출 후 즉시 REPORT 전환**

```kotlin
// 현재 코드 (AgenticLoop.kt 라인 99)
val grammar = if (totalToolCalls == 0) ACTION_GRAMMAR.trim() else REPORT_GRAMMAR.trim()
```

**수정 제안: MAX_ACTION_TURNS 까지 ACTION 유지**

```kotlin
// 수정안
companion object {
    const val MAX_ACTION_TURNS = 3  // ACTION 단계 최대 3회
}

// 문법 선택 로직 변경
val isLastActionTurn = totalToolCalls >= MAX_ACTION_TURNS
val lastToolWasNotify = lastToolName == "notify_user"
val grammar = when {
    lastToolWasNotify -> break  // notify_user 호출 시 루프 종료
    isLastActionTurn -> REPORT_GRAMMAR.trim()  // ACTION 횟수 초과 시 REPORT 강제
    else -> ACTION_GRAMMAR.trim()  // 계속 ACTION 허용
}
```

**수정된 GBNF ACTION 문법 (notify_user 포함):**
```
root        ::= tool-call | no-action
tool-call   ::= "<tool_call>\n" tool-json "\n</tool_call>"
no-action   ::= "NO_ACTION"
tool-json   ::= "{\"name\": \"" action-name "\", \"arguments\": " arguments "}"
action-name ::= "shell" | "shell_bg" | "shell_check" | "shell_kill" |
                "file_read" | "file_write" |
                "memory_read" | "memory_update" |
                "task_add" | "task_complete" |
                "notify_user" |
                "watch_emotion" | "watch_gaze" | "watch_effect"
```

**수정된 루프 흐름:**
```
Turn 1: ACTION → shell("apt install python3")
Turn 2: ACTION → shell("python3 script.py")
Turn 3: ACTION → watch_emotion(HAPPY)
Turn 4: ACTION → notify_user("완료!")  ← 루프 종료
```

이렇게 하면:
- `notify_user`를 ACTION 문법에 포함
- `notify_user` 호출 시 루프 즉시 종료 (현재와 동일)
- REPORT 문법 자체를 제거 (단순화)
- MAX_ACTION_TURNS 제한으로 무한 루프 방지

### 8.4 전체 2-B 파이프라인 시퀀스 (최종)

```
                         2-B 도구/샌드박스 파이프라인

[1] 트리거 발생
     ├── 사용자 채팅 → EventBus.UserChat
     ├── 센서 임계치 → SensorTriggerEvaluator → EventBus
     └── 하트비트 (3분 타임아웃)

[2] AgentController 이벤트 수신
     ├── setState(THINKING)
     └── AiboLifeEngine → watch: CURIOUS

[3] Context 판별기 (새 아키텍처)
     ├── "도구 필요" → Yi 모델로 라우팅 (2-B)
     └── "텍스트만" → Qwen 모델로 라우팅 (2-A)

[4] AgenticLoop.run() (Yi 모델)
     ├── buildSystemPrompt() (강화된 프롬프트)
     ├── buildPrompt() (ChatML + 슬라이딩 윈도우)
     │
     ├── [Turn 1: ACTION]
     │   ├── LLM 추론 (GBNF 제약)
     │   ├── ToolCallParser.parse()
     │   ├── ToolRouter.execute()
     │   ├── setState(ACTING) → watch: STAR
     │   └── 도구 결과 → 히스토리에 추가
     │
     ├── [Turn 2: ACTION] (다단계 허용)
     │   ├── 이전 결과 기반 추가 도구 호출
     │   └── 또는 watch_emotion 호출
     │
     ├── [Turn N: notify_user 호출 → 루프 종료]
     │   ├── 사용자에게 결과 전달 (채팅 + 노티)
     │   └── watch_effect(VIBRATE, success/error)
     │
     └── [MAX_ACTION_TURNS 초과 → REPORT 강제]
         └── REPORT_GRAMMAR로 notify_user 강제

[5] 결과 처리
     ├── 메모리 기록 (EpisodicMemory)
     ├── 작업 상태 업데이트 (TaskQueue)
     ├── setState(IDLE)
     └── AiboLifeEngine → watch: autoRevert

[6] 백그라운드 작업 관리
     ├── [하트비트] → shell_check 자동 체크
     ├── [완료 감지] → notify_user + HAPPY + VIBRATE
     └── [실패 감지] → 재시도 또는 알림
```

---

## 부록: 시나리오 요약 표

### A. 사용자 요청 시나리오 (12개)

| # | 시나리오 | 주요 도구 | 워치 감정 흐름 |
|---|---------|----------|--------------|
| A-1 | 다운로드 폴더 정리 | shell | CURIOUS→STAR→HAPPY |
| A-2 | 큰 파일 찾기 | shell | CURIOUS→STAR→HAPPY |
| A-3 | 파이썬 프로그램 작성 | file_write, shell | CURIOUS→STAR→STAR→HAPPY |
| A-4 | 코드 실행 | shell | CURIOUS→STAR→HAPPY |
| A-5 | 디스크 사용량 확인 | shell | CURIOUS→STAR→HAPPY/SURPRISED |
| A-6 | URL 내용 가져오기 | shell (+apt) | CURIOUS→STAR→HAPPY |
| A-7 | 서버 핑 | shell | CURIOUS→STAR→HAPPY/SAD |
| A-8 | CSV 분석 | shell (python3) | CURIOUS→STAR→HAPPY |
| A-9 | 이메일 주소 추출 | shell (grep) | CURIOUS→STAR→HAPPY |
| A-10 | Node.js 환경 설정 | shell_bg, shell_check | CURIOUS→STAR→...→HAPPY |
| A-11 | 프로젝트 백업 | shell_bg, task_add | CURIOUS→STAR→...→HAPPY |
| A-12 | 파일 다운로드 | shell_bg, task_add | CURIOUS→STAR→...→HAPPY |

### B. 센서 트리거 시나리오 (7개)

| # | 시나리오 | 센서 임계치 | 주요 도구 | 워치 감정 |
|---|---------|-----------|----------|----------|
| B-1 | 심박수 급등 | HR > 140 또는 +30bpm | shell (로그) | SURPRISED |
| B-2 | 장시간 미움직임 | 정지 30분+ | memory_read, shell | CURIOUS |
| B-3 | 수면 감지/기상 | HR<55+밤 / HR>65+아침 | shell (python3) | SLEEPY→HAPPY |
| B-4 | 충전 시작 | isCharging 전환 | shell (정리) | HAPPY |
| B-5 | 걷기 목표 달성 | 누적 30분 | shell (분석) | STAR |
| B-6 | 배터리 위험 | batteryLevel < 15 | shell (로그) | SAD |
| B-7 | 급격한 움직임 | shake + HR 급등 | shell (로그) | SURPRISED |

### C. 하트비트 시나리오 (7개)

| # | 시나리오 | 조건 | 주요 도구 | 워치 감정 |
|---|---------|------|----------|----------|
| C-1 | 미완료 작업 체크 | pending 작업 존재 | shell_check | STAR→HAPPY |
| C-2 | 센서 로그 분석 | 로그 축적 | shell (python3) | CURIOUS |
| C-3 | 시스템 정리 | 30분 주기 | shell (find/rm) | (무감정) |
| C-4 | 자기 학습 | 대화 20회+ | memory_read/update | (무감정) |
| C-5 | 환경 모니터링 | 주기적 | shell (df) | SURPRISED/없음 |
| C-6 | 실패 복구 | failed 작업 존재 | shell (재시도) | HAPPY/SAD |
| C-7 | 일일 요약 | 23시~00시 | shell (python3) | SLEEPY |

**총 시나리오 수: 26개** (A: 12개 + B: 7개 + C: 7개)

---

## 결론

AIBO의 2-B 도구/샌드박스 파이프라인은 현재 `AgenticLoop`의 ACTION/REPORT 2단계 구조를 기반으로 동작하며, 다음 핵심 개선이 필요하다:

1. **다단계 ACTION 지원** (P0): 도구 1회 호출 후 REPORT 전환 → MAX_ACTION_TURNS까지 ACTION 유지
2. **시스템 프롬프트 강화** (P0): 샌드박스 활용 범위, 센서 자율 행동, 하트비트 가이드 구체화
3. **센서 → LLM 트리거** (P1): AiboLifeEngine의 규칙 기반 반응과 LLM 자율 판단의 명확한 역할 분리
4. **워치 미연결 큐잉** (P2): 감정 명령 큐잉으로 재연결 시 최신 감정 전달
5. **백그라운드 작업 완료 감지** (P2): 하트비트 의존 → EventBus 기반 실시간 감지

현재 시스템의 강점은 GBNF 문법 제약으로 LLM 출력을 안정적으로 제어하는 구조이며, 이를 유지하면서 다단계 도구 체이닝을 지원하면 26개 시나리오를 모두 구현할 수 있다.
