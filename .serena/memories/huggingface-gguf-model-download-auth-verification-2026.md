# HuggingFace GGUF 모델 다운로드 인증 검증 결과 (2026-03-27)

## 핵심 발견
- bartowski 계정의 GGUF는 대부분 인증 없이 다운로드 가능 (HTTP 302→200)
- 원본 모델(meta-llama, google)은 gated라도 bartowski GGUF 변환본은 대부분 공개
- Ministral-3B(Mistral)은 bartowski에서도 인증 필요 (HTTP 401)
- unsloth 계정의 GGUF도 인증 없이 다운로드 가능

## 인증 불필요 (HTTP 200 확인됨)
- bartowski/Qwen2.5-0.5B-Instruct-GGUF
- bartowski/Qwen2.5-1.5B-Instruct-GGUF
- bartowski/Qwen2.5-3B-Instruct-GGUF
- unsloth/Phi-4-mini-instruct-GGUF
- bartowski/Yi-1.5-6B-Chat-GGUF
- bartowski/SmolLM2-1.7B-Instruct-GGUF
- bartowski/Llama-3.2-1B-Instruct-GGUF (원본 meta는 gated, bartowski는 공개!)
- bartowski/google_gemma-3-1b-it-GGUF (원본 google은 gated, bartowski는 공개!)
- TheBloke/TinyLlama-1.1B-Chat-v1.0-GGUF

## 인증 필요 (HTTP 401)
- bartowski/Ministral-3B-instruct-2410-GGUF (Mistral 라이선스 제약)
- meta-llama 원본 모델 (gated)
- google/gemma 원본 모델 (gated)
