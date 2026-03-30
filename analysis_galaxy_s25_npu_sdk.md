# Galaxy S25 Ultra NPU 하드웨어 및 SDK 심층 조사 보고서

> 조사일: 2026-03-25
> 대상 기기: Samsung Galaxy S25 Ultra (SM-S938x)
> SoC: Qualcomm Snapdragon 8 Elite for Galaxy (SM8750-AB)

---

## 목차

1. [하드웨어 스펙](#1-하드웨어-스펙)
2. [Qualcomm QNN SDK](#2-qualcomm-qnn-sdk)
3. [Samsung ONE (On-device Neural Engine)](#3-samsung-one-on-device-neural-engine)
4. [Android NNAPI](#4-android-nnapi)
5. [NPU 접근 경로 비교](#5-npu-접근-경로-비교)
6. [Galaxy S25 Ultra에서 LLM 구동 사례](#6-galaxy-s25-ultra에서-llm-구동-사례)
7. [결론 및 권장사항](#7-결론-및-권장사항)

---

## 1. 하드웨어 스펙

### 1.1 Snapdragon 8 Elite (SM8750-AB) 개요

| 항목 | 상세 |
|------|------|
| **SoC 명칭** | Qualcomm Snapdragon 8 Elite for Galaxy (SM8750-AB) |
| **공정** | TSMC 3nm |
| **CPU** | Qualcomm Oryon V2: 2x 4.47 GHz (Phoenix L) + 6x 3.53 GHz (Phoenix M) |
| **GPU** | Adreno 830 (1,100 MHz, 1,536 셰이더 유닛) |
| **NPU** | Hexagon NPU (HTP Gen 4) |
| **메모리** | LPDDR5X 5,300 MHz, 최대 24GB (Galaxy S25 Ultra: 12GB/16GB) |
| **스토리지** | UFS 4.0 |

- Galaxy S25 Ultra는 전 세계 모든 지역에서 Snapdragon 8 Elite를 통일 탑재 (Exynos 미사용)
- Samsung과 Qualcomm이 공동 커스텀한 "for Galaxy" 버전

### 1.2 Hexagon NPU 아키텍처

#### 핵심 구조: Fused AI Accelerator Architecture

Hexagon NPU는 세 가지 가속기를 하나의 통합 아키텍처로 융합한 구조를 사용합니다:

```
┌──────────────────────────────────────────────┐
│              Hexagon NPU (HTP Gen 4)         │
│                                              │
│  ┌──────────┐ ┌──────────┐ ┌──────────────┐ │
│  │  Scalar   │ │  Vector  │ │   Tensor     │ │
│  │Accelerator│ │Accelerator│ │ Accelerator  │ │
│  │  (VLIW)   │ │  (HVX)   │ │   (HTA)     │ │
│  └─────┬─────┘ └─────┬────┘ └──────┬──────┘ │
│        │              │              │        │
│        └──────────────┼──────────────┘        │
│                       │                       │
│          ┌────────────┴────────────┐          │
│          │  Large Shared Memory    │          │
│          │     (VTCM ~15MB)        │          │
│          └─────────────────────────┘          │
│                                              │
│  + Hexagon Direct Link                       │
│  + Micro Tile Inferencing                    │
│  + Upgraded Power Delivery System            │
└──────────────────────────────────────────────┘
```

**주요 구성요소:**

| 구성요소 | 역할 |
|----------|------|
| **Scalar Accelerator (VLIW)** | 제어 흐름 및 스칼라 연산. Very Long Instruction Word 아키텍처로 다중 명령 동시 발행 |
| **Vector Accelerator (HVX)** | 128-byte 벡터 SIMD 엔진. 패킹된 정수/부동소수점 연산에 최적화 |
| **Tensor Accelerator (HTA)** | 행렬 곱셈 전용 가속기. DNN의 핵심 연산(GEMM) 처리 |
| **Shared Memory (VTCM)** | 약 15MB의 고속 공유 메모리. 가속기 간 데이터 이동 최소화 |

#### TOPS 성능

| 정밀도 | TOPS | 비고 |
|--------|------|------|
| **INT8** | **~50 TOPS** | 공식 스펙 (HTP Gen 4) |
| **INT4** | ~100 TOPS (추정) | INT8의 약 2배 (비트 패킹) |
| **FP16** | ~25 TOPS (추정) | INT8의 약 절반 |

- 이전 세대 (Snapdragon 8 Gen 3, HTP Gen 3: 34 TOPS INT8) 대비 **약 45% 성능 향상**
- 전력 효율도 동일한 비율(45%)로 개선

#### 지원 데이터 타입

| 데이터 타입 | 지원 여부 | 용도 |
|------------|-----------|------|
| **INT4** | O | 초경량 양자화 모델 (LLM 가중치) |
| **INT8** | O | 표준 양자화 추론 |
| **INT16** | O | 높은 정밀도 필요 시 |
| **FP16** | O | 부동소수점 추론 |
| **혼합 정밀도 (INT8+INT16)** | O | 레이어별 최적 정밀도 조합 |

> **참고 - Snapdragon 8 Elite Gen 5 (SM8850, 차세대):**
> - 12 scalar + 8 vector + 1 tensor accelerator 구성
> - INT2, FP8 추가 지원
> - 64비트 메모리 가상화
> - Gen AI 모델 암호화 지원

#### Micro Tile Inferencing

Hexagon NPU의 핵심 기술로, 여러 마이크로 타일을 동시에 실행하여 scalar/vector/tensor 가속기를 동시에 활용합니다. 10개 이상의 레이어를 결합하여 중간 메모리 읽기/쓰기를 거의 완전히 제거함으로써 초저전력 고성능을 달성합니다.

#### Hexagon Direct Link

NPU가 메모리/ISP/센서 등과 직접 데이터를 교환할 수 있게 하여 CPU를 거치지 않는 저지연 AI 파이프라인을 가능하게 합니다.

#### Sensing Hub

- 듀얼 Micro NPU (오디오 + 센서용)
- 듀얼 Always-Sensing ISP (항시 카메라 2대 동시 감지)
- INT4 정밀도 지원
- 초저전력으로 상시 AI 감지 수행

---

## 2. Qualcomm QNN SDK

### 2.1 개요

QNN (Qualcomm Neural Network) SDK는 현재 **Qualcomm AI Engine Direct SDK** 또는 **QAIRT (Qualcomm AI Runtime) SDK**로 명칭이 변경되었습니다. Hexagon NPU에 직접 접근할 수 있는 가장 강력한 SDK입니다.

| 항목 | 상세 |
|------|------|
| **현재 명칭** | Qualcomm AI Runtime (QAIRT) SDK |
| **최신 버전** | QAIRT 2.34.0 (2025년 4월) |
| **AI Hub 최신** | QAIRT 2.33 (AI Hub 최신), 2.32 (디폴트) |
| **권장 안정 버전** | QNN 2.37.0 (ExecuTorch 권장) |
| **다운로드** | https://www.qualcomm.com/developer/software/qualcomm-ai-engine-direct-sdk |
| **문서** | https://docs.qualcomm.com/nav/home/general_setup.html?product=1601111740009302 |
| **GitHub (헬퍼)** | https://github.com/quic/ai-engine-direct-helper |

### 2.2 QNN 백엔드 종류

QNN SDK는 여러 하드웨어 백엔드를 통합 API로 제공합니다:

| 백엔드 | 라이브러리 | 대상 하드웨어 | 용도 |
|--------|-----------|-------------|------|
| **HTP** | `libQnnHtp.so` | **Hexagon NPU** | **AI 추론 최적 성능 (핵심)** |
| **GPU** | `libQnnGpu.so` | Adreno GPU | GPU 기반 추론 |
| **CPU** | `libQnnCpu.so` | Kryo/Oryon CPU | 레퍼런스 구현, 디버깅 |
| **Saver** | `libQnnSaver.so` | - | 모델 직렬화/저장 |
| **LPAI** | `libQnnLpai.so` | Sensing Hub NPU | 초저전력 AI |

### 2.3 QNN SDK 설정 방법

#### 필요 환경
- **호스트 OS**: Ubuntu 22.04 LTS x64 (또는 WSL2)
- **Android NDK**: r26c 이상 권장 (r28 최신)
- **Python**: 3.10, 3.11, 3.12, 3.13

#### 설치 단계

```bash
# 1. Qualcomm 개발자 사이트에서 QAIRT SDK 다운로드
# URL: https://www.qualcomm.com/developer/software/qualcomm-ai-engine-direct-sdk
# "Get Software" 버튼 클릭

# 2. SDK 압축 해제
# $QNN_SDK_ROOT = SDK 설치 경로 (QNN_README.txt가 있는 디렉토리)

# 3. 환경 변수 설정
export QNN_SDK_ROOT=/path/to/qairt/2.34.0

# 4. Hexagon SDK 설치 (cDSP 직접 프로그래밍 시 필요)
# URL: https://developer.qualcomm.com/software/hexagon-dsp-sdk/tools
# 버전: 6.0.0.2 권장

# 5. Android 디바이스에서 실행 시 라이브러리 경로 설정
export ADSP_LIBRARY_PATH=/path/to/qnn/libs:/dsp
export LD_LIBRARY_PATH=/path/to/qnn/libs:$LD_LIBRARY_PATH
```

#### SDK 디렉토리 구조

```
$QNN_SDK_ROOT/
├── QNN_README.txt
├── lib/
│   ├── aarch64-android/          # Android ARM64 라이브러리
│   │   ├── libQnnHtp.so          # HTP (NPU) 백엔드
│   │   ├── libQnnGpu.so          # GPU 백엔드
│   │   ├── libQnnCpu.so          # CPU 백엔드
│   │   └── libQnnHtpStub.so     # HTP 스텁
│   ├── x86_64-linux-clang/       # Linux 호스트 (컴파일용)
│   └── hexagon-v79/              # Hexagon DSP 스켈레톤
├── include/                       # QNN API 헤더
├── examples/                      # 예제 코드
└── docs/                          # 문서
```

### 2.4 QNN 워크플로우 (모델 변환 ~ 추론)

```
[원본 모델]          [변환]              [실행]
TensorFlow ──┐
PyTorch     ─┼─→ QNN Model ─→ Context Binary ─→ Hexagon NPU
ONNX        ─┘   Converter      Compiler         Runtime
                  (x86 호스트)   (x86 호스트)     (Android 디바이스)
```

1. **모델 변환**: ONNX/TF/PyTorch 모델을 QNN 형식으로 변환
2. **양자화**: FP32 → INT8/INT4 등으로 양자화
3. **컴파일**: QNN 컨텍스트 바이너리 (.bin) 생성
4. **실행**: Android 디바이스에서 HTP 백엔드로 추론

### 2.5 QNN과 llama.cpp 통합 방식

llama.cpp에서 Hexagon NPU를 사용하는 방식은 크게 **3가지**가 존재합니다:

#### 방식 1: QNN 백엔드 (ggml-qnn)

```
llama.cpp → ggml → ggml-qnn 백엔드 → QNN SDK API → Hexagon NPU
```

- QNN의 그래프 기반 추론 API 사용
- **장점**: 안정적, Qualcomm 공식 지원 경로
- **단점**: 정적 고정 크기 연산 그래프 제한, 동적 시퀀스 길이 처리 어려움
- **상태**: 실험적 지원 진행 중

#### 방식 2: Hexagon NPU 직접 접근 (ggml-hexagon / cDSP)

```
llama.cpp → ggml → ggml-hexagon → Hexagon SDK (cDSP) → HVX/HTA 직접 프로그래밍
```

- Hexagon SDK의 cDSP를 통해 NPU에 직접 접근
- FastRPC로 CPU-NPU 간 제로 카피 통신
- **장점**: 유연한 커스텀 커널, 동적 연산 가능
- **단점**: 행렬 유닛(HTA) 명령어 비공개, 리버스 엔지니어링 필요
- **주요 PR**: ggml-org/llama.cpp#12326, ggml-org/llama.cpp#16547 (2025년 10월 병합)
- **지원 버전**: Hexagon v68(888)~v79(8 Elite), v81(8 Elite Gen 5)

#### 방식 3: Qualcomm Genie 런타임 (LLM 전용)

```
Hugging Face 모델 → AI Hub 양자화/컴파일 → Genie Bundle → Genie Runtime → Hexagon NPU
```

- Qualcomm이 LLM 추론에 최적화한 전용 런타임
- 사전 컴파일된 QNN 컨텍스트 바이너리를 NPU에서 직접 실행
- **장점**: 최고 성능, 공식 최적화, 간편한 배포
- **단점**: 특정 모델만 지원, 유연성 낮음, llama.cpp와 직접 통합 아님
- **지원 모델**: Llama 3/3.1/3.2, Mistral, Qwen 등
- **양자화**: W4A16 (4비트 가중치, 16비트 활성화)

### 2.6 Qualcomm AI Hub

모델 변환/양자화/프로파일링을 클라우드에서 수행하는 플랫폼입니다:

- **URL**: https://aihub.qualcomm.com
- **기능**: 모델 업로드 → 자동 양자화 → QNN 바이너리 생성 → 디바이스 프로파일링
- **지원 칩셋**: Snapdragon 8 Elite, 8 Gen 3, 8 Gen 2, X Elite 등
- **Python 패키지**: `qai_hub_models`

```bash
# AI Hub를 이용한 LLM 배포 예시
pip install qai-hub qai-hub-models

python -m qai_hub_models.models.llama_v3_1_8b_instruct.export \
    --target-runtime qnn \
    --chipset qualcomm-snapdragon-8-elite \
    --quantize w4a16
```

---

## 3. Samsung ONE (On-device Neural Engine)

### 3.1 Samsung ONE 프레임워크

| 항목 | 상세 |
|------|------|
| **GitHub** | https://github.com/samsung/one |
| **유형** | 오픈소스 (커밋 11,907+개) |
| **목표** | CPU, GPU, DSP, NPU에서의 고성능 온디바이스 NN 추론 |
| **구성요소** | 컴파일러(circle-mlir), 런타임(onert), 마이크로(onert-micro) |
| **주요 타깃** | Samsung Exynos NPU |

#### 주요 특징
- TensorFlow Lite, ONNX 모델 형식 지원
- Circle IR (Samsung 자체 중간 표현) 사용
- **실질적으로 Exynos SoC 타깃**: Galaxy S25 Ultra는 Snapdragon을 사용하므로 **직접적 활용이 제한적**

### 3.2 Samsung Neural SDK

| 항목 | 상세 |
|------|------|
| **URL** | https://developer.samsung.com/neural/overview.html |
| **최신 버전** | 3.0 (2021년 5월 릴리즈) |
| **지원 형식** | Caffe, TensorFlow, TFLite, ONNX, SNF |
| **C++ API** | 제공 |

#### 알려진 제한사항
- **2021년 이후 업데이트 없음** (사실상 레거시)
- TensorFlow 모델은 Exynos NPU에서 미지원
- TFLite 모델은 Qualcomm NPU/DSP에서 미지원
- NPU 변환 도구는 SDK에 미포함 (각 벤더 사이트에서 별도 다운로드)

### 3.3 Exynos AI Studio (Samsung Semiconductor용)

Samsung Semiconductor 사업부의 내부/고객용 AI SDK 툴체인입니다:

- **EHT (High Level Toolchain)**: 그래프 최적화 + 양자화
- **ELT (Low Level Toolchain)**: NPU 세대별 최적화 + 컴파일
- **입력**: ONNX, TFLite
- **출력**: Exynos NPU 실행 가능 모델
- **타깃**: Exynos NPU (Galaxy S25 Ultra에는 해당 없음)

### 3.4 Galaxy S25 Ultra에서의 Samsung AI SDK 활용

**결론: Galaxy S25 Ultra는 Snapdragon 8 Elite를 사용하므로, Samsung의 Exynos 기반 NPU SDK(ONE, Neural SDK, Exynos AI Studio)는 직접 사용할 수 없습니다.**

Galaxy S25 Ultra에서 NPU를 활용하려면 **Qualcomm QNN SDK**를 사용해야 합니다. Samsung Galaxy AI 기능 자체도 내부적으로 Qualcomm QNN/Genie를 통해 NPU를 활용합니다.

---

## 4. Android NNAPI

### 4.1 현재 상태: Deprecated

| 항목 | 상세 |
|------|------|
| **도입** | Android 8.1 (API 27) |
| **Deprecated** | **Android 15** |
| **유형** | Android C API (NDK) |
| **목적** | 하드웨어 가속 ML 추론의 통합 인터페이스 |

#### 공식 Deprecation 이유 (Google)
> NNAPI 릴리즈 이후, 온디바이스 ML 분야가 급속히 발전했습니다. 트랜스포머/디퓨전 모델 등의 혁신과 높은 혁신 속도로 인해 개발자들은 자주 업데이트되는 도구와 인프라가 필요했습니다.

#### 대안 경로 (Google 권장)
1. **LiteRT (TensorFlow Lite)** + Google Play Services
2. **LiteRT QNN Accelerator**: Qualcomm NPU 직접 활용
3. **AICore**: Gemini Nano 등 파운데이션 모델

### 4.2 NNAPI를 통한 NPU 접근

- NNAPI는 여전히 Android 15 이하 기기에서 동작하지만, **향후 디바이스에서는 CPU 백엔드만 사용될 것으로 예상**
- Qualcomm은 NNAPI 대신 **QNN SDK 직접 사용**을 권장
- Google AI Hub에서도 NNAPI 관련 옵션을 제거 진행 중

### 4.3 NNAPI의 제한사항

| 제한사항 | 상세 |
|---------|------|
| **성능** | 벤더 SDK 직접 사용 대비 오버헤드 존재 |
| **연산자 지원** | 트랜스포머 등 최신 아키텍처의 연산자 지원 부족 |
| **업데이트** | OS 업데이트에 묶여 있어 빠른 혁신 반영 어려움 |
| **미래** | Deprecated, 새로운 기기에서 CPU fallback 예상 |
| **LLM 지원** | LLM/GenAI 워크로드에 대한 최적화 부재 |
| **양자화** | 제한된 양자화 스킴 지원 |

---

## 5. NPU 접근 경로 비교

### 5.1 경로별 비교표

| 경로 | 성능 | 유연성 | 개발 난이도 | LLM 지원 | 상태 |
|------|------|--------|-----------|---------|------|
| **QNN HTP 직접** | ★★★★★ | ★★★☆☆ | ★★★★☆ (높음) | ★★★★☆ | 공식 지원 |
| **Qualcomm Genie** | ★★★★★ | ★★☆☆☆ | ★★★☆☆ (중간) | ★★★★★ | 공식 LLM 최적화 |
| **Hexagon SDK (cDSP)** | ★★★★☆ | ★★★★★ | ★★★★★ (매우 높음) | ★★★☆☆ | 비공식/연구용 |
| **LiteRT + QNN Acc.** | ★★★★☆ | ★★★☆☆ | ★★☆☆☆ (낮음) | ★★★☆☆ | Google 공식 권장 |
| **ONNX Runtime + QNN** | ★★★★☆ | ★★★☆☆ | ★★☆☆☆ (낮음) | ★★☆☆☆ | 공식 지원 |
| **ExecuTorch + QNN** | ★★★★☆ | ★★★☆☆ | ★★★☆☆ (중간) | ★★★★☆ | Meta/Qualcomm 공동 |
| **NNAPI** | ★★☆☆☆ | ★★☆☆☆ | ★☆☆☆☆ (쉬움) | ★☆☆☆☆ | **Deprecated** |

### 5.2 각 경로 상세

#### QNN HTP 직접 사용 (권장 - 일반 AI 모델)
```
장점:
  - Hexagon NPU의 모든 기능 활용
  - 다양한 모델 형식 지원 (ONNX, TF, PyTorch → QNN 변환)
  - 공식 문서 및 지원
  - AI Hub와 연동하여 클라우드 컴파일 가능

단점:
  - 모델 변환/컴파일 과정 필요 (호스트 PC에서)
  - 정적 그래프 기반 (동적 형상 제한)
  - SDK 접근 시 Qualcomm 개발자 등록 필요
```

#### Qualcomm Genie (권장 - LLM)
```
장점:
  - LLM 추론에 최적화된 전용 런타임
  - AI Hub에서 원클릭 모델 준비
  - 토큰 단위 스트리밍 생성
  - 최소 CPU 오버헤드

단점:
  - 지원 모델 목록 제한적
  - 커스텀 모델 추가 어려움
  - 외부 앱과의 통합 복잡
```

#### Hexagon SDK cDSP 직접 프로그래밍
```
장점:
  - 최대 유연성 (커스텀 커널 작성)
  - QNN 그래프 제한 없음
  - FastRPC로 제로 카피 CPU-NPU 통신
  - HVX(벡터) 직접 프로그래밍 가능

단점:
  - HTA(텐서) 명령어 비공개 → 리버스 엔지니어링 필요
  - 극히 높은 개발 난이도
  - Qualcomm 공식 지원 외 영역
  - 디버깅 어려움
```

### 5.3 cui-llama.rn이 사용하는 경로

**cui-llama.rn** (https://github.com/Vali-98/cui-llama.rn)은 llama.rn의 ChatterUI 전용 포크입니다.

| 항목 | 상세 |
|------|------|
| **기반** | llama.cpp의 React Native 바인딩 |
| **GPU 가속** | OpenCL 백엔드 (Qualcomm Adreno GPU, Q4_0/Q6_K) |
| **NPU 가속** | **Hexagon NPU 실험적 지원** |
| **NPU 사용법** | `initLlama({ devices: ['HTP0'] })` 또는 `devices: ['HTP']` |
| **요구사항** | SM8450+ (Snapdragon 8 Gen 1 이상), 앱 매니페스트에 권한 추가 필요 |

#### cui-llama.rn의 NPU 접근 경로

```
React Native (JS)
    ↓
llama.rn 네이티브 모듈
    ↓
llama.cpp (C++)
    ↓
ggml 백엔드
    ↓
┌─────────────────────────────────────────┐
│ OpenCL 백엔드 (GPU)   또는              │
│ Hexagon NPU 백엔드 (HTP - 실험적)      │
│   → QNN HTP 라이브러리 사용             │
└─────────────────────────────────────────┘
    ↓
Adreno GPU 또는 Hexagon NPU
```

- **현재 상태**: NPU 지원은 **실험적(Experimental)**
- llama.cpp 메인스트림에 hexagon-npu 백엔드가 2025년 10월 병합되었으므로, 향후 안정화 예상
- `n_gpu_layers > 0` 설정으로 레이어를 NPU로 오프로드
- 네이티브 결과에서 `gpu`, `reasonNoGPU`, `devices` 필드로 런타임 상태 확인 가능

---

## 6. Galaxy S25 Ultra에서 LLM 구동 사례

### 6.1 Nexa AI 벤치마크 (CPU vs NPU)

Nexa AI가 Galaxy S25 Ultra에서 수행한 직접 비교 테스트:

| 항목 | Oryon CPU | Hexagon NPU |
|------|-----------|-------------|
| **초기 속도** | ~37 tok/s | **~90 tok/s** |
| **3분 후 속도** | ~19 tok/s (스로틀링) | **~90 tok/s (유지)** |
| **온도** | 42도C (급상승) | **36-38도C (안정)** |
| **10분간 처리 토큰** | 14,700 토큰 | **54,000 토큰** |
| **배터리 1%당 토큰** | 2,443 토큰 | **9,000 토큰** |
| **10분 배터리 소모** | ~6% | ~6% |

**핵심 결론**: NPU는 CPU 대비 **3.7배 높은 에너지 효율**, 스로틀링 없는 안정적 성능

### 6.2 Qualcomm Genie 런타임을 이용한 Llama 배포

GrapeUp 팀이 Snapdragon 8 Elite에서 수행한 실전 배포:

| 모델 | 양자화 | 토큰 속도 | RAM 요구 | 용도 |
|------|--------|----------|---------|------|
| **Llama 3.2 3B** | W4A16 | **~10 tok/s** | ~12GB | 실시간 음성 비서 |
| **Llama 3.1 8B** | W4A16 | **~5.1 tok/s** | ~16GB | 고품질 대화 |

- 모든 추론이 NPU에서 실행 (CPU/GPU는 다른 작업에 사용 가능)
- HTTP 서버 인터페이스로 외부 접근 가능
- 클라우드 연결 없이 완전 온디바이스 추론

### 6.3 Liquid AI LFM2-24B-A2B

| 항목 | 상세 |
|------|------|
| **모델** | LFM2-24B-A2B (24B 파라미터, MoE 기반으로 활성 2B) |
| **기기** | Galaxy S25 Ultra |
| **NPU 백엔드** | Hexagon NPU + NexaSDK |
| **속도** | **35.4 tok/s** |
| **특징** | 어려운 수학 문제 풀이 및 설명 가능 |

### 6.4 학술 연구: llm.npu (ASPLOS 2025)

| 항목 | 상세 |
|------|------|
| **논문** | "Fast On-device LLM Inference with NPUs" (ASPLOS 2025) |
| **구현** | MLLM + QNN 기반, 10K LOC (C/C++ + 어셈블리) |
| **테스트 모델** | Qwen1.5-1.8B, Gemma-2B, phi2-2.7B, LlaMA-2-7B, Mistral-7B |
| **테스트 기기** | Xiaomi 14, Redmi K60 Pro |
| **성능** | CPU 대비 7.3x~18.4x 빠른 prefill, GPU 대비 1.3x~43.6x |
| **정확도 손실** | FP16 대비 1% 미만 |

### 6.5 성공적인 모델 크기 및 양자화 요약

| 모델 크기 | 양자화 | NPU 속도 | 실용성 |
|----------|--------|---------|--------|
| **1.5B~3B** | W4A16 / INT4 | 10~90 tok/s | 실시간 대화, 음성 비서에 최적 |
| **7B~8B** | W4A16 | 5~10 tok/s | 고품질 대화, 텍스트 생성에 적합 |
| **24B (MoE, 활성 2B)** | W4A16 | ~35 tok/s | MoE 구조로 높은 품질+속도 양립 |
| **13B+** | - | 매우 느림 | 12GB RAM 한계로 실용적이지 않음 |

**핵심 인사이트:**
- **Galaxy S25 Ultra의 12GB RAM이 가장 큰 병목**: 16GB 모델(한국/중국/대만 판매분)이 유리
- **W4A16 (4비트 가중치 + 16비트 활성화)가 표준 양자화**: 품질과 크기의 최적 균형
- **3B 모델이 가장 실용적**: 빠른 속도 + 충분한 품질
- **8B 모델이 품질 상한**: RAM 제약 내에서 최대 품질

---

## 7. 결론 및 권장사항

### 7.1 NPU 접근 경로 권장 순위

| 순위 | 경로 | 적합 용도 | 이유 |
|------|------|----------|------|
| **1** | **Qualcomm Genie + AI Hub** | LLM 배포 | 최고 성능, 공식 LLM 최적화 |
| **2** | **QNN SDK HTP 백엔드** | 일반 AI 모델 | 가장 범용적, 공식 지원 |
| **3** | **LiteRT + QNN Accelerator** | TFLite 모델 | Google 생태계, AOT 컴파일 |
| **4** | **llama.cpp hexagon-npu** | GGUF 모델 실험 | 오픈소스, 유연, 실험적 |
| **5** | **ONNX Runtime + QNN EP** | ONNX 모델 | 크로스 플랫폼 호환 |

### 7.2 cui-llama.rn 기반 앱 개발 시 권장사항

1. **당장 안정적인 성능**: OpenCL 백엔드 (Adreno GPU) 사용
2. **실험적 NPU 활용**: `devices: ['HTP0']` 파라미터로 Hexagon NPU 사용
3. **향후 전략**: llama.cpp의 hexagon-npu 백엔드 안정화를 추적하며 점진적 전환
4. **모델 선택**: 3B~8B 크기, Q4_0 또는 Q4_K_M 양자화

### 7.3 핵심 URL 정리

| 리소스 | URL |
|--------|-----|
| **QNN SDK 다운로드** | https://www.qualcomm.com/developer/software/qualcomm-ai-engine-direct-sdk |
| **QNN 문서** | https://docs.qualcomm.com/nav/home/general_setup.html?product=1601111740009302 |
| **Qualcomm AI Hub** | https://aihub.qualcomm.com |
| **AI Hub 모델 (Llama 3.1 8B)** | https://aihub.qualcomm.com/models/llama_v3_1_8b_instruct |
| **AI Hub GitHub (모델)** | https://github.com/qualcomm/ai-hub-models |
| **AI Hub GitHub (앱)** | https://github.com/qualcomm/ai-hub-apps |
| **Hexagon SDK** | https://www.qualcomm.com/developer/software/hexagon-npu-sdk |
| **Hexagon NPU 소개** | https://www.qualcomm.com/processors/hexagon |
| **Samsung ONE** | https://github.com/samsung/one |
| **Samsung Neural SDK** | https://developer.samsung.com/neural/overview.html |
| **llama.cpp** | https://github.com/ggml-org/llama.cpp |
| **cui-llama.rn** | https://github.com/Vali-98/cui-llama.rn |
| **ggml-hexagon (참조 구현)** | https://github.com/ailia-ai/ggml-hexagon |
| **ExecuTorch + QNN** | https://docs.pytorch.org/executorch/1.0/backends-qualcomm.html |
| **NNAPI Migration Guide** | https://developer.android.com/ndk/guides/neuralnetworks/migration-guide |
| **LiteRT QNN** | https://ai.google.dev/edge/litert/next/qualcomm |

---

> **면책 조항**: 이 보고서의 정보는 2026년 3월 25일 기준 공개된 자료를 바탕으로 작성되었습니다. SDK 버전, 성능 수치, API 지원 범위는 업데이트에 따라 변경될 수 있습니다.
