# Qwen 2.5 Tool Calling Format 호환성 분석

## 1. Qwen 2.5 공식 Tool Calling 형식

### 1.1 Hermes 스타일 (공식 chat template에 내장)
Qwen 2.5의 `tokenizer_config.json`에 내장된 chat template은 **Hermes 스타일**을 사용:

```
<|im_start|>system
You are Qwen, created by Alibaba Cloud. You are a helpful assistant.

# Tools
You may call one or more functions to assist with the user query.
You are provided with function signatures within <tools></tools> XML tags:
<tools>
{"type": "function", "function": {"name": "get_weather", ...}}
</tools>

For each function call, return a json object with function name and arguments within <tool_call></tool_call> XML tags:
<tool_call>
{"name": <function-name>, "arguments": <args-json-object>}
</tool_call>
<|im_end|>
```

### 1.2 핵심 포인트
- 도구 정의: `<tools>...</tools>` XML 태그 안에 JSON 스키마
- 도구 호출: `<tool_call>...</tool_call>` XML 태그 안에 JSON 객체
- JSON 형식: `{"name": "함수명", "arguments": {파라미터}}`
- Ollama, vLLM, HuggingFace transformers 모두 이 형식 지원

### 1.3 vLLM에서의 사용
```
vllm serve Qwen/Qwen2.5-7B-Instruct --enable-auto-tool-choice --tool-call-parser hermes
```

## 2. 3B 모델 특이사항
- Qwen2.5-3B은 BFCL 벤치마크 80.5% (Non-Live 92.5%, Live 73.0%)
- 소형 모델은 할루시네이션, JSON 형식 오류, 파라미터 누락 빈번
- qwen2.5:1.5b가 qwen2.5:3b보다 tool calling 판단력이 좋다는 보고 있음 (보수적 판단)
- 3B 모델은 도구 호출이 필요없을 때도 호출하는 경향 (restraint 부족)

## 3. 우리 앱과의 호환성
- 우리 앱의 `<tool_call>JSON</tool_call>` 형식은 Qwen 2.5 공식 형식과 **일치함**
- 단, 우리는 `<tools>` 태그로 도구를 정의하지 않고 한국어 마크다운으로 정의
- 우리는 ChatML 토큰(`<|im_start|>`, `<|im_end|>`)을 사용하지 않음

*조사일: 2026-03-31*
