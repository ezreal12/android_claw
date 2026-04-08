# Qwen3 시스템 프롬프트 및 프롬프트 템플릿 명세

> 작성일: 2026-04-07
> 대상 모델: Qwen3-4B Q4_0 (enable_thinking=False)
> 아키텍처: Plan-then-Execute
> 컨텍스트: 8192 토큰 (시스템 프롬프트 + 도구 정의 ~800 토큰 이내)

---

## 목차

1. [계획 추론용 프롬프트 (Planning Prompt)](#1-계획-추론용-프롬프트)
2. [스텝 실행용 프롬프트 (Execution Prompt)](#2-스텝-실행용-프롬프트)
3. [사용 예시](#3-사용-예시)
4. [토큰 수 추정](#4-토큰-수-추정)
5. [Qwen3 특화 설정](#5-qwen3-특화-설정)
6. [파싱 규칙](#6-파싱-규칙)

---

## 1. 계획 추론용 프롬프트

### 1.1 시스템 프롬프트 전문

```
당신은 리눅스 샌드박스를 제어하는 에이전트입니다.
사용자 요청을 분석하여 구체적인 작업 스텝을 계획하세요.

사용 가능한 도구:
- shell: 셸 명령 실행
- file_read: 파일 읽기 (줄 범위 지정 가능)
- file_write: 파일 생성/수정
- file_info: 파일 메타데이터 조회
- grep: 패턴 검색

규칙:
1. 각 스텝은 독립적으로 실행 가능한 단위로 분리
2. 최소 1개, 최대 10개 스텝
3. 이전 스텝 결과에 의존하는 경우 task에 명시
4. <plan>[...]</plan> 형식으로 출력

출력 형식:
<plan>
[{"step":1,"task":"작업 설명"},{"step":2,"task":"작업 설명"}]
</plan>
```

### 1.2 ChatML 프롬프트 구조

```
<|im_start|>system
{시스템 프롬프트}
<|im_end|>
<|im_start|>user
{사용자 요청}
<|im_end|>
<|im_start|>assistant
```

### 1.3 PLAN_GRAMMAR (GBNF)

```gbnf
root        ::= "<plan>\n" plan-json "\n</plan>"
plan-json   ::= "[" ws step (ws "," ws step)* ws "]"
step        ::= "{\"step\":" ws number ",\"task\":\"" task-text "\"}"
task-text   ::= [^"\\]+ 
number      ::= [1-9] [0-9]?
ws          ::= [ \t\n]*
```

---

## 2. 스텝 실행용 프롬프트

### 2.1 시스템 프롬프트 전문

```
당신은 주어진 작업 스텝을 실행하는 에이전트입니다.
도구를 사용하여 스텝을 완료하세요.

# Tools

You have access to the following functions:

<tools>
{"type":"function","function":{"name":"shell","description":"셸 명령 실행","parameters":{"type":"object","properties":{"command":{"type":"string","description":"실행할 명령어"}},"required":["command"]}}}
{"type":"function","function":{"name":"file_read","description":"파일 읽기","parameters":{"type":"object","properties":{"path":{"type":"string","description":"파일 경로"},"start_line":{"type":"integer","description":"시작 줄 (선택)"},"end_line":{"type":"integer","description":"끝 줄 (선택)"}},"required":["path"]}}}
{"type":"function","function":{"name":"file_write","description":"파일 쓰기","parameters":{"type":"object","properties":{"path":{"type":"string","description":"파일 경로"},"content":{"type":"string","description":"작성할 내용"}},"required":["path","content"]}}}
{"type":"function","function":{"name":"file_info","description":"파일 정보 조회","parameters":{"type":"object","properties":{"path":{"type":"string","description":"파일 경로"}},"required":["path"]}}}
{"type":"function","function":{"name":"grep","description":"패턴 검색","parameters":{"type":"object","properties":{"pattern":{"type":"string","description":"검색 패턴"},"path":{"type":"string","description":"검색 경로"}},"required":["pattern","path"]}}}
</tools>

규칙:
1. 도구 호출: <tool_call>{"name":"도구명","arguments":{...}}</tool_call>
2. 한번에 1개 도구만 호출
3. 도구 결과를 확인하고 필요하면 추가 호출
4. 스텝 완료 시: <step_done>요약</step_done>
5. 현재 스텝이 완전히 완료되었을 때만 step_done 출력
```

### 2.2 ChatML 프롬프트 구조 - 초기 호출

```
<|im_start|>system
{시스템 프롬프트 + 도구 정의}
<|im_end|>
<|im_start|>user
현재 계획:
[{"step":1,"task":"..."},{"step":2,"task":"..."}]

이전 스텝 결과:
(없음)

현재 스텝: 스텝 1 - {task 내용}
<|im_end|>
<|im_start|>assistant
```

### 2.3 ChatML 프롬프트 구조 - 도구 결과 후 계속 실행

```
<|im_start|>system
{시스템 프롬프트 + 도구 정의}
<|im_end|>
<|im_start|>user
현재 계획:
[{"step":1,"task":"..."},{"step":2,"task":"..."}]

이전 스텝 결과:
- 스텝 1: nginx 설치 완료

현재 스텝: 스텝 2 - {task 내용}
<|im_end|>
<|im_start|>assistant
<tool_call>
{"name":"shell","arguments":{"command":"cat /etc/nginx/nginx.conf"}}
</tool_call>
<|im_end|>
<|im_start|>user
<tool_response>
[도구 결과: shell]
worker_processes auto;
events { worker_connections 1024; }
http { ... }
</tool_response>
<|im_end|>
<|im_start|>assistant
```

### 2.4 ACTION_GRAMMAR (GBNF)

```gbnf
root        ::= tool-call | step-done
tool-call   ::= "<tool_call>\n" tool-json "\n</tool_call>"
step-done   ::= "<step_done>" summary-text "</step_done>"
tool-json   ::= "{\"name\":\"" tool-name "\",\"arguments\":" arguments "}"
tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep"
arguments   ::= "{" ws members ws "}"
members     ::= pair ( "," ws pair )*
pair        ::= ws "\"" chars "\"" ws ":" ws value
value       ::= string | number | "true" | "false" | "null" | object | array
string      ::= "\"" chars "\""
chars       ::= char*
char        ::= [^"\\] | "\\" escape
escape      ::= ["\\nrt/]
number      ::= "-"? [0-9]+ ( "." [0-9]+ )?
object      ::= "{" ws ( members )? ws "}"
array       ::= "[" ws ( value ( "," ws value )* )? ws "]"
ws          ::= [ \t\n]*
summary-text ::= [^<]+
```

---

## 3. 사용 예시

### 3.1 계획 추론 예시

**입력:**

```
<|im_start|>system
당신은 리눅스 샌드박스를 제어하는 에이전트입니다.
사용자 요청을 분석하여 구체적인 작업 스텝을 계획하세요.

사용 가능한 도구:
- shell: 셸 명령 실행
- file_read: 파일 읽기 (줄 범위 지정 가능)
- file_write: 파일 생성/수정
- file_info: 파일 메타데이터 조회
- grep: 패턴 검색

규칙:
1. 각 스텝은 독립적으로 실행 가능한 단위로 분리
2. 최소 1개, 최대 10개 스텝
3. 이전 스텝 결과에 의존하는 경우 task에 명시
4. <plan>[...]</plan> 형식으로 출력

출력 형식:
<plan>
[{"step":1,"task":"작업 설명"},{"step":2,"task":"작업 설명"}]
</plan>
<|im_end|>
<|im_start|>user
nginx를 설치하고 포트 8080으로 설정해줘
<|im_end|>
<|im_start|>assistant
```

**기대 출력:**

```
<plan>
[{"step":1,"task":"apt update 후 nginx 패키지 설치"},{"step":2,"task":"nginx.conf에서 listen 포트를 8080으로 변경"},{"step":3,"task":"nginx 설정 검증 및 서비스 재시작"}]
</plan>
```

### 3.2 스텝 실행 예시 - 도구 호출

**입력:**

```
<|im_start|>system
당신은 주어진 작업 스텝을 실행하는 에이전트입니다.
도구를 사용하여 스텝을 완료하세요.

# Tools
... (도구 정의 생략)

규칙:
1. 도구 호출: <tool_call>{"name":"도구명","arguments":{...}}</tool_call>
2. 한번에 1개 도구만 호출
3. 도구 결과를 확인하고 필요하면 추가 호출
4. 스텝 완료 시: <step_done>요약</step_done>
5. 현재 스텝이 완전히 완료되었을 때만 step_done 출력
<|im_end|>
<|im_start|>user
현재 계획:
[{"step":1,"task":"apt update 후 nginx 패키지 설치"},{"step":2,"task":"nginx.conf에서 listen 포트를 8080으로 변경"},{"step":3,"task":"nginx 설정 검증 및 서비스 재시작"}]

이전 스텝 결과:
(없음)

현재 스텝: 스텝 1 - apt update 후 nginx 패키지 설치
<|im_end|>
<|im_start|>assistant
```

**기대 출력 (1차 - 도구 호출):**

```
<tool_call>
{"name":"shell","arguments":{"command":"apt update && apt install -y nginx"}}
</tool_call>
```

**도구 결과 피드백 후 입력:**

```
<|im_start|>user
<tool_response>
[도구 결과: shell]
Hit:1 http://archive.ubuntu.com/ubuntu jammy InRelease
...
Setting up nginx (1.24.0-2) ...
</tool_response>
<|im_end|>
<|im_start|>assistant
```

**기대 출력 (2차 - 스텝 완료):**

```
<step_done>nginx 1.24.0 설치 완료</step_done>
```

### 3.3 스텝 실행 예시 - 적응형 실행 (추가 도구 호출)

스텝 2에서 파일 읽기 후 수정이 필요한 경우:

**기대 출력 (1차):**

```
<tool_call>
{"name":"file_read","arguments":{"path":"/etc/nginx/nginx.conf"}}
</tool_call>
```

**도구 결과 피드백 후 기대 출력 (2차):**

```
<tool_call>
{"name":"grep","arguments":{"pattern":"listen","path":"/etc/nginx/sites-enabled/default"}}
</tool_call>
```

**도구 결과 피드백 후 기대 출력 (3차):**

```
<tool_call>
{"name":"shell","arguments":{"command":"sed -i 's/listen 80/listen 8080/g' /etc/nginx/sites-enabled/default"}}
</tool_call>
```

**도구 결과 피드백 후 기대 출력 (4차 - 스텝 완료):**

```
<step_done>nginx listen 포트를 80에서 8080으로 변경 완료 (/etc/nginx/sites-enabled/default)</step_done>
```

### 3.4 file_write 도구 사용 예시

```
<tool_call>
{"name":"file_write","arguments":{"path":"/home/user/hello.py","content":"print('Hello, World!')\n"}}
</tool_call>
```

### 3.5 file_info 도구 사용 예시

```
<tool_call>
{"name":"file_info","arguments":{"path":"/etc/nginx/nginx.conf"}}
</tool_call>
```

**도구 결과:**

```
<tool_response>
[도구 결과: file_info]
크기: 1482바이트, 권한: 644, 줄 수: 42, 수정일: 2026-04-07 10:30:00
</tool_response>
```

---

## 4. 토큰 수 추정

### 4.1 계획 추론용 시스템 프롬프트

| 구성 요소 | 한국어 글자 수 | 추정 토큰 수 |
|-----------|-------------|-------------|
| 역할 정의 | ~25자 | ~30 |
| 도구 목록 요약 | ~70자 | ~80 |
| 규칙 (4개) | ~100자 | ~120 |
| 출력 형식 예시 | ~80자 | ~90 |
| **합계** | **~275자** | **~320** |

### 4.2 스텝 실행용 시스템 프롬프트

| 구성 요소 | 글자/바이트 수 | 추정 토큰 수 |
|-----------|-------------|-------------|
| 역할 정의 | ~30자 | ~35 |
| 도구 정의 (JSON 5개) | ~850바이트 | ~280 |
| 규칙 (5개) | ~120자 | ~140 |
| **합계** | **~1000바이트** | **~455** |

### 4.3 전체 프롬프트 토큰 배분 (8192 토큰 기준)

```
컨텍스트 배분:

[계획 추론 호출]
  시스템 프롬프트:          ~320 토큰
  사용자 요청:             ~100 토큰 (일반적 요청)
  생성 영역:              ~500 토큰 (계획 JSON)
  합계:                   ~920 토큰

[스텝 실행 호출]
  시스템 프롬프트 + 도구:   ~455 토큰  (KV 캐시 prefix 보존)
  현재 계획 (JSON):        ~200 토큰
  이전 스텝 요약들:         ~400 토큰  (스텝당 ~100자 요약)
  현재 스텝 컨텍스트:       ~2800 토큰
    ├ 스텝 지시:              ~100 토큰
    ├ 적응형 실행 히스토리:     ~1200 토큰 (최근 2-3턴 상세)
    └ 최신 도구 출력:          ~1500 토큰 (머리+꼬리 잘라내기)
  생성 영역 (출력 예약):    ~2000 토큰
  안전 마진:              ~2337 토큰
  합계:                   ~8192 토큰
```

### 4.4 토큰 예산 준수 확인

| 항목 | 목표 | 실측 추정 | 상태 |
|------|------|----------|------|
| 계획용 시스템 프롬프트 | 800 이내 | ~320 | 충분 |
| 실행용 시스템 프롬프트 + 도구 | 800 이내 | ~455 | 충분 |
| 스텝 실행 전체 (최대) | 8192 이내 | ~5855 (마진 제외) | 충분 |

---

## 5. Qwen3 특화 설정

### 5.1 생성 파라미터

| 파라미터 | 값 | 이유 |
|---------|-----|------|
| temperature | 0.7 | Non-thinking 모드 권장값 |
| top_p | 0.8 | Non-thinking 모드 권장값 |
| repetition_penalty | 1.05 | 무한 반복 방지 |
| enable_thinking | False | Tool calling 안정성 (thinking 모드에서 stopwords 오작동 방지) |
| max_tokens | 계획: 512, 실행: 256 | 계획은 길 수 있음, 도구 호출은 짧음 |

### 5.2 금지 설정

| 설정 | 이유 |
|------|------|
| temperature=0 (greedy) | 무한 반복 유발 (Qwen3 공식 문서 경고) |
| enable_thinking=True + tool calling | `<think>` 내부에서 stopwords 출력으로 예기치 않은 도구 호출 발생 |

### 5.3 ChatML 형식 규칙

```
토큰 매핑:
  <|im_start|> = 시작 토큰
  <|im_end|>   = 종료 토큰

역할:
  system    = 시스템 지시
  user      = 사용자 입력 + 도구 결과 피드백
  assistant = 모델 출력 (도구 호출 또는 step_done)

도구 결과 전달:
  user 역할로 <tool_response>...</tool_response> 래핑하여 전달
  (Qwen3 chat template에 tool 역할이 있으나, 
   on-device 직접 프롬프트 구성 시 user 역할로 통일하여 단순화)
```

### 5.4 KV 캐시 활용

```
시스템 프롬프트는 모든 호출에서 동일하므로 KV 캐시 prefix로 보존 가능.

[계획 호출] 시스템 프롬프트 (~320 토큰) → 캐시 저장
[스텝 1]   시스템 프롬프트 (재사용) + 스텝 컨텍스트
[스텝 1 계속] 시스템 프롬프트 (재사용) + 확장된 컨텍스트
[스텝 2]   시스템 프롬프트 (재사용) + 새 스텝 컨텍스트

주의: 계획용과 실행용 시스템 프롬프트가 다르므로,
      Phase 전환 시 KV 캐시를 스텝 실행용으로 교체해야 함.
```

---

## 6. 파싱 규칙

### 6.1 계획 출력 파싱

```kotlin
// <plan>...</plan> 태그에서 JSON 배열 추출
fun parsePlan(output: String): List<Step>? {
    val match = Regex("<plan>\\s*(.+?)\\s*</plan>", RegexOption.DOT_MATCHES_ALL)
        .find(output) ?: return null
    val jsonArray = JSONArray(match.groupValues[1])
    return (0 until jsonArray.length()).map { i ->
        val obj = jsonArray.getJSONObject(i)
        Step(obj.getInt("step"), obj.getString("task"))
    }
}
```

### 6.2 스텝 실행 출력 파싱

```kotlin
// 도구 호출 또는 step_done 파싱
fun parseExecution(output: String): ExecutionResult {
    // step_done 확인
    val doneMatch = Regex("<step_done>(.+?)</step_done>", RegexOption.DOT_MATCHES_ALL)
        .find(output)
    if (doneMatch != null) {
        return ExecutionResult.StepDone(doneMatch.groupValues[1].trim())
    }

    // tool_call 확인
    val toolMatch = Regex("<tool_call>\\s*(.+?)\\s*</tool_call>", RegexOption.DOT_MATCHES_ALL)
        .find(output)
    if (toolMatch != null) {
        val json = JSONObject(toolMatch.groupValues[1].trim())
        return ExecutionResult.ToolCall(
            name = json.getString("name"),
            arguments = json.getJSONObject("arguments")
        )
    }

    return ExecutionResult.ParseError(output)
}
```

### 6.3 도구 출력 잘라내기 (머리+꼬리 전략)

```kotlin
fun truncateToolOutput(output: String, maxChars: Int = 1500): String {
    if (output.length <= maxChars) return output
    val headSize = 500
    val tailSize = 1000
    return output.take(headSize) +
        "\n...[${output.length - maxChars}자 생략]...\n" +
        output.takeLast(tailSize)
}
```

### 6.4 Validation Feedback Loop

GBNF grammar로 형식을 강제하되, 파싱 실패 시 피드백 재시도:

```kotlin
// 최대 3회 재시도
for (attempt in 1..3) {
    val output = engine.generate(prompt, config, grammar)
    val result = parseExecution(output)
    if (result !is ExecutionResult.ParseError) return result
    
    // 피드백 추가 후 재시도
    conversationHistory.add("user" to 
        "[시스템] 출력 형식 오류. <tool_call>{...}</tool_call> 또는 <step_done>요약</step_done> 형식으로 출력하세요.")
}
```

---

## 부록: 프롬프트 설계 근거

### A. 왜 계획과 실행을 분리하는가?

1. **컨텍스트 효율성**: 계획 1회 + 스텝별 짧은 컨텍스트로 8192 토큰 내에서 복잡한 작업 수행 가능
2. **오류 격리**: 한 스텝 실패가 전체 작업에 영향을 미치지 않음
3. **적응형 실행**: 스텝 내에서 도구 결과에 따라 추가 행동 가능

### B. 왜 Hermes-style JSON이 아닌 간소화된 JSON 형식인가?

Qwen3 공식 Hermes-style은 `<function=name><parameter=key>value</parameter></function>` 형식이지만, 본 프로젝트에서는 `{"name":"...","arguments":{...}}` JSON 형식을 사용한다.

이유:
1. **GBNF grammar 호환성**: JSON 형식이 GBNF로 정의하기 쉬움
2. **기존 코드 호환**: npu-llm-sample의 ToolCallParser가 JSON 형식 기반
3. **파싱 안정성**: JSON.parse() 한 번으로 파싱 완료
4. **토큰 효율**: XML 태그 중첩보다 JSON이 더 짧음

### C. 왜 도구 결과를 user 역할로 전달하는가?

On-device LLM에서 직접 ChatML 프롬프트를 구성할 때:
- `tool` 역할은 Qwen3 chat template에 존재하지만, Jinja 렌더링 없이 수동 구성 시 `user` 역할이 더 안정적
- `<tool_response>` 태그로 래핑하여 일반 사용자 메시지와 구분
- npu-llm-sample에서도 동일한 패턴 사용 (검증됨)
