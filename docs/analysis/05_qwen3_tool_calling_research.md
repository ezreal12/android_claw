# Qwen3 Tool Calling 능력 및 최신 기법 연구

> 작성일: 2026-04-07
> 목적: Qwen3 모델의 tool calling 능력, 최적 프롬프트 형식, 리눅스 기반 에이전트 시스템 활용 기법 연구

---

## 목차

1. [Qwen3 공식 Tool Calling 프로토콜](#1-qwen3-공식-tool-calling-프로토콜)
2. [Thinking 모드와 Tool Calling](#2-thinking-모드와-tool-calling)
3. [모델 크기별 Tool Calling 능력 비교](#3-모델-크기별-tool-calling-능력-비교)
4. [llama.cpp에서의 지원 현황](#4-llamacpp에서의-지원-현황)
5. [에이전트 프레임워크 통합 방법](#5-에이전트-프레임워크-통합-방법)
6. [소형 모델 한계 극복 기법](#6-소형-모델-한계-극복-기법)
7. [리눅스 환경 특화 에이전트 설계 가이드](#7-리눅스-환경-특화-에이전트-설계-가이드)
8. [실무 적용 권장사항](#8-실무-적용-권장사항)

---

## 1. Qwen3 공식 Tool Calling 프로토콜

### 1.1 Hermes-style Tool Use (권장)

Qwen3는 **Hermes-style tool use** 형식을 사용하여 function calling 성능을 극대화한다.
이 형식은 Qwen3의 `tokenizer_config.json` chat template에 이미 내장되어 있다.

### 1.2 시스템 프롬프트에서 도구 정의

시스템 메시지에 `<tools>` 태그로 도구를 JSON 형식으로 정의한다:

```
<|im_start|>system
# Tools

You have access to the following functions:

<tools>
{"type": "function", "function": {"name": "get_current_temperature", "description": "Get current temperature at a location.", "parameters": {"type": "object", "properties": {"location": {"type": "string", "description": "The location (City, State, Country)"}}, "required": ["location"]}}}
{"type": "function", "function": {"name": "get_temperature_date", "description": "Get temperature at a location on a specific date.", "parameters": {"type": "object", "properties": {"location": {"type": "string"}, "date": {"type": "string"}}, "required": ["location", "date"]}}}
</tools>

If you choose to call a function ONLY reply in the following format with NO suffix:

<tool_call>
<function=example_function_name>
<parameter=example_parameter_1>
value_1
</parameter>
<parameter=example_parameter_2>
value_2
</parameter>
</function>
</tool_call>
<|im_end|>
```

### 1.3 Tool Call 출력 형식 (Qwen3-Instruct)

모델이 도구를 호출할 때 생성하는 형식:

```xml
<tool_call>
<function=get_current_temperature>
<parameter=location>
San Francisco, CA, USA
</parameter>
</function>
</tool_call>
```

**핵심 특징:**
- `<tool_call>` 태그 안에 `<function=함수명>` 중첩
- 각 파라미터는 `<parameter=이름>` 태그로 래핑
- 멀티라인 값 지원
- 함수 호출 전 자연어 추론은 허용되나, 호출 후에는 불가

### 1.4 Qwen3-Coder vs Qwen3-Instruct 형식 차이

| 항목 | Qwen3-Instruct | Qwen3-Coder |
|------|---------------|-------------|
| 도구 정의 | JSON 형식 | 커스텀 XML 형식 |
| 도구 호출 | `<tool_call>` + JSON 래핑 | `<tool_call>` + 커스텀 XML |
| 파서 요구 | 표준 JSON 파서 | 전용 XML 파서 필요 |
| vLLM 파서 | `hermes` | `qwen3_coder` |

### 1.5 Parallel Function Calls

Qwen3는 **Parallel Function Calls를 네이티브로 지원**한다. 하나의 턴에서 여러 도구를 동시에 호출할 수 있다:

```json
[
  {"id": "tool-1", "function": {"name": "get_current_temperature", "arguments": "{\"location\": \"San Francisco\"}"}, "type": "function"},
  {"id": "tool-2", "function": {"name": "get_temperature_date", "arguments": "{\"location\": \"San Francisco\", \"date\": \"2024-10-01\"}"}, "type": "function"}
]
```

### 1.6 Tool 결과 피드백

도구 실행 결과를 모델에 전달하는 형식:

```json
{"role": "tool", "content": "{\"temperature\": 26.1, \"location\": \"San Francisco\"}", "tool_call_id": "tool-1"}
```

---

## 2. Thinking 모드와 Tool Calling

### 2.1 Thinking 모드 개요

Qwen3는 **하이브리드 사고 모드**를 제공한다:

| 모드 | 설정 | 동작 |
|------|------|------|
| Thinking Mode | `enable_thinking=True` (기본값) | `<think>...</think>` 블록으로 추론 후 응답 |
| Non-Thinking Mode | `enable_thinking=False` | 직접 응답 (Qwen2.5-Instruct 동작) |
| 소프트 스위치 | `/think`, `/no_think` 태그 | 턴별 동적 전환 |

### 2.2 Thinking 모드에서 Tool Calling 주의사항

**중요: Thinking 모드에서는 ReAct 같은 stopwords 기반 tool call template 사용을 피해야 한다.**

이유: 모델이 `<think>` 섹션 내부에서 stopwords를 출력할 수 있어 예기치 않은 tool call이 발생할 수 있다.

**권장 접근법:**
- Hermes-style XML 태그 기반 tool calling 사용
- vLLM에서 `chat_template_kwargs`로 `enable_thinking` 제어
- tool calling 시 non-thinking 모드가 더 안정적일 수 있음

### 2.3 권장 파라미터

```
Thinking 모드:
  Temperature = 0.6
  TopP = 0.95
  TopK = 20
  MinP = 0

Non-Thinking 모드:
  Temperature = 0.7
  TopP = 0.8
  repetition_penalty = 1.05
```

**주의:** Greedy decoding(temperature=0) 사용 금지 - 성능 저하 및 무한 반복 유발

### 2.4 Tool Calling 시 Thinking 모드 제어

```python
# vLLM에서 tool calling + thinking 모드 제어
response = client.chat.completions.create(
    model=model_name,
    messages=messages,
    tools=tools,
    temperature=0.7,
    top_p=0.8,
    max_tokens=512,
    extra_body={
        "repetition_penalty": 1.05,
        "chat_template_kwargs": {"enable_thinking": False}  # tool calling 시 비활성화 권장
    },
)
```

---

## 3. 모델 크기별 Tool Calling 능력 비교

### 3.1 Qwen3 모델 라인업

| 모델 | 유형 | 컨텍스트 | VRAM 요구 | Tool Calling 적합성 |
|------|------|---------|----------|-------------------|
| Qwen3-0.6B | Dense | 32K | 2-4GB | 제한적 (학습/프로토타이핑용) |
| Qwen3-1.7B | Dense | 32K | 2-4GB | 기초적 (단순 도구만) |
| Qwen3-4B | Dense | 32K | 8-16GB | **실용적** (Qwen2.5-7B급) |
| Qwen3-8B | Dense | 128K | 8-16GB | **권장** (Qwen2.5-14B급) |
| Qwen3-14B | Dense | 128K | 28-65GB | 우수 |
| Qwen3-32B | Dense | 128K | 28-65GB | 매우 우수 (87% tool-selection) |
| Qwen3-30B-A3B | MoE | 128K | ~20GB | 우수 (비용 효율적) |
| Qwen3-235B-A22B | MoE | 128K | ~130GB | 최고 (BFCL v3: 70.8) |

### 3.2 성능 등가 관계

Qwen3의 아키텍처와 훈련 개선으로 동일 크기 대비 이전 세대보다 훨씬 높은 성능:

```
Qwen3-1.7B  ≈ Qwen2.5-3B
Qwen3-4B   ≈ Qwen2.5-7B    (7배 파라미터 감소)
Qwen3-8B   ≈ Qwen2.5-14B   (1.75배 파라미터 감소)
Qwen3-14B  ≈ Qwen2.5-32B
Qwen3-32B  ≈ Qwen2.5-72B
```

### 3.3 BFCL (Berkeley Function Calling Leaderboard) 벤치마크

| 모델 | BFCL v3 점수 | 비고 |
|------|-------------|------|
| Qwen3-235B-A22B | 70.8 | 오픈소스 최고 |
| Gemini 2.5 Pro | 90.5 | 상용 최고 |
| OpenAI o4-mini | 88.2 | |
| Qwen3-32B | ~65 (추정) | ReAct 87% tool-selection |
| GPT-4o | ~92% tool-selection | ReAct 기준 |

### 3.4 소형 모델 Tool Calling 성능 (ToolRM 연구 결과)

ToolRM(Tool Reward Model)과 Best-of-n 샘플링을 통한 성능 향상:

| 모델 | 기본 정확도 | +ToolRM-14B | 향상폭 |
|------|-----------|------------|-------|
| Qwen3-0.6B | 39.5% | 64.38% | +24.9pp |
| Qwen3-1.7B | - | +5.3pp (BFCL) | 대폭 향상 |
| Qwen3-8B | 63.7% | 70.48% | +6.8pp |

**핵심 발견:** Qwen3-0.6B + ToolRM-14B의 성능(64.38%)이 Qwen3-32B의 greedy 성능(63.8%)을 초과

### 3.5 양자화가 Tool Calling에 미치는 영향

양자화 연구 (An Empirical Study of Qwen3 Quantization) 결과:

| 비트 수 | 영향 | 권장 여부 |
|--------|------|---------|
| 8-bit (Q8_0) | 거의 무손실 | 강력 권장 |
| 4-bit (Q4_K_M) | 소폭 하락 (Qwen3-8B MMLU: 74.7 -> 69.3) | 조건부 권장 |
| 3-bit | 대부분 이점 상실 | 비권장 |
| 2-bit | GPTQ만 최소 성능 유지 | 비권장 |

**모델 크기별 양자화 내성:**
- Qwen3-14B: 4-bit GPTQ에서 MMLU 약 1% 하락 (높은 내성)
- Qwen3-0.6B: 4-bit GPTQ에서 MMLU 약 10% 하락 (낮은 내성)
- **결론: 작은 모델일수록 양자화에 취약하며, tool calling 정확도에도 더 큰 영향**

---

## 4. llama.cpp에서의 지원 현황

### 4.1 기본 지원

- **지원 시작 버전:** `b5092` 이상
- **지원 모델:** Qwen3 (Dense) + Qwen3MoE
- **GGUF 변환:** `convert-hf-to-gguf.py`로 HuggingFace 모델을 GGUF로 변환

### 4.2 llama-server에서 Tool Calling 사용

```bash
# Qwen3-8B로 tool calling 지원 서버 실행
./llama-server \
  -hf Qwen/Qwen3-8B-GGUF:Q8_0 \
  --jinja \                    # 필수: GGUF 내장 chat template 사용
  --port 8080 \
  -ngl 99 \                    # GPU 레이어
  --ctx-size 32768 \
  -fa                          # Flash Attention
```

**핵심 플래그:**
- `--jinja`: GGUF 내장 Jinja2 chat template 활성화 (tool calling에 필수)
- llama-server는 thinking content parsing과 tool call parsing을 자동 지원

### 4.3 GGUF 직접 다운로드

```bash
# HuggingFace에서 직접 사용
./llama-cli -hf Qwen/Qwen3-8B-GGUF:Q8_0

# 로컬 파일 사용
./llama-cli -m qwen3-8b-q8_0.gguf
```

### 4.4 Tool Calling GGUF 모델 (커뮤니티)

HuggingFace에서 tool calling에 최적화된 GGUF 모델도 존재:

```python
# llama-cpp-python으로 Qwen3 tool calling
from llama_cpp import Llama

llm = Llama(
    model_path="Qwen3-4B-Function-Calling-Pro.gguf",
    n_ctx=2048,
    temperature=0.7
)

prompt = "<|im_start|>system\n# Tools\n..."
response = llm(prompt, max_tokens=512, stop=["<|im_end|>", "<|im_start|>"])
```

### 4.5 llama-server OpenAI 호환 API

llama-server는 `/v1/chat/completions` 엔드포인트를 제공하여 OpenAI SDK와 호환:

```python
from openai import OpenAI

client = OpenAI(
    api_key="EMPTY",
    base_url="http://localhost:8080/v1"
)

response = client.chat.completions.create(
    model="qwen3-8b",
    messages=messages,
    tools=tools,
    tool_choice="auto"
)
```

### 4.6 알려진 이슈 및 제한사항

- Jinja 파서에서 `[::-1]` 역순 슬라이싱 구문 미지원 (Qwen3 chat template 관련)
- `enable_thinking` 파라미터가 llama-server에서 기대대로 작동하지 않을 수 있음
- 복잡한 JSON Schema (`not`, `anyOf` 포함)에서 "Unrecognized Schema" 오류 발생 가능
- **해결책:** llama.cpp를 최신 버전으로 유지, `--jinja` 플래그 사용 필수

---

## 5. 에이전트 프레임워크 통합 방법

### 5.1 Qwen-Agent (공식 프레임워크)

Alibaba의 공식 에이전트 프레임워크로 function calling을 기본 지원한다.

```python
from qwen_agent.llm import get_chat_model

llm = get_chat_model({
    "model": "Qwen/Qwen3-8B",
    "model_server": "http://localhost:8080/v1",
    "api_key": "EMPTY",
    "generate_cfg": {
        "extra_body": {
            "chat_template_kwargs": {
                "enable_thinking": False  # tool calling 시 비활성화
            }
        }
    }
})
```

**특징:**
- `FnCallAgent`: 함수 호출 기반 에이전트
- `ReActChat`: ReAct 패턴 기반 에이전트
- Nous(Hermes) 스타일 기본 tool calling template
- Parallel Function Calls 네이티브 지원
- OpenAI 호환 API를 래핑하여 tool calling 자동 처리

### 5.2 smolagents (HuggingFace)

경량 에이전트 프레임워크로 ReAct 패턴을 구현한다.

```python
from smolagents import ToolCallingAgent, TransformersModel, Tool

# Qwen3 모델 로드
model = TransformersModel(
    model_id="Qwen/Qwen3-8B",
    max_new_tokens=4096,
    device_map="auto"
)

# 에이전트 생성
agent = ToolCallingAgent(
    tools=[my_custom_tool],
    model=model,
)

# 실행
result = agent.run("What is the weather in Seoul?")
```

**두 가지 에이전트 유형:**
- `ToolCallingAgent`: 도구 호출 기반 (JSON 형식)
- `CodeAgent`: 코드 생성/실행 기반 (복잡한 데이터 처리에 유리)

### 5.3 에이전트 루프 패턴 비교

#### 패턴 1: ToolCallingAgent (표준 도구 호출)
```
사용자 쿼리 -> LLM(도구 목록과 함께) -> 도구 호출 JSON -> 도구 실행 -> 결과 -> LLM -> 최종 응답
```

#### 패턴 2: CodeAgent (코드 기반)
```
사용자 쿼리 -> LLM(도구 목록과 함께) -> Python 코드 생성 -> 코드 실행 -> 결과 -> LLM -> 최종 응답
```

#### 패턴 3: ReAct (사고-행동 루프)
```
사용자 쿼리 -> Thought(추론) -> Action(도구 선택) -> Observation(결과 관찰) -> 반복 -> Final Answer
```

### 5.4 MCP (Model Context Protocol) 통합

Qwen3는 MCP를 네이티브로 지원하여 복잡한 에이전트 태스크에서 오픈소스 모델 중 선두:

```python
# MCP 서버와 Qwen3 연결 예시 (Qwen-Agent 사용)
from qwen_agent.agents import FnCallAgent

agent = FnCallAgent(
    llm={"model": "Qwen/Qwen3-8B", "model_server": "http://localhost:8080/v1"},
    function_list=["mcp_tool_1", "mcp_tool_2"],
)
```

> 6-8장은 [05_qwen3_tool_calling_research_part2.md](./05_qwen3_tool_calling_research_part2.md) 참조

---

## 참고 자료

- [Qwen3 Function Calling 공식 문서](https://qwen.readthedocs.io/en/latest/framework/function_call.html)
- [Qwen3 llama.cpp 가이드](https://qwen.readthedocs.io/en/latest/run_locally/llama.cpp.html)
- [Qwen3 기술 보고서 (arXiv)](https://arxiv.org/html/2505.09388v1)
- [Qwen3 양자화 연구 (arXiv)](https://arxiv.org/html/2505.02214v1)
- [ToolRM: Outcome Reward Models for Tool-Calling (arXiv)](https://arxiv.org/html/2509.11963v1)
- [smolagents GitHub](https://github.com/huggingface/smolagents)
- [Qwen-Agent GitHub](https://github.com/QwenLM/Qwen-Agent)
- [llama.cpp Qwen3-Coder Tool Call Parser Issue](https://github.com/ggml-org/llama.cpp/issues/15012)
- [Unsloth Tool Calling Guide](https://unsloth.ai/docs/basics/tool-calling-guide-for-local-llms)
- [샌드박스 비교 2026](https://michaellivs.com/blog/sandbox-comparison-2026/)
- [Function Calling Harness: From 6.75% to 100%](https://dev.to/samchon/qwen-meetup-function-calling-harness-from-675-to-100-3830)
