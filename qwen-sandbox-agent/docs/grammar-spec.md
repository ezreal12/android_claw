# GBNF Grammar 명세

> 작성일: 2026-04-07
> 대상: qwen-sandbox-agent (Plan-then-Execute 아키텍처)
> 모델: Qwen3-4B Q4_0, 컨텍스트 8192 토큰
> 관련 문서: [도구 인터페이스 + 출력 제한 명세](tool-spec.md)

---

## 1. 개요

qwen-sandbox-agent는 2종의 GBNF Grammar로 3가지 출력 형식을 제어한다.

| Grammar | 용도 | 사용 시점 | 출력 형식 |
|---------|------|----------|----------|
| **PLAN_GRAMMAR** | 계획 추론 | 사용자 요청 수신 직후 | `<plan>[...]</plan>` |
| **ACTION_GRAMMAR** | 스텝 실행 | 미니 에이전틱 루프 내 | `<tool_call>...</tool_call>` 또는 `<step_done>...</step_done>` |

> 기존 npu-llm-sample: ACTION_GRAMMAR + REPORT_GRAMMAR (2종)
> 새 아키텍처: PLAN_GRAMMAR + ACTION_GRAMMAR (2종), 3가지 출력 형식 커버

---

## 2. 공통 JSON 규칙

모든 Grammar에서 공유하는 JSON 파싱 기본 규칙이다.

```gbnf
# ── 공통 JSON 규칙 ──────────────────────────────────────────────
arguments   ::= "{" ws members ws "}"
members     ::= pair ( "," ws pair )*
pair        ::= ws string ws ":" ws value
value       ::= string | number | "true" | "false" | "null" | object | array
string      ::= "\"" chars "\""
chars       ::= char*
char        ::= [^\x00-\x1f"\\] | "\\" escape
escape      ::= ["\\/bfnrt] | "u" hexchar hexchar hexchar hexchar
hexchar     ::= [0-9a-fA-F]
number      ::= "-"? [0-9]+ ( "." [0-9]+ )?
object      ::= "{" ws ( members )? ws "}"
array       ::= "[" ws ( value ( "," ws value )* )? ws "]"
ws          ::= [ \t\n]*
```

### 기존 npu-llm-sample 대비 변경 사항

| 항목 | 기존 | 신규 | 이유 |
|------|------|------|------|
| `char` | `[^"\\]` | `[^\x00-\x1f"\\]` | 제어 문자(0x00-0x1f) 명시적 차단, UTF-8 유니코드 전 범위 허용 |
| `escape` | `["\\nrt/]` | `["\\/bfnrt] \| "u" hexchar{4}` | `\b`, `\f` 추가 + `\uXXXX` 유니코드 이스케이프 지원 |
| `pair` | `"\"" chars "\"" ws ":" ws value` | `string ws ":" ws value` | 키도 `string` 규칙 재사용으로 일관성 확보 |

### 유니코드 지원 상세

`char ::= [^\x00-\x1f"\\]` 규칙의 동작:

- **차단**: ASCII 제어 문자 (0x00~0x1f), 큰따옴표(`"`), 백슬래시(`\`)
- **허용**: ASCII 출력 가능 문자 (0x20~0x7e) + 모든 UTF-8 멀티바이트 시퀀스 (0x80~)
- llama.cpp의 GBNF 엔진은 `[^\x00-\x1f"\\]`에서 0x80 이상 바이트를 자동 통과시키므로, 한국어/중국어/일본어 등 유니코드 문자가 자연스럽게 허용됨
- 추가로 `\uXXXX` 이스케이프를 통한 유니코드 표현도 지원

---

## 3. PLAN_GRAMMAR -- 계획 추론용

### 3.1 전체 Grammar 코드

```gbnf
# ── PLAN_GRAMMAR ────────────────────────────────────────────────
# 용도: 사용자 요청을 분석하여 실행 계획(스텝 목록)을 JSON으로 생성
# 출력 형식: <plan>[{"step":1,"task":"..."}, ...]</plan>
# 스텝 수: 1~10개 (프롬프트에서 지시, Grammar에서는 1개 이상 강제)
# ────────────────────────────────────────────────────────────────

root        ::= "<plan>" ws plan-array ws "</plan>"
plan-array  ::= "[" ws step ( "," ws step )* ws "]"
step        ::= "{" ws step-key ws "," ws task-key ws "}"
step-key    ::= "\"step\"" ws ":" ws [0-9]+
task-key    ::= "\"task\"" ws ":" ws string

# ── JSON 공통 규칙 ──────────────────────────────────────────────
string      ::= "\"" chars "\""
chars       ::= char*
char        ::= [^\x00-\x1f"\\] | "\\" escape
escape      ::= ["\\/bfnrt] | "u" hexchar hexchar hexchar hexchar
hexchar     ::= [0-9a-fA-F]
ws          ::= [ \t\n]*
```

### 3.2 설계 결정 근거

1. **`step-key` 값이 `[0-9]+`인 이유**: 스텝 번호에 음수/소수점이 불필요하므로 양의 정수만 허용.
2. **스텝 수 제한을 Grammar에서 강제하지 않는 이유**: GBNF는 정규 문법이므로 "최대 10개" 카운팅 제약 표현 불가. 시스템 프롬프트에서 "최대 10스텝" 지시 + 파서에서 10개 초과 시 잘라냄.
3. **`<plan>` 태그 사용 이유**: 자유 텍스트와 구조화 출력의 명확한 경계 제공.

### 3.3 예시 출력

#### 정상: 다중 스텝

```
<plan>
[{"step": 1, "task": "nginx 패키지 설치 상태 확인"},
 {"step": 2, "task": "apt update 후 nginx 설치"},
 {"step": 3, "task": "nginx.conf 설정 파일 수정"},
 {"step": 4, "task": "nginx 서비스 재시작 및 상태 확인"}]
</plan>
```

#### 정상: 단일 스텝 (단순 질문)

```
<plan>
[{"step": 1, "task": "현재 디렉토리 경로 확인"}]
</plan>
```

#### 엣지: 유니코드 + 이스케이프 혼합

```
<plan>
[{"step": 1, "task": "config.json에서 \"server\" 키 값 확인"},
 {"step": 2, "task": "경로 /tmp/데이터 디렉토리 생성"}]
</plan>
```

#### 엣지: 긴 task 텍스트

```
<plan>
[{"step": 1, "task": "시스템의 /etc/apt/sources.list 파일을 열어 현재 설정된 패키지 저장소 목록을 확인하고 필요시 미러 서버 주소를 변경"}]
</plan>
```

---

## 4. ACTION_GRAMMAR -- 스텝 실행용

### 4.1 전체 Grammar 코드

```gbnf
# ── ACTION_GRAMMAR ──────────────────────────────────────────────
# 용도: 스텝 내부에서 도구 호출 또는 스텝 완료 신호 생성
# 분기 1: <tool_call>{"name":"...", "arguments":{...}}</tool_call>
# 분기 2: <step_done>요약 텍스트</step_done>
#
# 도구 목록 변경 시 tool-name 규칙을 수정할 것
# ────────────────────────────────────────────────────────────────

root        ::= tool-call | step-done

# ── 도구 호출 분기 ──────────────────────────────────────────────
tool-call   ::= "<tool_call>" ws tool-json ws "</tool_call>"
tool-json   ::= "{" ws "\"name\"" ws ":" ws "\"" tool-name "\"" ws "," ws "\"arguments\"" ws ":" ws arguments ws "}"
tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep"

# ── 스텝 완료 분기 ──────────────────────────────────────────────
step-done   ::= "<step_done>" summary-text "</step_done>"
summary-text ::= summary-char+
summary-char ::= [^\x00-\x1f<] | "<" [^/] | "</" [^s] | "</s" [^t]

# ── JSON 공통 규칙 ──────────────────────────────────────────────
arguments   ::= "{" ws members ws "}" | "{" ws "}"
members     ::= pair ( "," ws pair )*
pair        ::= ws string ws ":" ws value
value       ::= string | number | "true" | "false" | "null" | object | array
string      ::= "\"" chars "\""
chars       ::= char*
char        ::= [^\x00-\x1f"\\] | "\\" escape
escape      ::= ["\\/bfnrt] | "u" hexchar hexchar hexchar hexchar
hexchar     ::= [0-9a-fA-F]
number      ::= "-"? [0-9]+ ( "." [0-9]+ )?
object      ::= "{" ws ( members )? ws "}"
array       ::= "[" ws ( value ( "," ws value )* )? ws "]"
ws          ::= [ \t\n]*
```

### 4.2 설계 결정 근거

1. **`arguments`에 빈 객체 허용**: `"{" ws "}"` 분기 추가로, 인자 없는 도구 호출 허용 (향후 확장용).
2. **`summary-text`의 `</step_done>` 조기 종료 방지**: `summary-char` 규칙에서 `</st`로 시작하는 시퀀스를 차단. 네거티브 룩어헤드의 GBNF 근사 구현.
3. **도구 이름 리터럴 고정**: 존재하지 않는 도구 호출이 구조적으로 불가능. 새 도구 추가 시 `tool-name` 규칙에 리터럴 추가 필요.
4. **태그 내 줄바꿈 유연성**: `ws` 규칙이 `\n`을 포함하므로, 태그와 JSON 사이 줄바꿈 유무 모두 허용.

### 4.3 예시 출력

#### 정상: shell 도구 호출

```
<tool_call>
{"name": "shell", "arguments": {"command": "ls -la /etc/nginx/"}}
</tool_call>
```

#### 정상: file_read (줄 범위 지정)

```
<tool_call>
{"name": "file_read", "arguments": {"path": "/etc/nginx/nginx.conf", "start_line": 1, "end_line": 50}}
</tool_call>
```

#### 정상: file_write

```
<tool_call>
{"name": "file_write", "arguments": {"path": "/tmp/test.sh", "content": "#!/bin/bash\necho \"Hello World\"\nexit 0"}}
</tool_call>
```

#### 정상: grep

```
<tool_call>
{"name": "grep", "arguments": {"pattern": "server_name", "path": "/etc/nginx/nginx.conf"}}
</tool_call>
```

#### 정상: file_info

```
<tool_call>
{"name": "file_info", "arguments": {"path": "/etc/nginx/nginx.conf"}}
</tool_call>
```

#### 정상: step_done

```
<step_done>nginx 1.24.0 설치 완료. 설정파일 경로: /etc/nginx/nginx.conf, 포트 80 리스닝 확인됨.</step_done>
```

#### 엣지: command에 중괄호

```
<tool_call>
{"name": "shell", "arguments": {"command": "awk '{print $1}' /var/log/syslog | head -5"}}
</tool_call>
```

> 중괄호는 JSON 문자열 내부에서 이스케이프 없이 사용 가능. `char` 규칙에서 `{`, `}`는 차단 대상이 아님. JSON 파서가 `"` 기준으로 문자열 경계를 판별하므로 충돌 없음.

#### 엣지: command에 큰따옴표

```
<tool_call>
{"name": "shell", "arguments": {"command": "echo \"hello world\" > /tmp/out.txt"}}
</tool_call>
```

> `\"` 이스케이프로 표현. `escape ::= ["\\/bfnrt]` 규칙에 의해 허용.

#### 엣지: step_done에 한국어 + 특수문자

```
<step_done>파일 /tmp/결과.txt 에 총 3건의 데이터를 기록함 (크기: 1.2KB)</step_done>
```

---

## 5. Grammar 통합 흐름

Plan-then-Execute 아키텍처에서 Grammar가 사용되는 전체 흐름:

```
사용자 입력: "nginx를 설치하고 포트 8080으로 설정해줘"
    |
    v
[LLM 호출 #1] -- PLAN_GRAMMAR 적용
    |  출력:
    |    <plan>
    |    [{"step": 1, "task": "nginx 패키지 설치"},
    |     {"step": 2, "task": "nginx.conf 포트를 8080으로 수정"},
    |     {"step": 3, "task": "nginx 재시작 및 확인"}]
    |    </plan>
    |
    v 스텝 1 시작
[LLM 호출 #2] -- ACTION_GRAMMAR 적용
    |  출력:
    |    <tool_call>
    |    {"name": "shell", "arguments": {"command": "apt install -y nginx"}}
    |    </tool_call>
    |
    v 도구 실행 -> 결과를 컨텍스트에 추가
[LLM 호출 #3] -- ACTION_GRAMMAR 적용
    |  출력:
    |    <step_done>nginx 1.24.0 설치 완료</step_done>
    |
    v 스텝 1 완료, 요약만 전달 -> 스텝 2 시작
[LLM 호출 #4] -- ACTION_GRAMMAR 적용
    |  출력:
    |    <tool_call>
    |    {"name": "file_read", "arguments": {"path": "/etc/nginx/nginx.conf"}}
    |    </tool_call>
    |
    v ... (반복)
```

---

## 6. 새 도구 추가 가이드

| 순번 | 수정 위치 | 수정 내용 |
|------|----------|----------|
| 1 | ACTION_GRAMMAR `tool-name` | 새 도구명 리터럴 추가 (예: `\| "http_fetch"`) |
| 2 | `Tool` 인터페이스 구현 | 새 Kotlin 클래스 작성 |
| 3 | `ToolRouter` | 새 도구 인스턴스 등록 |
| 4 | 시스템 프롬프트 | 도구 설명 + parametersSchema 추가 |
| 5 | `OutputTruncator` 호출부 | 잘라내기 전략 적용 |
| 6 | `tool-spec.md` | 도구 스키마 추가 |

```gbnf
# 변경 전:
tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep"

# 변경 후 (http_fetch 추가):
tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep" | "http_fetch"
```

---

## 7. 기존 npu-llm-sample 대비 차이 요약

| 항목 | npu-llm-sample | qwen-sandbox-agent |
|------|---------------|-------------------|
| Grammar 수 | 2종 (ACTION + REPORT) | 2종 (PLAN + ACTION), 3가지 출력 형식 |
| 계획 단계 | 없음 (매 턴 도구 선택) | PLAN_GRAMMAR로 사전 계획 |
| 완료 신호 | `notify_user` 도구 | `<step_done>` 태그 |
| 무행동 신호 | `NO_ACTION` 리터럴 | 없음 (계획 단계에서 처리) |
| 유니코드 | `[^"\\]` (암묵적 허용) | `[^\x00-\x1f"\\]` (제어 문자 명시적 차단) |
| 이스케이프 | `["\\nrt/]` | `["\\/bfnrt] \| "u" hexchar{4}` (유니코드 이스케이프 추가) |
| 도구 목록 | shell, shell_bg 등 10종 | shell, file_read 등 5종 (경량화) |
| 잘라내기 | 전역 2000자 | 도구별 차등 적용 (상세: tool-spec.md) |
