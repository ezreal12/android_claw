# cui-llama.rn 프로젝트 NPU LLM 모듈 및 엔진 구조 상세 분석 보고서

## 목차
1. [프로젝트 전체 구조](#1-프로젝트-전체-구조)
2. [NPU 관련 코드 경로](#2-npu-관련-코드-경로)
3. [네이티브 코드 분석](#3-네이티브-코드-분석)
4. [QNN/NNAPI 통합 방식](#4-qnnnnapi-통합-방식)
5. [모델 포맷 및 양자화](#5-모델-포맷-및-양자화)
6. [React Native 바인딩 제거 가능성](#6-react-native-바인딩-제거-가능성)
7. [핵심 라이브러리 의존성](#7-핵심-라이브러리-의존성)

---

## 1. 프로젝트 전체 구조

### 1.1 기본 정보

| 항목 | 값 |
|------|-----|
| **GitHub** | `Vali-98/cui-llama.rn` |
| **원본 프로젝트** | `mybigday/llama.rn` |
| **버전** | 1.11.7 |
| **라이선스** | MIT |
| **용도** | ChatterUI 전용 llama.rn 포크 |
| **핵심 기능** | React Native에서 llama.cpp 기반 온디바이스 LLM 추론 |

### 1.2 디렉토리 구조

```
cui-llama.rn/
├── src/                          # TypeScript API 레이어
│   ├── index.ts                  # 공개 API, JSI 바인딩
│   ├── jsi.ts                    # JSI 글로벌 함수 관리
│   ├── types.ts                  # 타입 정의
│   ├── grammar.ts                # GBNF/JSON 스키마 그래머 헬퍼
│   └── NativeRNLlama.ts          # TurboModule (install() 전용)
│
├── cpp/                          # C/C++ 코어 (llama.cpp + 커스텀 래퍼)
│   ├── ggml*.c/h                 # GGML 텐서 라이브러리 코어
│   ├── llama*.cpp/h              # llama.cpp 메인 코드
│   ├── rn-llama.cpp/h            # React Native 컨텍스트 래퍼
│   ├── rn-completion.cpp/h       # 텍스트 생성 (completion)
│   ├── rn-slot.cpp/h             # 병렬 디코딩 슬롯
│   ├── rn-slot-manager.cpp/h     # 슬롯 관리자
│   ├── rn-tts.cpp/h              # 텍스트-투-스피치
│   ├── rn-mtmd.hpp               # 멀티모달 지원
│   │
│   ├── jsi/                      # JSI (JavaScript Interface) 브릿지
│   │   ├── RNLlamaJSI.cpp/h      # 핵심 JSI 바인딩
│   │   ├── JSIParams.cpp/h       # 매개변수 직렬화
│   │   ├── JSIContext.cpp/h       # 컨텍스트 관리
│   │   ├── JSICompletion.h       # 완성 결과 처리
│   │   ├── JSISession.h          # 세션 저장/로드
│   │   ├── JSIRequestManager.h   # 요청 큐 관리
│   │   └── ThreadPool.cpp/h      # 스레드 풀
│   │
│   ├── ggml-cpu/                 # CPU 백엔드 (ARM NEON, x86 등)
│   ├── ggml-metal/               # Metal 백엔드 (iOS GPU)
│   ├── ggml-opencl/              # OpenCL 백엔드 (Adreno GPU)
│   ├── ggml-hexagon/             # ★ Hexagon NPU 백엔드 (핵심 분석 대상)
│   │   ├── ggml-hexagon.cpp      # 호스트 측 백엔드 구현 (3,234줄)
│   │   ├── htp-drv.cpp/h         # FastRPC 드라이버 추상화
│   │   ├── htp-utils.c/h         # 유틸리티 함수
│   │   ├── CMakeLists.txt        # 호스트 + skel 빌드 설정
│   │   └── htp/                  # ★ DSP 측 코드 (Hexagon 프로세서에서 실행)
│   │       ├── main.c            # DSP 진입점, 전원/HVX/HMX 초기화
│   │       ├── matmul-ops.c      # 행렬 곱셈 커널
│   │       ├── flash-attn-ops.c  # Flash Attention 커널
│   │       ├── softmax-ops.c     # Softmax 커널
│   │       ├── rope-ops.c        # RoPE 커널
│   │       ├── binary-ops.c      # 이항 연산 (ADD, MUL 등)
│   │       ├── unary-ops.c       # 단항 연산 (SILU, GELU 등)
│   │       ├── act-ops.c         # 활성화 함수 (SWIGLU, GEGLU)
│   │       ├── cpy-ops.c         # 텐서 복사
│   │       ├── get-rows-ops.c    # 행 추출
│   │       ├── set-rows-ops.c    # 행 설정
│   │       ├── argsort-ops.c     # 정렬
│   │       ├── sum-rows-ops.c    # 행 합산
│   │       ├── hex-dma.c/h       # DMA 전송 관리
│   │       ├── hvx-*.h/c         # HVX 인트린식 유틸리티
│   │       ├── worker-pool.c/h   # DSP 스레드 풀
│   │       ├── htp-msg.h         # 호스트-DSP 메시지 프로토콜
│   │       ├── htp-ops.h         # 연산 인터페이스
│   │       ├── htp-ctx.h         # DSP 컨텍스트
│   │       └── htp_iface.idl     # FastRPC IDL 인터페이스
│   │
│   ├── common/                   # 공통 유틸리티 (채팅, 샘플링 등)
│   ├── models/                   # 100+ 모델 아키텍처 구현
│   └── tools/mtmd/               # 멀티모달 (비전/오디오)
│
├── android/                      # Android 플랫폼 코드
│   ├── build.gradle              # Gradle 빌드 설정 (HTP 에셋 동기화 포함)
│   └── src/main/
│       ├── CMakeLists.txt        # JNI 래퍼 빌드
│       ├── rnllama/CMakeLists.txt # rnllama 네이티브 라이브러리 빌드
│       ├── RNLlamaJSI.cpp        # Android JNI-JSI 브릿지
│       └── java/com/rnllama/
│           ├── RNLlama.java      # 네이티브 라이브러리 로더 + HTP 추출
│           ├── RNLlamaModule.java # React Native 모듈
│           └── RNLlamaPackage.java
│
├── ios/                          # iOS 플랫폼 코드
├── scripts/                      # 빌드 스크립트
│   ├── bootstrap.sh              # llama.cpp 서브모듈 동기화 + LM_ 접두사
│   ├── build-android.sh          # Android 네이티브 빌드
│   ├── build-hexagon-htp.sh      # ★ Hexagon HTP skel 라이브러리 빌드
│   ├── build-opencl.sh           # OpenCL 빌드
│   └── build-ios.sh              # iOS 프레임워크 빌드
│
├── third_party/                  # 서드파티 (llama.cpp 서브모듈, OpenCL 헤더)
└── example/                      # React Native 예제 앱
```

### 1.3 아키텍처 계층 구조

```
┌─────────────────────────────────────────────────────────┐
│                   React Native (JavaScript)              │
│            src/index.ts → JSI 글로벌 함수 호출           │
├─────────────────────────────────────────────────────────┤
│                    JSI Bridge (C++)                       │
│    cpp/jsi/RNLlamaJSI.cpp ← 네이티브 함수 바인딩         │
│    JSIParams, JSIContext, JSICompletion, ThreadPool       │
├─────────────────────────────────────────────────────────┤
│                   RN Llama Core (C++)                     │
│    rn-llama.cpp → rn-slot-manager → rn-slot → rn-completion │
├─────────────────────────────────────────────────────────┤
│                    llama.cpp (C/C++)                      │
│    llama-context, llama-model, llama-sampler 등          │
├─────────────────────────────────────────────────────────┤
│                  GGML Backend System                      │
│   ggml-backend-reg.cpp → 백엔드 자동 감지 및 등록        │
├────────────┬──────────────┬──────────────┬──────────────┤
│  ggml-cpu  │  ggml-metal  │ ggml-opencl  │ ggml-hexagon │
│ (ARM NEON) │ (iOS Metal)  │(Adreno GPU)  │ (★ NPU)     │
│            │              │              │              │
│            │              │              │ ┌──────────┐ │
│            │              │              │ │Host(ARM) │ │
│            │              │              │ │ggml-hex  │ │
│            │              │              │ │htp-drv   │ │
│            │              │              │ ├──FastRPC─┤ │
│            │              │              │ │DSP(HTP)  │ │
│            │              │              │ │main.c    │ │
│            │              │              │ │matmul-ops│ │
│            │              │              │ │flash-attn│ │
│            │              │              │ │softmax   │ │
│            │              │              │ └──────────┘ │
└────────────┴──────────────┴──────────────┴──────────────┘
```

---

## 2. NPU 관련 코드 경로

### 2.1 NPU 백엔드 초기화 흐름

NPU 백엔드는 앱 시작 시 자동으로 감지되고 초기화됩니다:

```
1. [Java] RNLlama.loadNative()
   ├── extractHtpLibrariesFromAssets()     # assets에서 libggml-htp-v*.so 추출
   │   ├── resolveHtpDirectory()            # HTP 라이브러리 저장 디렉토리 결정
   │   ├── ensureHtpLibraries()             # .so 파일 추출 및 권한 설정
   │   └── setenv("ADSP_LIBRARY_PATH", ...)  # DSP 라이브러리 경로 설정
   │   └── setenv("LM_GGML_HEXAGON_NDEV", "16") # 최대 디바이스 수
   │
   ├── isHexagonSupported()                 # SoC 감지 (SM8450+)
   │   ├── KNOWN_HEXAGON_SOC_PATTERN        # SM8450/SM8550/SM8635/...
   │   ├── HEXAGON_CODENAME_PATTERN         # taro/kalama/pineapple/sun/lanai
   │   └── SNAPDRAGON_8_SERIES_SOC_PATTERN  # SM8xxx 패턴
   │
   └── System.loadLibrary("rnllama_jni_v8_2_dotprod_i8mm_hexagon_opencl")
       # Hexagon+OpenCL 지원 라이브러리 우선 로드

2. [C++] ggml-backend-reg.cpp
   ├── #ifdef LM_GGML_USE_HEXAGON → ggml-hexagon.h 포함
   └── lm_ggml_backend_hexagon_reg() 호출

3. [C++] ggml-hexagon.cpp: lm_ggml_backend_hexagon_reg()
   ├── htpdrv_init()                        # FastRPC 드라이버 초기화
   │   └── libcdsprpc.so 동적 로드
   │       ├── rpcmem_alloc2, rpcmem_free, rpcmem_to_fd
   │       ├── dspqueue_create/close/export/write/read
   │       ├── remote_handle64_open/invoke/close
   │       └── fastrpc_mmap/munmap
   │
   ├── lm_ggml_hexagon_init()
   │   ├── get_hex_arch_ver()               # HTP 아키텍처 버전 감지 (v73, v75 등)
   │   ├── 환경변수 읽기 (NDEV, VERBOSE, HOSTBUF 등)
   │   └── lm_ggml_hexagon_registry 생성
   │       └── lm_ggml_hexagon_session() × ndev 개
   │           ├── remote_session_control(FASTRPC_RESERVE_NEW_SESSION)
   │           ├── htp_iface_open()         # DSP 측 프로세스 시작
   │           ├── dspqueue_create()        # 요청/응답 큐 생성
   │           ├── dspqueue_export()        # 큐 ID 익스포트
   │           └── htp_iface_start()        # DSP 서비스 시작
   │
   └── 최대 16개 세션(디바이스) 병렬 지원
```

### 2.2 모델 로딩 경로

모델 로딩 시 NPU 버퍼가 특별하게 처리됩니다:

```
llama_model_load() → ggml 백엔드 시스템
├── 백엔드 선택: ggml-hexagon이 GPU 타입으로 등록됨
│   (n_gpu_layers > 0이면 레이어를 HTP에 오프로드)
│
├── 버퍼 할당: lm_ggml_backend_hexagon_buffer_type_alloc_buffer()
│   └── rpcmem_alloc2()로 CPU-DSP 공유 메모리 할당
│       ├── RPCMEM_HEAP_ID_SYSTEM 힙 사용
│       └── rpcmem_to_fd()로 파일 디스크립터 획득
│
├── 텐서 초기화: lm_ggml_backend_hexagon_buffer_init_tensor()
│   └── fastrpc_mmap()으로 DSP 도메인에 매핑
│
└── 데이터 설정: lm_ggml_backend_hexagon_buffer_set_tensor()
    ├── Q4_0 → repack_q4_0_q4x4x2()  # 4행×2블록 패킹
    ├── Q8_0 → repack_q8_0_q8x4x2()  # 4행×2블록 패킹
    ├── MXFP4 → repack_mxfp4_mxfp4x4x2()
    └── 기타 → memcpy() 직접 복사
```

**리패킹의 의미**: HVX 벡터 명령어로 효율적인 SIMD 처리를 위해 양자화된 가중치를 4행씩 인터리빙합니다. 예를 들어 Q4_0의 경우 8개 블록(4+4)을 하나의 256바이트 슈퍼블록으로 재구성하여 양자값(quants)과 스케일(scales)을 분리 저장합니다.

### 2.3 추론 파이프라인

```
사용자 요청 (JavaScript)
  │
  ▼
JSI 바인딩 → rn-slot-manager → rn-slot → llama_decode()
  │
  ▼
ggml 컴퓨테이션 그래프 생성
  │
  ▼
lm_ggml_backend_hexagon_graph_compute()
  ├── lm_ggml_backend_hexagon_graph_optimize()  # 그래프 최적화 (노드 재정렬, 퓨징)
  │   ├── 연산 퓨징: ADD+MUL+RMS_NORM 등을 하나로 묶음
  │   └── 메모리 지역성 기반 재정렬
  │
  └── 각 노드(텐서 연산)에 대해:
      ├── supports_op() 체크 → Hexagon에서 처리 가능한지 판단
      │
      ├── [가능] lm_ggml_hexagon_dispatch_op<init_func>()
      │   ├── htp_general_req 구조체 구성 (op, tensors, flags)
      │   ├── dspqueue_buffer 초기화 (fd, offset, size, cache flags)
      │   └── sess->enqueue() → dspqueue_write()
      │       └── DSP 측에서 비동기 실행
      │           ├── 메시지 파싱 → op 디스패치
      │           ├── HVX/HMX 벡터 커널 실행
      │           └── htp_general_rsp 응답 전송
      │
      └── [불가능] CPU 백엔드 폴백
          └── ggml-cpu에서 ARM NEON으로 처리

lm_ggml_backend_hexagon_synchronize()
  └── sess->flush() → 모든 미완료 응답 대기
      └── dspqueue_read() 반복 호출
```

---

## 3. 네이티브 코드 분석

### 3.1 호스트 측 코드 (ARM CPU에서 실행)

#### `ggml-hexagon.cpp` (3,234줄) - 핵심 백엔드

**주요 구조체:**

```cpp
// DSP 세션 관리
struct lm_ggml_hexagon_session {
    std::string      name;           // "HTP0", "HTP1" 등
    remote_handle64  handle;         // FastRPC 핸들
    dspqueue_t       queue;          // 요청/응답 큐
    uint32_t         session_id;     // 세션 ID
    uint32_t         domain_id;      // DSP 도메인 (기본 3 = CDSP)
    uint64_t         queue_id;       // 큐 ID
    std::atomic<int> op_pending;     // 미완료 연산 카운터

    lm_ggml_backend_buffer_type buffer_type;        // 일반 버퍼 타입
    lm_ggml_backend_buffer_type repack_buffer_type; // 리패킹 버퍼 타입 (가중치용)
};

// 공유 메모리 버퍼 컨텍스트
struct lm_ggml_backend_hexagon_buffer_context {
    uint8_t * base;    // rpcmem 기본 주소
    size_t    size;    // 버퍼 크기
    int       fd;      // 파일 디스크립터
    bool      mapped;  // DSP에 매핑 여부
    bool      repack;  // 리패킹 버퍼 여부
};
```

**지원 연산 목록 (supports_op):**

| GGML 연산 | HTP 연산 | 지원 타입 | 비고 |
|-----------|---------|----------|------|
| `MUL_MAT` | `HTP_OP_MUL_MAT` | Q4_0, Q8_0, MXFP4, F16 (src0) + F32/F16 (src1) | 가중치 리패킹 필수, ne[0]%32==0 |
| `MUL_MAT_ID` | `HTP_OP_MUL_MAT_ID` | Q4_0, Q8_0, MXFP4 (src0) | MoE 모델용 |
| `ADD` | `HTP_OP_ADD` | F32 | 브로드캐스트 지원 |
| `MUL` | `HTP_OP_MUL` | F32 | 브로드캐스트 지원 |
| `SUB` | `HTP_OP_SUB` | F32 | |
| `DIV` | `HTP_OP_DIV` | F32 | |
| `RMS_NORM` | `HTP_OP_RMS_NORM` | F32 | |
| `SCALE` | `HTP_OP_SCALE` | F32 | |
| `SOFT_MAX` | `HTP_OP_SOFTMAX` | F32 (마스크: F32/F16) | |
| `ROPE` | `HTP_OP_ROPE` | F32 | MROPE/VISION 미지원 |
| `FLASH_ATTN_EXT` | `HTP_OP_FLASH_ATTN_EXT` | F16/F32 (src0), F16 (K,V) | 실험적 (opt_experimental) |
| `SET_ROWS` | `HTP_OP_SET_ROWS` | F32→F16 | |
| `GET_ROWS` | `HTP_OP_GET_ROWS` | F32→F32 | |
| `CPY` | `HTP_OP_CPY` | F32↔F16 | |
| `ARGSORT` | `HTP_OP_ARGSORT` | F32→I32 | ne[0] ≤ 16K |
| `UNARY(SILU)` | `HTP_OP_UNARY_SILU` | F32 | |
| `UNARY(GELU)` | `HTP_OP_UNARY_GELU` | F32 | |
| `GLU(SWIGLU)` | `HTP_OP_GLU_SWIGLU` | F32 | |
| `GLU(SWIGLU_OAI)` | `HTP_OP_GLU_SWIGLU_OAI` | F32 | |
| `GLU(GEGLU)` | `HTP_OP_GLU_GEGLU` | F32 | |
| `SQR` | `HTP_OP_SQR` | F32 | |
| `SQRT` | `HTP_OP_SQRT` | F32 | |
| `SUM_ROWS` | `HTP_OP_SUM_ROWS` | F32 | |
| `ADD_ID` | `HTP_OP_ADD_ID` | F32 | MoE용 |
| `NONE/RESHAPE/VIEW/PERMUTE/TRANSPOSE` | (패스스루) | 모든 타입 | 데이터 이동 없음 |

#### `htp-drv.cpp` - FastRPC 드라이버

`libcdsprpc.so`에서 다음 함수들을 동적 로드합니다:

```cpp
// 메모리 관리
rpcmem_alloc2()     // ION 공유 메모리 할당
rpcmem_free()       // 메모리 해제
rpcmem_to_fd()      // 파일 디스크립터 변환

// DSP 큐 통신
dspqueue_create()   // 요청/응답 큐 생성
dspqueue_write()    // 요청 전송
dspqueue_read()     // 응답 수신
dspqueue_export()   // 큐 ID 익스포트
dspqueue_close()    // 큐 종료

// FastRPC 원격 호출
remote_handle64_open()     // DSP 프로세스 열기
remote_handle64_close()    // DSP 프로세스 닫기
remote_session_control()   // 세션 제어 (다중 세션, unsigned PD)
fastrpc_mmap() / fastrpc_munmap()  // CPU-DSP 메모리 매핑
```

### 3.2 DSP 측 코드 (Hexagon 프로세서에서 실행)

#### `htp/main.c` - DSP 진입점

DSP 프로세서에서 실행되는 코드로, Hexagon SDK 툴체인(`clang`의 `__hexagon__` 타겟)으로 컴파일됩니다.

```c
// 1. 세션 오픈 시 전원 및 하드웨어 초기화
AEEResult htp_iface_open(const char * uri, remote_handle64 * handle) {
    // HAP_power_set: DCVS 성능 모드, 최대 코어/버스 주파수
    // HAP_power_set(HVX): HVX 유닛 전원 ON
    // HAP_power_set(HMX): HMX 유닛 전원 ON
}

// 2. 서비스 시작 - 큐 임포트 및 리스닝
AEEResult htp_iface_start(...) {
    // dspqueue_import() → 호스트의 큐를 DSP에서 사용
    // VTCM 할당 (벡터 TCM 메모리)
    // worker_pool_init() → 멀티스레드 실행 준비
}

// 3. 패킷 처리 콜백 - 각 요청을 연산별로 디스패치
void process_packet(...) {
    switch (req->op) {
        case HTP_OP_MUL_MAT:     op_matmul(octx);      break;
        case HTP_OP_SOFTMAX:     op_softmax(octx);      break;
        case HTP_OP_ROPE:        op_rope(octx);         break;
        case HTP_OP_FLASH_ATTN:  op_flash_attn_ext(octx); break;
        // ... 기타 연산들
    }
}
```

#### `htp/matmul-ops.c` - 행렬 곱셈 커널 (가장 핵심)

HVX (Hexagon Vector eXtensions) 인트린식을 사용한 고성능 행렬 곱셈:

```c
struct htp_matmul_context {
    // 타입별 dot product 함수 포인터
    void (*vec_dot_1x1)(...);  // 1행 × 1열
    void (*vec_dot_2x1)(...);  // 2행 × 1열
    void (*vec_dot_2x2)(...);  // 2행 × 2열 (최대 활용)
};

// Q4 양자화 행렬 곱셈 - HVX 벡터 연산
// Q6_Wqf32_vmpy_VhfVhf: HVX FP16 곱셈 → QF32 누적
// Q6_Vqf32_vadd: QF32 덧셈
// VTCM을 스크래치패드로 활용
```

#### `htp/flash-attn-ops.c` - Flash Attention 커널

```c
// HVX F16 dot product 기반 attention 구현
static inline void hvx_dot_f16_f16_aa(float * r, const void * x, const void * y, unsigned int n, float s) {
    // Q6_Wqf32_vmpy_VhfVhf: FP16 × FP16 → QF32
    // HVX 128바이트 벡터로 64개 FP16 동시 처리
}
```

#### DSP 컨텍스트 (`htp-ctx.h`)

```c
struct htp_context {
    dspqueue_t            queue;                    // DSP 측 큐
    dma_queue *           dma[HTP_MAX_NTHREADS];    // DMA 큐 (스레드별)
    worker_pool_context_t worker_pool;               // 워커 스레드 풀
    uint32_t              n_threads;                 // 스레드 수
    uint8_t *             vtcm_base;                 // VTCM 베이스 주소
    size_t                vtcm_size;                 // VTCM 크기
};
```

### 3.3 메시지 프로토콜 (`htp-msg.h`)

호스트와 DSP 간 통신은 고정 크기 메시지로 이루어집니다:

```c
// 요청 (호스트 → DSP)
struct htp_general_req {
    uint32_t op;                              // HTP 연산 코드
    int32_t  op_params[16];                   // 연산 매개변수 (epsilon 등)
    uint32_t flags;                           // 요청 플래그
    struct htp_tensor src0, src1, src2, src3, src4;  // 입력 텐서
    struct htp_tensor dst;                    // 출력 텐서
};

// 응답 (DSP → 호스트)
struct htp_general_rsp {
    uint32_t op;           // 연산 코드
    uint32_t status;       // 상태 (OK, NO_SUPPORT, INVAL_PARAMS, VTCM_TOO_SMALL, INTERNAL_ERR)
    uint32_t prof_usecs;   // 실행 시간 (마이크로초)
    uint32_t prof_cycles;  // CPU 사이클 수
    uint32_t prof_pkts;    // 명령어 패킷 수
};

// 텐서 디스크립터
struct htp_tensor {
    uint32_t data;             // 버퍼 오프셋
    uint32_t type;             // 데이터 타입 (F32, F16, Q4_0, Q8_0, MXFP4, I32, I64)
    uint32_t ne[4];            // 차원별 요소 수
    uint32_t nb[4];            // 차원별 바이트 스트라이드
};
```

### 3.4 CMakeLists.txt 구조

**호스트 빌드** (`cpp/ggml-hexagon/CMakeLists.txt`):

```cmake
# Hexagon SDK 경로 검증
# htp_iface IDL 빌드 (FastRPC 스텁 생성)
build_idl(htp/htp_iface.idl htp_iface)

# 호스트 라이브러리 (ggml-hexagon)
ggml_add_backend_library(ggml-hexagon
    ggml-hexagon.cpp   # 백엔드 구현
    htp-drv.cpp        # FastRPC 드라이버
)

# HTP skel 라이브러리 빌드 (v68~v81)
build_htp_skel(v68)  # Snapdragon 8 Gen 1
build_htp_skel(v69)
build_htp_skel(v73)  # Snapdragon 8 Gen 2
build_htp_skel(v75)  # Snapdragon 8 Gen 3
build_htp_skel(v79)
build_htp_skel(v81)
```

**DSP 빌드** (`cpp/ggml-hexagon/htp/CMakeLists.txt`):

```cmake
# Hexagon 크로스 컴파일 툴체인 사용
# cmake-toolchain.cmake → LLVM Hexagon 컴파일러

add_library(ggml-htp-${DSP_VERSION} SHARED
    main.c              # 진입점
    htp_iface_skel.c    # IDL 스켈레톤
    worker-pool.c       # 스레드 풀
    hex-dma.c           # DMA 관리
    matmul-ops.c        # 행렬 곱셈
    binary-ops.c        # 이항 연산
    unary-ops.c         # 단항 연산
    sum-rows-ops.c      # 합산
    softmax-ops.c       # Softmax
    act-ops.c           # 활성화 함수
    rope-ops.c          # RoPE
    flash-attn-ops.c    # Flash Attention
    set-rows-ops.c      # 행 설정
    get-rows-ops.c      # 행 추출
    cpy-ops.c           # 복사
    argsort-ops.c       # 정렬
)
```

**Android rnllama 빌드** (`android/src/main/rnllama/CMakeLists.txt`):

```cmake
# Hexagon 활성화 조건: 타겟 이름에 "hexagon" 포함
if (${target_name} MATCHES ".*_hexagon.*")
    set(ENABLE_HEXAGON ON)
endif()

# Hexagon SDK 검증 후 소스 추가
if (HEXAGON_SDK_AVAILABLE)
    target_sources(${target_name} PRIVATE
        ggml-hexagon/ggml-hexagon.cpp
        ggml-hexagon/htp-drv.cpp
    )
    target_link_libraries(${target_name} PRIVATE ${CDSPRPC_LIB})
    target_compile_options(${target_name} PRIVATE -DLM_GGML_USE_HEXAGON)
endif()

# ARM64 빌드 시 Hexagon+OpenCL 통합 바이너리 생성
build_rnllama_library("rnllama_v8_2_dotprod_i8mm_hexagon_opencl" "arm" "-march=armv8.2-a+dotprod+i8mm")
```

---

## 4. QNN/NNAPI 통합 방식

### 4.1 핵심 결론: QNN SDK를 사용하지 않음

**cui-llama.rn의 Hexagon NPU 백엔드는 Qualcomm의 QNN (AI Engine Direct) SDK를 사용하지 않습니다.** 대신 더 낮은 수준의 FastRPC + dspqueue 프레임워크를 직접 사용합니다.

| 항목 | QNN SDK 방식 | cui-llama.rn 방식 |
|------|-------------|------------------|
| **추상화 수준** | 높음 (그래프 기반) | 낮음 (연산자 수준) |
| **모델 변환** | 필요 (QNN 모델 포맷) | 불필요 (GGUF 직접 사용) |
| **통신 방식** | QNN Runtime API | FastRPC + dspqueue |
| **메모리 공유** | QNN 버퍼 관리 | rpcmem (ION 버퍼) 직접 관리 |
| **컴파일러** | QNN HTP 컴파일러 | Hexagon SDK LLVM 직접 사용 |
| **연산 구현** | QNN 사전 최적화 커널 | HVX 인트린식 직접 구현 |
| **유연성** | 제한적 (정적 그래프) | 높음 (동적 연산 디스패치) |
| **SDK 의존성** | QNN SDK 필수 | Hexagon SDK만 필요 |

### 4.2 왜 QNN을 사용하지 않는가?

이 프로젝트 (및 원본 llama.cpp-qnn-builder)의 접근 방식은 다음 장점이 있습니다:

1. **동적 연산 디스패치**: QNN은 정적 고정 형태(fixed-shape) 그래프를 요구하지만, LLM 추론은 가변 시퀀스 길이를 가짐. FastRPC 방식은 연산별 동적 디스패치가 가능.

2. **모델 변환 불필요**: QNN 방식은 별도의 모델 변환/컴파일 단계가 필요하지만, 이 방식은 GGUF 파일을 직접 사용.

3. **양자화 유연성**: Q4_0, Q8_0, MXFP4 등 llama.cpp의 모든 양자화 포맷을 직접 처리 가능.

4. **NNAPI 미사용**: Android NNAPI(Neural Networks API)도 사용하지 않음. NNAPI는 범용적이지만 LLM에 최적화되지 않았기 때문.

### 4.3 FastRPC 통신 아키텍처

```
┌──────────────────────────────────┐     ┌──────────────────────────────────┐
│          ARM CPU (HLOS)          │     │       Hexagon DSP (CDSP)         │
│                                  │     │                                  │
│  ggml-hexagon.cpp               │     │  main.c (libggml-htp-v*.so)     │
│   │                              │     │   │                              │
│   ├─ rpcmem_alloc2() ───────────┤─ION─┤── 공유 메모리 접근               │
│   │   (ION 공유 메모리)          │     │                                  │
│   │                              │     │                                  │
│   ├─ dspqueue_write(req) ──────►├─────┤──► dspqueue 패킷 수신            │
│   │   htp_general_req            │     │    ├─ op 디스패치                │
│   │                              │     │    ├─ HVX 벡터 연산 실행        │
│   │                              │     │    └─ DMA 전송                  │
│   │                              │     │                                  │
│   ├─ dspqueue_read(rsp) ◄──────┤─────┤──◄ dspqueue 응답 전송            │
│   │   htp_general_rsp            │     │    htp_general_rsp               │
│   │                              │     │                                  │
│   └─ fastrpc_mmap() ────────────┤─────┤── 버퍼 매핑/언매핑              │
│                                  │     │                                  │
│  libcdsprpc.so (Android 벤더)    │     │  QuRT RTOS                      │
└──────────────────────────────────┘     └──────────────────────────────────┘
```

### 4.4 FastRPC IDL 인터페이스

```idl
// htp_iface.idl - 호스트-DSP 간 RPC 인터페이스 정의
interface htp_iface : remote_handle64 {
    AEEResult start(in uint32 sess_id, in uint64 dsp_queue_id, in uint32 n_hvx);
    AEEResult stop();
    AEEResult enable_etm();   // ETM 트레이싱 활성화
    AEEResult disable_etm();  // ETM 트레이싱 비활성화
};
```

이 IDL은 Hexagon SDK의 `build_idl()` 매크로로 컴파일되어:
- **호스트 측**: `htp_iface_stub.c` (ARM CPU에서 호출)
- **DSP 측**: `htp_iface_skel.c` (Hexagon DSP에서 처리)

---

## 5. 모델 포맷 및 양자화

### 5.1 지원 모델 포맷

| 포맷 | 지원 | 설명 |
|------|------|------|
| **GGUF** | O | 유일하게 지원하는 모델 포맷 |
| ONNX | X | 미지원 |
| QNN Model | X | 미지원 (QNN 미사용) |
| TFLite | X | 미지원 |

### 5.2 NPU에서 지원하는 양자화 타입

| 양자화 | HTP 지원 | 리패킹 | 설명 |
|--------|---------|--------|------|
| **Q4_0** | O (핵심) | Q4_0 → Q4x4x2 | 4비트 양자화, 가장 일반적 |
| **Q8_0** | O | Q8_0 → Q8x4x2 | 8비트 양자화 |
| **MXFP4** | O | MXFP4 → MXFP4x4x2 | Microsoft MX 4비트 포맷 |
| **F16** | O | 리패킹 없음 | MUL_MAT src0, Flash Attention K/V |
| **F32** | O | 리패킹 없음 | 대부분의 중간 연산 |
| Q4_1/Q5_0/Q5_1 | X | - | CPU 폴백 |
| Q2_K/Q3_K/Q4_K/Q5_K/Q6_K | X | - | K-양자화는 CPU 폴백 |

### 5.3 리패킹 포맷 상세

NPU 최적화를 위해 양자화된 데이터를 HVX 친화적인 포맷으로 재배치합니다:

**Q4x4x2 포맷** (Q4_0용):
```
원본 Q4_0: [블록0(quants+scale), 블록1(quants+scale), ...]
    ↓ 리패킹 (8개 블록 = 4행 × 2그룹)
Q4x4x2:  [quants(256B)][scales(16B)]
          ├─ quants: 8개 블록의 양자값을 인터리빙
          └─ scales: 8개 블록의 스케일 값을 연속 배치

QK_Q4_0x4x2 = 256 (256바이트 = 4×2×32 양자값)
```

이 리패킹은 HVX의 128바이트 벡터 레지스터에 맞춰 정렬되어 단일 벡터 로드로 여러 블록을 동시에 처리할 수 있게 합니다.

---

## 6. React Native 바인딩 제거 가능성

### 6.1 아키텍처 레이어 분석

```
제거 가능성 평가:

[1] React Native 레이어 (완전 분리 가능)
    ├── src/*.ts (TypeScript API)
    ├── NativeRNLlama.ts (TurboModule)
    └── RNLlamaModule.java, RNLlamaPackage.java

[2] JSI 브릿지 (완전 분리 가능)
    ├── cpp/jsi/*.cpp/h (JSI 바인딩)
    ├── android/src/main/RNLlamaJSI.cpp
    └── ios/RNLlama*.mm

[3] RN 래퍼 (부분 분리 가능 - 일부 수정 필요)
    ├── rn-llama.cpp/h        # llama_rn_context 래퍼
    ├── rn-completion.cpp/h   # 완성 로직
    ├── rn-slot.cpp/h         # 슬롯 관리
    ├── rn-slot-manager.cpp/h # 병렬 디코딩
    ├── rn-tts.cpp/h          # TTS
    └── rn-mtmd.hpp           # 멀티모달

[4] llama.cpp 코어 (완전 독립)
    ├── llama*.cpp/h
    ├── ggml*.c/h
    ├── models/*.cpp
    └── common/*.cpp

[5] NPU 백엔드 (완전 독립!)
    ├── ggml-hexagon.h
    ├── ggml-hexagon/ggml-hexagon.cpp
    ├── ggml-hexagon/htp-drv.cpp/h
    └── ggml-hexagon/htp/*.c/h
```

### 6.2 RN 의존성 없이 독립 동작 가능한 부분

**완전 독립적 (RN 의존성 0%):**

| 컴포넌트 | 파일 | RN 의존성 |
|----------|------|-----------|
| **ggml-hexagon 백엔드** | `cpp/ggml-hexagon/` 전체 | 없음 |
| **ggml 코어** | `cpp/ggml*.c/h` | 없음 |
| **llama.cpp 코어** | `cpp/llama*.cpp/h` | 없음 |
| **모델 아키텍처** | `cpp/models/*.cpp` | 없음 |
| **공통 유틸리티** | `cpp/common/*.cpp` | 없음 |
| **OpenCL 백엔드** | `cpp/ggml-opencl/` | 없음 |
| **CPU 백엔드** | `cpp/ggml-cpu/` | 없음 |

**RN 의존성 있는 부분:**

| 컴포넌트 | 의존성 | 대체 방안 |
|----------|--------|-----------|
| JSI 브릿지 (`cpp/jsi/`) | React Native JSI | C++ API 직접 호출 |
| RNLlama.java | ReactApplicationContext | Android Context로 대체 |
| rn-llama.cpp | RN 콜백, JSON 직렬화 | 직접 C++ API 사용 |

### 6.3 RN 없이 네이티브만으로 사용하는 방법

1. **방법 A: llama.cpp 직접 사용**
   - `cpp/` 디렉토리의 llama.cpp + ggml + ggml-hexagon 코드를 직접 컴파일
   - `llama_model_load()`, `llama_new_context()`, `llama_decode()` 등 C API 직접 호출
   - RN 래퍼(`rn-*.cpp`) 불필요

2. **방법 B: Android NDK 네이티브 앱**
   - `rnllama/CMakeLists.txt`의 소스 파일 목록을 그대로 사용
   - JSI 관련 파일과 React Native 의존성만 제거
   - `RNLlama.java`의 HTP 라이브러리 추출 로직을 Java/Kotlin으로 이식
   - `ADSP_LIBRARY_PATH` 환경변수 설정 코드 필요

3. **핵심 분리 대상 파일:**
   ```
   # 필수 네이티브 코드 (RN 무관)
   cpp/ggml*.c/h
   cpp/ggml-hexagon/           # NPU 백엔드 전체
   cpp/ggml-cpu/               # CPU 백엔드
   cpp/ggml-opencl/            # GPU 백엔드 (선택)
   cpp/llama*.cpp/h            # llama.cpp 코어
   cpp/models/*.cpp            # 모델 아키텍처
   cpp/common/*.cpp            # 유틸리티
   cpp/unicode*.cpp/h
   cpp/anyascii.c/h
   cpp/tools/mtmd/             # 멀티모달 (선택)

   # HTP skel 라이브러리 (사전 빌드 .so)
   bin/arm64-v8a/libggml-htp-v*.so

   # Hexagon SDK 링크 라이브러리
   ${HEXAGON_SDK_ROOT}/ipc/fastrpc/remote/ship/android_aarch64/libcdsprpc.so
   ```

### 6.4 HTP 라이브러리 배포 주의사항

RN 없이 사용할 때도 HTP skel 라이브러리 배포가 필요합니다:

```
1. libggml-htp-v69.so ~ libggml-htp-v81.so를 앱에 포함
2. 런타임에 앱의 접근 가능한 디렉토리로 추출
3. ADSP_LIBRARY_PATH 환경변수 설정
4. libcdsprpc.so는 Android 벤더 라이브러리로 시스템에 존재
```

---

## 7. 핵심 라이브러리 의존성

### 7.1 llama.cpp 버전

- **소스 위치**: `third_party/llama.cpp` (git 서브모듈)
- **동기화 방식**: `scripts/bootstrap.sh`로 복사 + `LM_`/`lm_` 접두사 적용
- **패치 적용**: `scripts/patches/` 디렉토리에 커스텀 패치 포함
  - `ggml-hexagon.cpp.patch` (Hexagon 관련 패치)
  - `ggml-quants.c.patch`, `ggml.c.patch` 등

### 7.2 Hexagon SDK 의존성

| 항목 | 값 |
|------|-----|
| **SDK 버전** | 6.4.0.2 |
| **Tools 버전** | 19.0.04 (toolv19) |
| **툴체인** | Hexagon LLVM Clang |
| **빌드 환경** | Linux 또는 Docker (macOS는 Docker 필수) |

**필요한 SDK 컴포넌트:**
```
${HEXAGON_SDK_ROOT}/
├── incs/                    # 헤더: AEEStdErr.h, remote.h, dspqueue.h 등
├── incs/stddef/             # 표준 정의
├── utils/examples/          # domain.h
├── ipc/fastrpc/
│   ├── remote/ship/android_aarch64/
│   │   └── libcdsprpc.so   # FastRPC 라이브러리 (Android 링크용)
│   └── rpcmem/inc/          # rpcmem.h
├── build/cmake/
│   └── hexagon_fun.cmake   # CMake 헬퍼 (build_idl 등)
└── tools/                   # Hexagon 컴파일러/링커
```

### 7.3 Android NDK 의존성

| 항목 | 값 |
|------|-----|
| **NDK 버전** | r27.3 (검증됨) |
| **최소 API** | 24 |
| **대상 ABI** | arm64-v8a (필수), x86_64 (선택) |
| **STL** | c++_shared |
| **C++ 표준** | C++17 |

### 7.4 런타임 의존성 (Android 디바이스)

```
시스템 라이브러리:
├── libcdsprpc.so      # Qualcomm FastRPC (벤더 라이브러리, /vendor/lib64/)
├── liblog.so          # Android 로깅
├── libc++_shared.so   # C++ 런타임
└── libdl.so           # 동적 로딩

앱 번들 라이브러리:
├── librnllama_v8_2_dotprod_i8mm_hexagon_opencl.so  # Hexagon+OpenCL 네이티브
├── librnllama_jni_v8_2_dotprod_i8mm_hexagon_opencl.so  # JNI 래퍼
└── assets/ggml-hexagon/
    ├── libggml-htp-v69.so   # DSP skel (SM8450)
    ├── libggml-htp-v73.so   # DSP skel (SM8550)
    ├── libggml-htp-v75.so   # DSP skel (SM8650)
    ├── libggml-htp-v79.so   # DSP skel
    └── libggml-htp-v81.so   # DSP skel (최신)
```

### 7.5 지원 하드웨어

| SoC | Hexagon 버전 | 디바이스 예시 |
|-----|-------------|-------------|
| SM8450 | v69 | Galaxy S22, Xiaomi 12 (Snapdragon 8 Gen 1) |
| SM8550 | v73 | Galaxy S23, Xiaomi 13 (Snapdragon 8 Gen 2) |
| SM8635 | v73 | Snapdragon 8s Gen 3 |
| SM8650 | v75 | Galaxy S24, Xiaomi 14 (Snapdragon 8 Gen 3) |
| SM8750 | v79+ | Galaxy S25 (Snapdragon 8 Elite) |
| SM8845/SM8850 | v81 | 차세대 플래그십 |

### 7.6 환경변수 설정

| 환경변수 | 기본값 | 설명 |
|---------|--------|------|
| `ADSP_LIBRARY_PATH` | (필수) | HTP skel 라이브러리 경로 |
| `LM_GGML_HEXAGON_NDEV` | 1 (16 on RN) | 최대 HTP 세션 수 |
| `LM_GGML_HEXAGON_VERBOSE` | 0 | 디버그 로그 수준 (0~3) |
| `LM_GGML_HEXAGON_HOSTBUF` | 1 | 호스트 버퍼 모드 |
| `LM_GGML_HEXAGON_EXPERIMENTAL` | 0 | 실험적 기능 (Flash Attention) |
| `LM_GGML_HEXAGON_ARCH` | (자동) | HTP 아키텍처 강제 지정 (예: v73) |
| `LM_GGML_HEXAGON_NHVX` | 0 (전부) | HVX 유닛 수 |
| `LM_GGML_HEXAGON_OPMASK` | 7 | 연산 단계 마스크 (QUEUE\|QUANTIZE\|COMPUTE) |
| `LM_GGML_HEXAGON_OPSYNC` | 0 | 동기식 연산 모드 |
| `LM_GGML_HEXAGON_PROFILE` | 0 | 프로파일링 활성화 |
| `LM_GGML_HEXAGON_ETM` | 0 | ETM 트레이싱 활성화 |

---

## 부록: 핵심 파일 요약

| 파일 경로 | 줄 수 | 역할 |
|-----------|-------|------|
| `cpp/ggml-hexagon/ggml-hexagon.cpp` | 3,234 | 호스트 측 백엔드 (세션, 버퍼, 연산 디스패치) |
| `cpp/ggml-hexagon/htp-drv.cpp` | ~400 | FastRPC 드라이버 추상화 |
| `cpp/ggml-hexagon/htp/main.c` | ~500 | DSP 진입점, 전원/HVX/HMX 초기화 |
| `cpp/ggml-hexagon/htp/matmul-ops.c` | ~2,000+ | HVX 행렬 곱셈 커널 |
| `cpp/ggml-hexagon/htp/flash-attn-ops.c` | ~1,500+ | Flash Attention 커널 |
| `cpp/ggml-hexagon/htp/htp-msg.h` | 155 | 호스트-DSP 메시지 프로토콜 |
| `cpp/ggml-hexagon/htp/htp-ops.h` | 66 | DSP 연산 인터페이스 |
| `cpp/ggml-hexagon/htp/worker-pool.h` | 58 | DSP 스레드 풀 API |
| `cpp/ggml-hexagon/CMakeLists.txt` | 118 | 호스트+skel 빌드 설정 |
| `cpp/ggml-hexagon.h` | 20 | 공개 API 헤더 |
| `android/src/main/java/com/rnllama/RNLlama.java` | ~400 | 네이티브 로더 + HTP 추출 |
| `android/src/main/rnllama/CMakeLists.txt` | 364 | Android 네이티브 빌드 |
| `scripts/build-hexagon-htp.sh` | 189 | HTP skel 빌드 스크립트 |
| **전체 Hexagon 코드** | **~18,000** | **호스트 + DSP 합계** |
