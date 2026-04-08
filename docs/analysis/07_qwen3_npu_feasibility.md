# Qwen3 모델 Galaxy S25 Ultra NPU 실행 가능성 분석

> 분석 일자: 2026-04-07  
> 분석 대상: Qwen3 시리즈 (0.6B, 1.7B, 4B, 8B, 30B-A3B)  
> 하드웨어: Galaxy S25 Ultra (Snapdragon 8 Elite, Hexagon NPU)  
> NPU 백엔드: ggml-hexagon (cui-llama.rn 기반)  
> 기준선: Qwen2.5 3B Q4_0 (~1.8GB) - Prefill 37.9 tok/s, Decode 9.3 tok/s

---

## 목차

1. [하드웨어 제약 조건 요약](#1-하드웨어-제약-조건-요약)
2. [Qwen3 아키텍처 분석](#2-qwen3-아키텍처-분석)
3. [모델별 메모리 산출 및 NPU 적합성 판정](#3-모델별-메모리-산출-및-npu-적합성-판정)
4. [ggml-hexagon 백엔드 호환성](#4-ggml-hexagon-백엔드-호환성)
5. [GPU 없이 NPU만 사용하는 경우의 제약](#5-gpu-없이-npu만-사용하는-경우의-제약)
6. [Qwen3-30B-A3B MoE 특수성 분석](#6-qwen3-30b-a3b-moe-특수성-분석)
7. [성능 예측](#7-성능-예측)
8. [최종 권장 모델](#8-최종-권장-모델)

---

## 1. 하드웨어 제약 조건 요약

### 1.1 Galaxy S25 Ultra 사양

| 항목 | 값 |
|------|-----|
| SoC | Snapdragon 8 Elite (SM8750) |
| NPU | Hexagon NPU (12 scalar + 8 vector + 1 accelerator) |
| 총 RAM | 12GB LPDDR5x |
| OS/앱 사용 후 가용 RAM | ~7-8GB |
| cDSP 주소 공간 | **32비트 = 4GB 절대 상한** |
| VTCM (Tightly Coupled Memory) | ~8MB |
| HVX 벡터 폭 | 128바이트 |
| 지원 데이터 타입 | INT2, INT4, INT8, INT16, FP8, FP16 |

### 1.2 핵심 병목: cDSP 4GB 제한

cDSP(compute DSP)는 32비트 주소 공간을 사용하므로, NPU에 로드되는 모든 데이터(모델 가중치 + KV 캐시 + 중간 버퍼)의 합이 **4GB를 초과할 수 없다**.

현재 ndev(HTP 세션 수) 설정:
- `ndev=1`: 약 2GB 세션 1개 (Qwen2.5 3B Q4_0이 여기서 동작)
- `ndev=2`: 약 4GB까지 사용 가능 (Phi-4 Mini 3.8B Q4_K_M이 여기서 동작)

### 1.3 메모리 예산 분배

```
4GB (cDSP 전체) = 모델 가중치 + KV 캐시 + 연산 버퍼 + 리패킹 오버헤드
                   ├── 모델 가중치: GGUF 파일 크기 (+ 리패킹 ~10-15% 증가)
                   ├── KV 캐시: 컨텍스트 길이에 비례
                   └── 연산 버퍼: ~50-200MB (VTCM + 중간 텐서)
```

---

## 2. Qwen3 아키텍처 분석

### 2.1 Qwen3 Dense 모델 사양

| 모델 | 레이어 | Q 헤드 | KV 헤드 | hidden_size | intermediate | head_dim | 컨텍스트 | tie_embd |
|------|--------|--------|---------|-------------|-------------|----------|---------|----------|
| 0.6B | 28 | 16 | 8 | 1,024 | 3,072 | 128 | 32K | Yes |
| 1.7B | 28 | 16 | 8 | 2,048 | 6,144 | 128 | 32K | Yes |
| 4B | 36 | 32 | 8 | 2,560 | 9,728 | 128 | 128K | Yes |
| 8B | 36 | 32 | 8 | 4,096 | 12,288 | 128 | 128K | No |

### 2.2 Qwen3 MoE 모델 사양

| 모델 | 레이어 | Q 헤드 | KV 헤드 | 총 전문가 | 활성 전문가 | hidden | ff_exp | 컨텍스트 |
|------|--------|--------|---------|----------|-----------|--------|--------|---------|
| 30B-A3B | 48 | 32 | 4 | 128 | 8 | 2,048 | 768 | 128K |

### 2.3 Qwen2.5와 Qwen3의 아키텍처 차이점

| 항목 | Qwen2.5 | Qwen3 | 영향 |
|------|---------|-------|------|
| **QKV Bias** | 있음 (`attention_bias: true`) | **없음** (`attention_bias: false`) | 파라미터 약간 감소, 호환 문제 없음 |
| **QK-Norm** | 없음 | **있음** (`attn_q_norm`, `attn_k_norm`) | 레이어당 RMSNorm 2개 추가 (head_dim=128 크기) |
| GQA | 사용 | 동일 | - |
| SwiGLU | 사용 | 동일 | - |
| RoPE | 사용 (base freq 다름) | 동일 구조 (theta=1,000,000) | 호환 |
| RMSNorm | 사용 | 동일 | - |
| Vocab | 152,064 | 151,936 | 미미한 차이 |

**핵심 차이: QK-Norm 추가**

Qwen3는 각 어텐션 레이어에서 Q, K 프로젝션 후 별도의 RMSNorm을 적용한다. 이는 llama.cpp에서 `attn_q_norm`/`attn_k_norm` 텐서로 구현되며, 연산자 관점에서는 기존 `RMS_NORM`과 동일하다.

```
Qwen2.5: Q = Wq * x           → RoPE → Attention
Qwen3:   Q = Wq * x → QK_Norm → RoPE → Attention
                       ^^^^^^^^ 추가된 부분
```

---

## 3. 모델별 메모리 산출 및 NPU 적합성 판정

### 3.1 GGUF 파일 크기 (실측값)

| 모델 | Q4_0 | Q4_K_M | Q8_0 | BF16/F16 |
|------|------|--------|------|----------|
| Qwen3-0.6B | ~0.44 GB | ~0.46 GB | ~0.70 GB | ~1.40 GB |
| Qwen3-1.7B | ~1.06 GB | ~1.12 GB | ~1.84 GB | ~3.47 GB |
| Qwen3-4B | **2.38 GB** | **2.50 GB** | **4.28 GB** | 8.05 GB |
| Qwen3-8B | **4.44 GB** | **4.68 GB** | ~8.50 GB | ~15.3 GB |
| Qwen3-30B-A3B | ~16.5 GB* | **~19 GB** | ~32 GB | ~57 GB |

> *30B-A3B Q4_0은 공식 배포 없음, Q4_K_M 기준 19GB 확인 (Ollama)

### 3.2 KV 캐시 크기 계산

KV 캐시 공식:
```
KV_cache = 2 × n_layers × n_kv_heads × head_dim × context_length × dtype_size
```

F16(2바이트) 기준, 컨텍스트 2048 토큰:

| 모델 | n_layers | n_kv_heads | head_dim | KV 캐시 (ctx=2048) | KV 캐시 (ctx=4096) |
|------|----------|-----------|----------|-------------------|-------------------|
| 0.6B | 28 | 8 | 128 | **14 MB** | 28 MB |
| 1.7B | 28 | 8 | 128 | **14 MB** | 28 MB |
| 4B | 36 | 8 | 128 | **18 MB** | 36 MB |
| 8B | 36 | 8 | 128 | **18 MB** | 36 MB |
| 30B-A3B | 48 | 4 | 128 | **12 MB** | 24 MB |

> KV 캐시는 의외로 작다 (GQA 덕분). KV 헤드가 4-8개뿐이므로 컨텍스트 4096에서도 24-36MB.

### 3.3 총 NPU 메모리 사용량 추정

리패킹 오버헤드 ~15%, 연산 버퍼 ~150MB 가정:

| 모델 | 양자화 | 가중치 | +리패킹15% | +KV(4096) | +버퍼 | **총 합** | **4GB 이내?** |
|------|-------|--------|-----------|-----------|------|----------|-------------|
| 0.6B | Q4_0 | 0.44 | 0.51 | 0.03 | 0.15 | **0.69 GB** | **적합** |
| 0.6B | Q8_0 | 0.70 | 0.81 | 0.03 | 0.15 | **0.99 GB** | **적합** |
| 1.7B | Q4_0 | 1.06 | 1.22 | 0.03 | 0.15 | **1.40 GB** | **적합** |
| 1.7B | Q8_0 | 1.84 | 2.12 | 0.03 | 0.15 | **2.30 GB** | **적합** |
| 4B | Q4_0 | 2.38 | 2.74 | 0.04 | 0.15 | **2.93 GB** | **적합** |
| 4B | Q8_0 | 4.28 | 4.92 | 0.04 | 0.15 | **5.11 GB** | **초과** |
| 8B | Q4_0 | 4.44 | 5.11 | 0.04 | 0.15 | **5.30 GB** | **초과** |
| 8B | Q4_K_M | 4.68 | 5.38 | 0.04 | 0.15 | **5.57 GB** | **초과** |
| 30B-A3B | Q4_K_M | 19.0 | 21.85 | 0.02 | 0.15 | **22.0 GB** | **초과** |

### 3.4 NPU 적합성 판정 요약

| 모델 | Q4_0 | Q4_K_M | Q8_0 | 판정 |
|------|------|--------|------|------|
| **Qwen3-0.6B** | **적합** | 미지원* | **적합** | **NPU 탑재 가능** |
| **Qwen3-1.7B** | **적합** | 미지원* | **적합** | **NPU 탑재 가능** |
| **Qwen3-4B** | **적합** | 미지원* | 초과 | **Q4_0만 NPU 탑재 가능** |
| Qwen3-8B | 초과 | 미지원* | 초과 | **NPU 탑재 불가** |
| Qwen3-30B-A3B | 초과 | 미지원* | 초과 | **NPU 탑재 불가** |

> *중요: ggml-hexagon의 MUL_MAT는 Q4_0, Q8_0, MXFP4, F16만 지원한다. **Q4_K_M은 NPU에서 가속되지 않으며**, CPU 폴백되므로 실질적으로 사용 불가.

---

## 4. ggml-hexagon 백엔드 호환성

### 4.1 Qwen3에 필요한 연산자 vs ggml-hexagon 지원 현황

| 연산자 | Qwen3 필요 | ggml-hexagon 지원 | 비고 |
|--------|-----------|------------------|------|
| MUL_MAT | O | **O** (Q4_0, Q8_0, MXFP4, F16) | 핵심 연산, 지원됨 |
| RMS_NORM | O | **O** | QK-Norm도 RMS_NORM으로 처리 |
| ROPE | O (standard) | **O** | MROPE/VISION 미지원이나 Qwen3 dense는 표준 RoPE |
| SwiGLU | O | **O** (GLU_OP_SWIGLU) | 지원됨 |
| SILU (활성화) | O | **O** (UNARY_OP_SILU) | 지원됨 |
| SOFT_MAX | O | **O** | 지원됨 |
| ADD/MUL/DIV | O | **O** | 지원됨 |
| SCALE | O | **O** | 지원됨 |
| GET_ROWS | O | **O** | 임베딩 룩업 |
| CPY | O | **O** | 텐서 복사 |
| RESHAPE/VIEW/PERMUTE | O | **O** | 형상 변경 |
| MUL_MAT_ID | MoE만 | **O** (Q4_0, Q8_0, MXFP4) | MoE expert dispatch |
| ARGSORT | MoE만 | **O** | expert 선택 |
| FLASH_ATTN_EXT | 선택 | **O** (experimental) | opt_experimental 필요 |
| NORM (LayerNorm) | X | - | Qwen3는 RMSNorm만 사용 |

### 4.2 호환성 결론

**Qwen3 dense 모델(0.6B, 1.7B, 4B)은 ggml-hexagon과 완전 호환된다.**

핵심 근거:
1. Qwen3의 모든 연산자가 ggml-hexagon에서 지원됨
2. QK-Norm은 기존 `RMS_NORM` 연산을 재사용 (새로운 연산자 불필요)
3. QKV-bias 제거는 오히려 연산을 단순화 (bias ADD 불필요)
4. RoPE는 표준 모드 사용 (theta=1,000,000은 파라미터일 뿐 연산자 변경 없음)
5. llama.cpp가 `LLM_ARCH_QWEN3` 및 `LLM_ARCH_QWEN3MOE`를 공식 지원

### 4.3 양자화 호환성 주의사항

**ggml-hexagon은 Q4_K_M을 지원하지 않는다.**

```
지원 양자화: Q4_0, Q8_0, MXFP4, F16
미지원: Q4_K_M, Q5_K_M, Q6_K, Q3_K, Q2_K 등 K-quant 계열 전체
```

Q4_K_M 모델을 로드하면 MUL_MAT 연산이 CPU로 폴백되어 NPU 가속 효과를 잃는다.
따라서 NPU 실행 시에는 반드시 **Q4_0** 또는 **Q8_0** 양자화를 사용해야 한다.

---

## 5. GPU 없이 NPU만 사용하는 경우의 제약

### 5.1 현재 아키텍처: CPU + NPU 하이브리드

ggml-hexagon 백엔드는 **CPU + NPU 하이브리드**로 동작한다:

```
┌────────────────────────────────┐
│         llama.cpp 그래프       │
├────────────────────────────────┤
│  NPU 지원 연산 → Hexagon HTP  │  (MUL_MAT, RMS_NORM, ROPE, SILU 등)
│  NPU 미지원 연산 → CPU 폴백   │  (일부 edge case, 텐서 재배치 등)
└────────────────────────────────┘
```

### 5.2 GPU 미사용의 영향

| 항목 | GPU 사용 시 | NPU 전용 (현재) | 영향 |
|------|-----------|----------------|------|
| 메모리 | GPU VRAM 추가 사용 | cDSP 4GB만 사용 | 모델 크기 제한 |
| 연산 커버리지 | Vulkan으로 대부분 연산 | NPU 지원 연산만 가속 | 일부 CPU 폴백 |
| 전력 효율 | GPU는 전력 소모 큼 | NPU는 전력 효율 우수 | NPU 우위 |
| 발열 | GPU 발열 심함 | NPU 발열 적음 | NPU 우위 |
| 성능 | 더 큰 모델 가능 | 작은 모델로 제한 | GPU 우위 |

### 5.3 GPU를 전혀 사용하지 않는 것이 가능한가?

**가능하다.** 현재 시스템이 이미 GPU 없이 NPU + CPU만으로 동작 중이다.

- ggml-hexagon은 독립적인 백엔드로, Vulkan/OpenCL GPU 백엔드와 무관하게 동작
- NPU가 지원하지 않는 연산은 CPU가 자동 처리 (ggml의 기본 폴백 메커니즘)
- 현재 Qwen2.5 3B가 이 방식으로 성공적으로 실행 중 (Prefill 37.9, Decode 9.3 tok/s)

### 5.4 CPU + NPU 조합의 실제 동작

```
토큰 생성 1회 (Decode):
  1. 임베딩 룩업 (GET_ROWS) → NPU
  2. 레이어 반복 (x36 for 4B):
     a. RMS_NORM → NPU
     b. QKV 프로젝션 (MUL_MAT x3) → NPU
     c. QK-Norm (RMS_NORM x2) → NPU  ← Qwen3 추가
     d. RoPE → NPU
     e. Attention (SOFT_MAX + MUL_MAT) → NPU
     f. Output 프로젝션 (MUL_MAT) → NPU
     g. RMS_NORM → NPU
     h. SwiGLU FFN (MUL_MAT x3 + SILU) → NPU
  3. 최종 RMS_NORM → NPU
  4. LM Head (MUL_MAT) → NPU (ne[1] <= 16384 조건 충족 시)
```

대부분의 연산이 NPU에서 실행되므로 GPU 없이도 효율적으로 동작한다.

---

## 6. Qwen3-30B-A3B (MoE) 특수성 분석

### 6.1 메모리 분석

30B-A3B는 **활성 파라미터가 3B**이지만, 모든 128개 전문가의 가중치가 메모리에 로드되어야 한다.

```
전체 파라미터: 30.5B (128개 전문가 × 48 레이어)
활성 파라미터: ~3.3B (토큰당 8개 전문가만 활성)
추론 시 연산량: 3.3B급 (dense 모델과 유사)
메모리 필요량: 30.5B 전체 (모든 전문가 가중치 필요)
```

Q4_0 기준 추정:
```
30.5B × 4.5bit(Q4_0 실효)/8 = ~17.2GB (가중치만)
```

Q4_K_M 실측: 19GB (Ollama 확인)

### 6.2 NPU 적합성

| 항목 | 값 | 판정 |
|------|-----|------|
| Q4_0 가중치 크기 | ~17 GB | **4GB 초과: 불가** |
| Q4_K_M 가중치 크기 | 19 GB | **4GB 초과: 불가** |
| 총 RAM 가용량 | ~7-8 GB | **메모리 부족: 불가** |
| cDSP 제한 | 4 GB | **절대적 불가** |

### 6.3 MoE 구조의 ggml-hexagon 지원

ggml-hexagon은 MoE에 필요한 핵심 연산을 지원한다:
- `MUL_MAT_ID`: 전문가별 가중치 선택 + 행렬곱 (Q4_0, Q8_0, MXFP4 지원)
- `ADD_ID`: 전문가별 결과 합산
- `ARGSORT`: 라우터 점수 정렬 (top-k 선택)

**기술적으로는 MoE 구조가 NPU에서 실행 가능하지만, 메모리가 절대적으로 부족하다.**

### 6.4 분할 실행 가능성

이론적으로 전문가를 분할하여 일부만 NPU에 로드하는 방식이 있으나:
- 현재 ggml-hexagon은 이런 분할 로딩을 지원하지 않음
- 전문가 교체(swap) 시 FastRPC 오버헤드가 막대
- 128개 전문가 중 매 토큰마다 8개가 활성화되므로 교체 빈도가 높음
- **현실적으로 불가능**

### 6.5 결론

**Qwen3-30B-A3B는 Galaxy S25 Ultra NPU에서 실행 불가.**
- 가중치만 17GB로 cDSP 4GB의 4배 이상
- 총 RAM 12GB보다 크므로 CPU 실행도 불가능에 가까움
- 활성 파라미터가 3B라도 메모리에는 전체 30.5B가 필요

---

## 7. 성능 예측

### 7.1 기준선 데이터

현재 Qwen2.5 3B Q4_0 (1.82GB, ndev=1):
- Prefill: 37.9 tok/s
- Decode: 9.3 tok/s

### 7.2 성능 추정 모델

NPU 추론에서 성능은 주로 두 가지에 의해 결정된다:
1. **메모리 대역폭** (decode 단계): 모델 크기에 반비례
2. **연산량** (prefill 단계): 파라미터 수에 반비례

### 7.3 모델별 예상 성능

#### Qwen3-0.6B Q4_0 (~0.44GB, ndev=1)

```
가중치 비율: 0.44/1.82 = 0.24 (기준 대비 24%)
예상 Decode: 9.3 × (1.82/0.44) ≈ 38~40 tok/s (메모리 대역폭 한계 도달 가능)
예상 Prefill: 37.9 × (3.0/0.6) ≈ 150~190 tok/s (연산량 감소, 대역폭 한계)
QK-Norm 오버헤드: ~3-5% (레이어당 RMSNorm 2회 추가)
```

실용적 예상: **Prefill 100-150 tok/s, Decode 25-35 tok/s**
> 실제로는 메모리 대역폭 병목, PCIe/FastRPC 오버헤드 등으로 이론치보다 낮음

#### Qwen3-1.7B Q4_0 (~1.06GB, ndev=1)

```
가중치 비율: 1.06/1.82 = 0.58
예상 Decode: 9.3 × (1.82/1.06) ≈ 16 tok/s
예상 Prefill: 37.9 × (3.0/1.7) ≈ 67 tok/s
QK-Norm 오버헤드: ~3-5%
```

실용적 예상: **Prefill 55-65 tok/s, Decode 13-16 tok/s**

#### Qwen3-1.7B Q8_0 (~1.84GB, ndev=1)

```
가중치 비율: 1.84/1.82 ≈ 1.0 (기준과 거의 동일 크기)
예상 Decode: 9.3 × (1.82/1.84) ≈ 9.2 tok/s (거의 동일)
예상 Prefill: 37.9 × (3.0/1.7) × 0.95 ≈ 63 tok/s
Q8_0 vs Q4_0: 연산 복잡도 다소 높으나 NPU INT8 지원으로 효율적
```

실용적 예상: **Prefill 50-60 tok/s, Decode 8-10 tok/s**
> Q8_0은 Q4_0 대비 품질 우수하면서 크기가 비슷 (1.84 vs 1.82GB)

#### Qwen3-4B Q4_0 (~2.38GB, ndev=2)

```
가중치 비율: 2.38/1.82 = 1.31
예상 Decode: 9.3 × (1.82/2.38) ≈ 7.1 tok/s
예상 Prefill: 37.9 × (3.0/4.0) ≈ 28 tok/s
ndev=2 세션 간 통신 오버헤드: ~10-15%
QK-Norm 오버헤드: ~3-5%
```

실용적 예상: **Prefill 20-25 tok/s, Decode 5-7 tok/s**
> ndev=2 사용 시 세션 간 동기화 오버헤드 발생

### 7.4 성능 비교 표

| 모델 | 양자화 | 크기 | ndev | Prefill (예상) | Decode (예상) | 사용감 |
|------|-------|------|------|---------------|-------------|-------|
| Qwen2.5 3B (현재) | Q4_0 | 1.82GB | 1 | 37.9 tok/s | 9.3 tok/s | 양호 |
| **Qwen3-0.6B** | Q4_0 | 0.44GB | 1 | 100-150 | 25-35 | 매우 빠름 |
| **Qwen3-0.6B** | Q8_0 | 0.70GB | 1 | 80-120 | 20-28 | 빠름, 품질 향상 |
| **Qwen3-1.7B** | Q4_0 | 1.06GB | 1 | 55-65 | 13-16 | 빠름 |
| **Qwen3-1.7B** | Q8_0 | 1.84GB | 1 | 50-60 | 8-10 | 현재와 유사, 품질 향상 |
| **Qwen3-4B** | Q4_0 | 2.38GB | 2 | 20-25 | 5-7 | 느리지만 사용 가능 |
| Qwen3-8B | Q4_0 | 4.44GB | - | - | - | 불가 |
| Qwen3-30B-A3B | Q4_0 | ~17GB | - | - | - | 불가 |

---

## 8. 최종 권장 모델

### 8.1 종합 평가 매트릭스

| 모델 | NPU 적합 | 메모리 여유 | 품질 | 속도 | 종합 순위 |
|------|---------|-----------|------|------|---------|
| Qwen3-1.7B Q4_0 | O | 여유 (1.06/4GB) | **Qwen2.5-3B급** | 빠름 | **1위 (추천)** |
| Qwen3-4B Q4_0 | O (ndev=2) | 빡빡 (2.93/4GB) | **Qwen2.5-7B급** | 느림 | **2위 (조건부)** |
| Qwen3-0.6B Q8_0 | O | 매우 여유 | 제한적 | 매우 빠름 | 3위 (경량) |
| Qwen3-1.7B Q8_0 | O | 보통 (2.30/4GB) | **Qwen2.5-3B+ 급** | 보통 | 4위 (품질 우선) |

### 8.2 1순위 추천: Qwen3-1.7B Q4_0

**추천 이유:**
1. **성능 대비 크기 최적**: 1.06GB로 ndev=1에서 여유롭게 동작
2. **Qwen2.5-3B급 품질**: Qwen3 기술 보고서에 따르면 Qwen3-1.7B는 Qwen2.5-3B와 동등한 성능
3. **속도 향상**: 현재 기준선(Qwen2.5 3B) 대비 Prefill ~1.5배, Decode ~1.5배 향상 예상
4. **메모리 여유**: KV 캐시 확장 여유 충분 (n_ctx=8192도 가능)
5. **아키텍처 완전 호환**: ggml-hexagon의 모든 연산자 지원, Q4_0 양자화 지원

```kotlin
// 권장 설정
ModelInfo(
    id = "qwen3-1.7b",
    displayName = "Qwen3 1.7B",
    parameterSize = "1.7B",
    quantization = "Q4_0",
    fileSizeMb = 1060,
    downloadUrl = "https://huggingface.co/Qwen/Qwen3-1.7B-GGUF/resolve/main/qwen3-1.7b-q4_0.gguf",
    fileName = "qwen3-1.7b-q4_0.gguf",
    license = "Apache 2.0",
    description = "Qwen2.5-3B급 품질, 더 빠른 속도",
    defaultModelConfig = ModelConfig(nCtx = 4096, nBatch = 512),
    timeoutMs = 600_000L,
    ndev = 1
)
```

### 8.3 2순위 추천: Qwen3-4B Q4_0 (최대 품질 모드)

**추천 이유:**
1. **최고 품질**: Qwen2.5-7B급 성능, 현재 Qwen2.5-3B 대비 대폭 향상
2. **NPU 탑재 가능**: 2.38GB + 리패킹(2.74GB) + KV + 버퍼 = ~2.93GB < 4GB
3. **thinking 모드**: Qwen3의 하이브리드 thinking/non-thinking 모드 활용 가능

**주의 사항:**
1. **ndev=2 필수**: 2.38GB 모델이므로 HTP 세션 2개 필요
2. **메모리 빡빡**: 2.93GB/4GB로 여유가 적음, n_ctx를 2048-4096으로 제한 권장
3. **속도 저하**: 현재 기준선 대비 Decode ~30-40% 감소 예상
4. **발열 주의**: 큰 모델 + ndev=2 세션으로 발열 증가 가능

```kotlin
// 조건부 권장 설정
ModelInfo(
    id = "qwen3-4b",
    displayName = "Qwen3 4B (고품질)",
    parameterSize = "4B",
    quantization = "Q4_0",
    fileSizeMb = 2380,
    downloadUrl = "https://huggingface.co/Qwen/Qwen3-4B-GGUF/resolve/main/qwen3-4b-q4_0.gguf",
    fileName = "qwen3-4b-q4_0.gguf",
    license = "Apache 2.0",
    description = "Qwen2.5-7B급 최고 품질, 느린 속도",
    defaultModelConfig = ModelConfig(nCtx = 2048, nBatch = 256),
    timeoutMs = 1_800_000L,
    ndev = 2
)
```

---

## 부록 A: 위험 요소 및 검증 필요 항목

### A.1 검증 필요 사항

| 항목 | 설명 | 위험도 |
|------|------|-------|
| QK-Norm 호환성 | ggml-hexagon에서 Qwen3의 attn_q_norm/attn_k_norm이 정상 동작하는지 | 낮음 (RMS_NORM 재사용) |
| 모델 아키텍처 감지 | llama.cpp가 Qwen3 GGUF를 올바르게 LLM_ARCH_QWEN3로 감지하는지 | 낮음 (이미 지원) |
| 리패킹 크기 | Q4_0 리패킹 후 실제 크기가 예상(+15%)과 일치하는지 | 중간 |
| ndev=2 안정성 | Qwen3-4B에서 ndev=2 세션 안정적 동작 확인 | 중간 |
| thinking 모드 | /think 토큰 처리가 현재 토크나이저/파서에서 호환되는지 | 중간 |

### A.2 마이그레이션 체크리스트

- [ ] Qwen3-1.7B Q4_0 GGUF 다운로드 및 디바이스 로드
- [ ] 모델 로딩 성공 확인 (아키텍처 감지, 텐서 로딩)
- [ ] NPU 오프로딩 비율 확인 (대부분 NPU에서 실행되는지)
- [ ] Prefill/Decode 속도 측정 (기준선과 비교)
- [ ] 한국어 생성 품질 확인
- [ ] thinking/non-thinking 모드 전환 테스트
- [ ] 에이전트 도구 호출 호환성 확인
- [ ] 장시간 안정성 테스트 (발열, OOM 없는지)

---

## 부록 B: Qwen2.5 vs Qwen3 비교표 (빠른 참조)

| 항목 | Qwen2.5 3B (현재) | Qwen3-1.7B (1순위) | Qwen3-4B (2순위) |
|------|-------------------|-------------------|-------------------|
| 파라미터 | 3.09B | 1.72B | 4.02B |
| 양자화 | Q4_0 | Q4_0 | Q4_0 |
| GGUF 크기 | 1.82 GB | ~1.06 GB | 2.38 GB |
| ndev | 1 | 1 | 2 |
| 메모리 사용 | ~2.1 GB | ~1.4 GB | ~2.9 GB |
| Prefill | 37.9 tok/s | 55-65 tok/s (예상) | 20-25 tok/s (예상) |
| Decode | 9.3 tok/s | 13-16 tok/s (예상) | 5-7 tok/s (예상) |
| 벤치마크 수준 | Qwen2.5-3B | **= Qwen2.5-3B** | **= Qwen2.5-7B** |
| 컨텍스트 | 32K (native) | 32K (native) | 128K (native) |
| thinking 모드 | 없음 | **지원** | **지원** |
| 도구 호출 | 제한적 | **개선** | **개선** |
| 다국어 | 29언어 | **119언어** | **119언어** |
| QK-Norm | 없음 | 있음 | 있음 |
| 라이선스 | Apache 2.0 | Apache 2.0 | Apache 2.0 |
