# ggml-hexagon NPU 대체 모델 조사 보고서

> 작성일: 2026-04-07
> 대상 디바이스: Galaxy S25 Ultra (Snapdragon 8 Elite, Hexagon V79 NPU)
> 엔진: llama.cpp + ggml-hexagon 백엔드

---

## 1. 현재 시스템 현황

### 1.1 등록된 모델 (AgentModelRegistry.kt)

| 모델 | 파라미터 | 양자화 | 크기 | 라이선스 | 비고 |
|------|---------|--------|------|---------|------|
| Qwen2.5-3B-Instruct | 3B | Q4_0 | 1,820MB | Apache 2.0 | **기본 모델**, 한국어 최우수 |
| Phi-4-Mini-3.8B | 3.8B | Q4_K_M | 2,330MB | MIT | 추론/수학 강점 |
| Yi-1.5-6B-Chat | 6B | Q4_K_M | 3,480MB | Apache 2.0 | 최고 품질 |

**문제점:**
- Phi-4-Mini와 Yi-1.5-6B는 **Q4_K_M 양자화**를 사용 중 → ggml-hexagon은 Q4_K_M을 **지원하지 않음**
- 따라서 NPU에서 실제 실행 가능한 모델은 **Qwen2.5-3B (Q4_0)만** 해당
- Qwen2.5-3B는 tool calling/function calling 능력이 제한적

### 1.2 ggml-hexagon 제약 조건

#### 지원 양자화 포맷
| 포맷 | 지원 여부 |
|------|----------|
| Q4_0 | **지원** |
| Q8_0 | **지원** |
| MXFP4 | **지원** |
| F16 | **지원** |
| Q4_K_M | 미지원 |
| Q5_K_M | 미지원 |
| 기타 K-quant | 미지원 |

#### 지원 ggml 연산자
```
기본:      NONE, RESHAPE, VIEW, PERMUTE, TRANSPOSE
행렬곱:    MUL_MAT, MUL_MAT_ID
산술:      MUL, ADD, SUB, DIV, ADD_ID
정규화:    RMS_NORM, SCALE
기타:      SQR, SQRT, SUM_ROWS
활성화:    UNARY(SILU, GELU), GLU(SWIGLU, SWIGLU_OAI, GEGLU)
어텐션:    SOFT_MAX, FLASH_ATTN_EXT
위치인코딩: ROPE (표준 RoPE만, MROPE/VISION 미지원)
데이터:    SET_ROWS, GET_ROWS, CPY, ARGSORT
```

#### cDSP 메모리 한계
- **최대 4GB** (ndev=1: ~2GB, ndev=2: ~4GB)

### 1.3 호환 가능한 아키텍처 조건

ggml-hexagon이 지원하는 연산자 조합으로 볼 때, **표준 Dense Transformer** 아키텍처만 호환됩니다:

| 구성요소 | 필요 연산자 | ggml-hexagon 지원 |
|---------|-----------|-----------------|
| GQA / MHA | MUL_MAT, SOFT_MAX, FLASH_ATTN_EXT | **지원** |
| RoPE | ROPE | **지원** (표준 RoPE만) |
| SwiGLU FFN | GLU(SWIGLU) | **지원** |
| RMSNorm | RMS_NORM | **지원** |
| Embedding | GET_ROWS | **지원** |

**비호환 아키텍처:**
- **Mamba / Mamba-2** (SSM 연산자 미지원)
- **DeltaNet / GDN** (Gated Delta Network 연산자 미지원)
- **MoE 라우터** (MUL_MAT_ID로 부분 지원하나 전체 MoE 파이프라인은 미확인)
- **MROPE / Vision 인코더** (명시적으로 거부)

---

## 2. 후보 모델 조사

### 2.1 Qwen3-4B (최우선 추천)

| 항목 | 내용 |
|------|------|
| **파라미터** | 4B (Dense) |
| **아키텍처** | Dense Transformer, GQA (32Q / 8KV), SwiGLU, RoPE, RMSNorm |
| **레이어 수** | 36 |
| **컨텍스트** | 32K (기본), 128K (YaRN 확장) |
| **Q4_0 크기** | ~2.5GB |
| **라이선스** | Apache 2.0 |
| **한국어** | **우수** (29+ 언어, Qwen2.5 대비 개선) |
| **Tool Calling** | BFCL v3: 49.5 (non-thinking) / 53.5 (thinking) |
| **ggml-hexagon 호환** | **완전 호환** (모든 연산자 지원) |
| **ndev** | 2 (2.5GB → 2 세션 필요) |

**장점:**
- Qwen2.5-3B 대비 모든 벤치마크에서 유의미한 성능 향상 (MMLU-Pro 50.58 vs 34.61)
- 네이티브 tool calling 지원 (llama.cpp `--jinja` 플래그로 활성화)
- Dual mode: thinking/non-thinking 모드 전환 가능
- 한국어 성능이 소형 모델 중 최고 수준
- ggml-hexagon 연산자 100% 호환 (표준 Dense Transformer)

**단점:**
- Qwen2.5-3B (1.82GB) 대비 약 0.7GB 더 큼
- ndev=2 필요 (2개 HTP 세션)
- Tool calling 점수가 대형 모델(Qwen3-32B: 75.7%) 대비 낮음

### 2.2 Qwen3-1.7B (경량 대안)

| 항목 | 내용 |
|------|------|
| **파라미터** | 1.7B (Dense) |
| **아키텍처** | Dense Transformer, GQA (16Q / 8KV), SwiGLU, RoPE, RMSNorm |
| **레이어 수** | 28 |
| **컨텍스트** | 32K |
| **Q4_0 크기** | ~1.0GB |
| **라이선스** | Apache 2.0 |
| **한국어** | 지원 (Qwen3-4B 대비 낮은 수준) |
| **Tool Calling** | BFCL v3 점수 미공개, Qwen3-4B 대비 낮을 것으로 예상 |
| **ggml-hexagon 호환** | **완전 호환** |
| **ndev** | 1 (1.0GB → 1 세션) |

**장점:**
- 초경량으로 빠른 로딩과 추론 속도
- ndev=1로 단일 세션 가능
- KV 캐시에 여유 메모리 확보 (4GB 중 3GB 여유)
- Qwen2.5-1.5B 대비 벤치마크 향상 (MMLU-Pro 기준 Qwen2.5-3B 수준)

**단점:**
- Tool calling 능력이 4B 대비 제한적
- 복잡한 에이전트 작업에 부적합할 수 있음

### 2.3 Qwen3.5-4B (차세대 후보 - 호환성 검증 필요)

| 항목 | 내용 |
|------|------|
| **파라미터** | 4B (Dense, Hybrid) |
| **아키텍처** | **DeltaNet + Attention Hybrid**: 8x(3xDeltaNet→FFN→1xAttention→FFN) |
| **컨텍스트** | 262K (기본), 1M (확장) |
| **Q4_0 크기** | ~2.5GB (추정) |
| **라이선스** | Apache 2.0 |
| **한국어** | **최우수** (201개 언어) |
| **Tool Calling** | 97.5% (로컬 벤치마크, 소형 모델 중 1위) |
| **ggml-hexagon 호환** | **미확인 - DeltaNet 레이어 비호환 가능성 높음** |

**장점:**
- Tool calling 성능 소형 모델 중 압도적 1위 (97.5%)
- 201개 언어 지원으로 한국어 최우수
- MMLU-Pro 79.1%, GPQA Diamond 76.2%로 벤치마크 대폭 향상
- 멀티모달 지원 (비전-언어)

**단점 (치명적):**
- **DeltaNet (Gated Delta Network) 레이어가 ggml-hexagon에서 지원되지 않을 가능성이 매우 높음**
- 32개 레이어 중 24개가 DeltaNet → NPU 오프로드 비율 극히 낮을 수 있음
- llama.cpp 자체에서도 Qwen3.5 tool calling 이슈 보고됨 (GitHub #19872)
- 현재 Ollama에서도 GGUF 호환 문제 존재

**결론:** 아키텍처 호환성 문제로 현 시점에서는 **사용 불가**. ggml-hexagon이 DeltaNet 연산자를 지원한 이후 재평가 필요.

### 2.4 Nemotron 3 Nano 4B (비호환)

| 항목 | 내용 |
|------|------|
| **파라미터** | 30B total / 3.5B active (MoE) |
| **아키텍처** | **Mamba-2 + Transformer Hybrid** (23 Mamba-2 + 6 Attention) + MoE |
| **Q4_K_M 크기** | 2.8GB |
| **라이선스** | NVIDIA Open Model License |
| **한국어** | 학습 데이터에 포함되나, **공식 지원 언어에 한국어 없음** (영어 중심) |
| **Tool Calling** | 95% (로컬 벤치마크, 2위) |
| **ggml-hexagon 호환** | **비호환** (Mamba-2 아키텍처) |

**비호환 사유:**
- Mamba-2 레이어는 SSM (Structured State Space Model) 연산을 사용하며 ggml-hexagon에 해당 연산자 없음
- 23개 Mamba-2 레이어 + MoE 라우팅 → NPU에서 실행 불가능
- Q4_0 GGUF 공식 제공도 불확실

### 2.5 SmolLM3-3B (한국어 미지원)

| 항목 | 내용 |
|------|------|
| **파라미터** | 3B (Dense) |
| **아키텍처** | Dense Transformer, NoPE 하이브리드 (RoPE + NoPE) |
| **Q4_0 크기** | ~2.0GB |
| **라이선스** | Apache 2.0 |
| **한국어** | **미지원** (영어, 프랑스어, 스페인어, 독일어, 포르투갈어, 이탈리아어 6개 언어만) |
| **Tool Calling** | 공식 벤치마크 미공개 |
| **ggml-hexagon 호환** | 부분 호환 가능 (NoPE 레이어 동작 확인 필요) |

**탈락 사유:** 한국어 미지원

### 2.6 Phi-4 Mini 3.8B (tool calling 미약)

| 항목 | 내용 |
|------|------|
| **파라미터** | 3.8B (Dense) |
| **아키텍처** | Dense Transformer, GQA, SwiGLU, RoPE |
| **Q4_0 크기** | ~2.33GB |
| **라이선스** | MIT |
| **한국어** | **미지원** (영어 중심, 23개 언어이나 한국어 비공식) |
| **Tool Calling** | **57.5%** (로컬 벤치마크, 하위권) |
| **ggml-hexagon 호환** | 호환 가능 (표준 Dense Transformer) |

**탈락 사유:**
- Tool calling 성능 매우 낮음 (Qwen3-4B의 절반 수준)
- 한국어 미지원
- 이미 등록되어 있으나 Q4_K_M으로 등록 → Q4_0으로 변경 필요

### 2.7 Gemma 3 4B (tool calling 미약)

| 항목 | 내용 |
|------|------|
| **파라미터** | 4B (Dense) |
| **아키텍처** | Dense Transformer, 멀티모달 |
| **Q4_0 크기** | ~2.36GB |
| **라이선스** | Gemma ToU (제한적) |
| **한국어** | 부분 지원 |
| **Tool Calling** | **55%** (로컬 벤치마크, 하위권) |
| **ggml-hexagon 호환** | 호환 가능 (표준 Dense Transformer) |

**탈락 사유:**
- Tool calling 성능 낮음
- Gemma ToU 라이선스 제한
- HF 인증 필요

### 2.8 Llama 3.2 3B (tool calling 중간)

| 항목 | 내용 |
|------|------|
| **파라미터** | 3B (Dense) |
| **아키텍처** | Dense Transformer, GQA, SwiGLU, RoPE |
| **Q4_0 크기** | ~1.92GB |
| **라이선스** | Llama Community License |
| **한국어** | **미지원** (영어 중심) |
| **Tool Calling** | BFCL V2: 67% |
| **ggml-hexagon 호환** | **호환** (Hexagon 기본 타겟 모델) |

**탈락 사유:** 한국어 미지원

---

## 3. 종합 비교표

### 3.1 ggml-hexagon 호환 모델 비교

| 모델 | 파라미터 | Q4_0 크기 | Tool Calling | 한국어 | NPU 호환 | 라이선스 | 추천 |
|------|---------|----------|-------------|--------|---------|---------|------|
| **Qwen3-4B** | 4B | ~2.5GB | BFCL 53.5 | **우수** | **완전 호환** | Apache 2.0 | **1순위** |
| **Qwen3-1.7B** | 1.7B | ~1.0GB | 미공개 (낮음) | 지원 | **완전 호환** | Apache 2.0 | **2순위** |
| Qwen2.5-3B (현재) | 3B | 1.82GB | 제한적 | 우수 | 완전 호환 | Apache 2.0 | 기존 |
| Phi-4 Mini | 3.8B | 2.33GB | 57.5% | 미지원 | 호환 | MIT | 탈락 |
| Gemma 3 4B | 4B | 2.36GB | 55% | 부분 | 호환 | Gemma ToU | 탈락 |
| Llama 3.2 3B | 3B | 1.92GB | BFCL 67% | 미지원 | 호환 | Llama CL | 탈락 |

### 3.2 아키텍처 호환성 불가 모델

| 모델 | 비호환 사유 | Tool Calling | 비고 |
|------|-----------|-------------|------|
| Qwen3.5-4B | DeltaNet 레이어 | 97.5% | 향후 재평가 |
| Nemotron Nano 4B | Mamba-2 + MoE | 95% | 완전 비호환 |
| Qwen3-30B-A3B | MoE 라우팅 | BFCL 69.1 | 크기도 초과 |

---

## 4. 최종 추천

### 1순위: Qwen3-4B-Instruct (Q4_0)

**추천 이유:**
1. **ggml-hexagon 100% 호환**: 표준 Dense Transformer (GQA + SwiGLU + RoPE + RMSNorm)
2. **한국어 최우수**: 소형 모델 중 한국어 성능 최고
3. **Tool Calling 지원**: Qwen3 시리즈는 네이티브 tool calling 지원, llama.cpp `--jinja`로 활성화
4. **BFCL v3 53.5점**: Qwen2.5-3B 대비 큰 폭의 개선
5. **cDSP 4GB 이내**: Q4_0 ~2.5GB (ndev=2)
6. **Apache 2.0 라이선스**: 상용 사용 자유

**등록 설정 예시:**
```kotlin
ModelInfo(
    id = "qwen3-4b",
    displayName = "Qwen3 4B",
    parameterSize = "4B",
    quantization = "Q4_0",
    fileSizeMb = 2500,
    downloadUrl = "https://huggingface.co/bartowski/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_0.gguf",
    fileName = "Qwen3-4B-Q4_0.gguf",
    license = "Apache 2.0",
    description = "Tool Calling 지원, 한국어 우수 (권장)",
    defaultModelConfig = ModelConfig(nCtx = 4096, nBatch = 512),
    timeoutMs = 900_000L,
    ndev = 2
)
```

### 2순위: Qwen3-1.7B-Instruct (Q4_0)

**추천 이유:**
1. **초경량 (1.0GB)**: ndev=1로 단일 세션 실행
2. **빠른 응답**: 프리필/디코딩 속도 최적
3. **Qwen2.5-3B에 근접한 성능**: 1.7B임에도 Qwen2.5-3B 수준의 벤치마크
4. **폴백 모델로 이상적**: 메인 모델 로딩 실패 시 대체용

**등록 설정 예시:**
```kotlin
ModelInfo(
    id = "qwen3-1.7b",
    displayName = "Qwen3 1.7B",
    parameterSize = "1.7B",
    quantization = "Q4_0",
    fileSizeMb = 1000,
    downloadUrl = "https://huggingface.co/bartowski/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_0.gguf",
    fileName = "Qwen3-1.7B-Q4_0.gguf",
    license = "Apache 2.0",
    description = "초경량 에이전트, 빠른 응답 (보조용)",
    defaultModelConfig = ModelConfig(nCtx = 4096, nBatch = 512),
    timeoutMs = 600_000L,
    ndev = 1
)
```

### 주시 대상: Qwen3.5-4B

**이유:**
- Tool calling 97.5%로 소형 모델 중 압도적 1위
- 201개 언어 지원
- 그러나 **DeltaNet 아키텍처**가 ggml-hexagon 비호환
- ggml-hexagon이 DeltaNet/GDN 연산자를 추가 지원할 경우 즉시 채택 가능
- llama.cpp 커뮤니티에서 Qwen3.5 GGUF 지원 활발히 진행 중

---

## 5. 기존 모델 수정 사항

현재 `AgentModelRegistry.kt`에 등록된 모델 중 ggml-hexagon 비호환 문제:

| 모델 | 현재 양자화 | 문제 | 해결책 |
|------|-----------|------|--------|
| Phi-4 Mini | Q4_K_M | ggml-hexagon 미지원 | Q4_0으로 변경 또는 제거 |
| Yi-1.5-6B | Q4_K_M | ggml-hexagon 미지원 | Q4_0으로 변경 또는 제거 |

**권장 조치:**
1. Qwen3-4B (Q4_0)를 **새 기본 모델**로 등록
2. Qwen3-1.7B (Q4_0)를 **경량 대안**으로 추가
3. Phi-4 Mini와 Yi-1.5-6B는 Q4_0 GGUF URL로 교체하거나 제거
4. Qwen2.5-3B는 하위 호환용으로 유지 가능

---

## 6. Tool Calling 능력 상세 비교

### 로컬 실행 환경 벤치마크 (jdhodges, 2026)

| 순위 | 모델 | 크기 | 종합 | 선택 | 인자 | 병렬 | 에지 | 포맷 |
|------|------|------|------|------|------|------|------|------|
| 1 | **Qwen3.5-4B** | 3.4GB | **97.5%** | 8/8 | 7/8 | 8/8 | 8/8 | 8/8 |
| 2 | Nemotron Nano 4B | 4.2GB | 95.0% | 8/8 | 6/8 | 8/8 | 8/8 | 8/8 |
| 5 | Qwen3-8B | 5GB | 85.0% | 8/8 | 2/8 | 8/8 | 8/8 | 8/8 |
| 8 | **Phi-4 Mini** | 2.5GB | **57.5%** | 8/8 | 0/8 | 4/8 | 6/8 | 5/8 |
| 10 | **Gemma 3 4B QAT** | 3.2GB | **55.0%** | 8/8 | 1/8 | 3/8 | 6/8 | 4/8 |

> Qwen3-4B 단독 점수는 이 벤치마크에 미포함이나, Qwen3-8B (85%)에서 크기 비례 감소를 감안하면 **65-75% 수준**으로 추정됨.
> Qwen3-4B의 BFCL v3 공식 점수는 53.5로, **소형 모델 중 상위권**.

### Tool Calling 핵심 판단

| 기준 | Qwen3-4B | Phi-4 Mini | Gemma 3 4B |
|------|----------|-----------|-----------|
| 도구 선택 정확도 | 높음 | 높음 | 높음 |
| 인자 추출 정확도 | 중상 | 낮음 | 낮음 |
| 병렬 도구 호출 | 중상 | 낮음 | 낮음 |
| 멀티턴 대화 | 중상 | 중 | 낮음 |
| 한국어 도구 설명 이해 | **우수** | 미지원 | 미약 |

---

## 7. 결론

### ggml-hexagon NPU에서 tool calling 에이전트를 위한 최적 모델은 **Qwen3-4B**입니다.

**핵심 근거:**
1. ggml-hexagon 연산자 완전 호환 (표준 Dense Transformer)
2. 소형 모델 중 최고 수준의 한국어 + tool calling 조합
3. Q4_0 ~2.5GB로 cDSP 4GB 메모리 이내
4. Apache 2.0 라이선스로 상용 사용 자유
5. llama.cpp의 Qwen3 tool calling 지원 성숙도 높음

**차선책:**
- 속도 우선 → Qwen3-1.7B (Q4_0, 1.0GB, ndev=1)
- 향후 업그레이드 → Qwen3.5-4B (DeltaNet 지원 시)

**현실적 한계:**
- 4B 급 소형 모델의 tool calling 능력은 대형 모델(GPT-5, Claude Opus 4.6) 대비 30-50% 수준
- 복잡한 멀티턴 에이전트 시나리오에서는 도구 선택 실패, 인자 누락 가능
- 프롬프트 엔지니어링과 도구 설명 최적화로 보완 필요
