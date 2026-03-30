# ggml-hexagon 호스트 측 소스코드 심층 분석 보고서

> 분석 대상: `cui-llama.rn/cpp/ggml-hexagon/` 디렉토리
> 분석 일자: 2026-03-25
> 목적: NPU 백엔드 호스트 측 구현 완전 이해, 샘플 앱 구현 기초 자료

---

## 목차

1. [아키텍처 개요](#1-아키텍처-개요)
2. [빌드 시스템 (CMakeLists.txt)](#2-빌드-시스템-cmakeliststxt)
3. [드라이버 계층 (htp-drv)](#3-드라이버-계층-htp-drv)
4. [유틸리티 계층 (htp-utils)](#4-유틸리티-계층-htp-utils)
5. [메시지 프로토콜 (htp-msg.h)](#5-메시지-프로토콜-htp-msgh)
6. [연산 디스크립터 (op-desc.h)](#6-연산-디스크립터-op-desch)
7. [핵심 백엔드 구현 (ggml-hexagon.cpp)](#7-핵심-백엔드-구현-ggml-hexagoncpp)
   - 7.1 [전역 옵션 및 환경변수](#71-전역-옵션-및-환경변수)
   - 7.2 [세션 구조체 및 생명주기](#72-세션-구조체-및-생명주기)
   - 7.3 [버퍼 관리](#73-버퍼-관리)
   - 7.4 [양자화 리패킹 시스템](#74-양자화-리패킹-시스템)
   - 7.5 [연산 지원 판단 (supports_op)](#75-연산-지원-판단-supports_op)
   - 7.6 [그래프 실행 (graph_compute)](#76-그래프-실행-graph_compute)
   - 7.7 [그래프 최적화 (graph_optimize)](#77-그래프-최적화-graph_optimize)
   - 7.8 [디바이스 및 레지스트리](#78-디바이스-및-레지스트리)
8. [공개 API 인터페이스](#8-공개-api-인터페이스)
9. [데이터 흐름 요약](#9-데이터-흐름-요약)

---

## 1. 아키텍처 개요

ggml-hexagon 백엔드는 Qualcomm Hexagon DSP (cDSP/HTP)에서 LLM 추론 연산을 가속하는 ggml 백엔드이다. 호스트 측(HLOS: Android/Windows)에서 DSP 측(skel 라이브러리)으로 **dspqueue** 기반 비동기 메시지 패싱 방식으로 통신한다.

```
┌──────────────────────────────────────┐
│ 호스트 (HLOS: Android/Windows)       │
│                                      │
│  lm_ggml_backend_hexagon_reg()       │
│    └─ lm_ggml_hexagon_init()         │
│        └─ lm_ggml_hexagon_registry   │
│            └─ lm_ggml_hexagon_session│
│                ├─ dspqueue (write/read)
│                ├─ buffer_type         │
│                └─ repack_buffer_type  │
│                                      │
│  htpdrv_init() ← libcdsprpc.so 로드  │
│    ├─ rpcmem_alloc/free              │
│    ├─ fastrpc_mmap/munmap            │
│    ├─ dspqueue_create/write/read     │
│    └─ remote_handle64_open/close     │
└──────────┬───────────────────────────┘
           │ dspqueue (공유 메모리 큐)
           │ FastRPC (원격 프로시저 호출)
┌──────────▼───────────────────────────┐
│ DSP (Hexagon HTP)                    │
│  libggml-htp-v{68..81}.so           │
│    └─ HVX/HMX 기반 연산 커널        │
└──────────────────────────────────────┘
```

**핵심 통신 메커니즘**: dspqueue를 통한 비동기 요청/응답 패턴
- 호스트 → DSP: `dspqueue_write()` (htp_general_req 메시지 + dspqueue_buffer 참조)
- DSP → 호스트: `dspqueue_read()` (htp_general_rsp 응답)

---

## 2. 빌드 시스템 (CMakeLists.txt)

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/CMakeLists.txt` (118줄)

### 2.1 필수 요구사항

```cmake
# 줄 1-2: SDK 경로 설정
file(TO_CMAKE_PATH "${HEXAGON_SDK_ROOT}"   HEXAGON_SDK_ROOT)
file(TO_CMAKE_PATH "${HEXAGON_TOOLS_ROOT}" HEXAGON_TOOLS_ROOT)
```

`HEXAGON_SDK_ROOT`와 `HEXAGON_TOOLS_ROOT` 환경변수가 필수. Tools 경로가 없으면 `hexagon_sdk.json`에서 자동 탐색한다 (줄 9-17).

### 2.2 빌드 옵션

```cmake
# 줄 25-27
option(GGML_HEXAGON_HTP_DEBUG "ggml-hexagon: enable HTP debug output" OFF)
set(GGML_HEXAGON_HTP_CERT  "$ENV{HEXAGON_HTP_CERT}" CACHE PATH "...")
set(GGML_HEXAGON_FP32_QUANTIZE_GROUP_SIZE 128 CACHE STRING "ggml-hexagon: quantize group size (32, 64, or 128)")
```

### 2.3 호스트 라이브러리 구성

```cmake
# 줄 50-56: 호스트 측 백엔드 라이브러리
set(TARGET_NAME ggml-hexagon)
ggml_add_backend_library(${TARGET_NAME}
    ggml-hexagon.cpp
    htp-drv.cpp
    htp-drv.h
    libdl.h
    ../../include/ggml-hexagon.h)
```

호스트 측은 `ggml-hexagon.cpp`와 `htp-drv.cpp` 2개의 소스 파일로 구성된다.

### 2.4 DSP Skel 라이브러리 빌드

```cmake
# 줄 81-86: 6개 아키텍처 버전별 DSP skel 빌드
build_htp_skel(v68)
build_htp_skel(v69)
build_htp_skel(v73)
build_htp_skel(v75)
build_htp_skel(v79)
build_htp_skel(v81)
```

각 `build_htp_skel()` 함수는 `ExternalProject_Add`로 DSP 측 `libggml-htp-v{XX}.so`를 크로스 컴파일한다. 런타임에 디바이스 아키텍처에 맞는 skel이 로드된다.

### 2.5 Windows 서명 (선택)

줄 91-117: Windows에서 `GGML_HEXAGON_HTP_CERT` 설정 시 `inf2cat.exe` + `signtool.exe`로 skel 라이브러리 카탈로그 파일(.cat)을 서명한다.

---

## 3. 드라이버 계층 (htp-drv)

### 3.1 헤더: htp-drv.h (122줄)

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/htp-drv.h`

플랫폼 추상화 매크로와 드라이버 API 선언을 제공한다.

```c
// 줄 16-24: HTPDRV_API 매크로 (DLL 익스포트/가시성 제어)
#if defined(_WIN32) && !defined(__MINGW32__)
#    ifdef LM_GGML_BACKEND_BUILD
#        define HTPDRV_API __declspec(dllexport) extern
#    else
#        define HTPDRV_API __declspec(dllimport) extern
#    endif
#else
#    define HTPDRV_API __attribute__ ((visibility ("default"))) extern
#endif
```

```c
// 줄 86-89: dspqueue 타임아웃 설정
#ifdef _WIN32
#     define DSPQUEUE_TIMEOUT DSPQUEUE_TIMEOUT_NONE
#else
#     define DSPQUEUE_TIMEOUT 1000000  // 1초 (마이크로초 단위)
#endif
```

**공개 API 3개**:
- `htpdrv_init()` - 드라이버 초기화 (줄 96)
- `get_domain(int domain_id)` - 도메인 구조체 반환 (줄 106)
- `get_hex_arch_ver(int domain, int *arch)` - Hexagon 아키텍처 버전 조회 (줄 117)

### 3.2 구현: htp-drv.cpp (418줄)

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/htp-drv.cpp`

#### 3.2.1 동적 심볼 로딩 패턴

모든 Qualcomm 드라이버 API를 **함수 포인터**로 관리한다. 이는 빌드 타임에 라이브러리 링크 없이 런타임에 `libcdsprpc.so` (Linux/Android) 또는 `libcdsprpc.dll` (Windows)를 동적 로드하기 위함이다.

```cpp
// 줄 32-36: 함수 포인터 타입 정의
typedef void * (*rpcmem_alloc_pfn_t)(int heapid, uint32_t flags, int size);
typedef void * (*rpcmem_alloc2_pfn_t)(int heapid, uint32_t flags, size_t size);
typedef void   (*rpcmem_free_pfn_t)(void * po);
typedef int    (*rpcmem_to_fd_pfn_t)(void * po);

// 줄 74-93: 전역 함수 포인터 (17개)
rpcmem_alloc_pfn_t  rpcmem_alloc_pfn  = nullptr;
rpcmem_alloc2_pfn_t rpcmem_alloc2_pfn = nullptr;
rpcmem_free_pfn_t   rpcmem_free_pfn   = nullptr;
rpcmem_to_fd_pfn_t  rpcmem_to_fd_pfn  = nullptr;
fastrpc_mmap_pfn_t   fastrpc_mmap_pfn   = nullptr;
fastrpc_munmap_pfn_t fastrpc_munmap_pfn = nullptr;
dspqueue_create_pfn_t dspqueue_create_pfn = nullptr;
dspqueue_close_pfn_t  dspqueue_close_pfn  = nullptr;
dspqueue_export_pfn_t dspqueue_export_pfn = nullptr;
dspqueue_write_pfn_t  dspqueue_write_pfn  = nullptr;
dspqueue_read_pfn_t   dspqueue_read_pfn   = nullptr;
remote_handle64_open_pfn_t    remote_handle64_open_pfn    = nullptr;
remote_handle64_invoke_pfn_t  remote_handle64_invoke_pfn  = nullptr;
remote_handle64_close_pfn_t   remote_handle64_close_pfn   = nullptr;
remote_handle_control_pfn_t   remote_handle_control_pfn   = nullptr;
remote_handle64_control_pfn_t remote_handle64_control_pfn = nullptr;
remote_session_control_pfn_t  remote_session_control_pfn  = nullptr;
```

#### 3.2.2 htpdrv_init() (줄 308-360)

드라이버 초기화의 핵심 함수. `libcdsprpc.so`를 동적으로 로드하고 17개 심볼을 바인딩한다.

```cpp
int htpdrv_init() {
    static dl_handle_ptr lib_cdsp_rpc_handle = nullptr;
    static bool initialized = false;
#ifdef _WIN32
    std::string drv_path = get_driver_path() + "\\" + "libcdsprpc.dll";
#else
    std::string drv_path = "libcdsprpc.so";
#endif
    // ... (줄 316-319: 이미 초기화된 경우 즉시 반환)

    // 줄 322-327: 동적 라이브러리 로드
    fs::path path{ drv_path.c_str() };
    dl_handle_ptr handle { dl_load_library(path) };

    // 줄 338-354: dlsym 매크로로 17개 심볼 바인딩
    dlsym(handle.get(), rpcmem_alloc_pfn_t, rpcmem_alloc_pfn, rpcmem_alloc, false);
    dlsym(handle.get(), rpcmem_alloc2_pfn_t, rpcmem_alloc2_pfn, rpcmem_alloc2, true);  // true = optional
    // ... (나머지 15개)
}
```

`rpcmem_alloc2`만 `true` (선택적)로 처리된다 - 이전 SDK에서는 없을 수 있음.

#### 3.2.3 get_hex_arch_ver() (줄 375-418)

Hexagon 프로세서 아키텍처 버전을 FastRPC를 통해 조회한다.

```cpp
int get_hex_arch_ver(int domain, int * arch) {
    struct remote_dsp_capability arch_ver;
    arch_ver.domain       = (uint32_t) domain;
    arch_ver.attribute_ID = ARCH_VER;
    arch_ver.capability   = (uint32_t) 0;

    int err = remote_handle_control(DSPRPC_GET_DSP_INFO, &arch_ver, sizeof(arch_ver));
    // ... 줄 397-416: capability의 하위 바이트로 아키텍처 결정
    switch (arch_ver.capability & 0xff) {
        case 0x68: *arch = 68; return 0;  // v68
        case 0x69: *arch = 69; return 0;  // v69
        case 0x73: *arch = 73; return 0;  // v73
        case 0x75: *arch = 75; return 0;  // v75
        case 0x79: *arch = 79; return 0;  // v79
        case 0x81: *arch = 81; return 0;  // v81
    }
}
```

지원 아키텍처: **v68, v69, v73, v75, v79, v81**

#### 3.2.4 래퍼 함수들 (줄 99-193)

`rpcmem_alloc()`, `rpcmem_free()`, `rpcmem_to_fd()`, `fastrpc_mmap()`, `fastrpc_munmap()`, `dspqueue_create()` 등 17개 함수가 각각 함수 포인터를 통해 호출되는 단순 래퍼로 구현되어 있다. `rpcmem_alloc2()` (줄 103-110)만 fallback 로직이 있다:

```cpp
void * rpcmem_alloc2(int heapid, uint32_t flags, size_t size) {
    if (rpcmem_alloc2_pfn) {
        return rpcmem_alloc2_pfn(heapid, flags, size);
    } else {
        LM_GGML_LOG_INFO("ggml-hex: rpcmem_alloc2 not found, falling back to rpcmem_alloc\n");
        return rpcmem_alloc_pfn(heapid, flags, size);
    }
}
```

---

## 4. 유틸리티 계층 (htp-utils)

### 4.1 헤더: htp-utils.h (222줄)

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/htp-utils.h`

Hexagon SDK 기능 조회 래퍼 함수 선언. **주로 htp-utils.c에서 사용되며 호스트 백엔드(ggml-hexagon.cpp)에서는 직접 사용하지 않는다** (htp-drv.cpp가 별도로 같은 함수들을 구현).

주요 함수:
| 함수 | 설명 |
|------|------|
| `get_dsp_support(int *domain)` | DSP 지원 여부 확인 (CDSP/ADSP) |
| `get_vtcm_info(int domain, uint32_t *cap, uint32_t attr)` | VTCM 정보 조회 |
| `get_unsignedpd_support()` | 서명 없는 PD 지원 여부 |
| `is_valid_domain_id(int domain_id, int compute_only)` | 유효한 도메인 ID인지 확인 |
| `get_domain(int domain_id)` | 도메인 구조체 반환 |
| `get_domains_info(...)` | 전체 도메인 정보 조회 |
| `get_effective_domain_id(...)` | 유효 도메인 ID 획득 |
| `is_async_fastrpc_supported(int domain)` | 비동기 FastRPC 지원 여부 |
| `is_status_notification_supported(int domain)` | 상태 알림 지원 여부 |
| `get_hmx_support_info(int domain, uint32_t *cap, uint32_t attr)` | HMX 지원 정보 |
| `get_hex_arch_ver(int domain, int *arch)` | 아키텍처 버전 |
| `get_hvx_support_info(int domain, uint32_t *cap, uint32_t attr)` | HVX 지원 정보 |

### 4.2 구현: htp-utils.c (455줄)

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/htp-utils.c`

C 코드로 작성. `remote_handle_control(DSPRPC_GET_DSP_INFO, ...)` 패턴으로 DSP 능력을 조회한다. 이 파일은 CMakeLists.txt에서 직접 컴파일 대상이 아니며, 주로 DSP 측 skel 빌드 시 활용되는 유틸리티이다.

---

## 5. 메시지 프로토콜 (htp-msg.h)

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/htp/htp-msg.h` (155줄)

호스트와 DSP 간의 통신 프로토콜을 정의한다. 이 파일은 호스트와 DSP 양측에서 공유된다.

### 5.1 연산 마스크 (opmask)

```c
// 줄 10-14
enum {
    HTP_OPMASK_QUEUE    = (1 << 0),  // 큐잉 활성화 (DSP 호출)
    HTP_OPMASK_QUANTIZE = (1 << 1),  // 양자화 활성화
    HTP_OPMASK_COMPUTE  = (1 << 2),  // 계산 활성화
};
```

### 5.2 연산 플래그 (opflags)

```c
// 줄 17-21
enum {
    HTP_OPFLAGS_SKIP_QUANTIZE = (1 << 0),  // 동적 양자화 스킵 (양자화된 텐서 재사용)
    HTP_OPFLAGS_SKIP_COMPUTE  = (1 << 1),  // 계산 스킵 (프로파일링용)
    HTP_OPFLAGS_EARLY_WAKEUP  = (1 << 2),  // 조기 깨우기 알림
};
```

### 5.3 상태 코드

```c
// 줄 23-29
enum htp_status {
    HTP_STATUS_OK             = 1,
    HTP_STATUS_INTERNAL_ERR   = 2,
    HTP_STATUS_NO_SUPPORT     = 3,
    HTP_STATUS_INVAL_PARAMS   = 4,
    HTP_STATUS_VTCM_TOO_SMALL = 5,
};
```

### 5.4 데이터 타입 (htp_data_type)

```c
// 줄 34-43: ggml_type 값과 정확히 일치해야 함 (static_assert로 검증)
enum htp_data_type {
    HTP_TYPE_F32   = 0,
    HTP_TYPE_F16   = 1,
    HTP_TYPE_Q4_0  = 2,
    HTP_TYPE_Q8_0  = 8,
    HTP_TYPE_I32   = 26,
    HTP_TYPE_I64   = 27,
    HTP_TYPE_MXFP4 = 39,
    HTP_TYPE_COUNT
};
```

### 5.5 연산 코드 (htp_op) - 24개

```c
// 줄 46-72
enum htp_op {
    HTP_OP_MUL = 0,           // 원소별 곱
    HTP_OP_ADD = 1,           // 원소별 덧셈
    HTP_OP_SUB = 2,           // 원소별 뺄셈
    HTP_OP_DIV = 3,           // 원소별 나눗셈
    HTP_OP_MUL_MAT,           // 행렬 곱
    HTP_OP_MUL_MAT_ID,        // Expert별 행렬 곱 (MoE)
    HTP_OP_RMS_NORM,          // RMS 정규화
    HTP_OP_UNARY_SILU,        // SiLU 활성화
    HTP_OP_UNARY_GELU,        // GELU 활성화
    HTP_OP_GLU_SWIGLU,        // SwiGLU 게이트
    HTP_OP_GLU_SWIGLU_OAI,    // SwiGLU (OpenAI 변형)
    HTP_OP_GLU_GEGLU,         // GeGLU 게이트
    HTP_OP_SOFTMAX,           // Softmax
    HTP_OP_ADD_ID,            // Expert별 덧셈 (MoE)
    HTP_OP_ROPE,              // 회전 위치 인코딩
    HTP_OP_FLASH_ATTN_EXT,    // Flash Attention (실험적)
    HTP_OP_SET_ROWS,          // 행 설정
    HTP_OP_GET_ROWS,          // 행 추출
    HTP_OP_SCALE,             // 스케일링
    HTP_OP_CPY,               // 복사
    HTP_OP_ARGSORT,           // 인자 정렬
    HTP_OP_SQR,               // 제곱
    HTP_OP_SQRT,              // 제곱근
    HTP_OP_SUM_ROWS,          // 행 합
    INVALID
};
```

### 5.6 내부 양자화 타입 상수

```c
// 줄 111-113
#define QK_Q4_0x4x2   256  // 4x Q4_0 블록 + 다음 4x Q4_0 블록 패킹 (128바이트)
#define QK_Q8_0x4x2   256  // 4x Q8_0 블록 + 다음 4x Q8_0 블록
#define QK_MXFP4x4x2  256  // 4x MXFP4 블록 + 다음 4x MXFP4 블록
```

### 5.7 핵심 구조체

#### htp_tensor (줄 117-122)
```c
struct htp_tensor {
    uint32_t data;                // 버퍼 오프셋 (메시지) / 데이터 포인터 (NSP)
    uint32_t type;                // 데이터 타입
    uint32_t ne[HTP_MAX_DIMS];    // 원소 수 (4차원)
    uint32_t nb[HTP_MAX_DIMS];    // 스트라이드 (바이트)
};
```

#### htp_general_req (줄 126-140) - 요청 메시지
```c
struct htp_general_req {
    uint32_t op;                                          // 연산 코드
    int32_t  op_params[HTP_MAX_OP_PARAMS / sizeof(int32_t)]; // 연산 파라미터 (16개 int32)
    uint32_t flags;                                       // 요청 플래그

    struct htp_tensor src0;   // 입력 텐서 0
    struct htp_tensor src1;   // 입력 텐서 1
    struct htp_tensor src2;   // 입력 텐서 2
    struct htp_tensor src3;   // 입력 텐서 3
    struct htp_tensor src4;   // 입력 텐서 4
    struct htp_tensor dst;    // 출력 텐서
    // 64바이트 캐시라인의 배수여야 함
};
```

#### htp_general_rsp (줄 142-149) - 응답 메시지
```c
struct htp_general_rsp {
    uint32_t op;           // 연산 코드
    uint32_t status;       // HTP_STATUS_...
    uint32_t prof_usecs;   // 요청당 마이크로초
    uint32_t prof_cycles;  // 요청당 사이클
    uint32_t prof_pkts;    // 요청당 명령어 패킷 수
    uint8_t  unused[44];   // 64바이트 패딩
};
```

```c
// 줄 151-152
#define HTP_MAX_MESSAGE_SIZE   sizeof(struct htp_general_req)
#define HTP_MAX_PACKET_BUFFERS 8
```

---

## 6. 연산 디스크립터 (op-desc.h)

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/op-desc.h` (153줄)

디버그/프로파일링용 텐서 연산 정보 포맷터. `op_desc` 구조체는 텐서의 차원, 스트라이드, 타입, 버퍼, 이름을 문자열로 포맷한다.

```cpp
// 줄 11-151
struct op_desc {
    char strides[64 * LM_GGML_MAX_SRC];
    char dims[64 * LM_GGML_MAX_SRC];
    char types[16 * LM_GGML_MAX_SRC];
    char buffs[64 * LM_GGML_MAX_SRC];
    char names[64 * LM_GGML_MAX_SRC];

    // ... format_tensor_dims, format_op_dims, format_tensor_strides 등

    op_desc() {}
    op_desc(const lm_ggml_tensor * op) { format(op); }
};
```

`lm_ggml_hexagon_dump_op_exec()`, `lm_ggml_hexagon_dump_op_supp()`, `lm_ggml_hexagon_dump_op_prof()` 함수에서 사용된다.

---

## 7. 핵심 백엔드 구현 (ggml-hexagon.cpp)

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/ggml-hexagon.cpp` (3,234줄)

### 7.1 전역 옵션 및 환경변수

```cpp
// 줄 40-51: 전역 옵션 (기본값 포함)
static size_t opt_ndev         = 1;     // 디바이스(세션) 수
static size_t opt_nhvx         = 0;     // HVX 스레드 수 (0 = 전부 사용)
static int    opt_arch         = 0;     // 아키텍처 (0 = 자동감지)
static int    opt_etm          = 0;     // ETM 트레이싱
static int    opt_verbose      = 0;     // 상세 로깅
static int    opt_profile      = 0;     // 프로파일링
static int    opt_hostbuf      = 1;     // 호스트 버퍼 ON (기본)
static int    opt_experimental = 0;     // 실험적 기능 (Flash Attn 등)

static int opt_opmask = HTP_OPMASK_QUEUE | HTP_OPMASK_QUANTIZE | HTP_OPMASK_COMPUTE;  // 모든 단계 활성화
static int opt_opsync = 0;  // 동기 연산 (0 = 비동기)
```

#### 환경변수 매핑 (줄 3162-3194)

`lm_ggml_hexagon_init()`에서 읽는 환경변수:

| 환경변수 | 옵션 | 기본값 | 설명 |
|---------|------|-------|------|
| `LM_GGML_HEXAGON_EXPERIMENTAL` | `opt_experimental` | 0 | 실험적 연산 활성화 (Flash Attention) |
| `LM_GGML_HEXAGON_VERBOSE` | `opt_verbose` | 0 | 상세 로깅 레벨 |
| `LM_GGML_HEXAGON_HOSTBUF` | `opt_hostbuf` | 1 | 호스트 버퍼 모드 |
| `LM_GGML_HEXAGON_OPMASK` | `opt_opmask` | 7 (0x7) | 연산 마스크 (큐/양자화/계산) |
| `LM_GGML_HEXAGON_OPSYNC` | `opt_opsync` | 0 | 동기 연산 모드 |
| `LM_GGML_HEXAGON_PROFILE` | `opt_profile` | 0 | 프로파일링 활성화 |
| `LM_GGML_HEXAGON_ETM` | `opt_etm` | 0 | ETM 트레이싱 |
| `LM_GGML_HEXAGON_NHVX` | `opt_nhvx` | 0 | HVX 스레드 수 (0=전부) |
| `LM_GGML_HEXAGON_NDEV` | `opt_ndev` | 1 | 디바이스(세션) 수 (최대 16) |
| `LM_GGML_HEXAGON_ARCH` | `opt_arch` | 자동감지 | 아키텍처 강제 설정 ("v73", "75" 등) |

### 7.2 세션 구조체 및 생명주기

#### 구조체 정의 (줄 111-139)

```cpp
struct lm_ggml_hexagon_session {
    lm_ggml_hexagon_session(int dev_id, lm_ggml_backend_dev_t dev) noexcept(false);
    ~lm_ggml_hexagon_session() noexcept(true);

    void allocate(int dev_id) noexcept(false);
    void release() noexcept(true);

    void enqueue(struct htp_general_req &req, struct dspqueue_buffer *bufs,
                 uint32_t n_bufs, bool sync = false);
    void flush();

    lm_ggml_backend_buffer_type buffer_type        = {};   // 일반 버퍼 타입
    lm_ggml_backend_buffer_type repack_buffer_type = {};   // 리패킹 버퍼 타입

    std::string      name;            // "HTP0", "HTP1" 등
    remote_handle64  handle;          // FastRPC 핸들
    dspqueue_t       queue;           // dspqueue 핸들
    uint32_t         session_id;      // 세션 ID
    uint32_t         domain_id;       // 도메인 ID (기본 3 = CDSP)
    uint64_t         queue_id;        // 큐 ID (DSP 측에서 import)
    int              dev_id;          // 디바이스 인덱스
    bool             valid_session;   // 세션 예약 성공
    bool             valid_handle;    // 핸들 오픈 성공
    bool             valid_queue;     // 큐 생성 성공
    bool             valid_iface;     // 인터페이스 시작 성공
    std::atomic<int> op_pending;      // 미완료 연산 수 (원자적)
    uint32_t         prof_usecs;      // 프로파일링: 마이크로초
    uint32_t         prof_cycles;     // 프로파일링: 사이클
    uint32_t         prof_pkts;       // 프로파일링: 패킷
};
```

#### allocate() - 세션 할당 (줄 1535-1680)

세션 생성의 전체 과정:

1. **기본 초기화** (줄 1536-1549): domain_id=3 (CDSP), session_id=0으로 초기화
2. **세션 예약** (줄 1560-1577): `dev_id != 0`인 경우 `remote_session_control(FASTRPC_RESERVE_NEW_SESSION, ...)`로 새 세션 예약. session_id와 effective domain_id를 획득
3. **세션 URI 구성** (줄 1581-1604): `"file:///libggml-htp-v{arch}.so?htp_iface_skel_handle_invoke&_modver=1.0"` 형식. `remote_session_control(FASTRPC_GET_URI, ...)`로 정규화. 실패 시 fallback URI 사용
4. **Unsigned PD 활성화** (줄 1607-1616): `remote_session_control(DSPRPC_CONTROL_UNSIGNED_MODULE, ...)`
5. **세션 오픈** (줄 1619-1628): `htp_iface_open(session_uri, &handle)` - IDL 생성 스텁 함수
6. **QoS 모드** (줄 1631-1639): `remote_handle64_control(handle, DSPRPC_CONTROL_LATENCY, ...)` - FastRPC 레이턴시 최적화
7. **dspqueue 생성** (줄 1642-1662):
```cpp
err = dspqueue_create(this->domain_id,
                      0,              // 플래그
                      128 * 1024,     // 요청 큐 크기: 128KB
                      64 * 1024,      // 응답 큐 크기: 64KB
                      nullptr,        // 패킷 콜백 (미사용 - 명시적 읽기)
                      nullptr,        // 에러 콜백
                      (void *) this,  // 콜백 컨텍스트
                      &queue);
```
8. **큐 익스포트** (줄 1658-1662): `dspqueue_export(queue, &queue_id)` - DSP 측에서 import할 큐 ID 생성
9. **ETM 트레이싱** (줄 1664-1669): 선택적
10. **DSP 서비스 시작** (줄 1674-1679): `htp_iface_start(handle, dev_id, queue_id, opt_nhvx)` - DSP 측에서 큐를 import하고 패킷 리스닝 시작

#### enqueue() - 요청 전송 (줄 141-161)

```cpp
void lm_ggml_hexagon_session::enqueue(struct htp_general_req &req,
    struct dspqueue_buffer *bufs, uint32_t n_bufs, bool sync) {
    this->op_pending++;  // 원자적 증가

    int err = dspqueue_write(this->queue,
                             0,                       // flags
                             n_bufs,                  // 버퍼 참조 수
                             bufs,                    // 버퍼 참조 배열
                             sizeof(req),             // 메시지 길이
                             (const uint8_t *) &req,  // 메시지
                             DSPQUEUE_TIMEOUT         // 타임아웃 (1초)
    );
    // ... 에러 처리
    if (sync) { flush(); }
}
```

#### flush() - 응답 수집 (줄 164-215)

미완료 연산이 모두 완료될 때까지 dspqueue_read()를 반복 호출한다.

```cpp
void lm_ggml_hexagon_session::flush() {
    while (this->op_pending) {
        struct htp_general_rsp rsp;
        // ...
        int err = dspqueue_read(q, &flags,
                                HTP_MAX_PACKET_BUFFERS, &n_bufs, bufs,
                                sizeof(rsp), &rsp_size, (uint8_t *) &rsp,
                                DSPQUEUE_TIMEOUT);
        if (err == AEE_EEXPIRED) { continue; }  // 타임아웃 시 재시도
        // ... 에러 검사, 상태 확인
        this->prof_usecs  = rsp.prof_usecs;   // 프로파일링 데이터 저장
        this->prof_cycles = rsp.prof_cycles;
        this->prof_pkts   = rsp.prof_pkts;
        this->op_pending--;  // 원자적 감소
    }
}
```

#### release() - 세션 해제 (줄 1682-1712)

역순으로 자원 해제: `htp_iface_stop()` -> `htp_iface_disable_etm()` -> `dspqueue_close()` -> `htp_iface_close()`

#### 생성자/소멸자 (줄 1714-1737)

```cpp
lm_ggml_hexagon_session::lm_ggml_hexagon_session(int dev_id, lm_ggml_backend_dev_t dev) {
    buffer_type.device        = dev;
    repack_buffer_type.device = dev;

    try {
        allocate(dev_id);
        buffer_type.iface   = lm_ggml_backend_hexagon_buffer_type_interface;
        buffer_type.context = new lm_ggml_backend_hexagon_buffer_type_context(this->name, this);
        repack_buffer_type.iface   = lm_ggml_backend_hexagon_repack_buffer_type_interface;
        repack_buffer_type.context = new lm_ggml_backend_hexagon_buffer_type_context(
            this->name + "-REPACK", this);
    } catch (...) {
        release();
        throw;
    }
}
```

### 7.3 버퍼 관리

#### 7.3.1 버퍼 컨텍스트 구조체 (줄 229-305)

```cpp
struct lm_ggml_backend_hexagon_buffer_context {
    lm_ggml_hexagon_session * sess;  // 소유 세션
    uint8_t * base;                  // rpcmem 기본 주소
    size_t    size;                  // 할당 크기
    int       fd;                    // 파일 디스크립터 (fastrpc_mmap용)
    bool      mapped;               // mmap 완료 여부
    bool      repack;               // 리패킹 버퍼 여부
};
```

#### 7.3.2 rpcmem 할당 흐름 (줄 265-289)

```cpp
lm_ggml_backend_hexagon_buffer_context(lm_ggml_hexagon_session * sess, size_t size, bool repack) {
    size += 4 * 1024;  // 패딩용 추가 페이지 (4KB)

    this->base = (uint8_t *) rpcmem_alloc2(
        RPCMEM_HEAP_ID_SYSTEM,                    // 시스템 힙
        RPCMEM_DEFAULT_FLAGS | RPCMEM_HEAP_NOREG, // 기본 플래그 + 미등록
        size);
    // ... 실패 시 throw

    this->fd = rpcmem_to_fd(this->base);  // 파일 디스크립터 획득
    // ... 실패 시 rpcmem_free 후 throw
}
```

핵심: `rpcmem_alloc2()`로 공유 메모리 할당 -> `rpcmem_to_fd()`로 FD 획득 -> `fastrpc_mmap()`으로 DSP에 매핑

#### 7.3.3 mmap/munmap (줄 230-263)

```cpp
bool mmap_to(lm_ggml_hexagon_session * s) {
    int err = fastrpc_mmap(s->domain_id, this->fd, (void *) this->base,
                           0, this->size, FASTRPC_MAP_FD);
    // ...
}

void munmap() {
    fastrpc_munmap(this->sess->domain_id, this->fd, this->base, this->size);
}
```

mmap은 `init_tensor` 시점에 지연(lazy) 실행된다 (줄 321-337).

#### 7.3.4 buffer_type vs repack_buffer_type

| 속성 | buffer_type | repack_buffer_type |
|------|------------|-------------------|
| 이름 | "HTP0" | "HTP0-REPACK" |
| alloc_buffer | 일반 할당 (repack=false) | 리패킹 할당 (repack=true) |
| is_host | `opt_hostbuf` (기본 true) | **항상 false** |
| 정렬 | 128 (HVX) | 128 (HVX) |
| 최대 크기 | 1GB | 1GB |
| 용도 | 활성화, 일반 텐서 | 가중치 (양자화 모델) |

**핵심 차이**: `is_host` 값. 일반 버퍼는 호스트 접근 가능(CPU가 직접 읽기/쓰기), 리패킹 버퍼는 호스트 버퍼가 아님(ggml이 CPU 폴백하지 않음).

가중치가 리패킹 버퍼에 있으면 `MUL_MAT`의 src0가 "상수"로 취급되어 캐시 관리 불필요 (줄 2274, `DSPQBUF_TYPE_CONSTANT`).

#### 7.3.5 버퍼 인터페이스 함수 테이블 (줄 1451-1461, 1517-1533)

```cpp
static lm_ggml_backend_buffer_i lm_ggml_backend_hexagon_buffer_interface = {
    /* .free_buffer     = */ lm_ggml_backend_hexagon_buffer_free_buffer,
    /* .get_base        = */ lm_ggml_backend_hexagon_buffer_get_base,
    /* .init_tensor     = */ lm_ggml_backend_hexagon_buffer_init_tensor,
    /* .memset_tensor   = */ NULL,
    /* .set_tensor      = */ lm_ggml_backend_hexagon_buffer_set_tensor,
    /* .get_tensor      = */ lm_ggml_backend_hexagon_buffer_get_tensor,
    /* .cpy_tensor      = */ lm_ggml_backend_hexagon_buffer_cpy_tensor,  // returns false (미구현)
    /* .clear           = */ lm_ggml_backend_hexagon_buffer_clear,
    /* .reset           = */ NULL,
};
```

`set_tensor`과 `get_tensor`에서 양자화 리패킹이 발생한다.

### 7.4 양자화 리패킹 시스템

DSP의 HVX 벡터 유닛은 데이터가 특정 레이아웃으로 정렬되어야 효율적이다. 이를 위해 Q4_0, Q8_0, MXFP4 양자화 데이터를 **x4x2 포맷**으로 리패킹한다.

#### 7.4.1 x4x2 포맷의 의미

8개의 연속된 양자화 블록(4+4)을 하나의 "슈퍼블록"으로 묶어서:
- **양자화 값(quants)을 먼저** 연속 배치
- **스케일 값(scales)을 뒤에** 연속 배치

이 레이아웃은 HVX에서 SIMD 연산 시 메모리 접근 패턴을 최적화한다.

#### 7.4.2 Q4_0 -> Q4x4x2 리패킹 (줄 402-465)

```cpp
static void repack_row_q4x4x2(uint8_t * y, const block_q4_0 * x, int64_t k) {
    static const int qk = QK_Q4_0x4x2;         // 256
    const int nb = (k + qk - 1) / qk;           // 블록 수 (패딩)
    const int dblk_size = 8 * 2;                 // 스케일: 8x fp16
    const int qblk_size = qk / 2;               // 양자화: 128바이트 (int4)
    const int qrow_size = k / 2;                 // 행 크기 (int4)

    uint8_t * y_q = y + 0;                       // 양자화 먼저
    uint8_t * y_d = y + qrow_size;               // 스케일 뒤에

    for (int i = 0; i < nb; i++) {
        // 8개 블록의 quants를 언패킹
        uint8_t qs[QK_Q4_0x4x2];
        unpack_q4_0_quants(qs, &x[i * 8 + 0], 0);
        // ... 7개 더
        // 상위/하위 니블을 재배치
        uint8_t * q = y_q + (i * qblk_size);
        for (int j = 0; j < qk / 2; j++) {
            q[j] = (qs[j + 128] << 4) | qs[j];
        }
    }
    // 스케일도 별도 배치
    for (int i = 0; i < nb; i++) {
        lm_ggml_half * d = (lm_ggml_half *) (y_d + i * dblk_size);
        d[0] = x[i * 8 + 0].d;
        // ... 7개 더
    }
}
```

#### 7.4.3 set_tensor에서 리패킹 (줄 1362-1396)

```cpp
static void lm_ggml_backend_hexagon_buffer_set_tensor(...) {
    switch (tensor->type) {
        case LM_GGML_TYPE_Q4_0:
            repack_q4_0_q4x4x2(tensor, data, size);    // Q4_0 → Q4x4x2
            break;
        case LM_GGML_TYPE_Q8_0:
            repack_q8_0_q8x4x2(tensor, data, size);    // Q8_0 → Q8x4x2
            break;
        case LM_GGML_TYPE_MXFP4:
            repack_mxfp4_mxfp4x4x2(tensor, data, size); // MXFP4 → MXFP4x4x2
            break;
        default:
            memcpy((char *) tensor->data + offset, data, size);  // 그대로 복사
            break;
    }
}
```

#### 7.4.4 get_tensor에서 역리패킹 (줄 1398-1432)

`set_tensor`의 역방향. Q4x4x2 -> Q4_0, Q8x4x2 -> Q8_0, MXFP4x4x2 -> MXFP4로 변환.

#### 7.4.5 지원 양자화 포맷 요약

| 원본 포맷 | DSP 내부 포맷 | 블록 크기 | 리패킹 함수 |
|----------|-------------|---------|-----------|
| Q4_0 | Q4x4x2 | 256 (4bit) | `repack_q4_0_q4x4x2` / `repack_q4x4x2_q4_0` |
| Q8_0 | Q8x4x2 | 256 (8bit) | `repack_q8_0_q8x4x2` / `repack_q8x4x2_q8_0` |
| MXFP4 | MXFP4x4x2 | 256 (4bit) | `repack_mxfp4_mxfp4x4x2` / `repack_mxfp4x4x2_mxfp4` |

### 7.5 연산 지원 판단 (supports_op)

#### 7.5.1 메인 함수 (줄 2920-3022)

`lm_ggml_backend_hexagon_device_supports_op()`는 ggml 프레임워크가 각 텐서 연산을 이 백엔드에서 실행할 수 있는지 확인하는 함수다.

```cpp
static bool lm_ggml_backend_hexagon_device_supports_op(lm_ggml_backend_dev_t dev,
                                                       const struct lm_ggml_tensor * op) {
    auto sess = static_cast<lm_ggml_hexagon_session *>(dev->context);

    // 모든 src & dst가 동일 세션 버퍼인지 확인
    if (!lm_ggml_hexagon_supported_buffers(sess, op)) {
        return false;
    }

    bool supp = false;
    switch (op->op) {
        // 무조건 지원 (메타 연산)
        case LM_GGML_OP_NONE:
        case LM_GGML_OP_RESHAPE:
        case LM_GGML_OP_VIEW:
        case LM_GGML_OP_PERMUTE:
        case LM_GGML_OP_TRANSPOSE:
            supp = true; break;

        case LM_GGML_OP_MUL_MAT:     supp = lm_ggml_hexagon_supported_mul_mat(sess, op);    break;
        case LM_GGML_OP_MUL_MAT_ID:  supp = lm_ggml_hexagon_supported_mul_mat_id(sess, op); break;
        case LM_GGML_OP_MUL:
        case LM_GGML_OP_ADD:
        case LM_GGML_OP_SUB:
        case LM_GGML_OP_DIV:         supp = lm_ggml_hexagon_supported_binary(sess, op);     break;
        case LM_GGML_OP_ADD_ID:      supp = lm_ggml_hexagon_supported_add_id(sess, op);     break;
        case LM_GGML_OP_RMS_NORM:
        case LM_GGML_OP_SCALE:       supp = lm_ggml_hexagon_supported_unary(sess, op);      break;
        case LM_GGML_OP_SQR:
        case LM_GGML_OP_SQRT:        supp = lm_ggml_hexagon_supported_unary(sess, op);      break;
        case LM_GGML_OP_SUM_ROWS:    supp = lm_ggml_hexagon_supported_sum_rows(sess, op);   break;
        case LM_GGML_OP_SOFT_MAX:    supp = lm_ggml_hexagon_supported_softmax(sess, op);    break;
        case LM_GGML_OP_UNARY:       // SILU, GELU만 지원
        case LM_GGML_OP_GLU:         // SWIGLU, SWIGLU_OAI, GEGLU만 지원
        case LM_GGML_OP_ROPE:        supp = lm_ggml_hexagon_supported_rope(sess, op);       break;
        case LM_GGML_OP_FLASH_ATTN_EXT: supp = lm_ggml_hexagon_supported_flash_attn_ext(sess, op); break;
        case LM_GGML_OP_SET_ROWS:    supp = lm_ggml_hexagon_supported_set_rows(sess, op);   break;
        case LM_GGML_OP_GET_ROWS:    supp = lm_ggml_hexagon_supported_get_rows(sess, op);   break;
        case LM_GGML_OP_CPY:         supp = lm_ggml_hexagon_supported_cpy(sess, op);        break;
        case LM_GGML_OP_ARGSORT:     supp = lm_ggml_hexagon_supported_argsort(sess, op);    break;
        default: break;  // 지원하지 않음 → CPU 폴백
    }
    return supp;
}
```

#### 7.5.2 연산별 지원 조건 상세

##### MUL_MAT (줄 1784-1830)

```
지원 조건:
- dst 타입: F32만
- src1 타입: F32 또는 F16
- src0 타입별:
  - Q4_0, Q8_0, MXFP4:
    - src0->ne[0] % 32 == 0 (32의 배수)
    - src0->ne[1] <= 16*1024 (VTCM 크기 제한)
    - src1->ne[2] == 1 && src1->ne[3] == 1 (배치 아님)
    - src0->buffer가 리패킹 버퍼여야 함
  - F16:
    - src0가 전치되지 않아야 함 (nb[1] >= nb[0])
```

##### MUL_MAT_ID (줄 1832-1861) - MoE용

```
지원 조건:
- src1: F32, dst: F32, src2 (expert IDs): I32
- src0: Q4_0, Q8_0, MXFP4만
  - ne[0] % 32 == 0
  - 리패킹 버퍼 필수
```

##### 이항 연산: ADD, MUL, SUB, DIV (줄 1863-1885)

```
지원 조건:
- src0, src1, dst: 모두 F32
- src0과 dst: 같은 shape
- src1이 src0에 broadcast 가능, src1 비전치
```

##### 단항 연산: RMS_NORM, SCALE, SQR, SQRT (줄 1913-1933)

```
지원 조건:
- src0, dst: F32
- 같은 shape
- 연속(contiguous) 필수
```

##### UNARY (줄 2976-2983): SILU, GELU만 지원

##### GLU (줄 2984-2991): SWIGLU, SWIGLU_OAI, GEGLU만 지원

##### SOFTMAX (줄 1986-2032)

```
지원 조건:
- src2 (sinks) 있으면 미지원
- src0, dst: F32
- src1: F32 또는 F16 (마스크)
  - ne[0] 일치, ne[1] >= src0, ne[2,3] 나누어떨어짐
- 연속 필수
```

##### ROPE (줄 2094-2142)

```
지원 조건:
- MROPE, VISION 모드 미지원
- mode & 1 미지원
- src0, dst: F32
- src1: I32
- src2: F32 (선택), ne[0] >= n_dims/2
- 연속 필수
```

##### FLASH_ATTN_EXT (줄 1752-1781)

```
지원 조건:
- src0: F16 또는 F32
- src1, src2: F16
- src3 (mask): F16 (선택)
- src4 (sinks): F32 (선택)
- dst: F32 또는 F16
- opt_experimental == 1 필수 (환경변수 LM_GGML_HEXAGON_EXPERIMENTAL=1)
```

##### SET_ROWS (줄 2034-2052): src0: F32, src1: I32/I64, dst: F16
##### GET_ROWS (줄 2054-2072): src0: F32, src1: I32/I64, dst: F32
##### CPY (줄 2899-2918): F32 <-> F16 변환 (같은 shape일 때)
##### ARGSORT (줄 2074-2092): src0: F32, dst: I32, ne[0] <= 16*1024

#### 7.5.3 CPU 폴백 연산 (supports_op에서 false 반환하는 경우)

다음 연산들은 Hexagon 백엔드에서 지원하지 않아 CPU로 폴백된다:
- `NORM` (일반 정규화 - RMS_NORM만 지원)
- `CONT` (contiguous 변환)
- `REPEAT` (반복)
- `CONCAT` (연결)
- `POOL_2D` (풀링)
- `CONV_2D` (합성곱)
- `UPSCALE` (업스케일)
- 기타 모든 열거되지 않은 연산

### 7.6 그래프 실행 (graph_compute)

#### 7.6.1 메인 함수 (줄 2492-2607)

```cpp
static lm_ggml_status lm_ggml_backend_hexagon_graph_compute(lm_ggml_backend_t backend,
                                                            lm_ggml_cgraph * graph) {
    auto sess = static_cast<lm_ggml_hexagon_session *>(backend->context);

    const int last = last_compute_op(graph);  // 마지막 계산 노드 인덱스
    const struct lm_ggml_tensor * prev_op = nullptr;

    for (int i = 0; i < graph->n_nodes; ++i) {
        lm_ggml_tensor * node = graph->nodes[i];
        if (!is_compute_op(node)) { continue; }

        uint32_t flags = 0;

        // src1 재사용 최적화: 이전 연산과 같은 src1이면 양자화 스킵
        if (op_reuse_src1(node, prev_op)) {
            flags |= HTP_OPFLAGS_SKIP_QUANTIZE;
        }
        prev_op = node;

        // 마지막 연산에 EARLY_WAKEUP 플래그
        if (i == last) {
            flags |= HTP_OPFLAGS_EARLY_WAKEUP;
        }

        switch (node->op) {
            case LM_GGML_OP_MUL_MAT:
                if (lm_ggml_is_quantized(node->src[0]->type)) {
                    lm_ggml_hexagon_dispatch_op<init_binary_req<true>>(sess, node, flags);
                } else {
                    lm_ggml_hexagon_dispatch_op<init_binary_req<false>>(sess, node, flags);
                }
                break;
            // ... 모든 연산 디스패치
        }
    }

    sess->flush();  // 모든 미완료 연산 완료 대기
    return LM_GGML_STATUS_SUCCESS;
}
```

#### 7.6.2 dispatch_op 템플릿 (줄 2217-2244)

모든 연산 디스패치의 공통 패턴:

```cpp
template <htp_req_init_func_t _init_req_func>
static inline void lm_ggml_hexagon_dispatch_op(lm_ggml_hexagon_session *sess,
    const struct lm_ggml_tensor * op, uint32_t flags) {
    uint64_t t = lm_ggml_time_us();

    htp_general_req req;
    memset(&req, 0, sizeof(req));

    req.flags = flags;
    if (!(opt_opmask & HTP_OPMASK_QUANTIZE)) req.flags |= HTP_OPFLAGS_SKIP_QUANTIZE;
    if (!(opt_opmask & HTP_OPMASK_COMPUTE))  req.flags |= HTP_OPFLAGS_SKIP_COMPUTE;

    if ((opt_opmask & HTP_OPMASK_QUEUE)) {
        dspqueue_buffer bufs[HTP_MAX_PACKET_BUFFERS];
        size_t n_bufs = _init_req_func(&req, bufs, op);  // 요청 초기화
        sess->enqueue(req, bufs, n_bufs, opt_opsync);    // DSP에 전송
    }

    t = lm_ggml_time_us() - t;
    // 프로파일링 출력
}
```

#### 7.6.3 요청 초기화 함수들

각 연산 유형별 요청 초기화 함수:

| 함수 | 연산 | 버퍼 구성 |
|------|------|---------|
| `init_binary_req<true>` | MUL_MAT (양자화) | src0(CONSTANT) + src1(CPU→DSP) + dst(DSP→CPU) |
| `init_binary_req<false>` | ADD, MUL, SUB, DIV | src0(CPU→DSP) + src1(CPU→DSP) + dst(DSP→CPU) |
| `init_binary_id_req<true>` | MUL_MAT_ID | src0(CONST) + src1(CPU→DSP) + src2(CPU→DSP) + dst(DSP→CPU) |
| `init_unary_req` | RMS_NORM, SCALE, SQR, SQRT, SILU, GELU, GLU, SOFTMAX | src0 + src1(선택) + dst |
| `init_rope_req` | ROPE | src0 + src1 + src2(선택) + dst |
| `init_flash_attn_ext_req` | FLASH_ATTN_EXT | src0 + src1 + src2 + src3(선택) + src4(선택) + dst |
| `init_set_rows_req` | SET_ROWS | src0 + src1 + dst |
| `init_get_rows_req` | GET_ROWS | src0 + src1 + dst |
| `init_cpy_req` | CPY | src0 + dst |
| `init_argsort_req` | ARGSORT | src0 + dst |
| `init_sum_rows_req` | SUM_ROWS | src0 + dst |

#### 7.6.4 dspqueue_buffer 타입 (줄 2144-2148)

```cpp
enum dspqbuf_type {
    DSPQBUF_TYPE_DSP_WRITE_CPU_READ = 0,   // 출력: DSP 쓰기 → CPU 읽기
    DSPQBUF_TYPE_CPU_WRITE_DSP_READ,       // 입력: CPU 쓰기 → DSP 읽기
    DSPQBUF_TYPE_CONSTANT,                  // 상수: 캐시 관리 불필요
};
```

캐시 플래그 매핑 (줄 2193-2206):
- `DSP_WRITE_CPU_READ`: `FLUSH_SENDER` (DSP 캐시 플러시)
- `CPU_WRITE_DSP_READ`: `FLUSH_SENDER | INVALIDATE_RECIPIENT` (CPU 플러시 + DSP 무효화)
- `CONSTANT`: 플래그 없음

#### 7.6.5 src1 재사용 최적화 (줄 2471-2473, 2510-2513)

```cpp
static inline bool op_reuse_src1(const lm_ggml_tensor * op1, const lm_ggml_tensor * op0) {
    return (op0 && op0->src[1] == op1->src[1] && lm_ggml_is_quantized(op0->src[0]->type));
}
```

연속된 두 MUL_MAT 연산이 같은 src1 (활성화 텐서)를 사용하면, DSP 측에서 VTCM에 이미 양자화된 src1을 재사용할 수 있다. 이 경우 `HTP_OPFLAGS_SKIP_QUANTIZE` 플래그를 설정한다.

### 7.7 그래프 최적화 (graph_optimize)

#### 7.7.1 node_info 구조체 (줄 2618-2660)

```cpp
struct node_info {
    lm_ggml_tensor * node;
    std::vector<lm_ggml_tensor *> fused;  // 퓨전된 텐서들

    bool stackable() const {
        switch (this->op()) {
            case LM_GGML_OP_MUL_MAT:
            case LM_GGML_OP_MUL_MAT_ID:
                return lm_ggml_is_quantized(this->src0()->type);
            default: return false;
        }
    }
    bool same_input(const node_info& n) const {
        return n.src1() == this->src1();
    }
};
```

#### 7.7.2 그래프 재정렬 (줄 2662-2707)

```cpp
static std::vector<int> lm_ggml_hexagon_graph_optimize_reorder(const std::vector<node_info> & nodes) {
    // 목표: 같은 src1을 공유하는 MUL_MAT 연산을 연속 배치
    // → VTCM에서 양자화된 src1 재사용 가능

    for (int i0 = 0; i0 < n; i0++) {
        res.push_back(i0);
        if (!node0.stackable()) continue;

        constexpr int N_FORWARD = 16;  // 전방 탐색 범위
        for (int i1 = i0 + 1; i1 < i0 + N_FORWARD && i1 < n; i1++) {
            if (node1.stackable() && node1.same_input(node0)) {
                res.push_back(i1);  // 같은 입력의 stackable 노드를 바로 뒤에 배치
                used[i1] = true;
            }
        }
    }
}
```

#### 7.7.3 그래프 퓨전 (줄 2709-2783)

`lm_ggml_backend_hexagon_graph_optimize()`에서:

1. **퓨전 단계**: ADD, NORM, RMS_NORM으로 시작하는 연속 연산을 최대 16개까지 퓨전 후보로 탐색. `lm_ggml_can_fuse()`로 유효성 검증.
2. **재정렬 단계**: 퓨전된 노드 단위로 src1 공유 MUL_MAT 연산 재정렬
3. **언퓨전 단계**: 재정렬된 결과를 다시 원래 그래프에 기록

### 7.8 디바이스 및 레지스트리

#### 7.8.1 레지스트리 구조체 (줄 3070-3077)

```cpp
#define LM_GGML_HEXAGON_MAX_SESSIONS 16

struct lm_ggml_hexagon_registry {
    lm_ggml_hexagon_registry(lm_ggml_backend_reg_t reg);
    ~lm_ggml_hexagon_registry();
    lm_ggml_backend_device devices[LM_GGML_HEXAGON_MAX_SESSIONS];
};
```

#### 7.8.2 레지스트리 생성자 (줄 3079-3112)

```cpp
lm_ggml_hexagon_registry::lm_ggml_hexagon_registry(lm_ggml_backend_reg_t reg) {
    // 1. 아키텍처 자동감지 (opt_arch == 0일 때)
    if (!opt_arch) {
        int err = get_hex_arch_ver(CDSP_DOMAIN_ID, &opt_arch);
        if (err != 0) { opt_arch = 73; }  // 기본: v73
    }

    // 2. Android에서 v75 미만은 ndev=1 강제
    #if defined(__ANDROID__)
    if (opt_arch < 75) { opt_ndev = 1; }
    #endif

    // 3. opt_ndev개 디바이스/세션 생성
    for (size_t i = 0; i < opt_ndev; i++) {
        devices[i].iface = lm_ggml_backend_hexagon_device_i;
        devices[i].reg   = reg;
        devices[i].context = new lm_ggml_hexagon_session(i, &devices[i]);
    }
}
```

#### 7.8.3 디바이스 속성 (줄 2853-2864)

```cpp
static void lm_ggml_backend_hexagon_device_get_props(...) {
    props->name        = lm_ggml_backend_hexagon_device_get_name(dev);
    props->description = "Hexagon";
    props->type        = LM_GGML_BACKEND_DEVICE_TYPE_GPU;  // GPU 타입으로 보고
    // 메모리: ~2GB free/total
    props->caps = {
        .async                = true,           // 비동기 지원
        .host_buffer          = (bool) opt_hostbuf,  // 호스트 버퍼 (기본 true)
        .buffer_from_host_ptr = false,          // 호스트 포인터에서 생성 불가
        .events               = false,          // 이벤트 미지원
    };
}
```

#### 7.8.4 extra_buffers_type (줄 3040-3048)

```cpp
static lm_ggml_backend_buffer_type_t * lm_ggml_backend_hexagon_device_get_extra_buffers_type(...) {
    static lm_ggml_backend_buffer_type_t bufts[2];
    bufts[0] = lm_ggml_backend_hexagon_device_get_repack_buffer_type(dev);  // 리패킹 버퍼
    bufts[1] = NULL;  // 종료자
    return bufts;
}
```

`opt_hostbuf`가 켜져있을 때만 `get_proc_address("lm_ggml_backend_dev_get_extra_bufts")`로 이 함수를 반환한다 (줄 3144-3151). 이를 통해 ggml 프레임워크가 양자화 가중치를 리패킹 버퍼에 별도 할당한다.

#### 7.8.5 백엔드 인터페이스 테이블 (줄 2785-2800)

```cpp
static struct lm_ggml_backend_i hexagon_backend_i = {
    /* .get_name                = */ lm_ggml_backend_hexagon_name,
    /* .free                    = */ lm_ggml_backend_hexagon_free,
    /* .set_tensor_async        = */ NULL,
    /* .get_tensor_async        = */ NULL,
    /* .cpy_tensor_async        = */ NULL,
    /* .synchronize             = */ lm_ggml_backend_hexagon_synchronize,
    /* .graph_plan_create       = */ NULL,
    /* .graph_plan_free         = */ NULL,
    /* .graph_plan_update       = */ NULL,
    /* .graph_plan_compute      = */ NULL,
    /* .graph_compute           = */ lm_ggml_backend_hexagon_graph_compute,
    /* .event_record            = */ NULL,
    /* .event_wait              = */ NULL,
    /* .graph_optimize          = */ lm_ggml_backend_hexagon_graph_optimize,
};
```

#### 7.8.6 디바이스 인터페이스 테이블 (줄 3050-3066)

```cpp
static const struct lm_ggml_backend_device_i lm_ggml_backend_hexagon_device_i = {
    /* .get_name             = */ lm_ggml_backend_hexagon_device_get_name,
    /* .get_description      = */ lm_ggml_backend_hexagon_device_get_description,
    /* .get_memory           = */ lm_ggml_backend_hexagon_device_get_memory,
    /* .get_type             = */ lm_ggml_backend_hexagon_device_get_type,
    /* .get_props            = */ lm_ggml_backend_hexagon_device_get_props,
    /* .init_backend         = */ lm_ggml_backend_hexagon_device_init,
    /* .get_buffer_type      = */ lm_ggml_backend_hexagon_device_get_buffer_type,
    /* .get_host_buffer_type = */ NULL,
    /* .buffer_from_host_ptr = */ NULL,
    /* .supports_op          = */ lm_ggml_backend_hexagon_device_supports_op,
    /* .supports_buft        = */ lm_ggml_backend_hexagon_device_supports_buft,
    /* .offload_op           = */ NULL,
    /* .event_new            = */ NULL,
    /* .event_free           = */ NULL,
    /* .event_synchronize    = */ NULL,
};
```

---

## 8. 공개 API 인터페이스

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon.h`

```cpp
// 백엔드 인스턴스 생성 (선언만, 구현 없음 - reg 통해 접근)
LM_GGML_BACKEND_API lm_ggml_backend_t lm_ggml_backend_hexagon_init(void);

// Hexagon 백엔드인지 확인
LM_GGML_BACKEND_API bool lm_ggml_backend_is_hexagon(lm_ggml_backend_t backend);

// 백엔드 레지스트리 반환 (싱글톤, 진입점)
LM_GGML_BACKEND_API lm_ggml_backend_reg_t lm_ggml_backend_hexagon_reg(void);
```

### 8.1 진입점: lm_ggml_backend_hexagon_reg() (줄 3209-3234)

```cpp
lm_ggml_backend_reg_t lm_ggml_backend_hexagon_reg(void) {
    static bool initialized = false;
    static lm_ggml_backend_reg reg = {
        .api_version = LM_GGML_BACKEND_API_VERSION,
        .iface       = lm_ggml_backend_hexagon_reg_i,
        .context     = NULL
    };

    {
        static std::mutex mutex;
        std::lock_guard<std::mutex> lock(mutex);
        if (!initialized) {
            auto nErr = htpdrv_init();       // 1. 드라이버 로드
            if (nErr != AEE_SUCCESS) { return NULL; }
            lm_ggml_hexagon_init(&reg);      // 2. 백엔드 초기화
        }
        initialized = true;
    }
    return &reg;
}
```

```cpp
// 줄 3234: 동적 라이브러리 진입점 매크로
LM_GGML_BACKEND_DL_IMPL(lm_ggml_backend_hexagon_reg)
```

### 8.2 ggml 백엔드 시스템에 의해 호출되는 함수 체인

```
lm_ggml_backend_hexagon_reg()
  ├─ htpdrv_init()                         → 드라이버 로드
  └─ lm_ggml_hexagon_init()                → 환경변수 파싱 + 레지스트리 생성
      └─ lm_ggml_hexagon_registry()         → 세션/디바이스 생성
          └─ lm_ggml_hexagon_session()       → DSP 연결

[ggml이 호출하는 함수들]
  reg_get_device_count()                    → opt_ndev 반환
  reg_get_device(index)                     → &devices[index]
  device_get_props()                        → 속성 반환
  device_supports_op(op)                    → 연산 지원 판단
  device_get_buffer_type()                  → buffer_type 반환
  get_proc_address("...extra_bufts")        → repack_buffer_type 반환
  device_init()                             → backend 인스턴스 생성
    ├─ backend.graph_optimize(graph)        → 그래프 최적화
    ├─ backend.graph_compute(graph)         → 그래프 실행
    │   ├─ dispatch_op() × N               → DSP에 요청 전송
    │   └─ flush()                          → 응답 수집
    └─ backend.synchronize()                → 동기화
```

---

## 9. 데이터 흐름 요약

### 9.1 모델 로딩 시

```
1. ggml이 텐서 할당 요청
2. 양자화 가중치(Q4_0, Q8_0, MXFP4) → repack_buffer_type으로 할당
   - rpcmem_alloc2()로 공유 메모리 할당
   - rpcmem_to_fd()로 FD 획득
3. set_tensor() 호출 시 리패킹 수행
   - Q4_0 → Q4x4x2 (HVX 최적 레이아웃)
   - Q8_0 → Q8x4x2
   - MXFP4 → MXFP4x4x2
4. init_tensor() 호출 시 fastrpc_mmap() → DSP에 메모리 매핑
5. 활성화/임시 텐서 → buffer_type으로 할당 (is_host=true)
```

### 9.2 추론 실행 시

```
1. graph_optimize()
   - 퓨전 가능한 노드 묶기
   - 같은 src1 MUL_MAT 재정렬 (VTCM 재사용)

2. graph_compute()
   - 각 노드에 대해:
     a. 연산별 init_*_req() 함수로 htp_general_req 구성
     b. dspqueue_buffer[]에 텐서 참조 (FD + offset + size + 캐시 플래그) 설정
     c. sess->enqueue()로 dspqueue_write() 호출 (비동기)
     d. op_pending++ (원자적)
   - 마지막 노드: HTP_OPFLAGS_EARLY_WAKEUP 설정

3. flush()
   - while (op_pending):
     - dspqueue_read()로 htp_general_rsp 수신
     - 상태 확인 (HTP_STATUS_OK)
     - 프로파일링 데이터 수집
     - op_pending-- (원자적)
```

### 9.3 핵심 최적화 메커니즘

1. **비동기 파이프라인**: `dspqueue_write()`는 비동기. 여러 연산을 연속 전송하고 마지막에 일괄 수집.
2. **src1 양자화 재사용**: 연속된 MUL_MAT이 같은 src1을 사용하면 DSP VTCM에서 양자화 결과 재사용 (`SKIP_QUANTIZE` 플래그).
3. **그래프 재정렬**: 같은 src1을 공유하는 MUL_MAT를 연속 배치하여 2번 최적화 극대화.
4. **호스트 버퍼**: `opt_hostbuf=1`일 때 활성화 텐서는 CPU에서도 직접 접근 가능 → CPU 폴백이 별도 복사 없이 가능.
5. **상수 버퍼 캐시 관리**: 가중치 텐서는 `DSPQBUF_TYPE_CONSTANT`로 캐시 관리 오버헤드 제거.
6. **EARLY_WAKEUP**: 마지막 연산에 조기 깨우기 플래그를 설정하여 호스트 깨우기 지연 최소화.
7. **퓨전**: ADD+MUL, RMS_NORM+MUL 등 연속 연산을 ggml 프레임워크 수준에서 퓨전 가능하도록 지원.

---

## 부록: 파일 간 의존 관계

```
ggml-hexagon.cpp (3,234줄) - 핵심 백엔드
  ├─ includes: ggml-backend-impl.h, ggml-common.h, ggml-hexagon.h,
  │            ggml-impl.h, ggml-quants.h
  ├─ includes: op-desc.h (디버그 포맷팅)
  ├─ includes: htp-msg.h (메시지 프로토콜, htp/ 하위)
  ├─ includes: htp_iface.h (IDL 생성 스텁)
  ├─ includes: htp-drv.h (드라이버 API)
  ├─ SDK: AEEStdErr.h, dspqueue.h, rpcmem.h
  └─ 사용: htpdrv_init(), get_hex_arch_ver(), get_domain()

htp-drv.cpp (418줄) - 드라이버 동적 로딩
  ├─ includes: htp-drv.h, ggml-impl.h, libdl.h
  ├─ includes: domain.h (SDK)
  └─ 내보냄: htpdrv_init(), get_domain(), get_hex_arch_ver()

htp-drv.h (122줄) - 드라이버 인터페이스 헤더
  ├─ includes: AEEStdErr.h, rpcmem.h, remote.h, dspqueue.h
  └─ 정의: HTPDRV_API, DSPQUEUE_TIMEOUT, weak references

htp-utils.c (455줄) - DSP 기능 유틸리티
  ├─ includes: ggml-backend-impl.h, ggml-common.h, ggml-hexagon.h,
  │            ggml-impl.h, htp-utils.h
  └─ (주로 DSP 측 빌드에서 사용)

htp-utils.h (222줄) - DSP 기능 유틸리티 헤더
  └─ includes: AEEStdErr.h, remote.h, rpcmem.h

htp/htp-msg.h (155줄) - 호스트/DSP 공유 메시지 프로토콜
  └─ depends: ggml-common.h (QK4_0, QK8_0, block_q4_0 등)

op-desc.h (153줄) - 연산 디스크립터
  └─ includes: ggml-backend-impl.h, ggml-common.h

ggml-hexagon.h (20줄) - 공개 API 헤더
  └─ includes: ggml.h, ggml-backend.h
```
