# llama.cpp NPU 백엔드 (QNN/Hexagon) 심층 분석 보고서

> 작성일: 2026-03-25
> 대상 프로젝트: [ggml-org/llama.cpp](https://github.com/ggml-org/llama.cpp)
> 분석 범위: Qualcomm QNN 백엔드, Hexagon NPU 백엔드, NNAPI, Android 빌드 체계

---

## 목차

1. [개요](#1-개요)
2. [llama.cpp 백엔드 아키텍처](#2-llamacpp-백엔드-아키텍처)
3. [QNN 백엔드 구현 상세](#3-qnn-백엔드-구현-상세)
4. [Hexagon NPU 백엔드 (공식)](#4-hexagon-npu-백엔드-공식)
5. [GGML QNN 통합 구조](#5-ggml-qnn-통합-구조)
6. [Android 빌드 설정](#6-android-빌드-설정)
7. [NPU 추론 파이프라인](#7-npu-추론-파이프라인)
8. [NNAPI 백엔드 현황](#8-nnapi-백엔드-현황)
9. [성능 벤치마크 및 최적화](#9-성능-벤치마크-및-최적화)
10. [제한사항 및 알려진 이슈](#10-제한사항-및-알려진-이슈)
11. [최신 변경사항 및 개발 현황](#11-최신-변경사항-및-개발-현황)
12. [관련 프로젝트 및 참고 자료](#12-관련-프로젝트-및-참고-자료)

---

## 1. 개요

### 1.1 llama.cpp란?

llama.cpp는 순수 C/C++로 작성된 LLM 추론 엔진으로, 외부 의존성 없이 다양한 하드웨어에서 LLM 추론을 가능하게 하는 오픈소스 프로젝트이다. GGUF 포맷의 양자화 모델을 사용하며, ggml 텐서 라이브러리를 기반으로 한다.

### 1.2 NPU 백엔드의 필요성

모바일/엣지 디바이스에서의 LLM 추론 수요가 급증하면서, Qualcomm Snapdragon SoC에 내장된 Hexagon NPU를 활용하여 전력 효율적이고 빠른 추론을 수행할 필요성이 대두되었다. NPU는 CPU/GPU 대비 AI 연산에 특화되어 있으며, 특히 행렬 곱셈(MATMUL) 등의 연산에서 높은 TOPS(Tera Operations Per Second) 성능을 제공한다.

### 1.3 Qualcomm NPU 지원 현황 요약

llama.cpp에서 Qualcomm NPU를 활용하는 방법은 현재 **3가지 경로**가 존재한다:

| 경로 | 상태 | 설명 |
|------|------|------|
| **Hexagon 백엔드 (공식)** | `[In Progress]` - 공식 리포지토리에 병합됨 | `ggml/src/ggml-hexagon/` 경로, Hexagon SDK 기반 |
| **QNN 백엔드 (PR #12063)** | Draft PR (미병합) | chraac의 포크, QNN SDK 기반 리팩토링 |
| **QNN 백엔드 (PR #12326)** | Open PR (미병합) | jeffzhou2000의 포크, QNN + cDSP 직접 접근 |

> **중요**: llama.cpp 공식 리포지토리의 지원 백엔드 목록에는 `Hexagon [In Progress]`로 Snapdragon 타겟이 등록되어 있다. QNN이라는 이름의 독립 백엔드는 공식적으로 병합되지 않았다.

---

## 2. llama.cpp 백엔드 아키텍처

### 2.1 GGML 백엔드 추상화 계층

ggml은 텐서 연산을 위한 C 라이브러리로, 백엔드 시스템을 통해 다양한 하드웨어 가속기를 지원한다. 핵심 추상화 구조는 다음과 같다:

```
llama.cpp (모델 로더, 그래프 컴포저, 토크나이저, 양자화기)
    |
    v
GGML (텐서, 메모리 관리, 연산 정의, CPU 런타임)
    |
    v
Backend 추상화 계층 (ggml_backend_i 인터페이스)
    |
    +-- ggml-cpu     (CPU SIMD: AVX, NEON 등)
    +-- ggml-metal   (Apple Silicon)
    +-- ggml-cuda    (NVIDIA GPU)
    +-- ggml-vulkan  (크로스 플랫폼 GPU)
    +-- ggml-opencl  (Adreno GPU)
    +-- ggml-hexagon (Qualcomm Hexagon NPU) <-- 본 분석 대상
    +-- ggml-cann    (Ascend NPU)
    +-- ... (기타 백엔드)
```

### 2.2 백엔드 인터페이스 핵심 구조

```c
// ggml-backend.h 에 정의된 핵심 인터페이스
struct ggml_backend_i {
    const char * (*get_name)(ggml_backend_t backend);
    void         (*free)(ggml_backend_t backend);

    // 핵심: 연산 그래프 실행
    enum ggml_status (*graph_compute)(
        ggml_backend_t backend,
        struct ggml_cgraph * cgraph
    );

    // 핵심: 특정 연산 지원 여부 확인
    bool (*supports_op)(
        ggml_backend_t backend,
        const struct ggml_tensor * op
    );
};
```

### 2.3 백엔드 등록 메커니즘

`ggml/src/ggml-backend-reg.cpp`에서 `ggml_backend_registry` 생성자를 통해 백엔드를 등록한다. `#ifdef` 분기를 통해 컴파일 시 활성화된 백엔드만 등록된다.

### 2.4 연산 디스패치 과정

1. llama.cpp가 모델 구조에 따라 **연산 그래프(cgraph)** 를 구성
2. GGML 백엔드 스케줄러가 각 연산 노드에 대해 `supports_op()`을 호출
3. 백엔드가 지원하는 연산은 해당 백엔드로 디스패치
4. 지원하지 않는 연산은 **CPU 백엔드로 폴백**
5. `graph_compute()`를 통해 실제 연산 실행

```c
// supports_op 구현 예시 (일반적인 패턴)
static bool ggml_backend_xxx_device_supports_op(
    ggml_backend_dev_t device,
    const struct ggml_tensor * op
) {
    switch(op->op) {
        case GGML_OP_NONE:    return true;  // 텐서 데이터 자체
        case GGML_OP_ADD:     return true;
        case GGML_OP_MUL_MAT: return true;
        default:              return false;  // CPU 폴백
    }
}
```

---

## 3. QNN 백엔드 구현 상세

### 3.1 QNN (Qualcomm AI Engine Direct) SDK 개요

QNN SDK는 Qualcomm의 AI 추론 SDK로, 다양한 하드웨어 백엔드를 통합 API로 제공한다:

| QNN 백엔드 | 대상 하드웨어 | 라이브러리 |
|-----------|------------|----------|
| QNN CPU | ARM CPU | `libQnnCpu.so` |
| QNN GPU | Adreno GPU | `libQnnGpu.so` |
| QNN HTP | Hexagon NPU | `libQnnHtp.so` |
| QNN DSP | Hexagon DSP (레거시) | `libQnnDsp.so` |

QNN SDK의 핵심 API 구성요소:

| API | 역할 |
|-----|------|
| `QnnBackend` | 백엔드 초기화 및 Op 패키지 레지스트리 |
| `QnnContext` | 실행 컨텍스트 생성/관리 |
| `QnnGraph` | 연산 그래프 생성 (`QnnGraph_create`, `QnnGraph_addNode`, `QnnGraph_finalize`) |
| `QnnTensor` | 텐서 데이터 관리 |
| `QnnOpPackage` | 커스텀 연산 패키지 등록 |
| `QnnDevice` | 디바이스 리소스 관리 |
| `QnnProfile` | 성능 프로파일링 |

### 3.2 QNN 백엔드 구현 접근 방식

llama.cpp에서 QNN을 통합하는 데에는 **3가지 기술적 접근 방식**이 존재한다:

#### 접근 방식 1: QNN SDK를 통한 일반 접근 (HWACCEL_QNN)

```
ggml op -> QNN op 매핑 -> QNN 내부에서 Hexagon cDSP로 전달
```

- 각 ggml 연산을 개별 QNN 연산으로 매핑
- QNN SDK가 내부적으로 HTP(Hexagon Tensor Processor)를 통해 실행
- 장점: QNN SDK의 최적화를 활용, 비교적 단순한 구현
- 단점: 개별 연산 단위 오버헤드, 그래프 최적화 제한

#### 접근 방식 2: Hexagon SDK를 통한 직접 접근 (HWACCEL_CDSP)

```
ggml op -> Hexagon cDSP 직접 실행 (FastRPC)
```

- QNN을 거치지 않고 Hexagon cDSP에 직접 연산을 오프로드
- HVX(Hexagon Vector eXtension) 인트린식 직접 사용
- 장점: 더 낮은 오버헤드, 하드웨어 직접 제어
- 단점: 수동 최적화 필요, Hexagon SDK 의존성

#### 접근 방식 3: 전체 ggml cgraph를 단일 QNN 그래프로 매핑

```
전체 ggml cgraph -> 단일 QNN graph -> 일괄 실행
```

- 가장 이상적인 접근이나, 구현 난이도가 매우 높음
- 모든 ggml 연산을 QNN에서 지원해야 함
- QNN의 그래프 수준 최적화(fusion, 메모리 최적화 등) 활용 가능

### 3.3 소스 코드 구조 (PR #12063 - chraac 포크)

PR #12063은 3계층 구조로 설계되어 있다:

```
ggml/src/ggml-qnn/
├── qnn/
│   ├── backend-ops.cpp          # GGML 적응 계층: 그래프 캐싱, 매핑, 실행
│   ├── op-config-caps.cpp       # 연산 설정 및 능력(capabilities)
│   ├── op-config-impl.cpp       # 연산 설정 구현
│   ├── (QNN 객체 계층)           # QNN 시스템/인스턴스 관리
│   └── (유틸리티 계층)           # 동적 라이브러리 로딩, 검색 경로 관리
├── npu/                          # Hexagon NPU FastRPC 백엔드
│   ├── host/                     # 호스트(ARM CPU) 측 구현
│   ├── device/                   # 디바이스(DSP) 측 구현
│   └── idl/                      # Interface Definition Language
└── shared/                       # 공유 QNN 유틸리티
```

**3계층 아키텍처:**

```
+-------------------------------------------+
|      GGML Adaptation Layer                |
|  - Graph Caching, Mapping, Execution     |
|  - Tensor Binding and Execution Flow     |
+-------------------------------------------+
            |  Uses
+-------------------------------------------+
|      QNN Object Layer                     |
|  - QNN System & Instance Management      |
|  - Dynamic Resource Handling             |
+-------------------------------------------+
            |  Relies on
+-------------------------------------------+
|      Utility Layer                        |
|  - Dynamic Library Loading               |
|  - Search Path Management                |
|  - General Utilities                     |
+-------------------------------------------+
```

### 3.4 소스 코드 구조 (PR #12326 - jeffzhou2000 포크)

PR #12326은 단일 파일 기반의 간결한 구현을 지향한다:

```
ggml/src/ggml-hexagon/
├── ggml-hexagon.cpp              # 메인 백엔드 구현 (단일 파일)
├── ggml-hexagon.cfg              # 런타임 설정 파일
├── stub.c                        # FastRPC 스텁 (ARM CPU 측)
└── (DSP 측 라이브러리)
    ├── ggmldsp.c                 # DSP 메인 로직
    ├── skel.c                    # FastRPC 스켈레톤
    ├── add.c                     # ADD 연산 구현
    └── mulmat.c                  # MUL_MAT 연산 구현
```

**핵심 함수들:**

| 함수명 | 역할 |
|--------|------|
| `ggmlqnn_compute_elementwise()` | 요소별 연산 오프로드 (ADD, MUL, SUB, DIV, LOG, SQRT) |
| `ggml_qnn_mulmat()` | 2D/3D 행렬 곱셈 QNN 오프로드 |
| `ggml_qnn_mulmat_4d()` | 4D 행렬 곱셈 QNN 오프로드 |
| `ggml_qnn_general_node()` | 범용 QNN 노드 처리 |
| `ggmlhexagon_load_cfg()` | 설정 파일(ggml-hexagon.cfg) 로딩 |

### 3.5 QNN 지원 연산자 목록

현재 QNN 백엔드(두 PR 통합 기준)에서 지원하는 ggml 연산:

| ggml 연산 | QNN 매핑 | 상태 |
|-----------|---------|------|
| `GGML_OP_NONE` | 텐서 데이터 | 지원 |
| `GGML_OP_ADD` | QNN Add | 지원 |
| `GGML_OP_MUL` | QNN Multiply | 지원 |
| `GGML_OP_SUB` | QNN Subtract | 지원 |
| `GGML_OP_DIV` | QNN Divide | 지원 |
| `GGML_OP_LOG` | QNN Log | 지원 |
| `GGML_OP_SQRT` | QNN Sqrt | 지원 |
| `GGML_OP_MUL_MAT` | QNN MatMul (2D/3D/4D) | 부분 지원 (FP32 위주) |

> **주의**: 양자화된 텐서(Q4_0, Q4_K_M 등)에 대한 `MUL_MAT` 오프로드는 아직 완전히 구현되지 않았다. FP32 데이터에 대한 연산은 QNN으로 오프로드되지만, 양자화 타입의 `MUL_MAT`은 대부분 CPU로 폴백된다. 이는 성능에 큰 영향을 미친다.

### 3.6 QNN 백엔드 초기화 과정

```
1. ggml_backend_registry 생성 시 QNN 백엔드 등록
2. QNN 백엔드 초기화:
   a. QNN SDK 동적 라이브러리 로딩 (libQnnHtp.so 등)
   b. QnnBackend_create() 호출
   c. QnnDevice_create() 호출 - HTP 디바이스 연결
   d. QnnContext_create() 호출 - 실행 컨텍스트 생성
3. 텐서 버퍼 할당:
   a. ggml_backend_buffer 인터페이스를 통한 메모리 관리
   b. QNN 텐서와 ggml 텐서 간 데이터 매핑
4. 그래프 생성 및 실행:
   a. QnnGraph_create() - QNN 그래프 생성
   b. QnnGraph_addNode() - 노드(연산) 추가
   c. QnnGraph_finalize() - 그래프 최적화 및 확정
   d. QnnGraph_execute() - 실행
```

### 3.7 설정 파일 (ggml-hexagon.cfg)

PR #12326에서는 런타임 설정 파일을 통해 동작을 제어한다:

```ini
[cdsp]
enable_rpc_dma_mempool = 1        # FastRPC DMA 메모리 풀 활성화
enable_rpc_ion_mempool = 1        # ION 메모리 풀 활성화

[qnn]
precision_mode = "fp16"           # 연산 정밀도: fp16/fp32
enable_dlbc = 1                   # Deep Learning Bandwidth Compression
vtcm_size_in_mb = 8               # VTCM 크기 설정 (MB)
hvx_threads = 4                   # HVX 스레드 수

[general]
hwaccel_approach = 1              # 0: QNN, 1: cDSP 직접
print_qnn_internal_log = 0        # QNN 내부 로그 출력
enable_q_mulmat = 1               # 양자화 MUL_MAT 활성화
```

---

## 4. Hexagon NPU 백엔드 (공식)

### 4.1 공식 백엔드 위치 및 상태

공식 llama.cpp 리포지토리에는 `Hexagon [In Progress]` 백엔드가 등록되어 있다:

- **경로**: `ggml/src/ggml-hexagon/`
- **문서**: `docs/backend/snapdragon/README.md`
- **CMake 옵션**: `GGML_HEXAGON=ON`
- **상태**: 실험적(experimental), 활발히 개발 중

### 4.2 공식 Hexagon 백엔드 기능

공식 문서(`docs/backend/snapdragon/README.md`)에 따르면:

- `test-backend-ops`를 통해 `MUL_MAT` 연산 테스트 지원 (q4_0, f32 등)
- 다중 HTP 디바이스 지원 (HTP0, HTP1)
- `llama-bench` 벤치마크 실행 가능
- 모델 레이어의 GPU 오프로딩 지원

### 4.3 지원 칩셋

```
Snapdragon 8 Gen 1     (Hexagon v69)
Snapdragon 8 Gen 1+    (Hexagon v69)
Snapdragon 8 Gen 2     (Hexagon v73)
Snapdragon 8 Gen 3     (Hexagon v75)
Snapdragon 8 Elite      (Hexagon v79, aka 8 Gen 4)
Snapdragon X Elite      (Hexagon v73/v75, Windows on ARM)
```

### 4.4 디바이스 측 아키텍처

```
+--------------------------------------------------+
|  ARM CPU 측                                       |
|  libggml-hexagon.so                              |
|    ├── ggml-hexagon.cpp (백엔드 메인 로직)         |
|    └── stub.c (FastRPC 스텁)                      |
+--------------------------------------------------+
            |  FastRPC 통신
+--------------------------------------------------+
|  Hexagon DSP (cDSP) 측                           |
|  libggmldsp_skel.so                              |
|    ├── ggmldsp.c (DSP 메인 로직)                  |
|    ├── skel.c (FastRPC 스켈레톤)                   |
|    ├── add.c (ADD 연산, HVX 최적화)               |
|    ├── mulmat.c (MUL_MAT 연산, HVX 최적화)        |
|    └── ... (추가 연산 커널)                        |
+--------------------------------------------------+
            |  HVX/HMX 실행
+--------------------------------------------------+
|  Hexagon NPU 하드웨어                             |
|    ├── HVX (Hexagon Vector Extensions)            |
|    ├── HMX (Hexagon Matrix Extensions)            |
|    └── VTCM (Vector Tightly Coupled Memory)       |
+--------------------------------------------------+
```

---

## 5. GGML QNN 통합 구조

### 5.1 텐서 매핑

ggml 텐서와 QNN 텐서 간의 매핑은 백엔드의 핵심이다:

```c
// ggml 텐서 구조
struct ggml_tensor {
    enum ggml_type    type;           // F32, F16, Q4_0, Q8_0 등
    int64_t           ne[GGML_MAX_DIMS]; // 각 차원 요소 수
    size_t            nb[GGML_MAX_DIMS]; // 바이트 단위 스트라이드
    enum ggml_op      op;             // 연산 타입 (NONE, ADD, MUL_MAT 등)
    struct ggml_tensor * src[GGML_MAX_SRC]; // 소스 텐서 포인터
    void            * data;           // 데이터 포인터
    char              name[GGML_MAX_NAME];
};

// QNN 텐서로의 매핑 (개념적)
QnnTensor_t qnn_tensor = {
    .version    = QNN_TENSOR_VERSION_2,
    .v2 = {
        .id          = tensor_id,
        .name        = ggml_tensor->name,
        .type        = QNN_TENSOR_TYPE_APP_WRITE,  // 또는 APP_READ
        .dataFormat  = QNN_TENSOR_DATA_FORMAT_FLAT_BUFFER,
        .dataType    = map_ggml_type_to_qnn(ggml_tensor->type), // F32->QNN_DATATYPE_FLOAT_32
        .dimensions  = {ne[0], ne[1], ne[2], ne[3]},
        .memType     = QNN_TENSORMEMTYPE_RAW,
        .clientBuf   = { .data = ggml_tensor->data, .dataSize = size }
    }
};
```

### 5.2 그래프 처리 방식

QNN 백엔드가 ggml 연산 그래프를 처리하는 과정:

```
1. ggml 스케줄러가 각 노드에 대해 supports_op() 호출
   -> 백엔드가 처리 가능한 연산만 수락

2. graph_compute() 호출 시:
   a. ggml cgraph의 노드를 순회
   b. 각 노드의 연산 타입에 따라 분기:
      - GGML_OP_ADD: ggmlqnn_compute_elementwise() 호출
      - GGML_OP_MUL_MAT: ggml_qnn_mulmat() 또는 ggml_qnn_mulmat_4d() 호출
   c. QNN 그래프 생성 (캐싱 메커니즘 적용):
      - 동일한 형태의 그래프는 캐시에서 재사용
      - 새로운 형태면 QnnGraph_create() -> addNode() -> finalize()
   d. 입력 텐서 데이터를 QNN 텐서에 바인딩
   e. QnnGraph_execute() 실행
   f. 결과를 ggml 출력 텐서에 복사
```

### 5.3 메모리 관리

NPU 메모리 관리는 두 가지 경로가 있다:

#### QNN SDK 경로:
- QNN이 내부적으로 HTP 메모리를 관리
- `QnnMem` API를 통한 메모리 할당/해제
- 호스트(ARM CPU)와 디바이스(HTP) 간 데이터 전송은 QNN이 자동 처리

#### cDSP 직접 접근 경로:
- **ION 메모리 풀**: Android ION 할당자를 통한 공유 메모리
- **FastRPC DMA**: 호스트-DSP 간 제로카피 데이터 전송
- **VTCM (Vector TCAM)**: HVX 연산을 위한 온칩 고속 메모리 (수 MB)
- **L2 캐시 인식 메모리 접근 패턴**: 데이터 지역성 최적화

```
메모리 계층:
  VTCM (가장 빠름, ~8MB)
    -> L2 Cache
      -> DDR (공유 메모리, ION/FastRPC)
        -> 호스트 RAM
```

### 5.4 QNN 그래프 캐싱 메커니즘

QNN 그래프 생성(finalize)은 비용이 높은 연산이므로, 캐싱이 필수적이다:

```
1. 연산 형태(op type + 입력 shape + 출력 shape)를 키로 사용
2. 이미 생성된 QNN 그래프가 캐시에 있으면 재사용
3. 없으면 새로 생성 후 캐시에 저장
4. LLM 추론에서 대부분의 연산은 동일한 형태를 반복하므로 효과적
```

---

## 6. Android 빌드 설정

### 6.1 공식 Hexagon 백엔드 빌드 (권장)

공식 llama.cpp의 Hexagon 백엔드 빌드 방법:

#### 사전 요구사항

| 항목 | 버전/설명 |
|------|----------|
| CMake | 3.16+ |
| Android NDK | r28b 이상 권장 |
| Hexagon SDK | 6.x (검증 버전: 6.0.0.2 ~ 6.4.0.2) |
| Python | llama.cpp 빌드 스크립트용 |

#### CMake 프리셋을 이용한 빌드

```bash
# 1. CMakeUserPresets.json 복사
cp docs/backend/snapdragon/CMakeUserPresets.json .

# 2. CMake 설정 (프리셋 사용)
cmake --preset arm64-android-snapdragon-release -B build-snapdragon
```

프리셋에 포함된 주요 변수:

```json
{
    "ANDROID_ABI": "arm64-v8a",
    "CMAKE_TOOLCHAIN_FILE": "/opt/android-ndk-r28b/build/cmake/android.toolchain.cmake",
    "GGML_HEXAGON": "ON",
    "GGML_OPENCL": "ON",
    "GGML_OPENMP": "OFF",
    "HEXAGON_SDK_ROOT": "/opt/hexagon/6.4.0.2"
}
```

#### 수동 빌드

```bash
# 환경변수 설정
export ANDROID_NDK=/path/to/android-ndk-r28b
export HEXAGON_SDK_ROOT=/path/to/hexagon-sdk-6.x

# CMake 설정
cmake \
  -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DGGML_HEXAGON=ON \
  -DGGML_OPENCL=ON \
  -DGGML_OPENMP=OFF \
  -DHEXAGON_SDK_ROOT=$HEXAGON_SDK_ROOT \
  -DCMAKE_BUILD_TYPE=Release \
  -B build-snapdragon

# 빌드
cmake --build build-snapdragon -j$(nproc)
```

#### 빌드 산출물

```
build-snapdragon/
├── bin/
│   ├── llama-cli              # CLI 추론 실행기
│   ├── llama-bench            # 벤치마크 도구
│   ├── llama-quantize         # 양자화 도구
│   └── test-backend-ops       # 백엔드 연산 테스트
├── src/
│   └── libllama.so            # llama 라이브러리
└── ggml/
    ├── libggml.so             # ggml 코어
    ├── libggml-base.so        # ggml 기본
    ├── libggml-cpu.so         # CPU 백엔드
    └── src/ggml-hexagon/
        └── libggml-hexagon.so # Hexagon 백엔드
```

**DSP 측 라이브러리** (Hexagon SDK로 별도 빌드):

```
# Hexagon 아키텍처별 스켈레톤 라이브러리
libggmldsp-skelv73.so    # Snapdragon 8 Gen 2용
libggmldsp-skelv75.so    # Snapdragon 8 Gen 3용
libggmldsp-skelv79.so    # Snapdragon 8 Elite용
libggmldsp-skelv81.so    # 차세대 Snapdragon용
```

### 6.2 QNN 백엔드 빌드 (chraac 포크)

```bash
# Docker를 이용한 빌드 (권장)
# chraac/llama-cpp-qnn-builder 리포지토리 사용

# 수동 빌드 옵션 예시:

# Hexagon NPU 백엔드 + 양자화 텐서 지원 (디버그)
cmake ... -DGGML_QNN=ON -DGGML_QNN_HEXAGON_NPU=ON -DCMAKE_BUILD_TYPE=Debug

# QNN-only 빌드 + 성능 로깅
cmake ... -DGGML_QNN=ON -DGGML_QNN_PERF_LOG=ON

# OpenCL 지원 (Adreno 커널)
cmake ... -DGGML_OPENCL=ON
```

### 6.3 llama.cpp-npu 빌드 (haozixu 포크 - 논문 구현)

"Scaling LLM Test-Time Compute with Mobile NPU on Smartphones" 논문의 구현:

```bash
# 주요 CMake 옵션
cmake \
  -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DGGML_HTP=ON \
  -DGGML_OPENMP=OFF \
  -DBUILD_SHARED_LIBS=OFF \
  -B build-android

cmake --build build-android --config Release -j$(nproc)
```

> 이 포크는 QNN SDK에 의존하지 않으며, Hexagon SDK(LLVM 툴체인)를 직접 사용하여 NPU 커널을 생성한다.

### 6.4 디바이스 배포

```bash
# 바이너리 및 라이브러리 전송
adb push build-snapdragon/bin/llama-cli /data/local/tmp/llama.cpp/
adb push build-snapdragon/ggml/libggml*.so /data/local/tmp/llama.cpp/
adb push libggmldsp-skelv75.so /data/local/tmp/llama.cpp/

# 모델 파일 전송
adb push model.gguf /data/local/tmp/llama.cpp/

# 환경변수 설정 및 실행
adb shell
export LD_LIBRARY_PATH=/data/local/tmp/llama.cpp
export DSP_LIBRARY_PATH=/data/local/tmp/llama.cpp

# 실행
cd /data/local/tmp/llama.cpp
./llama-cli -m model.gguf -p "Hello" -n 128 -fa
```

### 6.5 QNN SDK 라이브러리 링킹

QNN SDK 사용 시 필요한 라이브러리:

```
# 필수 QNN 라이브러리 (Android aarch64)
libQnnHtp.so                  # HTP 백엔드 메인 라이브러리
libQnnHtpPrepare.so           # 그래프 준비/최적화
libQnnHtpV75Stub.so           # HTP v75 스텁 (아키텍처별)
libQnnSystem.so               # QNN 시스템 라이브러리

# DSP 측 라이브러리 (디바이스에 배포)
libQnnHtpV75Skel.so           # HTP v75 스켈레톤
```

CMakeLists.txt에서의 링킹:

```cmake
# QNN SDK 경로 설정
set(QNN_SDK_ROOT "/path/to/qnn-sdk")

# 헤더 포함
include_directories(${QNN_SDK_ROOT}/include/QNN)
include_directories(${QNN_SDK_ROOT}/include/QNN/HTP)

# 라이브러리 검색 경로
link_directories(${QNN_SDK_ROOT}/lib/aarch64-android)

# 링킹
target_link_libraries(ggml-qnn PRIVATE
    QnnHtp
    QnnSystem
)
```

---

## 7. NPU 추론 파이프라인

### 7.1 전체 추론 흐름

```
[모델 로딩]
    |
    v
GGUF 파일 파싱 -> 텐서 데이터 로드 -> 양자화 타입 확인
    |
    v
[백엔드 초기화]
    |
    v
ggml_backend_registry 조회 -> Hexagon/QNN 백엔드 발견 -> 초기화
    |
    v
[컨텍스트 생성]
    |
    v
llama_context 생성 -> KV 캐시 할당 -> 백엔드 버퍼 할당
    |
    v
[텐서 오프로딩]
    |
    v
모델 가중치 텐서를 NPU 버퍼로 전송 (가능한 경우)
    |
    v
[토큰 생성 루프]
    |
    +-> 입력 토큰 -> 임베딩 룩업
    |       |
    |       v
    |   Transformer 레이어 반복 (N 레이어):
    |       |
    |       +-> RMS Norm
    |       +-> Q/K/V 프로젝션 (MUL_MAT) -----> NPU 또는 CPU
    |       +-> Attention 계산
    |       +-> Feed-Forward (MUL_MAT) ---------> NPU 또는 CPU
    |       +-> ADD (잔차 연결) -----------------> NPU 또는 CPU
    |       |
    |       v
    |   최종 Norm -> 출력 프로젝션 (MUL_MAT)
    |       |
    |       v
    |   로짓 -> 샘플링 -> 다음 토큰
    |       |
    +-------+ (반복)
```

### 7.2 NPU 실행 연산 vs CPU 폴백 연산

#### NPU에서 실행 가능한 연산 (현재 상태 기준):

| 연산 | NPU 지원 | 비고 |
|------|---------|------|
| ADD (F32) | O | 요소별 덧셈 |
| MUL (F32) | O | 요소별 곱셈 |
| MUL_MAT (F32) | O | 행렬 곱셈 (FP32) |
| MUL_MAT (Q4_0) | 부분적 | Hexagon 백엔드에서 지원 시작 |
| SUB, DIV, LOG, SQRT | O | 요소별 연산 |

#### CPU로 폴백하는 연산:

| 연산 | 폴백 이유 |
|------|----------|
| RMS_NORM | QNN에 직접 매핑 없음 |
| ROPE (위치 인코딩) | 커스텀 연산 필요 |
| SOFTMAX | 복잡한 리덕션 연산 |
| MUL_MAT (양자화 타입) | 양자화 디퀀타이즈 + MUL_MAT 조합 미지원 |
| CONT, RESHAPE, PERMUTE | 메모리 레이아웃 조작 |
| VIEW, TRANSPOSE | 제로카피 뷰 연산 |
| GET_ROWS | 임베딩 룩업 |

> **성능 병목**: LLM 추론에서 `MUL_MAT`이 전체 연산 시간의 대부분을 차지한다. 현재 양자화 타입의 `MUL_MAT`이 NPU로 완전히 오프로드되지 않아, NPU 활용 효과가 제한적이다.

### 7.3 성능 최적화 옵션

```bash
# FlashAttention 활성화 (Hexagon 백엔드에서 지원 시)
llama-cli -m model.gguf -fa

# 배치 크기 조정
llama-cli -m model.gguf -b 512    # 프롬프트 처리 배치
llama-cli -m model.gguf -ub 32    # 업데이트 배치

# 컨텍스트 길이 설정
llama-cli -m model.gguf -c 2048   # 컨텍스트 크기

# NPU 레이어 오프로딩
llama-cli -m model.gguf -ngl 99   # 가능한 모든 레이어를 NPU로

# 다중 HTP 디바이스 사용
NDEV=2 D=HTP0,HTP1 llama-cli -m model.gguf

# QNN 정밀도 설정 (ggml-hexagon.cfg)
precision_mode = "fp16"           # FP16으로 성능 향상
```

---

## 8. NNAPI 백엔드 현황

### 8.1 NNAPI (Android Neural Networks API) 개요

NNAPI는 Android 8.1(API 27) 이상에서 제공되는 C API로, 기기의 하드웨어 가속기(CPU, GPU, NPU)를 통합적으로 활용할 수 있게 해준다.

### 8.2 llama.cpp에서의 NNAPI 지원 상태

**llama.cpp에는 NNAPI 백엔드가 존재하지 않는다.**

주요 이유:

1. **NNAPI 폐기(Deprecated)**: Android 15에서 NNAPI가 공식적으로 폐기됨
2. **제한적 연산 지원**: NNAPI는 TFLite 등 고수준 프레임워크를 위해 설계되었으며, ggml의 저수준 텐서 연산과 직접 매핑이 어려움
3. **QNN SDK 우위**: Qualcomm NPU에 접근하려면 QNN SDK가 NNAPI보다 더 직접적이고 유연한 제어를 제공
4. **정적 그래프 제한**: NNAPI는 정적 계산 그래프를 요구하여, LLM의 동적 시퀀스 길이 처리에 부적합

### 8.3 NNAPI vs QNN 비교

| 항목 | NNAPI | QNN SDK |
|------|-------|---------|
| 추상화 수준 | 매우 높음 (OS 레벨) | 중간 (SDK 레벨) |
| 하드웨어 제어 | 간접적 | 직접적 |
| 연산 지원 | TFLite 위주 | Qualcomm 하드웨어 특화 |
| 그래프 유연성 | 정적 | 동적 가능 |
| Android 버전 | 8.1+ (15에서 폐기) | SDK 설치 필요 |
| 커스텀 커널 | 불가 | OpPackage로 가능 |
| LLM 적합성 | 낮음 | 높음 |

---

## 9. 성능 벤치마크 및 최적화

### 9.1 Snapdragon X Elite (Windows on ARM) CPU 기준

```
모델: Llama 8B Q4_0_4_8
백엔드: CPU (10 스레드)
  - pp512: 161.48 t/s
  - tg128: 16.17 t/s

모델: Llama 8B Q4_0_4_8
백엔드: CPU (12 스레드)
  - pp512: 173.87 t/s
  - tg128: 15.90 t/s
```

### 9.2 Hexagon NPU 성능 (실험적)

PR #12326에서 보고된 데이터 (Snapdragon 8 Gen 3, qwen1.5-1.8B-chat-q4_0):

- **HWACCEL_QNN** (QNN SDK 경유): NPU 연산은 동작하나, MUL_MAT 오프로드 부분 미완성
- **HWACCEL_CDSP** (직접 접근): cDSP에서 ADD 연산은 좋은 성능, MUL_MAT은 개선 중
- QNN SDK v2.33.0으로 업그레이드 후 QNN-NPU 성능이 "유의미하게 향상"됨

### 9.3 NPU 성능 한계 분석

Hexagon NPU 성능 관련 주요 이슈 (#18139):

- Snapdragon 8 Elite(45 TOPS 하드웨어 스펙) 대비 실제 측정 ~0.5 TOPS
- `[q8_0][4096,4096] * [fp32][4096,64]` 연산에서 약 5ms 소요
- 하드웨어 이론 성능과 실제 소프트웨어 성능 간 큰 격차
- **원인**: 단일 NPU 세션 사용, 그래프 최적화 부족, 메모리 전송 오버헤드

### 9.4 논문 기반 성능 (llama.cpp-npu, 학술 연구)

"Scaling LLM Test-Time Compute with Mobile NPU on Smartphones" (arxiv: 2509.23324):

- Hexagon SDK 6.0.0.2 기반, QNN 미사용
- ~7K 줄의 C/C++ 및 인라인 어셈블리 코드
- 4B 이하 모델에 최적화
- HVX 인트린식을 통한 4-thread 병렬 실행
- VTCM 메모리 최적화
- **제한**: 32비트 주소 공간으로 인해 대형 모델 지원 불가

---

## 10. 제한사항 및 알려진 이슈

### 10.1 QNN 백엔드 제한사항

| 제한사항 | 상세 |
|---------|------|
| **양자화 MUL_MAT 미완성** | Q4_0, Q4_K_M 등 양자화 타입의 MUL_MAT이 NPU로 완전히 오프로드되지 않음. FP32 연산만 QNN으로 전송됨 |
| **지원 연산 제한** | RMS_NORM, ROPE, SOFTMAX 등 핵심 Transformer 연산 미지원 -> CPU 폴백 |
| **Draft PR 상태** | PR #12063은 여전히 WIP/Draft 상태, PR #12326은 미병합 |
| **32비트 주소 제한** | Hexagon cDSP는 32비트 프로세서로 4GB 가상 주소 제한. 대형 모델 지원 불가 |
| **모델 크기 제한** | 4B 이하 모델 권장 (NPU 메모리 제약) |
| **QNN SDK 라이선스** | QNN SDK는 무료이나, Qualcomm 개발자 사이트 등록 필요 |
| **ggml API 변경 추종** | ggml 백엔드 API가 빈번히 변경되어 포크 유지 보수 부담 |

### 10.2 알려진 버그

1. **QNN 검증 실패**: `QNN_OP_PACKAGE_ERROR_VALIDATION_FAILURE` - Gather 연산에서 인덱스 범위 초과
2. **kQnnSupportedOps 배열 불일치**: ggml OP 카운트가 변경될 때 QNN 지원 테이블과 불일치 (static_assert 실패)
3. **Hexagon 아키텍처 불일치**: 특정 Hexagon 버전용 skel 라이브러리를 잘못된 디바이스에서 사용 시 크래시
4. **그래프 분할 문제**: Q, K, V 그래프가 별도로 분할되어 중간 텐서 재사용 불가

### 10.3 지원되는 모델 아키텍처

QNN/Hexagon 백엔드에서 테스트된 모델:

| 모델 | 크기 | 양자화 | 상태 |
|------|------|--------|------|
| Qwen 1.5 1.8B Chat | 1.8B | Q4_0 | 동작 확인 |
| Llama 3.2 1B Instruct | 1B | Q4_0 | 동작 확인 |
| Llama 3 8B Instruct | 8B | Q4_K_M | 부분 동작 (MUL_MAT CPU 폴백) |
| OLMoE 1B-7B | 1B/7B MoE | Q4_0 | 실험적 (다중 HTP 디바이스) |

> **권장**: 4B 이하 모델을 Q4_0 양자화로 사용하는 것이 가장 안정적이다.

### 10.4 호환성 문제

- **Hexagon SDK 버전**: SDK 6.x 필수, 이전 버전과 호환 불가
- **Android 버전**: API 28 이상 권장
- **SoC 호환성**: Snapdragon 8 Gen 2 이상에서만 실질적 NPU 활용 가능
- **QNN SDK 버전**: v2.32+ 권장, 버전 간 API 차이 존재

---

## 11. 최신 변경사항 및 개발 현황

### 11.1 개발 타임라인

```
2023-08 : 최초 NPU 지원 이슈 등록 (#2687)
2024-03 : jeffzhou2000의 ggml-qnn PoC 시작
2024-04 : 첫 번째 PR 제출 (ADD, MUL, MUL_MAT 지원)
2024-05 : Windows on ARM QNN 지원 요청 (#7541)
2025-02 : PR #12063 (chraac) - QNN 백엔드 리팩토링 Draft
2025-02 : PR #12326 (jeffzhou2000) - Hexagon 백엔드 리파인
2025-03 : 양자화 MUL_MAT 및 QNN SDK v2.33 성능 개선
2025-06 : llama.cpp 공식 리포지토리에 Hexagon 백엔드 등록
2025-07~ : 활발한 개발 및 벤치마크 진행 중
2025-09 : "Scaling LLM Test-Time Compute with Mobile NPU" 논문 발표
2025-12 : Hexagon 백엔드 성능 이슈 보고 (#18139)
```

### 11.2 현재 개발 상태 (2026-03 기준)

**공식 리포지토리:**
- `Hexagon [In Progress]` 백엔드가 공식 백엔드 목록에 등록
- `docs/backend/snapdragon/README.md` 공식 문서 존재
- CMakeUserPresets.json 제공
- `test-backend-ops` 테스트 통과

**PR #12063 (chraac):**
- 여전히 Draft/WIP 상태
- 3계층 아키텍처로 잘 설계되었으나 완성도 미흡
- Windows on ARM 지원도 포함

**PR #12326 (jeffzhou2000):**
- Open 상태, 활발히 업데이트 중
- 실제 디바이스에서 llama-cli 동작 확인
- HWACCEL_QNN과 HWACCEL_CDSP 두 가지 접근 지원
- 벤치마크 데이터 공개

### 11.3 활발히 개발 중인 영역

1. **양자화 텐서 MUL_MAT NPU 오프로드**: 가장 중요한 성능 병목 해결 과제
2. **다중 HTP 세션**: 32비트 주소 제한 극복을 위한 다중 세션 지원
3. **그래프 수준 최적화**: 전체 ggml cgraph를 단일 QNN 그래프로 매핑
4. **Windows on ARM 지원**: Snapdragon X Elite 등 WoA 플랫폼
5. **HVX/HMX 인트린식 최적화**: cDSP 직접 접근 경로의 커널 최적화

### 11.4 커뮤니티 동향

- Qualcomm은 공식적으로 **OpenCL 기반 Adreno GPU 백엔드**에 더 집중하는 것으로 보임 (IWOCL 2025 발표)
- NPU 백엔드는 주로 커뮤니티 주도로 개발 중
- 두 개의 경쟁 PR(#12063, #12326) 사이에 갈등이 존재
- llama.cpp 메인테이너(slaren)는 "Qualcomm이 라이브러리를 오픈 라이선스로 쉽게 접근 가능하게 만들어야 한다"는 입장

---

## 12. 관련 프로젝트 및 참고 자료

### 12.1 관련 프로젝트

| 프로젝트 | 설명 | URL |
|---------|------|-----|
| **llama-cpp-qnn-builder** | chraac의 QNN 빌더 (Docker 기반) | https://github.com/chraac/llama-cpp-qnn-builder |
| **ggml-hexagon** | jeffzhou2000의 Hexagon 백엔드 포크 | https://github.com/jeffzhou2000/ggml-hexagon |
| **llama.cpp-npu** | haozixu의 NPU 연구 프로토타입 | https://github.com/haozixu/llama.cpp-npu |
| **Qualcomm AI Hub** | Qualcomm의 모델 배포 플랫폼 | https://aihub.qualcomm.com/ |
| **ExecuTorch + QNN** | Meta의 QNN 백엔드 구현 | https://github.com/pytorch/executorch |

### 12.2 핵심 GitHub 이슈/PR

| 번호 | 제목 | 상태 |
|------|------|------|
| #2687 | NPU 지원 요청 (Qualcomm Hexagon) | Closed |
| #7541 | Windows on ARM QNN 지원 요청 | Closed |
| #8273 | Snapdragon X Elite 성능 논의 | Open (Discussion) |
| #12063 | QNN 백엔드 통합 (chraac) | Draft PR |
| #12326 | Hexagon 백엔드 리파인 (jeffzhou2000) | Open PR |
| #14356 | Android 디바이스 성능 논의 | Open (Discussion) |
| #18139 | Hexagon 백엔드 성능 vs QNN SDK | Open Issue |

### 12.3 참고 문서

- **Qualcomm QNN SDK 문서**: https://docs.qualcomm.com (QNN HTP Backend Extensions)
- **Hexagon SDK 프로그래머 레퍼런스**: Hexagon SDK에 포함
- **FOSDEM 2025 발표**: "Building new GGML backends for novel accelerators"
- **IWOCL 2025 발표**: "Introduction to the Qualcomm Adreno Optimized llama.cpp Backend"
- **논문**: "Scaling LLM Test-Time Compute with Mobile NPU on Smartphones" (arXiv: 2509.23324)

---

## 부록: 주요 용어 정리

| 용어 | 설명 |
|------|------|
| **ggml** | Georgi Gerganov's Machine Learning library - llama.cpp의 텐서 연산 라이브러리 |
| **GGUF** | GGML Universal File format - 양자화 모델 파일 형식 |
| **QNN** | Qualcomm Neural Network (Qualcomm AI Engine Direct) |
| **HTP** | Hexagon Tensor Processor - Qualcomm NPU의 공식 명칭 |
| **cDSP** | compute Digital Signal Processor - Hexagon NPU의 하드웨어 구성요소 |
| **HVX** | Hexagon Vector eXtensions - SIMD 벡터 확장 명령어 |
| **HMX** | Hexagon Matrix eXtensions - 행렬 연산 확장 명령어 |
| **VTCM** | Vector Tightly Coupled Memory - HVX용 온칩 고속 메모리 |
| **FastRPC** | Qualcomm의 원격 프로시저 호출 프레임워크 (ARM CPU <-> DSP) |
| **ION** | Android 커널의 공유 메모리 할당자 |
| **DLBC** | Deep Learning Bandwidth Compression - QNN 대역폭 압축 기술 |
| **TOPS** | Tera Operations Per Second - NPU 연산 처리량 단위 |
| **cgraph** | Computation Graph - ggml의 연산 그래프 자료구조 |
| **WoA** | Windows on ARM - ARM 기반 Windows 플랫폼 |
