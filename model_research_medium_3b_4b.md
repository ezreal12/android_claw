# NPU 호환 중형 LLM 모델 조사 (3B ~ 4B 파라미터)

> 조사일: 2026-03-27
> 대상 디바이스: Galaxy S25 Ultra (Snapdragon 8 Elite, Hexagon V79 NPU)
> 백엔드: ggml-hexagon (llama.cpp)
> 필수 조건: GGUF 포맷, Q4_0 양자화 지원, 12GB RAM 이내

---

## 1. 모델 비교 요약표

| 모델 | 파라미터 | Q4_0 크기 | 라이선스 | llama.cpp 아키텍처 | 다국어 | 비전 | 인증 필요 | NPU 호환성 |
|------|---------|----------|---------|-------------------|-------|------|----------|-----------|
| **Llama 3.2 3B** | 3.21B | 1.92 GB | Llama 3.2 Community | `llama` | O (8개) | X | O (Meta 승인) | **높음** |
| **Llama 3.2 3B Instruct** | 3.21B | 1.92 GB | Llama 3.2 Community | `llama` | O (8개) | X | O (Meta 승인) | **높음** |
| **Qwen2.5 3B** | 3.09B | 1.83 GB | Qwen Research | `qwen2` | O (29개+) | X | X | **높음** |
| **Qwen2.5 3B Instruct** | 3.09B | 1.82 GB | Qwen Research | `qwen2` | O (29개+) | X | X | **높음** |
| **Phi-4 Mini 3.8B Instruct** | 3.84B | 2.33 GB | MIT | `phi3` | O (다국어) | X | X | **중간** |
| **Gemma 3 4B IT** | 4.3B | 2.36 GB | Gemma Terms of Use | `gemma3` | O (140개+) | O | X | **중간** |
| **Ministral 3 3B Instruct** | 3.0B | 2.05 GB | Apache 2.0 | `mistral3` | O (다국어) | O | X | **중간** |
| **StableLM Zephyr 3B** | 2.8B | 1.61 GB | Stability AI Community | `stablelm` | 제한적 | X | X | **낮음** |

---

## 2. 모델별 상세 분석

### 2.1 Llama 3.2 3B / 3B Instruct

| 항목 | 내용 |
|------|------|
| **개발사** | Meta |
| **파라미터** | 3.21B |
| **출시일** | 2024-09-25 |
| **라이선스** | Llama 3.2 Community License (상업적 사용 가능, 조건부) |
| **지원 언어** | 영어, 독일어, 프랑스어, 이탈리아어, 포르투갈어, 힌디어, 스페인어, 태국어 (8개 공식) |
| **컨텍스트 길이** | 128K 토큰 |
| **아키텍처** | LLaMA (GQA, Grouped-Query Attention) |
| **llama.cpp 아키텍처** | `llama` (완전 지원) |
| **인증/토큰** | **필요** - Meta에 사용 승인 요청 후 HuggingFace 토큰 필요 |

**양자화 파일 크기:**

| 양자화 | 파일 크기 |
|--------|----------|
| Q4_0 | 1.92 GB |
| Q4_K_M | 2.02 GB |
| Q8_0 | 3.42 GB |
| Q4_0_4_4 (ARM 최적화) | 1.92 GB |

**HuggingFace URL:**
- Base: https://huggingface.co/meta-llama/Llama-3.2-3B
- Instruct: https://huggingface.co/meta-llama/Llama-3.2-3B-Instruct

**GGUF 다운로드:**
- bartowski: https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF
- tensorblock: https://huggingface.co/tensorblock/Llama-3.2-3B-GGUF

**주요 특징:**
- llama.cpp에서 가장 안정적으로 지원되는 아키텍처
- Hexagon NPU 백엔드에서 `llama` 아키텍처 우선 지원
- Q4_0_4_4 ARM 최적화 양자화 사용 가능
- 8개 언어 공식 지원, 추가 언어 파인튜닝 가능

**NPU 호환성 분석:**
- `llama` 아키텍처는 ggml-hexagon 백엔드의 기본 타겟 아키텍처
- cDSP 32비트 주소 공간 (4GB 제한) 이내 - Q4_0 1.92GB로 충분
- RAM 사용량: ~2.9 GB (Q4_0 기준, 파일 크기 x 1.5)

---

### 2.2 Qwen2.5 3B / 3B Instruct

| 항목 | 내용 |
|------|------|
| **개발사** | Alibaba Cloud (Qwen Team) |
| **파라미터** | 3.09B |
| **출시일** | 2024-09 |
| **라이선스** | **Qwen Research License** (비상업적 무료, 상업적 사용시 별도 확인 필요) |
| **지원 언어** | 29개 이상 (영어, 중국어, 일본어, 한국어 포함) |
| **컨텍스트 길이** | 128K 토큰 (최대 8K 토큰 생성) |
| **아키텍처** | Qwen2 (GQA) |
| **llama.cpp 아키텍처** | `qwen2` (완전 지원) |
| **인증/토큰** | **불필요** - 자유롭게 다운로드 가능 |

> **주의:** Qwen2.5에서 3B와 72B 모델만 Qwen Research License이며, 나머지 모델(0.5B, 1.5B, 7B, 14B, 32B)은 Apache 2.0입니다.

**양자화 파일 크기:**

| 양자화 | 파일 크기 |
|--------|----------|
| Q4_0 | 1.83 GB |
| Q4_K_M | 1.93 GB |
| Q8_0 | 3.29 GB |

**HuggingFace URL:**
- Base: https://huggingface.co/Qwen/Qwen2.5-3B
- Instruct: https://huggingface.co/Qwen/Qwen2.5-3B-Instruct
- 공식 GGUF: https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF

**GGUF 다운로드:**
- bartowski: https://huggingface.co/bartowski/Qwen2.5-3B-Instruct-GGUF
- tensorblock: https://huggingface.co/tensorblock/Qwen2.5-3B-Instruct-GGUF

**주요 특징:**
- 한국어 포함 다국어 지원이 뛰어남
- llama.cpp가 공식적으로 Qwen2.5를 지원 (qwen2 아키텍처)
- 수학/코드 능력이 동일 크기 모델 대비 우수
- 18조 토큰으로 사전학습

**NPU 호환성 분석:**
- `qwen2` 아키텍처는 llama.cpp에서 `llama`와 유사한 수준으로 지원
- cDSP 제한 이내 - Q4_0 1.83GB로 충분
- RAM 사용량: ~2.7 GB (Q4_0 기준)
- Hexagon 백엔드에서의 호환성은 `llama` 아키텍처 다음으로 높을 것으로 예상

---

### 2.3 Phi-4 Mini 3.8B Instruct

| 항목 | 내용 |
|------|------|
| **개발사** | Microsoft |
| **파라미터** | 3.84B |
| **출시일** | 2025-02 |
| **라이선스** | MIT License |
| **지원 언어** | 다국어 (Multilingual MMLU 49.3%) |
| **컨텍스트 길이** | 128K 토큰 |
| **아키텍처** | Phi-3 계열 Transformer |
| **llama.cpp 아키텍처** | `phi3` |
| **인증/토큰** | **불필요** |

**양자화 파일 크기:**

| 양자화 | 파일 크기 |
|--------|----------|
| Q4_0 | 2.33 GB |
| Q4_K_M | 2.49 GB |
| Q8_0 | 4.08 GB |

**HuggingFace URL:**
- Instruct: https://huggingface.co/microsoft/Phi-4-mini-instruct
- Reasoning: https://huggingface.co/microsoft/Phi-4-mini-reasoning

**GGUF 다운로드:**
- bartowski: https://huggingface.co/bartowski/microsoft_Phi-4-mini-instruct-GGUF
- 공식 (Phi-3): https://huggingface.co/microsoft/Phi-3-mini-4k-instruct-gguf

**주요 특징:**
- MIT 라이선스로 상업적 사용 완전 자유
- 수학/추론 능력 뛰어남 (MATH 64.0, GSM8K 88.6)
- 동일 크기 모델 중 종합 벤치마크 최상위 (Overall 63.5)
- Phi-4-mini-reasoning 변형도 제공 (MATH-500: 94.6)
- 어휘 크기 200,064 토큰

**NPU 호환성 분석:**
- `phi3` 아키텍처는 llama.cpp에서 지원되지만 `llama`/`qwen2`보다 Hexagon 백엔드에서의 테스트 이력이 적음
- cDSP 제한 이내 - Q4_0 2.33GB로 충분
- RAM 사용량: ~3.5 GB (Q4_0 기준)
- Ollama에서 phi3 아키텍처로 실행 확인

---

### 2.4 Gemma 3 4B IT

| 항목 | 내용 |
|------|------|
| **개발사** | Google |
| **파라미터** | 4.3B (실효 파라미터) |
| **출시일** | 2025-03 |
| **라이선스** | Gemma Terms of Use (상업적 사용 가능, 조건부) |
| **지원 언어** | 140개 이상 |
| **컨텍스트 길이** | 128K 토큰 |
| **아키텍처** | Gemma3 (SigLIP 이미지 인코더 포함) |
| **llama.cpp 아키텍처** | `gemma3` |
| **인증/토큰** | **불필요** |
| **비전 지원** | **O** (이미지 입력 가능) |

**양자화 파일 크기:**

| 양자화 | 파일 크기 |
|--------|----------|
| Q4_0 | 2.36 GB |
| Q4_K_M | 2.49 GB |
| Q8_0 | 4.13 GB |
| Q4_0 (QAT) | 2.37 GB |

**HuggingFace URL:**
- IT: https://huggingface.co/google/gemma-3-4b-it
- QAT: https://huggingface.co/google/gemma-3-4b-it-qat

**GGUF 다운로드:**
- bartowski: https://huggingface.co/bartowski/google_gemma-3-4b-it-GGUF
- bartowski (QAT): https://huggingface.co/bartowski/google_gemma-3-4b-it-qat-GGUF
- tensorblock: https://huggingface.co/tensorblock/gemma-3-4b-it-GGUF

**주요 특징:**
- 140개+ 언어 지원 (가장 넓은 다국어 커버리지)
- 멀티모달 (비전) 지원 - 이미지 입력 가능
- QAT (Quantization-Aware Training) 버전 제공 - Q4_0 품질 향상
- Google에서 Gemma.cpp 별도 런타임도 제공

**NPU 호환성 분석:**
- `gemma3` 아키텍처는 llama.cpp에서 비교적 최근 지원 시작
- 비전 기능은 NPU에서 미지원 가능성 높음 (텍스트만 사용 권장)
- cDSP 제한 이내 - Q4_0 2.36GB로 충분하나, 4.3B는 경계 수준
- RAM 사용량: ~3.5 GB (Q4_0 기준)
- 비전 관련 추가 파일(mmproj) 제외 시 텍스트 전용으로 사용 가능

---

### 2.5 Ministral 3 3B Instruct (2512)

| 항목 | 내용 |
|------|------|
| **개발사** | Mistral AI |
| **파라미터** | 3.0B |
| **출시일** | 2025-12 |
| **라이선스** | **Apache 2.0** (완전 개방) |
| **지원 언어** | 다국어 (영, 프, 스, 독, 이, 포, 네, 중, 일, 한, 아랍어 등) |
| **컨텍스트 길이** | 미공개 (추정 32K+) |
| **아키텍처** | Mistral3 |
| **llama.cpp 아키텍처** | `mistral3` |
| **인증/토큰** | **불필요** |
| **비전 지원** | **O** (이미지 입력 가능) |

**양자화 파일 크기:**

| 양자화 | 파일 크기 |
|--------|----------|
| Q4_0 | 2.05 GB |
| Q4_K_M | 2.15 GB |
| Q8_0 | ~3.5 GB (추정) |

**HuggingFace URL:**
- Instruct: https://huggingface.co/mistralai/Ministral-3-3B-Instruct-2512
- Reasoning: https://huggingface.co/mistralai/Ministral-3-3B-Reasoning-2512-GGUF
- 공식 GGUF: https://huggingface.co/mistralai/Ministral-3-3B-Instruct-2512-GGUF

**GGUF 다운로드:**
- 공식: https://huggingface.co/mistralai/Ministral-3-3B-Instruct-2512-GGUF
- ggml-org: https://huggingface.co/ggml-org/Ministral-3-3B-Instruct-2512-GGUF
- bartowski: https://huggingface.co/bartowski/mistralai_Ministral-3-3B-Instruct-2512-GGUF
- unsloth: https://huggingface.co/unsloth/Ministral-3-3B-Instruct-2512-GGUF

**주요 특징:**
- Apache 2.0 라이선스 (가장 자유로운 라이선스)
- 멀티모달 (비전) 지원
- 추론(Reasoning) 특화 변형 제공 (AIME25: 0.721, MATH: 0.830)
- 에지 디바이스 배포 최적화 설계
- Ministral 3 가족 중 가장 작은 모델

**NPU 호환성 분석:**
- `mistral3` 아키텍처는 llama.cpp에서 2025년 말부터 지원
- Hexagon 백엔드에서의 `mistral3` 지원은 최신 llama.cpp 빌드 필요
- cDSP 제한 이내 - Q4_0 2.05GB로 충분
- RAM 사용량: ~3.1 GB (Q4_0 기준)
- 비전 기능은 NPU에서 미지원 가능성 높음

---

### 2.6 StableLM Zephyr 3B

| 항목 | 내용 |
|------|------|
| **개발사** | Stability AI |
| **파라미터** | 2.8B |
| **출시일** | 2023-12 |
| **라이선스** | Stability AI Community License (비상업: 무료, 상업: 조건부) |
| **지원 언어** | 주로 영어 |
| **컨텍스트 길이** | 4K 토큰 |
| **아키텍처** | StableLM (GPT-NeoX 기반) |
| **llama.cpp 아키텍처** | `stablelm` |
| **인증/토큰** | **불필요** |

**양자화 파일 크기:**

| 양자화 | 파일 크기 |
|--------|----------|
| Q4_0 | 1.61 GB |
| Q4_K_S | 1.62 GB |
| Q4_K_M | ~1.70 GB (추정) |
| Q8_0 | ~2.8 GB (추정) |

**HuggingFace URL:**
- 원본: https://huggingface.co/stabilityai/stablelm-zephyr-3b

**GGUF 다운로드:**
- TheBloke: https://huggingface.co/TheBloke/stablelm-zephyr-3b-GGUF

**주요 특징:**
- 가장 작은 파일 크기 (Q4_0 1.61GB)
- 2023년 모델로 상대적으로 오래됨
- 영어 중심 (다국어 제한)
- 4K 컨텍스트로 현재 기준 매우 짧음
- HugginFaceH4의 Zephyr 7B 훈련 파이프라인 기반

**NPU 호환성 분석:**
- `stablelm` 아키텍처는 llama.cpp에서 지원되지만 주류가 아님
- Hexagon 백엔드에서 stablelm 아키텍처의 지원은 미확인
- 파일 크기가 가장 작아 메모리 부담 최소
- 오래된 모델이라 최신 백엔드 최적화 혜택을 못 받을 가능성

---

## 3. NPU 호환성 종합 평가

### 3.1 Hexagon V79 NPU 제약 조건

| 제약 | 상세 |
|------|------|
| cDSP 주소 공간 | 32비트 (최대 4GB) |
| 지원 양자화 | Q4_0 (필수), Q8_0, MXFP4 가능 |
| 지원 연산 | ADD, MUL, SUB, DIV, LOG, SQRT (FP32), MUL_MAT (부분) |
| 양자화 MUL_MAT | 미완성 (가장 큰 병목) |
| 디바이스 RAM | 12GB |

### 3.2 NPU 호환성 등급

| 등급 | 모델 | 사유 |
|------|------|------|
| **A (최우선 추천)** | Llama 3.2 3B Instruct | `llama` 아키텍처 = Hexagon 백엔드 기본 타겟, 가장 많은 테스트 이력 |
| **A (최우선 추천)** | Qwen2.5 3B Instruct | `qwen2` 아키텍처 안정 지원, 한국어 지원 우수, 인증 불필요 |
| **B (권장)** | Phi-4 Mini 3.8B Instruct | MIT 라이선스, 우수한 벤치마크, `phi3` 아키텍처 지원됨 |
| **B (권장)** | Ministral 3 3B Instruct | Apache 2.0, 비전 지원, 최신 모델, `mistral3` 아키텍처 지원 |
| **B- (조건부 권장)** | Gemma 3 4B IT | 4.3B로 경계 수준, `gemma3` 아키텍처 비교적 신규 |
| **C (비추천)** | StableLM Zephyr 3B | 오래된 모델, 영어 전용, 짧은 컨텍스트, 비주류 아키텍처 |

### 3.3 추천 우선순위

**1순위: Qwen2.5 3B Instruct**
- 이유: 인증 불필요, 한국어 지원 우수, Q4_0 1.82GB로 가장 작은 편, `qwen2` 아키텍처 안정 지원

**2순위: Llama 3.2 3B Instruct**
- 이유: `llama` 아키텍처로 Hexagon 백엔드 기본 타겟, 가장 넓은 호환성
- 단점: Meta 승인 필요 (HuggingFace 토큰)

**3순위: Phi-4 Mini 3.8B Instruct**
- 이유: MIT 라이선스 완전 자유, 동급 최강 벤치마크 성능
- 단점: 약간 큰 파일 크기 (2.33GB), `phi3` 아키텍처 Hexagon 테스트 이력 적음

**4순위: Ministral 3 3B Instruct**
- 이유: Apache 2.0 라이선스, 비전 지원, 최신 모델
- 단점: `mistral3` 아키텍처가 매우 최신이라 Hexagon 백엔드 호환성 미확인

---

## 4. 다운로드 명령어 (Q4_0)

```bash
# Llama 3.2 3B Instruct (Meta 승인 필요)
huggingface-cli download bartowski/Llama-3.2-3B-Instruct-GGUF \
  --include "Llama-3.2-3B-Instruct-Q4_0.gguf" --local-dir ./models/

# Qwen2.5 3B Instruct (인증 불필요)
huggingface-cli download bartowski/Qwen2.5-3B-Instruct-GGUF \
  --include "Qwen2.5-3B-Instruct-Q4_0.gguf" --local-dir ./models/

# Phi-4 Mini Instruct (인증 불필요)
huggingface-cli download bartowski/microsoft_Phi-4-mini-instruct-GGUF \
  --include "Phi-4-mini-instruct-Q4_0.gguf" --local-dir ./models/

# Gemma 3 4B IT (인증 불필요)
huggingface-cli download bartowski/google_gemma-3-4b-it-GGUF \
  --include "google_gemma-3-4b-it-Q4_0.gguf" --local-dir ./models/

# Ministral 3 3B Instruct (인증 불필요)
huggingface-cli download bartowski/mistralai_Ministral-3-3B-Instruct-2512-GGUF \
  --include "Ministral-3-3B-Instruct-2512-Q4_0.gguf" --local-dir ./models/

# StableLM Zephyr 3B (인증 불필요)
huggingface-cli download TheBloke/stablelm-zephyr-3b-GGUF \
  --include "stablelm-zephyr-3b.Q4_0.gguf" --local-dir ./models/
```

---

## 5. RAM 사용량 추정

> 공식: `필요 RAM = 모델 파일 크기 x 1.5`

| 모델 | Q4_0 크기 | 추정 RAM | 12GB RAM 여유 |
|------|----------|---------|--------------|
| Qwen2.5 3B Instruct | 1.82 GB | ~2.7 GB | 충분 (9.3GB 여유) |
| Llama 3.2 3B Instruct | 1.92 GB | ~2.9 GB | 충분 (9.1GB 여유) |
| Ministral 3 3B Instruct | 2.05 GB | ~3.1 GB | 충분 (8.9GB 여유) |
| Phi-4 Mini 3.8B Instruct | 2.33 GB | ~3.5 GB | 충분 (8.5GB 여유) |
| Gemma 3 4B IT | 2.36 GB | ~3.5 GB | 충분 (8.5GB 여유) |
| StableLM Zephyr 3B | 1.61 GB | ~2.4 GB | 충분 (9.6GB 여유) |

> 모든 모델이 12GB RAM 제한 이내에서 충분히 동작 가능합니다.

---

## 6. 벤치마크 비교 (동일 크기 모델)

| 벤치마크 | Phi-4 Mini | Qwen2.5 3B | Llama 3.2 3B | Ministral 3 3B | Gemma 3 4B |
|----------|-----------|-----------|-------------|---------------|-----------|
| MMLU (5-shot) | **67.3** | 65.0 | 61.8 | 70.7 | 58.9 |
| MATH (CoT) | **64.0** | 61.7 | 46.7 | 60.1 | 29.4 |
| GSM8K (8-shot) | **88.6** | 80.6 | 75.6 | 83.0 | - |
| Arena Hard | 32.8 | 32.0 | 17.0 | 30.5 | 31.8 |
| 다국어 MMLU | 49.3 | **55.9** | 48.1 | 65.2 | 51.6 |

> Ministral 3 3B의 MMLU 70.7, 다국어 MMLU 65.2는 Base 모델 기준이며 Instruct 모델과 다른 설정으로 직접 비교에 주의 필요합니다.

---

## 7. 참고사항

### 7.1 ggml-hexagon 백엔드 현재 상태
- Hexagon 백엔드는 llama.cpp에 공식 병합됨 (In Progress 상태)
- 양자화 MUL_MAT NPU 오프로드가 미완성으로, 현재 대부분의 연산은 CPU에서 처리될 가능성
- Q4_0 양자화는 Hexagon NPU에서 가장 많이 테스트된 양자화 포맷
- unsigned PD 지원으로 root 없이 NPU 접근 가능 (Galaxy S25 Ultra 확인)

### 7.2 Genie Runtime 참고 성능 (Galaxy S25 Ultra)
- Llama 3B NPU: ~10 tok/s
- Llama 8B NPU: ~5 tok/s
- Nexa AI NPU 90 tok/s vs CPU 37 tok/s (모델 미상)

### 7.3 라이선스 요약

| 라이선스 유형 | 모델 | 상업적 사용 |
|-------------|------|-----------|
| Apache 2.0 | Ministral 3 3B | **완전 자유** |
| MIT | Phi-4 Mini 3.8B | **완전 자유** |
| Gemma ToU | Gemma 3 4B | 조건부 허용 |
| Llama 3.2 Community | Llama 3.2 3B | 조건부 허용 (7억 MAU 제한) |
| Qwen Research | Qwen2.5 3B | **비상업적 무료, 상업적 별도 확인** |
| Stability AI Community | StableLM Zephyr 3B | 조건부 허용 |
