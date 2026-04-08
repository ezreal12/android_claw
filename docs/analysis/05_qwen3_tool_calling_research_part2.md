# Qwen3 Tool Calling 연구 - Part 2: 한계 극복 및 실무 가이드

> 본 문서는 [05_qwen3_tool_calling_research.md](./05_qwen3_tool_calling_research.md)의 연속 (6-8장)

---

## 6. 소형 모델 한계 극복 기법

### 6.1 핵심 한계

소형 LLM(30B 미만)의 tool calling에서 관찰되는 주요 문제:

| 문제 | 설명 | 영향 모델 |
|------|------|---------|
| 형식 불일치 | JSON/XML 출력이 정확하지 않음 | 0.6B ~ 4B |
| 도구 선택 오류 | 잘못된 도구를 선택하거나 불필요한 호출 | 0.6B ~ 8B |
| 파라미터 추출 실패 | 사용자 입력에서 올바른 값을 추출하지 못함 | 0.6B ~ 4B |
| 멀티턴 혼동 | 대화가 길어지면 이전 컨텍스트를 잃음 | 0.6B ~ 1.7B |
| 3B 미만 품질 전환점 | 3B 미만에서는 전반적으로 품질이 급격히 저하 | 0.6B ~ 1.7B |

### 6.2 프롬프트 엔지니어링 기법

#### 기법 1: 구조화된 프롬프트 (Structured Prompting)
```
당신은 도구 호출 전문가입니다.
사용 가능한 도구가 주어지면, 사용자 요청에 가장 적합한 도구를 선택하세요.

규칙:
1. 반드시 하나의 도구만 선택
2. 모든 필수 파라미터를 포함
3. JSON 형식을 정확히 따를 것

도구 목록:
[도구 정의]

사용자: [질문]
```

#### 기법 2: Few-shot Prompting
```
예시 1:
사용자: "서울 날씨 알려줘"
도구 호출: {"name": "get_weather", "arguments": {"city": "Seoul"}}

예시 2:
사용자: "뉴욕에서 런던까지 항공편"
도구 호출: {"name": "search_flights", "arguments": {"from": "New York", "to": "London"}}

실제 질문:
사용자: [실제 질문]
도구 호출:
```

#### 기법 3: Chain of Thought (CoT)
```
다음 단계를 따라 도구를 선택하세요:
1. 사용자가 요청하는 작업의 유형을 파악
2. 해당 작업에 맞는 도구를 도구 목록에서 찾기
3. 필요한 파라미터를 사용자 입력에서 추출
4. JSON 형식으로 도구 호출 생성
```

#### 기법 4: Hierarchical Prompting (계층적 프롬프트)
```
Phase 1: "다음 질문의 의도를 분류하세요: 날씨 조회 / 일정 관리 / 검색"
Phase 2: "분류 결과에 맞는 도구를 선택하고 파라미터를 추출하세요"
Phase 3: "최종 도구 호출을 검증하고 출력하세요"
```

### 6.3 Validation Feedback Loop

typia 프로젝트에서 입증된 기법 - 모델과 무관하게 100% 정확도 달성:

```python
async def call_with_feedback(llm, func, prompt, max_retries=10):
    feedback = None
    for i in range(max_retries):
        # 1. LLM에 도구 호출 요청 (이전 피드백 포함)
        raw_output = await llm.call(prompt, feedback)

        # 2. 관대한 JSON 파싱 + 타입 변환
        parsed = func.parse(raw_output)
        if not parsed.success:
            feedback = f"JSON 파싱 실패: {json.dumps(parsed.errors)}"
            continue

        # 3. 스키마 검증
        validated = func.validate(parsed.data)
        if not validated.success:
            # 4. 구조화된 피드백 생성
            feedback = LlmJson.stringify(validated)
            continue

        # 5. 성공
        return validated.data
```

**장점:**
- 모델 중립적 (Qwen, GPT, Claude 모두 동일한 파이프라인)
- 강한 모델은 1-2회, 약한 모델은 3-4회 시도로 100% 달성
- JSON Schema 검증으로 출력 보장

### 6.4 ToolRM (Tool Reward Model)

소형 모델의 tool calling을 외부 보상 모델로 보강:

```
기존 방식: 소형 LLM -> 1개 응답 -> 사용 (정확도 낮음)
ToolRM 방식: 소형 LLM -> n개 응답 생성 -> ToolRM이 최적 응답 선택 (정확도 높음)
```

**효과:**
- Qwen3-0.6B: 39.5% -> 64.38% (+24.9pp)
- Qwen3-8B: 63.7% -> 70.48% (+6.8pp)
- 소형 모델일수록 개선 효과가 큼

### 6.5 Fine-tuning 없이 성능 향상하는 방법 요약

| 기법 | 난이도 | 효과 | 적용 모델 |
|------|-------|------|---------|
| 구조화된 프롬프트 | 낮음 | 중간 | 모든 모델 |
| Few-shot 예시 | 낮음 | 높음 | 4B 이상 |
| CoT 추론 | 중간 | 높음 | 4B 이상 |
| JSON Schema 검증 | 중간 | 매우 높음 | 모든 모델 |
| Validation Feedback Loop | 중간 | 극대 (100%) | 모든 모델 |
| ToolRM + Best-of-n | 높음 | 극대 | 소형 모델 |
| enable_thinking=False | 낮음 | 안정성 향상 | Qwen3 전체 |

---

## 7. 리눅스 환경 특화 에이전트 설계 가이드

### 7.1 샌드박스 아키텍처 비교

리눅스에서 LLM 에이전트를 안전하게 실행하기 위한 격리 방법:

| 방법 | 격리 수준 | 오버헤드 | 사용 사례 |
|------|---------|---------|---------|
| **bubblewrap (bwrap)** | OS 프리미티브 | 최소 | Claude Code 로컬 |
| **Landlock + seccomp** | OS 프리미티브 | 최소 | OpenAI Codex CLI |
| **Docker/Podman** | 컨테이너 | 중간 | LLM-Sandbox |
| **gVisor (runsc)** | 사용자공간 커널 | 중간-높음 | Claude 웹 샌드박스 |
| **MicroVM (Firecracker)** | VM | 높음 | 프로덕션 클라우드 |
| **Nix jail** | Nix 패키지 격리 | 낮음 | 개발 환경 |

### 7.2 권장 아키텍처: 경량 로컬 에이전트

```
+-------------------+      +-------------------+
|   사용자 인터페이스   |      |   LLM 서버          |
|   (CLI/TUI)        |<---->|   (llama-server)    |
+-------------------+      |   Qwen3-8B GGUF     |
         |                  +-------------------+
         v                           |
+-------------------+               v
|   에이전트 코어      |      +-------------------+
|   - 도구 관리        |      |   Tool Call 파서    |
|   - 대화 관리        |<---->|   (Hermes-style)   |
|   - 안전성 검사      |      +-------------------+
+-------------------+
         |
         v
+-------------------+
|   샌드박스 실행      |
|   - bubblewrap     |
|   - 명령어 화이트리스트|
|   - 출력 캡처        |
+-------------------+
```

### 7.3 안전한 명령어 실행 패턴

```python
# 1. 명령어 화이트리스트
ALLOWED_COMMANDS = {
    "ls", "cat", "grep", "find", "head", "tail",
    "wc", "sort", "uniq", "diff", "file", "stat",
    "pwd", "whoami", "date", "echo", "mkdir", "touch",
    "cp", "mv", "rm",  # 제한적 허용
}

BLOCKED_PATTERNS = [
    r"rm\s+-rf\s+/",        # 루트 삭제
    r"mkfs",                  # 파일시스템 포맷
    r"dd\s+if=.*of=/dev/",   # 디스크 직접 쓰기
    r":(){ :|:& };:",        # Fork bomb
    r"chmod\s+777\s+/",      # 루트 권한 변경
]

# 2. bubblewrap로 격리 실행
def execute_in_sandbox(command: str, workspace: str) -> str:
    bwrap_cmd = [
        "bwrap",
        "--ro-bind", "/usr", "/usr",
        "--ro-bind", "/bin", "/bin",
        "--ro-bind", "/lib", "/lib",
        "--ro-bind", "/lib64", "/lib64",
        "--bind", workspace, "/workspace",
        "--chdir", "/workspace",
        "--unshare-net",        # 네트워크 격리
        "--unshare-pid",        # PID 격리
        "--die-with-parent",    # 부모 종료 시 자동 종료
        "--", "bash", "-c", command
    ]
    result = subprocess.run(
        bwrap_cmd, capture_output=True, text=True, timeout=30
    )
    return result.stdout + result.stderr
```

### 7.4 에이전트 루프 구현 예시

```python
import json
from openai import OpenAI

client = OpenAI(base_url="http://localhost:8080/v1", api_key="EMPTY")

TOOLS = [
    {
        "type": "function",
        "function": {
            "name": "execute_shell",
            "description": "리눅스 셸 명령어를 실행합니다.",
            "parameters": {
                "type": "object",
                "properties": {
                    "command": {
                        "type": "string",
                        "description": "실행할 셸 명령어"
                    }
                },
                "required": ["command"]
            }
        }
    },
    {
        "type": "function",
        "function": {
            "name": "read_file",
            "description": "파일 내용을 읽습니다.",
            "parameters": {
                "type": "object",
                "properties": {
                    "path": {"type": "string", "description": "파일 경로"}
                },
                "required": ["path"]
            }
        }
    }
]

def agent_loop(user_message: str, max_iterations: int = 10):
    messages = [
        {"role": "system", "content": "당신은 리눅스 시스템 관리 에이전트입니다."},
        {"role": "user", "content": user_message}
    ]

    for i in range(max_iterations):
        response = client.chat.completions.create(
            model="qwen3-8b",
            messages=messages,
            tools=TOOLS,
            tool_choice="auto",
            temperature=0.7,
            top_p=0.8,
        )

        assistant_msg = response.choices[0].message
        messages.append(assistant_msg.model_dump())

        # 도구 호출이 없으면 최종 응답
        if not assistant_msg.tool_calls:
            return assistant_msg.content

        # 도구 실행
        for tool_call in assistant_msg.tool_calls:
            fn_name = tool_call.function.name
            fn_args = json.loads(tool_call.function.arguments)

            if fn_name == "execute_shell":
                result = execute_in_sandbox(fn_args["command"], "/workspace")
            elif fn_name == "read_file":
                result = read_file_safe(fn_args["path"])
            else:
                result = f"Unknown tool: {fn_name}"

            messages.append({
                "role": "tool",
                "tool_call_id": tool_call.id,
                "content": result
            })

    return "최대 반복 횟수 초과"
```

### 7.5 보안 패턴 참고 사례

| 프로젝트 | 격리 방법 | 네트워크 | 특징 |
|---------|---------|---------|------|
| Claude Code | bubblewrap + 프록시 | 도메인 화이트리스트 | OS 프리미티브 기반 |
| Codex CLI | Landlock + seccomp | 기본 비활성화 | 작업공간 쓰기 제한 |
| EdgeBox | Docker + MCP | 로컬 전용 | GUI 데스크톱 포함 |
| browser-use | Unikraft MicroVM | Control Plane 프록시 | 자격증명 격리 |
| jail.nix | Nix + bwrap | 격리 | 선언적 환경 구성 |

---

## 8. 실무 적용 권장사항

### 8.1 모델 선택 가이드

```
리소스 제한 (2-4GB VRAM):
  -> Qwen3-4B Q4_K_M (약 3GB)
  -> 단순 도구만, Validation Feedback Loop 필수

중간 리소스 (8-16GB VRAM):
  -> Qwen3-8B Q8_0 (약 9GB) [최적 선택]
  -> 복잡한 도구 호출 가능, thinking 모드 활용

충분한 리소스 (20GB+ VRAM):
  -> Qwen3-30B-A3B Q4_K_M (약 18GB)
  -> MoE로 비용 효율적, 128K 컨텍스트
```

### 8.2 llama.cpp 기반 에이전트 서버 구성

```bash
# 권장 서버 실행 명령
./llama-server \
  -hf Qwen/Qwen3-8B-GGUF:Q8_0 \
  --jinja \
  --port 8080 \
  --ctx-size 32768 \
  -ngl 99 \
  -fa \
  --temp 0.7 \
  --top-p 0.8 \
  --top-k 20 \
  --min-p 0.0 \
  --repeat-penalty 1.05
```

### 8.3 Tool Calling 최적화 체크리스트

- [ ] Hermes-style XML 태그 형식 사용 (ReAct stopwords 방식 피하기)
- [ ] Tool calling 시 `enable_thinking=False` 설정 검토
- [ ] JSON Schema 검증 레이어 추가
- [ ] Validation Feedback Loop 구현 (최대 3-5회 재시도)
- [ ] 도구 정의를 간결하고 명확하게 작성
- [ ] 도구 수를 10개 이내로 제한 (소형 모델 기준)
- [ ] 4-bit 이하 양자화 시 tool calling 정확도 추가 테스트
- [ ] 타임아웃 및 에러 핸들링 구현
- [ ] 샌드박스 격리 적용 (bubblewrap 또는 Docker)

### 8.4 프로젝트에 적용할 핵심 결론

1. **모델 선택:** 리눅스 에이전트용으로 **Qwen3-8B Q8_0**이 성능/비용 최적점
2. **Tool Calling 형식:** Hermes-style (`<tool_call>` 태그) 사용, ReAct 비권장
3. **Thinking 모드:** Tool calling 시에는 `enable_thinking=False`로 안정성 확보
4. **llama.cpp:** `--jinja` 플래그 필수, b5092 이상 사용
5. **소형 모델 보강:** Validation Feedback Loop + JSON Schema 검증으로 정확도 극대화
6. **샌드박스:** bubblewrap 기반 OS 프리미티브 격리가 가장 경량이고 효과적
7. **에이전트 프레임워크:** Qwen-Agent(공식) 또는 smolagents(HF)와 통합 가능
