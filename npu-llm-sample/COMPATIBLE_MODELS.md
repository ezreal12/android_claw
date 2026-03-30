# NPU 호환 LLM 모델 목록

> Galaxy S25 Ultra (Snapdragon 8 Elite, Hexagon V79 NPU, 12GB RAM)
> ggml-hexagon 백엔드, GGUF 포맷, Q4_0 양자화

## NPU 완전 오프로드 가능 모델 (cDSP 4GB 이내)

| 모델 | 파라미터 | Q4_0 크기 | 라이선스 | 인증 | 특징 |
|------|---------|----------|---------|------|------|
| **Qwen2.5-0.5B-Instruct** | 0.5B | ~0.35GB | Apache 2.0 | 불필요 | NPU 테스트용, 한국어 |
| **SmolLM2-1.7B-Instruct** | 1.7B | ~1.0GB | Apache 2.0 | 불필요 | 초경량 |
| **Gemma-3-1B-IT** | 1B | ~0.6GB | Gemma ToU | HF 인증 | Google QAT 최적화 |
| **Llama-3.2-1B-Instruct** | 1B | ~0.77GB | Llama Community | HF 인증 | 128K 문맥 |
| **Qwen2.5-1.5B-Instruct** | 1.5B | ~1.0GB | Apache 2.0 | 불필요 | 29+ 언어, 한국어 우수 |
| **TinyLlama-1.1B-Chat** | 1.1B | ~0.64GB | Apache 2.0 | 불필요 | 3T 토큰 학습 |
| **StableLM-2-Zephyr-1.6B** | 1.6B | ~0.9GB | Stability AI | 불필요 | 다국어 7개 |
| **Qwen2.5-3B-Instruct** | 3B | ~1.82GB | Qwen Research | 불필요 | 한국어 최우수 |
| **Llama-3.2-3B-Instruct** | 3B | ~1.92GB | Llama Community | HF 인증 | Hexagon 기본 타겟 |
| **Phi-4-Mini-3.8B** | 3.8B | ~2.33GB | MIT | 불필요 | 추론/수학 강점 |
| **Ministral-3B** | 3B | ~2.05GB | Apache 2.0 | 불필요 | 비전 지원, 최신 |
| **Gemma-3-4B-IT** | 4B | ~2.36GB | Gemma ToU | HF 인증 | 멀티모달 |
| **Yi-1.5-6B-Chat** | 6B | ~3.48GB | Apache 2.0 | 불필요 | NPU 오프로드 가능 최대 모델 |

## NPU 부분 오프로드 모델 (4GB 초과, 일부 레이어 CPU)

| 모델 | 파라미터 | Q4_0 크기 | 라이선스 | 인증 | 비고 |
|------|---------|----------|---------|------|------|
| Qwen2.5-7B-Instruct | 7B | ~4.44GB | Apache 2.0 | 불필요 | 한국어 최고 |
| DeepSeek-R1-Distill-Qwen-7B | 7B | ~4.44GB | MIT | 불필요 | 추론 특화 |
| Mistral-7B-Instruct-v0.3 | 7B | ~4.11GB | Apache 2.0 | 불필요 | 빠른 추론 |

## 앱 내장 권장 목록 (최종 선정)

| 카테고리 | 모델 | 이유 |
|---------|------|------|
| **기본 (테스트)** | Qwen2.5-0.5B-Instruct | 가장 가벼움, 인증 불필요 |
| **경량** | Qwen2.5-1.5B-Instruct | 균형잡힌 성능, 한국어, Apache 2.0 |
| **권장** | Qwen2.5-3B-Instruct | NPU 최적 크기, 한국어 우수 |
| **고성능** | Phi-4-Mini-3.8B | 추론/수학 강점, MIT |
| **최대** | Yi-1.5-6B-Chat | NPU 완전 오프로드 가능 최대 |

## GGUF 다운로드 URL (bartowski)

```
# Qwen2.5-0.5B (인증 불필요)
https://huggingface.co/bartowski/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/Qwen2.5-0.5B-Instruct-Q4_0.gguf

# Qwen2.5-1.5B (인증 불필요)
https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-1.5B-Instruct-Q4_0.gguf

# Qwen2.5-3B (인증 불필요)
https://huggingface.co/bartowski/Qwen2.5-3B-Instruct-GGUF/resolve/main/Qwen2.5-3B-Instruct-Q4_0.gguf

# Phi-4-Mini (인증 불필요)
https://huggingface.co/bartowski/microsoft_Phi-4-mini-instruct-GGUF/resolve/main/microsoft_Phi-4-mini-instruct-Q4_0.gguf

# Yi-1.5-6B (인증 불필요)
https://huggingface.co/bartowski/Yi-1.5-6B-Chat-GGUF/resolve/main/Yi-1.5-6B-Chat-Q4_0.gguf
```
