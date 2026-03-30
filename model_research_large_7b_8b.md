# NPU 호환 대형 LLM 모델 조사 (7B ~ 8B 파라미터)

> 조사일: 2026-03-27
> 대상 디바이스: Galaxy S25 Ultra (12GB RAM, Snapdragon 8 Elite, Hexagon V79 NPU)
> 백엔드: ggml-hexagon (llama.cpp 공식 Hexagon 백엔드)
> 필수 양자화: Q4_0 (GGUF 포맷)

---

## 1. 환경 제약 조건 요약

| 항목 | 값 | 비고 |
|------|-----|------|
| 디바이스 | Galaxy S25 Ultra | SM8750-AB (Snapdragon 8 Elite) |
| 총 RAM | 12GB | OS + 앱 + 모델 + KV 캐시 공유 |
| NPU | Hexagon V79 (HTP Gen 4) | 50 TOPS (INT8), cDSP 도메인 |
| cDSP 주소 공간 | 32비트 (최대 4GB) | NPU에 직접 매핑 가능한 모델 크기 제한 |
| 가용 RAM (모델용 추정) | ~7-8GB | OS ~3GB + 앱 ~1GB 제외 |
| KV 캐시 오버헤드 | ~0.5-2GB | 컨텍스트 길이에 따라 변동 |
| 실질 모델 크기 제한 | ~4.5-6GB | KV 캐시 + 런타임 오버헤드 고려 |

### 핵심 제약 사항
1. **cDSP 32비트 주소 공간**: NPU에 오프로드 시 모델이 4GB 이내여야 함 (cDSP 주소 공간 제한)
2. **Q4_0 MUL_MAT 오프로드**: ggml-hexagon 백엔드에서 양자화 MUL_MAT의 NPU 오프로드는 진행 중 (완전하지 않음)
3. **실행 모드**: 현재 CPU 추론 위주 + 부분적 NPU 오프로드 가능
4. **Q4_0 필수**: Hexagon NPU의 vlut16 명령어로 INT4→FP16 변환 최적화가 Q4_0에 맞춰 구현됨

---

## 2. 모델별 상세 조사

### 2.1 Meta Llama 3.1 8B / 8B Instruct

| 항목 | 내용 |
|------|------|
| **모델명** | Meta-Llama-3.1-8B / Meta-Llama-3.1-8B-Instruct |
| **파라미터 수** | 8.03B |
| **아키텍처** | LlamaForCausalLM (GQA, RoPE) |
| **컨텍스트 길이** | 128K |
| **학습 데이터** | 15T+ 토큰 |
| **지원 언어** | 영어, 독일어, 프랑스어, 이탈리아어, 포르투갈어, 힌디어, 스페인어, 태국어 |
| **라이선스** | Llama 3.1 Community License (상업적 사용 가능, 월간 7억 MAU 미만) |
| **인증/토큰 필요** | HuggingFace에서 Meta 라이선스 동의 필요 |
| **HuggingFace URL** | https://huggingface.co/meta-llama/Llama-3.1-8B-Instruct |
| **GGUF 다운로드 (bartowski)** | https://huggingface.co/bartowski/Meta-Llama-3.1-8B-Instruct-GGUF |
| **Q4_0 파일 크기** | **~4.68GB** |
| **12GB RAM 실행 가능 여부** | 가능 (모델 4.68GB + KV 캐시 ~1GB = ~5.7GB, 충분한 여유) |
| **NPU 호환성** | llama 아키텍처 지원, Q4_0 지원. 단, 모델 크기(4.68GB)가 cDSP 4GB 제한 초과 → **NPU 전체 오프로드 불가**, CPU 추론 + 부분 오프로드 가능 |
| **주요 특징** | 범용 대화/지시 모델. 다국어 지원. 코딩, 수학, 추론 능력 우수. 가장 널리 사용되는 오픈소스 8B 모델 |

### 2.2 Qwen2.5 7B / 7B Instruct

| 항목 | 내용 |
|------|------|
| **모델명** | Qwen2.5-7B / Qwen2.5-7B-Instruct |
| **파라미터 수** | 7.61B |
| **아키텍처** | Qwen2ForCausalLM (GQA, RoPE) |
| **컨텍스트 길이** | 128K (1M 버전도 존재) |
| **지원 언어** | 29개 이상 언어 (영어, 중국어, 한국어 포함) |
| **라이선스** | **Apache 2.0** (가장 관대한 오픈소스 라이선스) |
| **인증/토큰 필요** | 불필요 (자유 다운로드) |
| **HuggingFace URL** | https://huggingface.co/Qwen/Qwen2.5-7B-Instruct |
| **GGUF 다운로드 (bartowski)** | https://huggingface.co/bartowski/Qwen2.5-7B-Instruct-GGUF |
| **Q4_0 파일 크기** | **~4.44GB** |
| **12GB RAM 실행 가능 여부** | 가능 (모델 4.44GB + KV 캐시 ~1GB = ~5.4GB, 충분한 여유) |
| **NPU 호환성** | qwen2 아키텍처 llama.cpp 지원. Q4_0 지원. cDSP 4GB 제한 초과(4.44GB) → **NPU 전체 오프로드 제한적**, CPU 추론 + 부분 오프로드 가능 |
| **주요 특징** | 한국어 지원 우수. 코딩/수학/추론 능력 매우 강함. Apache 2.0 라이선스로 상업적 사용 자유. Llama 3.1 8B 대비 더 작은 Q4_0 크기 |

### 2.3 Mistral 7B v0.3 / 7B Instruct v0.3

| 항목 | 내용 |
|------|------|
| **모델명** | Mistral-7B-v0.3 / Mistral-7B-Instruct-v0.3 |
| **파라미터 수** | 7.25B |
| **아키텍처** | MistralForCausalLM (GQA, Sliding Window Attention) |
| **컨텍스트 길이** | 32K |
| **지원 언어** | 주로 영어 (다국어 부분 지원) |
| **라이선스** | **Apache 2.0** |
| **인증/토큰 필요** | 불필요 (자유 다운로드) |
| **HuggingFace URL** | https://huggingface.co/mistralai/Mistral-7B-Instruct-v0.3 |
| **GGUF 다운로드 (bartowski)** | https://huggingface.co/bartowski/Mistral-7B-Instruct-v0.3-GGUF |
| **Q4_0 파일 크기** | **~4.11GB** |
| **12GB RAM 실행 가능 여부** | 가능 (모델 4.11GB + KV 캐시 ~0.8GB = ~4.9GB, 넉넉한 여유) |
| **NPU 호환성** | llama 계열 아키텍처 지원. Q4_0 지원. cDSP 4GB 제한에 근접(4.11GB) → **NPU 오프로드 매우 빠듯**, 부분 오프로드 가능성 있음 |
| **주요 특징** | 가벼운 7B 모델 중 효율성 우수. v0.3에서 확장 어휘(32K vocab) 및 function calling 지원 추가. 추론 속도 빠름 |

### 2.4 Google Gemma 2 9B / 9B IT

| 항목 | 내용 |
|------|------|
| **모델명** | gemma-2-9b / gemma-2-9b-it |
| **파라미터 수** | 9.24B |
| **아키텍처** | Gemma2ForCausalLM (특수 어텐션 구조) |
| **컨텍스트 길이** | 8K |
| **지원 언어** | 주로 영어 |
| **라이선스** | **Gemma Terms of Use** (상업적 사용 가능, Google 이용약관 준수) |
| **인증/토큰 필요** | HuggingFace에서 Google 라이선스 동의 필요 |
| **HuggingFace URL** | https://huggingface.co/google/gemma-2-9b-it |
| **GGUF 다운로드** | https://huggingface.co/bartowski/gemma-2-9b-it-GGUF |
| **Q4_0 파일 크기** | **~5.44GB** |
| **12GB RAM 실행 가능 여부** | 가능하나 빠듯함 (모델 5.44GB + KV 캐시 ~1GB = ~6.4GB, 여유 적음) |
| **NPU 호환성** | gemma 아키텍처 llama.cpp 지원. Q4_0 지원. **cDSP 4GB 제한 크게 초과(5.44GB) → NPU 오프로드 불가**, CPU 전용 추론 |
| **주요 특징** | 9B 파라미터로 동급 최강 벤치마크 성능. 단, Q4_0 크기가 커서 NPU 활용 불가. RAM도 빠듯. 컨텍스트 길이 8K로 짧음 |

### 2.5 Microsoft Phi-3 Medium (14B) -- 범위 초과 참고

| 항목 | 내용 |
|------|------|
| **모델명** | Phi-3-medium-4k-instruct / Phi-3-medium-128k-instruct |
| **파라미터 수** | **14B** (7B~8B 범위 초과) |
| **아키텍처** | Phi3ForCausalLM |
| **Q4_0 파일 크기** | **~8GB+** (추정) |
| **12GB RAM 실행 가능 여부** | **불가** (모델만 8GB+, KV 캐시 포함 시 12GB 초과) |
| **NPU 호환성** | **cDSP 4GB 제한 크게 초과 → NPU 오프로드 불가** |
| **비고** | Phi-3 Medium은 14B 모델로 7B~8B 범위에 해당하지 않음. Phi-3 Mini (3.8B)는 소형 모델 범위. **이 범위에 맞는 Phi 모델 없음** |

> **참고**: Phi-3.5 Mini Instruct (3.82B, Q4_0 ~2.18GB)는 소형 모델 범위(1B~4B)에 해당합니다.

### 2.6 01.AI Yi-1.5 6B / 6B Chat

| 항목 | 내용 |
|------|------|
| **모델명** | Yi-1.5-6B / Yi-1.5-6B-Chat |
| **파라미터 수** | 6.06B |
| **아키텍처** | LlamaForCausalLM (Yi 변형) |
| **컨텍스트 길이** | 4K (기본), 16K/32K 버전 존재 |
| **학습 데이터** | 3.6T 토큰 (Yi 기반 + 500B 추가) |
| **지원 언어** | 영어, 중국어 |
| **라이선스** | **Apache 2.0** |
| **인증/토큰 필요** | 불필요 (자유 다운로드) |
| **HuggingFace URL** | https://huggingface.co/01-ai/Yi-1.5-6B-Chat |
| **GGUF 다운로드 (bartowski)** | https://huggingface.co/bartowski/Yi-1.5-6B-Chat-GGUF |
| **Q4_0 파일 크기** | **~3.48GB** |
| **12GB RAM 실행 가능 여부** | **매우 여유** (모델 3.48GB + KV 캐시 ~0.5GB = ~4GB, 8GB 여유) |
| **NPU 호환성** | llama 계열 아키텍처 지원. Q4_0 지원. **cDSP 4GB 제한 이내(3.48GB) → NPU 오프로드 가능!** |
| **주요 특징** | 6B로 가장 작은 모델이지만 코딩/수학/추론 능력 양호. cDSP 제한 내에서 NPU 활용 가능한 유일한 대형 모델 후보. 중국어 능력 우수 |

### 2.7 DeepSeek-R1-Distill-Qwen-7B

| 항목 | 내용 |
|------|------|
| **모델명** | DeepSeek-R1-Distill-Qwen-7B |
| **파라미터 수** | 7.61B (Qwen2.5-7B 기반 증류) |
| **아키텍처** | Qwen2ForCausalLM |
| **컨텍스트 길이** | 128K |
| **지원 언어** | 영어, 중국어 등 다국어 |
| **라이선스** | **MIT License** |
| **인증/토큰 필요** | 불필요 (자유 다운로드) |
| **HuggingFace URL** | https://huggingface.co/deepseek-ai/DeepSeek-R1-Distill-Qwen-7B |
| **GGUF 다운로드 (bartowski)** | https://huggingface.co/bartowski/DeepSeek-R1-Distill-Qwen-7B-GGUF |
| **Q4_0 파일 크기** | **~4.44GB** |
| **12GB RAM 실행 가능 여부** | 가능 (모델 4.44GB + KV 캐시 ~1GB = ~5.4GB, 충분한 여유) |
| **NPU 호환성** | qwen2 아키텍처 지원. Q4_0 지원. cDSP 4GB 제한 초과(4.44GB) → **NPU 전체 오프로드 제한적**, 부분 오프로드 가능 |
| **주요 특징** | DeepSeek-R1의 추론 능력을 7B 모델로 증류. MATH-500: 92.8%, AIME 2024: 55.5%. 추론/수학 특화 모델. MIT 라이선스로 매우 자유로운 사용 |

### 2.8 DeepSeek-R1-Distill-Llama-8B

| 항목 | 내용 |
|------|------|
| **모델명** | DeepSeek-R1-Distill-Llama-8B |
| **파라미터 수** | 8.03B (Llama-3.1-8B 기반 증류) |
| **아키텍처** | LlamaForCausalLM |
| **컨텍스트 길이** | 128K |
| **지원 언어** | 영어 중심 |
| **라이선스** | **Llama 3.1 Community License** (베이스 모델 라이선스 계승) |
| **인증/토큰 필요** | HuggingFace에서 라이선스 동의 필요 |
| **HuggingFace URL** | https://huggingface.co/deepseek-ai/DeepSeek-R1-Distill-Llama-8B |
| **GGUF 다운로드 (bartowski)** | https://huggingface.co/bartowski/DeepSeek-R1-Distill-Llama-8B-GGUF |
| **Q4_0 파일 크기** | **~4.68GB** |
| **12GB RAM 실행 가능 여부** | 가능 (모델 4.68GB + KV 캐시 ~1GB = ~5.7GB, 충분한 여유) |
| **NPU 호환성** | llama 아키텍처 지원. Q4_0 지원. cDSP 4GB 제한 초과(4.68GB) → **NPU 전체 오프로드 불가**, CPU 추론 + 부분 오프로드 가능 |
| **주요 특징** | DeepSeek-R1의 추론 능력을 Llama-8B로 증류. MATH-500: 89.1%, AIME 2024: 50.4%. Qwen-7B 증류 버전 대비 약간 낮은 수학 성능이지만 영어 능력 우수 |

---

## 3. 종합 비교표

| 모델 | 파라미터 | Q4_0 크기 | 라이선스 | 인증 필요 | 12GB RAM | NPU 오프로드 | 한국어 | 추천도 |
|------|---------|----------|---------|----------|---------|------------|--------|--------|
| **Qwen2.5-7B-Instruct** | 7.61B | 4.44GB | Apache 2.0 | 불필요 | 가능 | 제한적 (4GB 초과) | 우수 | ★★★★★ |
| **DeepSeek-R1-Distill-Qwen-7B** | 7.61B | 4.44GB | MIT | 불필요 | 가능 | 제한적 (4GB 초과) | 양호 | ★★★★★ |
| **Yi-1.5-6B-Chat** | 6.06B | 3.48GB | Apache 2.0 | 불필요 | 매우 여유 | **가능 (4GB 이내)** | 미지원 | ★★★★☆ |
| **Mistral-7B-Instruct-v0.3** | 7.25B | 4.11GB | Apache 2.0 | 불필요 | 가능 | 빠듯 (~4GB) | 미지원 | ★★★★☆ |
| **Llama-3.1-8B-Instruct** | 8.03B | 4.68GB | Llama 3.1 | 필요 | 가능 | 불가 (4GB 초과) | 미지원 | ★★★☆☆ |
| **DeepSeek-R1-Distill-Llama-8B** | 8.03B | 4.68GB | Llama 3.1 | 필요 | 가능 | 불가 (4GB 초과) | 미지원 | ★★★☆☆ |
| **Gemma-2-9B-IT** | 9.24B | 5.44GB | Gemma ToU | 필요 | 빠듯 | 불가 (4GB 초과) | 미지원 | ★★☆☆☆ |
| **Phi-3-Medium (14B)** | 14B | ~8GB+ | MIT | 불필요 | **불가** | 불가 | 미지원 | ☆☆☆☆☆ |

---

## 4. NPU 호환성 심층 분석

### 4.1 cDSP 32비트 주소 공간 제한

Hexagon NPU(cDSP)는 32비트 주소 공간을 사용하므로 최대 4GB까지만 메모리 매핑 가능합니다. 이는 NPU에 오프로드할 수 있는 모델의 최대 크기를 실질적으로 4GB 이하로 제한합니다.

| Q4_0 크기 범위 | NPU 오프로드 | 해당 모델 |
|--------------|------------|---------|
| **4GB 미만** | 전체 가능 | Yi-1.5-6B (3.48GB) |
| **4.0~4.2GB** | 빠듯/부분 가능 | Mistral-7B (4.11GB) |
| **4.2~4.7GB** | 제한적/부분만 | Qwen2.5-7B (4.44GB), DeepSeek-R1-Distill-Qwen-7B (4.44GB), Llama-3.1-8B (4.68GB), DeepSeek-R1-Distill-Llama-8B (4.68GB) |
| **4.7GB 초과** | 불가 (CPU 전용) | Gemma-2-9B (5.44GB), Phi-3-Medium (8GB+) |

### 4.2 현재 ggml-hexagon 백엔드 상태

- **지원 연산**: ADD, MUL, SUB, DIV, LOG, SQRT (FP32), MUL_MAT (FP32, 부분)
- **양자화 MUL_MAT**: Q4_0 등 양자화 텐서의 MUL_MAT NPU 오프로드는 **아직 미완성** (가장 큰 병목)
- **실질 동작**: 현재는 대부분 CPU에서 추론하며, FP32 연산 일부만 NPU로 오프로드
- **향후 전망**: Q4_0 MUL_MAT 오프로드 완성 시 속도 대폭 향상 기대 (논문: arXiv 2509.23324에서 NPU 90 tok/s 달성 사례)

### 4.3 Hexagon NPU Q4_0 최적화 (논문 기반)

arXiv 2509.23324 (llama.cpp-npu) 논문에 따르면:
- **vlut16 명령어**로 Q4_0 INT4→FP16 변환을 테이블 룩업으로 수행 (고효율)
- Galaxy S25 Ultra에서 NPU 사용 시 **90 tok/s** 달성 (CPU 37 tok/s 대비 2.4배)
- 단, 이는 최적화된 커스텀 구현 기준이며, 공식 ggml-hexagon에서는 아직 동일 수준 미달

---

## 5. 12GB RAM에서의 실행 가능성 상세

### 메모리 사용량 추정 (Q4_0, 2048 컨텍스트 기준)

| 모델 | 모델 크기 | KV 캐시 (2K ctx) | 런타임 오버헤드 | 총 예상 | 가용 RAM (~8GB) |
|------|----------|----------------|--------------|---------|---------------|
| Yi-1.5-6B | 3.48GB | ~0.4GB | ~0.3GB | ~4.2GB | 충분 (3.8GB 여유) |
| Mistral-7B | 4.11GB | ~0.5GB | ~0.3GB | ~4.9GB | 충분 (3.1GB 여유) |
| Qwen2.5-7B | 4.44GB | ~0.5GB | ~0.3GB | ~5.2GB | 충분 (2.8GB 여유) |
| DS-R1-Qwen-7B | 4.44GB | ~0.5GB | ~0.3GB | ~5.2GB | 충분 (2.8GB 여유) |
| Llama-3.1-8B | 4.68GB | ~0.5GB | ~0.3GB | ~5.5GB | 충분 (2.5GB 여유) |
| DS-R1-Llama-8B | 4.68GB | ~0.5GB | ~0.3GB | ~5.5GB | 충분 (2.5GB 여유) |
| Gemma-2-9B | 5.44GB | ~0.6GB | ~0.3GB | ~6.3GB | 빠듯 (1.7GB 여유) |

> 모든 7B~8B 모델은 12GB RAM에서 2K 컨텍스트로 실행 가능합니다. Gemma-2-9B는 여유가 적어 주의가 필요합니다.

---

## 6. 추천 순위 및 근거

### Tier 1: 최우선 추천

#### 1위: Qwen2.5-7B-Instruct
- **근거**: 한국어 지원 우수, Apache 2.0 라이선스, Q4_0 크기 4.44GB로 RAM 여유, 코딩/수학/추론 능력 최상급, 인증 불필요
- **GGUF URL**: `https://huggingface.co/bartowski/Qwen2.5-7B-Instruct-GGUF`
- **파일명**: `Qwen2.5-7B-Instruct-Q4_0.gguf`

#### 2위: DeepSeek-R1-Distill-Qwen-7B
- **근거**: MIT 라이선스(가장 자유), 추론/수학 특화(MATH-500: 92.8%), Qwen2.5-7B 기반이므로 동일한 Q4_0 크기, 인증 불필요
- **GGUF URL**: `https://huggingface.co/bartowski/DeepSeek-R1-Distill-Qwen-7B-GGUF`
- **파일명**: `DeepSeek-R1-Distill-Qwen-7B-Q4_0.gguf`

### Tier 2: 좋은 선택

#### 3위: Yi-1.5-6B-Chat
- **근거**: Q4_0 3.48GB로 **유일하게 cDSP 4GB 제한 이내** → NPU 완전 오프로드 가능. Apache 2.0. 다만 6B로 성능은 7B 대비 낮음
- **GGUF URL**: `https://huggingface.co/bartowski/Yi-1.5-6B-Chat-GGUF`
- **파일명**: `Yi-1.5-6B-Chat-Q4_0.gguf` (bartowski에는 Q4_0 직접 없음, second-state 또는 QuantFactory 참조)
- **대안 URL**: `https://huggingface.co/second-state/Yi-1.5-6B-Chat-GGUF`

#### 4위: Mistral-7B-Instruct-v0.3
- **근거**: Q4_0 4.11GB로 비교적 작음(cDSP 근접), Apache 2.0, 빠른 추론, function calling 지원
- **GGUF URL**: `https://huggingface.co/bartowski/Mistral-7B-Instruct-v0.3-GGUF`
- **파일명**: `Mistral-7B-Instruct-v0.3-Q4_0.gguf` (bartowski에 Q4_0 미포함 시 QuantFactory 참조)
- **대안 URL**: `https://huggingface.co/QuantFactory/Mistral-7B-Instruct-v0.3-GGUF`

### Tier 3: 조건부 추천

#### 5위: Llama-3.1-8B-Instruct
- **근거**: 가장 널리 사용되는 8B 모델, 생태계 우수. 단, 라이선스 동의 필요, Q4_0 4.68GB로 NPU 활용 불가
- **GGUF URL**: `https://huggingface.co/bartowski/Meta-Llama-3.1-8B-Instruct-GGUF`
- **파일명**: `Meta-Llama-3.1-8B-Instruct-Q4_0.gguf`

#### 6위: DeepSeek-R1-Distill-Llama-8B
- **근거**: 추론 특화, Llama 기반이라 호환성 우수. 단, 라이선스 동의 필요, Q4_0 4.68GB
- **GGUF URL**: `https://huggingface.co/bartowski/DeepSeek-R1-Distill-Llama-8B-GGUF`
- **파일명**: `DeepSeek-R1-Distill-Llama-8B-Q4_0.gguf`

### Tier 4: 비추천

#### 7위: Gemma-2-9B-IT
- **근거**: Q4_0 5.44GB로 NPU 불가, RAM 빠듯, 라이선스 동의 필요, 컨텍스트 8K로 짧음
- 성능은 우수하나 모바일 환경에서 실용성 낮음

#### 제외: Phi-3 Medium (14B)
- **근거**: 14B 파라미터로 7B~8B 범위 초과. Q4_0 ~8GB+로 12GB RAM에서 실행 불가

---

## 7. 다운로드 명령어 예시

### Qwen2.5-7B-Instruct Q4_0 다운로드
```bash
pip install -U "huggingface_hub[cli]"
huggingface-cli download bartowski/Qwen2.5-7B-Instruct-GGUF \
  --include "Qwen2.5-7B-Instruct-Q4_0.gguf" \
  --local-dir ./models/
```

### DeepSeek-R1-Distill-Qwen-7B Q4_0 다운로드
```bash
huggingface-cli download bartowski/DeepSeek-R1-Distill-Qwen-7B-GGUF \
  --include "DeepSeek-R1-Distill-Qwen-7B-Q4_0.gguf" \
  --local-dir ./models/
```

### Yi-1.5-6B-Chat Q4_0 다운로드
```bash
huggingface-cli download second-state/Yi-1.5-6B-Chat-GGUF \
  --include "Yi-1.5-6B-Chat-Q4_0.gguf" \
  --local-dir ./models/
```

---

## 8. 결론

### Galaxy S25 Ultra (12GB RAM) 환경에서의 핵심 결론:

1. **모든 7B~8B 모델은 12GB RAM에서 실행 가능** (Q4_0 양자화 기준, 2K 컨텍스트)
2. **NPU 완전 오프로드 가능한 모델은 Yi-1.5-6B(3.48GB)가 유일** (cDSP 4GB 제한)
3. **종합 최추천 모델: Qwen2.5-7B-Instruct** (한국어 지원, Apache 2.0, 성능 우수, 인증 불필요)
4. **추론/수학 특화: DeepSeek-R1-Distill-Qwen-7B** (MIT 라이선스, 추론 능력 최상)
5. **NPU 활용 최적: Yi-1.5-6B-Chat** (유일하게 cDSP 4GB 이내, 다만 성능은 7B 대비 낮음)
6. **Phi-3 Medium(14B)은 범위 초과로 부적합**, Gemma-2-9B(5.44GB)는 NPU 불가 + RAM 빠듯
7. **향후 ggml-hexagon의 Q4_0 MUL_MAT 오프로드가 완성되면** Mistral-7B(4.11GB)도 NPU 부분 활용 가능성 있음
