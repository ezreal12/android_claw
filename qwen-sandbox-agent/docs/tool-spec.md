# 도구 인터페이스 + 출력 제한 명세

> 작성일: 2026-04-07
> 대상: qwen-sandbox-agent (Plan-then-Execute 아키텍처)
> 관련 문서: [GBNF Grammar 명세](grammar-spec.md)

---

## 1. 도구 인터페이스 (Kotlin)

### 1.1 핵심 인터페이스

```kotlin
package com.example.qwenagent.agent

import org.json.JSONObject

/**
 * 도구 호출 요청. GBNF Grammar의 tool-json에서 파싱된 결과.
 */
data class ToolCall(
    val name: String,
    val arguments: JSONObject
)

/**
 * 도구 실행 결과. output은 잘라내기(truncation)가 적용된 최종 출력.
 */
data class ToolResult(
    val success: Boolean,
    val output: String,       // 잘라내기 적용된 출력
    val rawLength: Int        // 원본 출력 길이 (잘라내기 전)
)

/**
 * 모든 도구가 구현해야 하는 인터페이스.
 *
 * 새 도구 추가 시 체크리스트:
 * 1. 이 인터페이스를 구현하는 클래스 작성
 * 2. ACTION_GRAMMAR의 tool-name 규칙에 리터럴 추가
 * 3. ToolRouter에 등록
 * 4. 시스템 프롬프트의 도구 정의 블록에 추가
 */
interface Tool {
    /** 도구 이름. ACTION_GRAMMAR의 tool-name 리터럴과 정확히 일치해야 함 */
    val name: String

    /** 시스템 프롬프트에 포함될 도구 설명 */
    val description: String

    /** JSON Schema 형태의 파라미터 설명 (시스템 프롬프트에 포함) */
    val parametersSchema: String

    /** 도구 실행. arguments는 GBNF에 의해 유효한 JSON이 보장됨 */
    suspend fun execute(arguments: JSONObject): ToolResult
}
```

### 1.2 기존 npu-llm-sample 대비 변경 사항

| 항목 | 기존 | 신규 | 이유 |
|------|------|------|------|
| `ToolResult.rawLength` | 없음 | 추가 | 잘라내기 적용 여부를 상위 레이어에서 판단 가능 |
| `ToolResult.timedOut` | 있음 | 제거 | 타임아웃은 `success=false` + output 메시지로 표현 |
| `execute` 파라미터명 | `args` | `arguments` | GBNF의 `"arguments"` 키와 명칭 통일 |

---

## 2. 도구별 arguments 스키마

### 2.1 shell

**설명**: proot 샌드박스 내에서 셸 명령을 실행한다.

```json
{
  "type": "object",
  "properties": {
    "command": {
      "type": "string",
      "description": "실행할 셸 명령. 파이프, 리디렉션 등 사용 가능."
    }
  },
  "required": ["command"]
}
```

**입력 예시**:
```json
{"command": "ls -la /home"}
{"command": "cat /etc/passwd | grep root"}
{"command": "apt update && apt install -y curl"}
```

**출력 제한**: 머리 500자 + 꼬리 1000자 (총 상한 1500자)

**출력 예시** (잘라내기 적용):
```
total 48
drwxr-xr-x  2 root root 4096 Apr  7 10:00 .
drwxr-xr-x 18 root root 4096 Apr  7 09:55 ..
-rw-r--r--  1 root root  220 Apr  7 09:55 .bash_logout
[...3542자 생략...]
-rw-r--r--  1 root root  807 Apr  7 09:55 .profile
-rw-r--r--  1 root root    0 Apr  7 10:00 test.txt
```

---

### 2.2 file_read

**설명**: 파일 내용을 읽는다. 선택적으로 줄 범위를 지정할 수 있다.

```json
{
  "type": "object",
  "properties": {
    "path": {
      "type": "string",
      "description": "읽을 파일의 절대 경로"
    },
    "start_line": {
      "type": "integer",
      "description": "읽기 시작 줄 번호 (1-based, 선택적)"
    },
    "end_line": {
      "type": "integer",
      "description": "읽기 종료 줄 번호 (inclusive, 선택적)"
    }
  },
  "required": ["path"]
}
```

**입력 예시**:
```json
{"path": "/etc/nginx/nginx.conf"}
{"path": "/etc/nginx/nginx.conf", "start_line": 10, "end_line": 30}
```

**출력 제한**: 최대 1500자 (머리만 잘라내기)

**출력 형식**: 각 줄에 줄 번호 접두사 포함
```
   1 | user www-data;
   2 | worker_processes auto;
   3 | pid /run/nginx.pid;
```

초과 시:
```
  42 | line 42 content
[...잘림: 총 500줄 중 42줄 표시]
```

---

### 2.3 file_write

**설명**: 파일을 생성하거나 덮어쓴다. 부모 디렉토리가 없으면 자동 생성한다.

```json
{
  "type": "object",
  "properties": {
    "path": {
      "type": "string",
      "description": "쓸 파일의 절대 경로"
    },
    "content": {
      "type": "string",
      "description": "파일에 쓸 내용"
    }
  },
  "required": ["path", "content"]
}
```

**입력 예시**:
```json
{"path": "/tmp/hello.sh", "content": "#!/bin/bash\necho \"Hello\"\n"}
```

**출력 제한**: 성공/실패만 반환 (~50자)

**출력 예시**:
```
OK: /tmp/hello.sh (35 bytes written)
```
```
ERROR: Permission denied: /etc/shadow
```

---

### 2.4 file_info

**설명**: 파일 또는 디렉토리의 메타데이터를 반환한다.

```json
{
  "type": "object",
  "properties": {
    "path": {
      "type": "string",
      "description": "조회할 파일 또는 디렉토리의 절대 경로"
    }
  },
  "required": ["path"]
}
```

**입력 예시**:
```json
{"path": "/etc/nginx/nginx.conf"}
```

**출력 제한**: ~100자

**출력 형식 및 예시**:
```
type=file size=2468 lines=87 perm=-rw-r--r-- modified=2026-04-07T10:00:00
```
```
type=dir entries=12 perm=drwxr-xr-x modified=2026-04-07T09:55:00
```
```
ERROR: No such file: /tmp/nonexistent.txt
```

---

### 2.5 grep

**설명**: 파일 또는 디렉토리 내에서 정규표현식 패턴을 검색한다.

```json
{
  "type": "object",
  "properties": {
    "pattern": {
      "type": "string",
      "description": "검색할 정규표현식 패턴"
    },
    "path": {
      "type": "string",
      "description": "검색 대상 파일 또는 디렉토리의 절대 경로"
    }
  },
  "required": ["pattern", "path"]
}
```

**입력 예시**:
```json
{"pattern": "server_name", "path": "/etc/nginx/nginx.conf"}
{"pattern": "error|warning", "path": "/var/log/"}
```

**출력 제한**: 최대 매칭 10줄

**출력 형식**: `파일경로:줄번호:내용`
```
/etc/nginx/nginx.conf:15:    server_name localhost;
/etc/nginx/nginx.conf:32:    server_name example.com;
```

초과 시:
```
[...총 150건 중 10건 표시]
```

---

## 3. 출력 제한 전략 상세

### 3.1 머리+꼬리 잘라내기 (Head-Tail Truncation)

컨텍스트 윈도우(8192 토큰)를 효율적으로 사용하기 위해, 각 도구의 출력을 제한한다.

```
원본 출력이 상한 초과 시:

+----------------------+
| 머리 (Head)          |  <- 첫 N자 보존 (명령 시작 출력 확인용)
+----------------------+
| [... M자 생략 ...]    |  <- 생략 표시
+----------------------+
| 꼬리 (Tail)          |  <- 마지막 K자 보존 (최종 결과/에러 확인용)
+----------------------+
```

### 3.2 도구별 잘라내기 설정 요약

| 도구 | 전략 | 머리 | 꼬리 | 총 상한 | 근거 |
|------|------|------|------|---------|------|
| **shell** | 머리+꼬리 | 500자 | 1000자 | 1500자 | 끝부분(에러, 최종 결과)이 더 중요 |
| **file_read** | 머리만 | 1500자 | - | 1500자 | 앞부분부터 순서대로 중요 |
| **file_write** | 고정 메시지 | - | - | ~50자 | 성공/실패만 필요 |
| **file_info** | 고정 형식 | - | - | ~100자 | 항상 고정 길이 |
| **grep** | 줄 수 제한 | 10줄 | - | ~1000자 | 처음 10줄만 표시 |

### 3.3 잘라내기 구현 유틸리티 (Kotlin)

```kotlin
object OutputTruncator {

    /**
     * 머리+꼬리 잘라내기 (shell용).
     * @param text 원본 텍스트
     * @param headChars 머리 보존 글자 수
     * @param tailChars 꼬리 보존 글자 수
     */
    fun headTail(text: String, headChars: Int, tailChars: Int): String {
        val maxChars = headChars + tailChars
        if (text.length <= maxChars) return text

        val omitted = text.length - maxChars
        return text.take(headChars) +
               "\n[...${omitted}자 생략...]\n" +
               text.takeLast(tailChars)
    }

    /**
     * 머리만 잘라내기 (file_read용).
     * @param text 원본 텍스트
     * @param maxChars 최대 글자 수
     * @param totalLines 원본 총 줄 수
     * @param shownLines 표시된 줄 수
     */
    fun headOnly(
        text: String,
        maxChars: Int,
        totalLines: Int = 0,
        shownLines: Int = 0
    ): String {
        if (text.length <= maxChars) return text

        val suffix = if (totalLines > 0) {
            "\n[...잘림: 총 ${totalLines}줄 중 ${shownLines}줄 표시]"
        } else {
            "\n[...${text.length - maxChars}자 잘림]"
        }
        return text.take(maxChars) + suffix
    }

    /**
     * 줄 수 제한 잘라내기 (grep용).
     * @param lines 매칭된 줄 목록
     * @param maxLines 최대 줄 수
     * @param totalMatches 전체 매칭 수
     */
    fun limitLines(
        lines: List<String>,
        maxLines: Int,
        totalMatches: Int
    ): String {
        val shown = lines.take(maxLines)
        val result = shown.joinToString("\n")
        return if (totalMatches > maxLines) {
            result + "\n[...총 ${totalMatches}건 중 ${maxLines}건 표시]"
        } else {
            result
        }
    }
}
```

### 3.4 도구별 잘라내기 적용 예시

**shell -- 대용량 출력**:
```
# 원본: find / -type f (50000자 출력)
# 적용 후:
/bin/bash
/bin/cat
/bin/chmod
... (머리 500자)
[...48500자 생략...]
/var/log/syslog
/var/log/auth.log
/var/log/kern.log
... (꼬리 1000자)
```

**file_read -- 대형 파일**:
```
# 원본: 500줄 파일, start_line/end_line 미지정, 1500자 초과
   1 | line 1 content
   2 | line 2 content
   ...
  42 | line 42 content
[...잘림: 총 500줄 중 42줄 표시]
```

**grep -- 많은 매칭**:
```
# 원본: 150건 매칭
/var/log/syslog:100:Apr  7 10:00:01 server error: connection refused
/var/log/syslog:203:Apr  7 10:01:15 server error: timeout
... (10줄)
[...총 150건 중 10건 표시]
```
