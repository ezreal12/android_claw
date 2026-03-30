# NPU 호환 소형 LLM 모델 조사 (0.5B ~ 2B 파라미터)

> 조사일: 2026-03-27
> 대상 디바이스: Galaxy S25 Ultra (Snapdragon 8 Elite, Hexagon V79 NPU)
> 백엔드: ggml-hexagon (llama.cpp)

---

## 1. 요약 비교 표

| 모델 | 파라미터 | Q4_0 파일 크기 | 라이선스 | 다국어 | 코드 | 채팅 | NPU 호환 | 인증 필요 |
|------|---------|---------------|---------|--------|------|------|---------|----------|
| **Qwen2.5-0.5B-Instruct** | 0.49B | ~0.35 GB | Apache 2.0 | O (29+언어) | O | O | O | X |
| **Qwen2.5-1.5B-Instruct** | 1.54B | ~1.0 GB | Apache 2.0 | O (29+언어) | O | O | O | X |
| **Llama 3.2 1B Instruct** | 1.23B | ~0.77 GB | Llama 3.2 Community | O (8언어) | O | O | O | O (HF 승인) |
| **Phi-3.5 Mini Instruct** | 3.8B | ~2.2 GB | MIT | O (제한적) | O | O | **범위 초과** | X |
| **Phi-4 Mini Instruct** | 3.8B | ~2.2 GB | MIT | O (23언어) | O | O | **범위 초과** | X |
| **Gemma 2 2B IT** | 2.61B | ~1.6 GB | Gemma License | O (제한적) | X | O | O (경계) | O (HF 승인) |
| **Gemma 3 1B IT** | 1.0B | ~0.6 GB | Gemma License | X (영어 중심) | X | O | O | O (HF 승인) |
| **TinyLlama 1.1B Chat** | 1.1B | ~0.64 GB | Apache 2.0 | X (영어) | X | O | O | X |
| **SmolLM2 135M Instruct** | 0.135B | ~0.08 GB | Apache 2.0 | X (영어) | X | O | O | X |
| **SmolLM2 360M Instruct** | 0.36B | ~0.23 GB | Apache 2.0 | X (영어) | X | O | O | X |
| **SmolLM2 1.7B Instruct** | 1.7B | ~0.99 GB | Apache 2.0 | X (영어) | O | O | O | X |
| **StableLM 2 1.6B Chat** | 1.6B | ~0.92 GB | StabilityAI License | O (7언어) | O | O | O | O (이메일 등록) |

> **NPU 호환**: llama.cpp 아키텍처 지원 + Q4_0 양자화 지원 + 12GB RAM 이내 = O
> **범위 초과**: 파라미터 수 3.8B로 0.5B~2B 범위를 초과하지만 참고용으로 포함

---

## 2. 모델 상세 정보

### 2.1 Qwen2.5-0.5B-Instruct

| 항목 | 내용 |
|------|------|
| **파라미터** | 0.49B (Non-Embedding: 0.36B) |
| **아키텍처** | Qwen2 (Transformer + RoPE, SwiGLU, RMSNorm, GQA) |
| **컨텍스트** | 32,768 토큰 (생성: 8,192 토큰) |
| **라이선스** | Apache 2.0 |
| **HuggingFace** | https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct |
| **GGUF (공식)** | https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF |
| **GGUF (bartowski)** | https://huggingface.co/bartowski/Qwen2.5-0.5B-Instruct-GGUF |
| **Q4_0 파일 크기** | ~0.33-0.35 GB |
| **Q8_0 파일 크기** | ~0.49-0.53 GB |
| **인증/토큰** | 불필요 |
| **주요 특징** | 29+ 언어 지원, 코드 생성, 수학, 지시 따르기, 장문맥 |
| **llama.cpp 지원** | O (qwen2 아키텍처, 공식 지원) |
| **NPU 호환성** | 매우 좋음 - 극소형 모델, cDSP 4GB 제한 내 여유로움 |

### 2.2 Qwen2.5-1.5B-Instruct

| 항목 | 내용 |
|------|------|
| **파라미터** | 1.54B |
| **아키텍처** | Qwen2 (Transformer + RoPE, SwiGLU, RMSNorm, GQA) |
| **컨텍스트** | 32,768 토큰 (생성: 8,192 토큰) |
| **라이선스** | Apache 2.0 |
| **HuggingFace** | https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct |
| **GGUF (공식)** | https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF |
| **GGUF (bartowski)** | https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF |
| **Q4_0 파일 크기** | ~0.95-1.0 GB |
| **Q4_K_M 파일 크기** | ~1.12 GB |
| **Q8_0 파일 크기** | ~1.6 GB |
| **인증/토큰** | 불필요 |
| **주요 특징** | 29+ 언어 지원, 코드 생성, 수학 추론, 장문맥, 벤치마크 우수 |
| **llama.cpp 지원** | O (qwen2 아키텍처, 공식 지원, OpenVINO Q4_0 검증됨) |
| **NPU 호환성** | 좋음 - Q4_0 시 ~1GB, cDSP 4GB 제한 내 충분 |

### 2.3 Llama 3.2 1B Instruct

| 항목 | 내용 |
|------|------|
| **파라미터** | 1.23B |
| **아키텍처** | LLaMA (Transformer + RoPE, GQA, Shared Embeddings) |
| **컨텍스트** | 128K 토큰 |
| **라이선스** | Llama 3.2 Community License (상업적 사용 가능, 월간 7억 활성 사용자 이상 시 별도 허가) |
| **HuggingFace** | https://huggingface.co/meta-llama/Llama-3.2-1B-Instruct |
| **GGUF (ggml-org)** | https://huggingface.co/ggml-org/Llama-3.2-1B-Instruct-Q4_0-GGUF |
| **GGUF (bartowski)** | https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF |
| **Q4_0 파일 크기** | ~0.77 GB |
| **Q4_K_M 파일 크기** | ~0.75-0.81 GB |
| **Q8_0 파일 크기** | ~1.32 GB |
| **인증/토큰** | HuggingFace 계정 + 라이선스 동의 필요 |
| **주요 특징** | 다국어(8언어), 코드, 수학, 128K 장문맥, 모바일 최적화 |
| **llama.cpp 지원** | O (llama 아키텍처, 최우선 지원 모델) |
| **NPU 호환성** | 매우 좋음 - Meta의 모바일 최적화, Q4_0 시 ~0.77GB |

### 2.4 Phi-3.5 Mini Instruct (참고 - 범위 초과)

| 항목 | 내용 |
|------|------|
| **파라미터** | 3.8B |
| **아키텍처** | Phi (Transformer 변형) |
| **컨텍스트** | 128K 토큰 |
| **라이선스** | MIT |
| **HuggingFace** | https://huggingface.co/microsoft/Phi-3.5-mini-instruct |
| **GGUF (bartowski)** | https://huggingface.co/bartowski/Phi-3.5-mini-instruct-GGUF |
| **GGUF (공식)** | https://huggingface.co/microsoft/Phi-3-mini-4k-instruct-gguf |
| **Q4_0 파일 크기** | ~2.2 GB |
| **Q4_K_M 파일 크기** | ~2.39 GB |
| **Q8_0 파일 크기** | ~4.06 GB |
| **인증/토큰** | 불필요 |
| **주요 특징** | 수학/코드 강점, 128K 문맥, 3.8B이지만 7B급 성능 |
| **llama.cpp 지원** | O (phi3 아키텍처 지원) |
| **NPU 호환성** | 주의 - 3.8B로 파라미터 범위 초과, Q4_0 시 ~2.2GB이지만 cDSP 4GB 제한에 근접 |
| **비고** | **0.5B~2B 범위 초과** (3.8B). 참고용으로만 포함 |

### 2.5 Phi-4 Mini Instruct (참고 - 범위 초과)

| 항목 | 내용 |
|------|------|
| **파라미터** | 3.8B |
| **아키텍처** | Phi4 (Transformer, 200K vocab, GQA, Shared Embedding) |
| **컨텍스트** | 128K 토큰 |
| **라이선스** | MIT |
| **HuggingFace** | https://huggingface.co/microsoft/Phi-4-mini-instruct |
| **GGUF (bartowski)** | https://huggingface.co/bartowski/microsoft_Phi-4-mini-instruct-GGUF |
| **GGUF (Mungert)** | https://huggingface.co/Mungert/Phi-4-mini-instruct.gguf |
| **Q4_0 파일 크기** | ~2.2 GB (추정) |
| **Q4_K_M 파일 크기** | ~2.4 GB |
| **Q8_0 파일 크기** | ~4.0 GB |
| **인증/토큰** | 불필요 |
| **주요 특징** | 23개 언어 지원, 수학/추론 강점, 도구 호출, RAG 최적화 |
| **llama.cpp 지원** | O (phi4 아키텍처 지원) |
| **NPU 호환성** | 주의 - 3.8B로 파라미터 범위 초과, cDSP 메모리 제한에 근접 |
| **비고** | **0.5B~2B 범위 초과** (3.8B). 2025년 2월 출시, Phi-3.5의 후속 |

### 2.6 Gemma 2 2B IT

| 항목 | 내용 |
|------|------|
| **파라미터** | 2.61B |
| **아키텍처** | Gemma2 (Transformer 변형) |
| **컨텍스트** | 8,192 토큰 |
| **라이선스** | Gemma Terms of Use (상업적 사용 가능, Google 약관 동의 필요) |
| **HuggingFace** | https://huggingface.co/google/gemma-2-2b-it |
| **GGUF (bartowski)** | https://huggingface.co/bartowski/gemma-2-2b-it-GGUF |
| **GGUF (QuantFactory)** | https://huggingface.co/QuantFactory/gemma-2-2b-it-GGUF |
| **Q4_0 파일 크기** | ~1.6 GB (추정, Q4_K_M: 1.71GB) |
| **Q8_0 파일 크기** | ~2.78 GB |
| **인증/토큰** | HuggingFace 계정 + Gemma 라이선스 동의 필요 |
| **주요 특징** | 제한적 다국어, 추론/상식 강점, 소형 모델 대비 우수 벤치마크 |
| **llama.cpp 지원** | O (gemma2 아키텍처 지원) |
| **NPU 호환성** | 경계 - 2.61B로 파라미터 범위 경계, Q4_0 시 ~1.6GB로 cDSP 제한 내 |

### 2.7 Gemma 3 1B IT

| 항목 | 내용 |
|------|------|
| **파라미터** | 1.0B |
| **아키텍처** | Gemma3 (Transformer 변형) |
| **컨텍스트** | 32,768 토큰 |
| **라이선스** | Gemma Terms of Use (상업적 사용 가능, Google 약관 동의 필요) |
| **HuggingFace** | https://huggingface.co/google/gemma-3-1b-it |
| **GGUF (Google 공식 QAT)** | https://huggingface.co/google/gemma-3-1b-it-qat-q4_0-gguf |
| **GGUF (ggml-org)** | https://huggingface.co/ggml-org/gemma-3-1b-it-GGUF |
| **Q4_0 파일 크기** | ~0.6 GB |
| **Q4_K_M 파일 크기** | ~0.7 GB (추정) |
| **인증/토큰** | HuggingFace 계정 + Gemma 라이선스 동의 필요 |
| **주요 특징** | 텍스트 전용 (1B는 비전 미지원), 영어 중심, 32K 문맥 |
| **llama.cpp 지원** | O (gemma3 아키텍처 지원) |
| **NPU 호환성** | 매우 좋음 - Q4_0 시 ~0.6GB, Google이 QAT 최적화 GGUF 직접 제공 |
| **비고** | Google이 QAT(Quantization Aware Training) 적용 Q4_0 GGUF를 공식 제공하여 품질 우수 |

### 2.8 TinyLlama 1.1B Chat v1.0

| 항목 | 내용 |
|------|------|
| **파라미터** | 1.1B |
| **아키텍처** | LLaMA (Transformer + RoPE) |
| **컨텍스트** | 2,048 토큰 |
| **라이선스** | Apache 2.0 |
| **HuggingFace** | https://huggingface.co/TinyLlama/TinyLlama-1.1B-Chat-v1.0 |
| **GGUF (TheBloke)** | https://huggingface.co/TheBloke/TinyLlama-1.1B-Chat-v1.0-GGUF |
| **Q4_0 파일 크기** | ~0.64 GB |
| **Q4_K_M 파일 크기** | ~0.67 GB |
| **Q8_0 파일 크기** | ~1.09 GB |
| **인증/토큰** | 불필요 |
| **주요 특징** | 3조 토큰 학습, 초경량, 빠른 추론, ChatML 형식 |
| **llama.cpp 지원** | O (llama 아키텍처, 완전 호환) |
| **NPU 호환성** | 매우 좋음 - Q4_0 시 ~0.64GB, 극소형으로 가장 빠른 추론 기대 |
| **비고** | 2024년 모델이라 최신 모델 대비 품질은 다소 떨어짐 |

### 2.9 SmolLM2 135M Instruct

| 항목 | 내용 |
|------|------|
| **파라미터** | 0.135B |
| **아키텍처** | LLaMA 계열 (Transformer) |
| **컨텍스트** | 2,048 토큰 (추정) |
| **라이선스** | Apache 2.0 |
| **HuggingFace** | https://huggingface.co/HuggingFaceTB/SmolLM2-135M-Instruct |
| **GGUF** | https://huggingface.co/bartowski/SmolLM2-135M-Instruct-GGUF (커뮤니티) |
| **Q4_0 파일 크기** | ~0.08 GB (추정) |
| **인증/토큰** | 불필요 |
| **주요 특징** | 초소형, 엣지 디바이스 최적화, 영어 중심 |
| **llama.cpp 지원** | O (llama 아키텍처 호환) |
| **NPU 호환성** | 매우 좋음 - 극소형으로 메모리 부담 최소 |
| **비고** | 매우 작아서 기능 제한적이나 테스트/데모 용도로 적합 |

### 2.10 SmolLM2 360M Instruct

| 항목 | 내용 |
|------|------|
| **파라미터** | 0.36B |
| **아키텍처** | LLaMA 계열 (Transformer) |
| **컨텍스트** | 2,048 토큰 (추정) |
| **라이선스** | Apache 2.0 |
| **HuggingFace** | https://huggingface.co/HuggingFaceTB/SmolLM2-360M-Instruct |
| **GGUF** | https://huggingface.co/bartowski/SmolLM2-360M-Instruct-GGUF (커뮤니티) |
| **Q4_0 파일 크기** | ~0.23 GB |
| **인증/토큰** | 불필요 |
| **주요 특징** | 소형, 엣지 디바이스 최적화, 영어 중심, 지시 따르기 |
| **llama.cpp 지원** | O (llama 아키텍처 호환) |
| **NPU 호환성** | 매우 좋음 - 소형으로 메모리 부담 최소 |

### 2.11 SmolLM2 1.7B Instruct

| 항목 | 내용 |
|------|------|
| **파라미터** | 1.7B |
| **아키텍처** | LLaMA 계열 (Transformer) |
| **컨텍스트** | 8,192 토큰 |
| **라이선스** | Apache 2.0 |
| **HuggingFace** | https://huggingface.co/HuggingFaceTB/SmolLM2-1.7B-Instruct |
| **GGUF (bartowski)** | https://huggingface.co/bartowski/SmolLM2-1.7B-Instruct-GGUF |
| **GGUF (unsloth)** | https://huggingface.co/unsloth/SmolLM2-1.7B-Instruct-GGUF |
| **Q4_0 파일 크기** | ~0.99 GB |
| **Q4_K_M 파일 크기** | ~1.06 GB |
| **Q8_0 파일 크기** | ~1.8 GB (추정) |
| **BF16 크기** | ~3.4 GB |
| **인증/토큰** | 불필요 |
| **주요 특징** | 11조 토큰 학습, 효율적 소형 모델, 지시 따르기, 요약, 함수 호출 |
| **llama.cpp 지원** | O (llama 아키텍처 호환) |
| **NPU 호환성** | 좋음 - Q4_0 시 ~1GB, cDSP 4GB 제한 내 충분 |

### 2.12 StableLM 2 1.6B Chat

| 항목 | 내용 |
|------|------|
| **파라미터** | 1.6B (1,644,417,024) |
| **아키텍처** | StableLM (Transformer, 24 layers, 32 heads, 2048 hidden) |
| **컨텍스트** | 4,096 토큰 |
| **라이선스** | Stability AI License (상업적 사용 시 약관 동의 및 등록 필요) |
| **HuggingFace (base)** | https://huggingface.co/stabilityai/stablelm-2-1_6b |
| **HuggingFace (chat)** | https://huggingface.co/stabilityai/stablelm-2-1_6b-chat |
| **HuggingFace (zephyr)** | https://huggingface.co/stabilityai/stablelm-2-zephyr-1_6b |
| **GGUF** | https://huggingface.co/RichardErkhov/stabilityai_-_stablelm-2-1_6b-gguf (커뮤니티) |
| **Q4_0 파일 크기** | ~0.92 GB |
| **Q4_K_M 파일 크기** | ~0.96 GB |
| **Q8_0 파일 크기** | ~1.63 GB |
| **인증/토큰** | HuggingFace에서 이름/이메일 등록 필요 |
| **주요 특징** | 7개 언어 지원 (영/독/스/불/이/포/네), DPO 학습, ChatML 형식 |
| **llama.cpp 지원** | O (stablelm 아키텍처 지원) |
| **NPU 호환성** | 좋음 - Q4_0 시 ~0.92GB, cDSP 4GB 제한 내 충분 |
| **비고** | 출시 당시 2B 이하 모델 중 SOTA 성능. 공식 Q4_0/Q4_1/Q5_K_M GGUF 제공 |

---

## 3. NPU 호환성 종합 평가

### 3.1 Hexagon NPU 제약 사항 (메모리 참고)
- **cDSP 주소 공간**: 32비트 -> 최대 ~4GB
- **Galaxy S25 Ultra RAM**: 12GB
- **권장 모델 크기**: Q4_0 기준 4GB 이하 (cDSP 제한)
- **현재 Hexagon 백엔드 상태**: 양자화 MUL_MAT NPU 오프로드 미완성 (Q4_0 지원 진행 중)

### 3.2 llama.cpp 아키텍처 지원 상태

| 아키텍처 | llama.cpp 지원 | 해당 모델 |
|---------|--------------|---------|
| llama | O (최우선) | Llama 3.2, TinyLlama, SmolLM2 |
| qwen2 | O (공식) | Qwen2.5 시리즈 |
| phi3 | O (공식) | Phi-3.5 Mini |
| phi4 | O (공식) | Phi-4 Mini |
| gemma2 | O (공식) | Gemma 2 2B |
| gemma3 | O (공식) | Gemma 3 1B |
| stablelm | O (공식) | StableLM 2 1.6B |

### 3.3 Q4_0 양자화 파일 크기 비교 (작은 순)

| 순위 | 모델 | Q4_0 파일 크기 | RAM 추정 (추론 시) |
|-----|------|---------------|-------------------|
| 1 | SmolLM2 135M | ~0.08 GB | ~0.5 GB |
| 2 | SmolLM2 360M | ~0.23 GB | ~0.8 GB |
| 3 | Qwen2.5-0.5B | ~0.35 GB | ~1.0 GB |
| 4 | Gemma 3 1B | ~0.6 GB | ~1.5 GB |
| 5 | TinyLlama 1.1B | ~0.64 GB | ~1.5 GB |
| 6 | Llama 3.2 1B | ~0.77 GB | ~1.5 GB |
| 7 | StableLM 2 1.6B | ~0.92 GB | ~2.0 GB |
| 8 | Qwen2.5-1.5B | ~1.0 GB | ~2.0 GB |
| 9 | SmolLM2 1.7B | ~0.99 GB | ~2.0 GB |
| 10 | Gemma 2 2B | ~1.6 GB | ~3.0 GB |
| 11 | Phi-3.5 Mini (범위 초과) | ~2.2 GB | ~4.0 GB |
| 12 | Phi-4 Mini (범위 초과) | ~2.2 GB | ~4.0 GB |

---

## 4. 추천 모델 (우선순위)

### 4.1 1순위: 가장 균형 잡힌 선택

| 추천 | 모델 | 이유 |
|-----|------|------|
| **최우선** | **Qwen2.5-1.5B-Instruct** | Apache 2.0, 다국어(한국어 포함), 우수한 벤치마크, ~1GB, 인증 불필요 |
| **2순위** | **Llama 3.2 1B Instruct** | Meta 모바일 최적화, 128K 문맥, ~0.77GB, 우수한 llama.cpp 호환 |
| **3순위** | **Gemma 3 1B IT (QAT)** | Google의 QAT Q4_0 공식 GGUF, ~0.6GB, 품질 최적화 양자화 |

### 4.2 2순위: 특수 용도

| 추천 | 모델 | 이유 |
|-----|------|------|
| 초경량 테스트 | **Qwen2.5-0.5B-Instruct** | ~0.35GB, 다국어, Apache 2.0, NPU 성능 테스트 최적 |
| 최소 데모 | **SmolLM2 135M/360M** | ~0.08-0.23GB, Apache 2.0, 인증 불필요, 데모/POC용 |
| 효율적 영어 | **SmolLM2 1.7B Instruct** | ~0.99GB, Apache 2.0, 11T 토큰 학습, 함수 호출 지원 |
| 다국어 대화 | **StableLM 2 1.6B Chat** | ~0.92GB, 7개 언어 지원, DPO 대화 최적화 |

### 4.3 주의 모델

| 모델 | 주의 사항 |
|------|---------|
| Phi-3.5 Mini / Phi-4 Mini | 3.8B로 파라미터 범위 초과. cDSP 4GB 제한에 근접하여 NPU 오프로드 시 메모리 부족 가능 |
| Gemma 2 2B | 2.61B로 범위 경계. Q4_0 ~1.6GB로 사용 가능하지만 여유 적음 |
| TinyLlama 1.1B | 가장 가벼운 1B급이지만 2024년 모델로 최신 모델 대비 품질 열세 |

---

## 5. GGUF 다운로드 명령어 (참고)

```bash
# pip install -U "huggingface_hub[cli]"

# Qwen2.5-0.5B Q4_0
huggingface-cli download Qwen/Qwen2.5-0.5B-Instruct-GGUF qwen2.5-0.5b-instruct-q4_0.gguf --local-dir ./models

# Qwen2.5-1.5B Q4_K_M
huggingface-cli download Qwen/Qwen2.5-1.5B-Instruct-GGUF qwen2.5-1.5b-instruct-q4_k_m.gguf --local-dir ./models

# Llama 3.2 1B Q4_0 (인증 필요)
huggingface-cli download bartowski/Llama-3.2-1B-Instruct-GGUF --include "Llama-3.2-1B-Instruct-Q4_0.gguf" --local-dir ./models

# Gemma 3 1B QAT Q4_0 (인증 필요)
huggingface-cli download google/gemma-3-1b-it-qat-q4_0-gguf --local-dir ./models

# TinyLlama 1.1B Q4_0
huggingface-cli download TheBloke/TinyLlama-1.1B-Chat-v1.0-GGUF tinyllama-1.1b-chat-v1.0.Q4_0.gguf --local-dir ./models

# SmolLM2 1.7B Q4_0
huggingface-cli download bartowski/SmolLM2-1.7B-Instruct-GGUF --include "SmolLM2-1.7B-Instruct-Q4_0.gguf" --local-dir ./models

# StableLM 2 1.6B Q4_0 (등록 필요)
huggingface-cli download RichardErkhov/stabilityai_-_stablelm-2-1_6b-gguf stablelm-2-1_6b.Q4_0.gguf --local-dir ./models

# Gemma 2 2B Q4_0 (인증 필요)
huggingface-cli download bartowski/gemma-2-2b-it-GGUF --include "gemma-2-2b-it-Q4_0.gguf" --local-dir ./models
```

---

## 6. 라이선스 비교

| 라이선스 | 모델 | 상업적 사용 | 제한 사항 |
|---------|------|-----------|----------|
| **Apache 2.0** | Qwen2.5, TinyLlama, SmolLM2 | 무제한 | 없음 |
| **MIT** | Phi-3.5, Phi-4 | 무제한 | 없음 |
| **Llama 3.2 Community** | Llama 3.2 | 7억 MAU 이하 가능 | 월간 7억 활성 사용자 초과 시 Meta 별도 허가 필요 |
| **Gemma Terms of Use** | Gemma 2, Gemma 3 | 가능 | Google 약관 동의 필요, 일부 제한 |
| **Stability AI License** | StableLM 2 | 조건부 가능 | 이메일/이름 등록 필요, 약관 동의 |

> **상업적 사용 최적**: Apache 2.0 (Qwen2.5, SmolLM2, TinyLlama) 또는 MIT (Phi 시리즈)

---

## 7. 결론

Galaxy S25 Ultra의 Hexagon V79 NPU에서 ggml-hexagon 백엔드를 사용하는 프로젝트에 가장 적합한 모델은 다음과 같습니다:

1. **Qwen2.5-1.5B-Instruct**: 한국어 포함 다국어 지원, Apache 2.0, 우수한 품질/크기 비율, 인증 불필요
2. **Llama 3.2 1B Instruct**: Meta의 모바일 최적화, 128K 장문맥, llama.cpp 최우선 지원
3. **Gemma 3 1B IT QAT Q4_0**: Google의 양자화 인식 학습(QAT) 적용으로 Q4_0 품질 최고

NPU 성능 테스트용으로는 **Qwen2.5-0.5B** (~0.35GB)가 가장 가볍고 빠르게 테스트 가능하며, 인증이 불필요합니다.
