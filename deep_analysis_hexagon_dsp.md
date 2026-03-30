# Hexagon DSP (HTP) 소스코드 심층 분석 보고서

## 개요

이 보고서는 `cui-llama.rn/cpp/ggml-hexagon/htp/` 디렉토리에 위치한 Qualcomm Hexagon DSP용 NPU 커널 코드를 심층 분석한다. 이 코드는 Hexagon SDK 툴체인(hexagon-clang)으로 크로스 컴파일되어 Snapdragon SoC의 Hexagon DSP에서 실행되며, LLM 추론의 핵심 연산(행렬 곱셈, Flash Attention, Softmax, RoPE 등)을 HVX(Hexagon Vector eXtension) SIMD 인트린식을 사용하여 가속한다.

**분석 대상**: 14개 소스 파일, 총 약 600KB
**아키텍처**: Hexagon V68+ (HVX 128-byte 벡터, QF32/QF16 확장, UDMA 엔진)

---

## 1. DSP 초기화 흐름

### 1.1 FastRPC IDL 인터페이스 (`htp_iface.idl`, 줄 9-14)

```c
interface htp_iface : remote_handle64 {
    AEEResult start(in uint32 sess_id, in uint64 dsp_queue_id, in uint32 n_hvx);
    AEEResult stop();
    AEEResult enable_etm();
    AEEResult disable_etm();
};
```

호스트(CPU) 측에서 FastRPC를 통해 DSP의 `htp_iface_open`, `htp_iface_start`, `htp_iface_stop`, `htp_iface_close`를 호출한다. `remote_handle64`를 상속하므로 `open`/`close`는 자동 생성된다.

### 1.2 `htp_iface_open()` (`main.c`, 줄 28-100)

DSP 세션의 진입점. 수행 단계:

1. **컨텍스트 할당** (줄 29-35): `struct htp_context`를 `calloc`으로 할당하고 핸들로 반환
2. **FARF 로깅 활성화** (줄 41): `HAP_setFARFRuntimeLoggingParams(0xffff, NULL, 0)`
3. **전원 설정 - Client Class** (줄 44-53): `HAP_POWER_COMPUTE_CLIENT_CLASS`로 설정
4. **전원 설정 - DCVS v3** (줄 55-83):
   - `HAP_DCVS_V2_PERFORMANCE_MODE`로 DCVS 모드 설정
   - 버스/코어 파라미터 모두 `HAP_DCVS_VCORNER_MAX`으로 최대 클럭
   - 슬립 비활성화 (`sleep_disable = TRUE`)
   - **HVX 전원 ON** (`HAP_power_set_HVX`, `power_up = TRUE`)
5. **HMX 전원 ON** (줄 85-97): `HAP_power_set_HMX` (Hexagon Matrix eXtension, HMX는 최신 아키텍처)

핵심: 모든 전원 코너를 MAX로 설정하여 최대 성능 모드에서 동작한다.

### 1.3 `htp_iface_start()` (`main.c`, 줄 249-314)

세션 시작. 수행 단계:

1. **DSP Queue 임포트** (줄 262-266): CPU에서 생성한 `dspqueue`를 DSP 측에서 임포트. 패킷 콜백(`htp_packet_callback`)과 에러 콜백(`htp_error_callback`) 등록
2. **스레드 정보 기록** (줄 273-274): 현재 스레드 ID와 우선순위 저장
3. **VTCM 할당** (줄 277-281): `vtcm_alloc(ctx)` 호출
4. **HVX 유닛 수 결정** (줄 283-296):
   ```c
   uint32_t hw_nhvx = (qurt_hvx_get_units() >> 8) & 0xFF;
   ```
   하드웨어 HVX 유닛 수를 쿼리하고, `n_hvx` 파라미터, 최대 하드웨어 스레드 수, `HTP_MAX_NTHREADS(10)` 중 최소값 사용
5. **DMA 큐 생성** (줄 298-301): 각 스레드마다 용량 64의 DMA 큐 생성
6. **워커 풀 초기화** (줄 303-308): `worker_pool_init(&ctx->worker_pool, n_hvx)`

### 1.4 `htp_iface_stop()` (`main.c`, 줄 316-347)

세션 종료:
1. `dspqueue_close()` - 콜백 완료 대기 포함
2. `worker_pool_release()` - 워커 스레드 종료
3. 각 스레드의 DMA 큐 삭제
4. `vtcm_free()` - VTCM 해제

---

## 2. 메시지 프로토콜 (`htp-msg.h`)

### 2.1 Op 코드 (`htp-msg.h`, 줄 46-72)

```c
enum htp_op {
    HTP_OP_MUL = 0,        // 이항 곱셈
    HTP_OP_ADD = 1,        // 이항 덧셈
    HTP_OP_SUB = 2,        // 이항 뺄셈
    HTP_OP_DIV = 3,        // 이항 나눗셈
    HTP_OP_MUL_MAT,        // 행렬 곱셈
    HTP_OP_MUL_MAT_ID,     // 행렬 곱셈 (MoE용 ID 기반)
    HTP_OP_RMS_NORM,        // RMS Normalization
    HTP_OP_UNARY_SILU,      // SiLU 활성화
    HTP_OP_UNARY_GELU,      // GELU 활성화
    HTP_OP_GLU_SWIGLU,      // SwiGLU (Gated Linear Unit)
    HTP_OP_GLU_SWIGLU_OAI,  // SwiGLU OpenAI 변형
    HTP_OP_GLU_GEGLU,       // GeGLU
    HTP_OP_SOFTMAX,         // Softmax
    HTP_OP_ADD_ID,          // ADD with ID (MoE용)
    HTP_OP_ROPE,            // Rotary Position Embedding
    HTP_OP_FLASH_ATTN_EXT,  // Flash Attention
    HTP_OP_SET_ROWS,        // 행 설정
    HTP_OP_GET_ROWS,        // 행 추출
    HTP_OP_SCALE,           // 스칼라 스케일링
    HTP_OP_CPY,             // 텐서 복사
    HTP_OP_ARGSORT,         // 인자 정렬
    HTP_OP_SQR,             // 제곱
    HTP_OP_SQRT,            // 제곱근
    HTP_OP_SUM_ROWS,        // 행 합계
    INVALID
};
```

총 **24개 연산**을 지원한다.

### 2.2 데이터 타입 (`htp-msg.h`, 줄 34-43)

```c
enum htp_data_type {
    HTP_TYPE_F32   = 0,
    HTP_TYPE_F16   = 1,
    HTP_TYPE_Q4_0  = 2,
    HTP_TYPE_Q8_0  = 8,
    HTP_TYPE_I32   = 26,
    HTP_TYPE_I64   = 27,
    HTP_TYPE_MXFP4 = 39,   // MX FP4 (Microsoft MXFP 형식)
};
```

`lm_ggml_type`과 값이 일치해야 하며, ggml.h를 직접 포함하지 않고 별도 정의한다.

### 2.3 요청/응답 구조체

**요청 (`htp_general_req`, 줄 126-140)**:
```c
struct htp_general_req {
    uint32_t op;
    int32_t  op_params[HTP_MAX_OP_PARAMS / sizeof(int32_t)]; // 16개 int32
    uint32_t flags;
    struct htp_tensor src0;  // 입력 텐서 0
    struct htp_tensor src1;  // 입력 텐서 1
    struct htp_tensor src2;  // 입력 텐서 2
    struct htp_tensor src3;  // 입력 텐서 3 (Flash Attn mask)
    struct htp_tensor src4;  // 입력 텐서 4 (Flash Attn sinks)
    struct htp_tensor dst;   // 출력 텐서
};
```

**응답 (`htp_general_rsp`, 줄 142-149)**:
```c
struct htp_general_rsp {
    uint32_t op;           // 연산 코드
    uint32_t status;       // HTP_STATUS_OK 등
    uint32_t prof_usecs;   // 마이크로초 단위 실행 시간
    uint32_t prof_cycles;  // CPU 사이클 수
    uint32_t prof_pkts;    // 명령 패킷 수
    uint8_t  unused[44];   // 64바이트 정렬용 패딩
};
```

**텐서 기술자 (`htp_tensor`, 줄 117-122)**:
```c
struct htp_tensor {
    uint32_t data;             // 메시지에서는 버퍼 오프셋, DSP에서는 데이터 포인터
    uint32_t type;             // htp_data_type
    uint32_t ne[HTP_MAX_DIMS]; // 차원별 요소 수 (4D)
    uint32_t nb[HTP_MAX_DIMS]; // 차원별 바이트 스트라이드
};
```

### 2.4 Op 플래그 (`htp-msg.h`, 줄 17-21)

```c
HTP_OPFLAGS_SKIP_QUANTIZE = (1 << 0),  // 동적 양자화 건너뛰기 (양자화된 텐서 재사용)
HTP_OPFLAGS_SKIP_COMPUTE  = (1 << 1),  // 계산 건너뛰기 (프로파일링용)
HTP_OPFLAGS_EARLY_WAKEUP  = (1 << 2)   // 조기 깨우기 알림 전송
```

---

## 3. 패킷 처리: `htp_packet_callback()` (`main.c`, 줄 966-1150)

### 3.1 처리 흐름

```
while (1) {
    dspqueue_read_noblock() → 패킷 읽기 (큐가 빌 때까지 반복)
    → 요청 크기 검증 (sizeof(htp_general_req))
    → 조기 깨우기 처리 (HTP_OPFLAGS_EARLY_WAKEUP)
    → switch(req.op) 분기
}
```

**핵심 설계**: 콜백당 하나의 패킷만 처리하는 것이 아니라, `while(1)` 루프로 큐의 모든 패킷을 소비한다. 이는 CPU 대기 시간을 최소화하고 DSP를 최대한 바쁘게 유지하기 위함이다.

### 3.2 switch문 전체 경로 (`main.c`, 줄 1012-1148)

| Op 코드 | 버퍼 수 | 처리 함수 | 핵심 함수 |
|---------|--------|----------|----------|
| `HTP_OP_MUL_MAT` | 3 | `proc_matmul_req()` | `op_matmul()` |
| `HTP_OP_MUL_MAT_ID` | 4 | `proc_matmul_id_req()` | `op_matmul_id()` |
| `HTP_OP_MUL/ADD/SUB/DIV` | 3 | `proc_binary_req()` | `op_binary()` |
| `HTP_OP_RMS_NORM/SCALE` | 2 | `proc_unary_req()` | `op_unary()` |
| `HTP_OP_SQR/SQRT` | 2 | `proc_unary_req()` | `op_unary()` |
| `HTP_OP_SUM_ROWS` | 2 | `proc_sum_rows_req()` | `op_sum_rows()` |
| `HTP_OP_UNARY_SILU/GELU` | 2 | `proc_activations_req()` | `op_activations()` |
| `HTP_OP_GLU_SWIGLU/SWIGLU_OAI/GEGLU/SOFTMAX` | 2 or 3 | `proc_activations_req()` | softmax이면 `op_softmax()`, 아니면 `op_activations()` |
| `HTP_OP_ADD_ID` | 4 | `proc_add_id_req()` | `op_binary()` |
| `HTP_OP_ROPE` | 3 or 4 | `proc_rope_req()` | `op_rope()` |
| `HTP_OP_FLASH_ATTN_EXT` | 4-6 | `proc_flash_attn_ext_req()` | `op_flash_attn_ext()` |
| `HTP_OP_SET_ROWS` | 3 | `proc_set_rows_req()` | `op_set_rows()` |
| `HTP_OP_GET_ROWS` | 3 | `proc_get_rows_req()` | `op_get_rows()` |
| `HTP_OP_CPY` | 2 | `proc_cpy_req()` | `op_cpy()` |
| `HTP_OP_ARGSORT` | 2 | `proc_argsort_req()` | `op_argsort()` |

### 3.3 공통 처리 패턴 (예: `proc_matmul_req`, 줄 401-441)

모든 `proc_*_req` 함수는 동일한 패턴을 따른다:

1. **응답 버퍼 설정**: 출력 버퍼에 `FLUSH_SENDER | INVALIDATE_RECIPIENT` 플래그 (DSP 캐시 플러시 + CPU 캐시 무효화)
2. **Op 컨텍스트 구성**: `htp_ops_context` 구조체에 텐서 메타데이터와 데이터 포인터 설정
3. **데이터 포인터 업데이트**: `bufs[N].ptr`로 실제 DSP 주소 반영
4. **프로파일링 시작**: `profile_start()`
5. **VTCM 획득 → 연산 실행 → VTCM 해제**
6. **프로파일링 종료 → 응답 전송**: `send_htp_rsp()`

---

## 4. MatMul 커널 심층 분석 (`matmul-ops.c`, 2596줄)

이 파일은 전체 코드베이스에서 가장 큰 파일(123KB)로, LLM 추론의 핵심인 행렬 곱셈을 구현한다.

### 4.1 내부 데이터 포맷

DSP 내부에서는 표준 ggml 양자화 포맷 대신, HVX에 최적화된 "평탄화(flattened)" 포맷을 사용한다:

- **q4x4x2** (`QK_Q4_0x4x2 = 256`): Q4_0 블록 4개를 묶어 양자값(quants)을 먼저, 스케일(scales)을 뒤에 배치
- **q8x4x2** (`QK_Q8_0x4x2 = 256`): Q8_0 블록 4개를 같은 방식으로 배치
- **mxfp4x4x2** (`QK_MXFP4x4x2 = 256`): MXFP4 블록 4개를 같은 방식으로 배치

이 포맷은 양자값(quants)과 스케일(scales)을 분리하여 HVX 벡터 로드의 효율성을 극대화한다.

**q8x4x2 행 크기 계산** (`matmul-ops.c`, 줄 73-78):
```c
static inline size_t q8x4x2_row_size(uint32_t ne) {
    const uint32_t qk = QK_Q8_0x4x2;
    const uint32_t nb = (ne + qk - 1) / qk;
    return hex_round_up(ne + nb * 8 * sizeof(__fp16), 128);
}
```
양자값(ne 바이트) + 스케일(블록당 8개 fp16) 을 128바이트 정렬로 반올림한다.

### 4.2 vec_dot 커널 변형

MatMul 커널은 세 종류의 vec_dot 함수를 데이터 타입별로 제공한다:

| 소스 타입 | 1x1 함수 | 2x1 함수 | 2x2 함수 |
|----------|---------|---------|---------|
| Q4_0 | `vec_dot_q4x4x2_q8x4x2_1x1` (줄 227) | `vec_dot_q4x4x2_q8x4x2_2x1` (줄 302) | `vec_dot_q4x4x2_q8x4x2_2x2` (줄 396) |
| Q8_0 | `vec_dot_q8x4x2_q8x4x2_1x1` (줄 526) | `vec_dot_q8x4x2_q8x4x2_2x1` (줄 601) | `vec_dot_q8x4x2_q8x4x2_2x2` (줄 695) |
| MXFP4 | `vec_dot_mxfp4x4x2_q8x4x2_1x1` (줄 825) | `vec_dot_mxfp4x4x2_q8x4x2_2x1` (줄 930) | `vec_dot_mxfp4x4x2_q8x4x2_2x2` (줄 1060) |
| F16 (정렬) | `vec_dot_f16_f16_aa_1x1` (줄 1230) | `vec_dot_f16_f16_aa_2x1` (줄 1260) | `vec_dot_f16_f16_aa_2x2` (줄 1302) |
| F16 (비정렬) | `vec_dot_f16_f16_uu_1x1` (줄 1378) | — | — |
| F16-F32 | `vec_dot_f16_f32_uu_1x1` (줄 1408) | — | — |

**타일링 전략**:
- **1x1**: 단일 src0 행 × 단일 src1 열
- **2x1**: 2개 src0 행 × 1개 src1 열 (주 경로: matvec에서 사용)
- **2x2**: 2개 src0 행 × 2개 src1 열 (최대 데이터 재사용, matmul에서 사용)

### 4.3 핵심 HVX 인트린식 패턴

#### 4.3.1 Q4_0 디코딩 (`hvx_vec_load_q4x4x8`, 줄 80-112)

```c
HVX_Vector v0_1 = vptr[0];  // 128바이트 = 256 nybbles
const HVX_Vector mask_h4 = Q6_Vb_vsplat_R(0x0F);
const HVX_Vector i8 = Q6_Vb_vsplat_R(8);

HVX_Vector v0 = Q6_V_vand_VV(v0_1, mask_h4);  // 하위 4비트
HVX_Vector v1 = Q6_Vub_vlsr_VubR(v0_1, 4);    // 상위 4비트
v0 = Q6_Vb_vsub_VbVb(v0, i8);                  // uint4 → int4 (x - 8)
```

4비트 양자값을 마스킹과 시프트로 분리한 후, 8을 빼서 부호 있는 정수로 변환한다.

#### 4.3.2 MXFP4 디코딩 (`hvx_vec_load_mxfp4x4x8`, 줄 114-145)

```c
const HVX_Vector lut = *(const HVX_Vector *) kvalues_mxfp4_lut;
v0 = Q6_Vb_vlut32_VbVbI(v0, lut, 0);  // LUT로 디코딩
```

Q4_0과 달리 LUT(`kvalues_mxfp4_lut`)를 사용하여 FP4 값을 정수로 변환한다. LUT 값은 `{0,0,1,0,2,0,3,0,4,0,6,0,8,0,12,0, ...}` 형태로, MXFP4의 비선형 양자화 레벨을 반영한다.

#### 4.3.3 Reduce-Multiply (`hvx_vec_rmpy_x8_n`, 줄 169-213)

1024개의 int8 × int8 원소를 곱하여 32개의 int32 누적값으로 줄이는 핵심 함수:

```c
// 8개 HVX 벡터 쌍의 바이트 단위 곱셈-누적
r0 = Q6_Vw_vrmpy_VbVb(x.v[0], y.v[0]);  // 128바이트 → 32×int32
r1 = Q6_Vw_vrmpy_VbVb(x.v[1], y.v[1]);  // ...

// 트리 리덕션: 8개 → 4개 → 2개 → 1개 벡터
p0 = Q6_W_vdeal_VVR(r1, r0, -4);   // 인터리브 해제
r0 = Q6_Vw_vadd_VwVw(Q6_V_lo_W(p0), Q6_V_hi_W(p0)); // 쌍끼리 합산
// ... 3단계 더 반복하여 최종 1개 벡터로 축소
```

`Q6_Vw_vrmpy_VbVb`는 4바이트씩 곱하여 int32로 누적하는 HVX 인트린식이다. `Q6_W_vdeal_VVR(..., -4)`는 짝수/홀수 32비트 원소를 분리하여 리덕션을 수행한다.

#### 4.3.4 전체 내적 파이프라인 (Q4_0 1x1, 줄 227-300)

```
1. 양자값 로드:    hvx_vec_load_q4x4x8() / hvx_vec_load_q8x4x8()
2. 정수 내적:      Q6_Vw_vrmpy_VbVb() → int32 누적
3. int32→float:   Q6_Vsf_equals_Vw()
4. 스케일 로드:    Q6_Vh_vshuff_Vh() (fp16 스케일 재배열)
5. 스케일 곱셈:    Q6_Wqf32_vmpy_VhfVhf() (fp16×fp16→qf32)
6. 최종 곱셈:      Q6_Vqf32_vmpy_VsfVsf() (float×float→qf32)
7. 누적:          Q6_Vqf32_vadd_Vqf32Vsf()
8. 벡터 리덕션:   hvx_vec_reduce_sum_f32()
```

#### 4.3.5 MXFP4 스케일 변환 (줄 866-879)

MXFP4는 e8m0 형식의 공유 지수(shared exponent)를 사용한다:

```c
// uint8 e8m0 → uint32로 확장
r0_d = Q6_V_vdelta_VV(r0_d, expand);        // 바이트 확장
r0_d = Q6_V_vand_VV(r0_d, e8m0_mask);       // 마스킹
r0_d = Q6_Vw_vasl_VwR(r0_d, 23);            // 23비트 좌측 시프트 → IEEE754 지수 필드

// Q8 스케일은 fp16 → fp32 + 0.5 스케일링 (e8m0 halving)
HVX_Vector half = Q6_Vh_vsplat_R(0x3800);   // 0.5 in fp16
vy_d = Q6_V_lo_W(Q6_Wqf32_vmpy_VhfVhf(Q6_Vh_vshuff_Vh(vy_d), half));
```

e8m0 바이트를 IEEE754 float의 지수 필드 위치(비트 23)로 시프트하여 직접 `2^exponent` 값을 생성하는 **비트 트릭**이다.

### 4.4 MatMul 실행 경로

#### 4.4.1 `op_matmul()` 진입점 (줄 2358-2492)

```
1. 텐서 프리앰블 (ne, nb 추출)
2. src0_nrows_per_thread 계산 (짝수로 반올림)
3. 데이터 타입별 경로 결정:
   a. F16 → VTCM 적합 여부 확인 → 최적 f16-f16 또는 폴백 f16-f32/f16-f16 (DDR)
   b. Q4_0/Q8_0/MXFP4 → htp_mminit_vec_dot()로 vec_dot 함수 포인터 설정
4. VTCM 스크래치패드 크기 계산 및 할당
5. 동적 양자화 실행 (src1 → q8x4x2 변환)
6. MatMul 워커 실행
```

#### 4.4.2 F16 경로 결정 로직 (줄 2384-2445)

```c
if (src0->type == HTP_TYPE_F16) {
    // VTCM에 전체 src1이 들어가는지 확인
    if (!is_batched && !is_permuted && f16_total_size <= octx->ctx->vtcm_size) {
        // 최적 경로: src1 전체를 VTCM에 유지
        quant_job_func = (src1->type == HTP_TYPE_F32) ? quantize_f32_f16 : quantize_f16_f16;
        matmul_job_func = src1_nrows > 1 ? matmul_2d : matvec_2d;
    } else {
        // 폴백: DDR에서 직접 읽기, matmul_4d 사용 (4D 브로드캐스팅 지원)
        matmul_job_func = matmul_4d;
    }
}
```

#### 4.4.3 vec_dot 함수 선택 (`htp_mminit_vec_dot`, 줄 2307-2330)

```c
switch (type) {
    case HTP_TYPE_Q4_0:  // q4x4x2 × q8x4x2
    case HTP_TYPE_Q8_0:  // q8x4x2 × q8x4x2
    case HTP_TYPE_MXFP4: // mxfp4x4x2 × q8x4x2
}
```

**모든 양자화 타입에서 src1(활성화)은 q8x4x2로 동적 양자화된다.**

### 4.5 MatMul 워커 함수들

#### 4.5.1 `matvec_2d()` (줄 1694-1774) - 단일 벡터 × 행렬

src1이 1행일 때 사용. DMA로 src0을 2행씩 VTCM으로 프리페치하여 2x1 vec_dot 호출:

```c
for (ir0 = src0_start_row; ir0 < src0_end_row_x2; ir0 += 2) {
    const uint8_t * ss0 = dma_queue_pop(dma_queue).dst;   // DMA 완료 대기
    mmctx->vec_dot_2x1(ne00, &tmp[ir0], ss0, ss0 + src0_stride, src1_col);
    // 다음 블록 DMA 프리페치
    dma_queue_push_ddr_to_vtcm(dma_queue, ...);
}
```

#### 4.5.2 `matmul_2d()` (줄 1594-1691) - 다중 벡터 × 행렬

src1이 2행 이상일 때 사용. src1 전체가 VTCM에 있고, src0을 DMA로 가져와 2x2 타일링:

```c
for (ir0 = src0_start_row; ir0 < src0_end_row_x2; ir0 += 2) {
    const uint8_t * ss0 = dma_queue_pop(dma_queue).dst;
    // src1 열을 2개씩 처리 (2×2 타일)
    for (ir1 = 0; ir1 + 1 < src1_nrows; ir1 += 2) {
        mmctx->vec_dot_2x2(ne00, &dst_row0[ir0], &dst_row1[ir0],
                           ss0, ss0 + src0_stride, src1_col0, src1_col1);
    }
    // 남은 1개 처리 (2×1 폴백)
}
```

#### 4.5.3 `matmul_4d()` (줄 1514-1591) - 4D 텐서 브로드캐스팅

F16 폴백 경로에서 사용. DDR에서 직접 읽고, `fastdiv`로 4D 인덱스 계산:

```c
for (iir1 = ir1_start; iir1 < ir1_end; iir1 += blck_1) {
    for (iir0 = ir0_start; iir0 < ir0_end; iir0 += blck_0) {
        // 64×64 블록 타일링
        for (ir0 = iir0; ir0 < ir0_block_end; ir0++) {
            mmctx->vec_dot_1x1(ne00, &dst_col[ir0], src0_row, src1_col);
        }
    }
}
```

### 4.6 동적 양자화

#### 4.6.1 `quantize_f32_q8x4x2()` (줄 2172-2217)

워커 함수. 각 스레드가 src1의 행 범위를 담당:

```c
for (i = ir_first; i < ir_last; ++i) {
    hex_l2fetch(src_data, src_row_size, src_row_size, 2);  // L2 프리페치
    hvx_copy_f32_aa(tmp_data, src_data, ne0);               // 정렬된 복사
    quantize_row_f32_q8x4x2((float *) tmp_data, dst_data, ne0); // 양자화
}
```

#### 4.6.2 `quantize_block_f32_q8x1()` (줄 1995-2052)

32원소 블록의 F32→Q8 양자화:

```
1. HVX reduce max: 각 블록의 max(abs(x)) 계산
2. 스케일 = max / 127.0 (fp16)
3. 역수 계산: hvx_vec_inverse_f16()
4. 입력 / 스케일
5. fp16 → int16 반올림: hvx_vec_i16_from_hf_rnd_sat()
6. int16 → int8 포화: Q6_Vb_vpack_VhVh_sat()
```

### 4.7 MoE용 MatMul ID

#### `op_matmul_id()` (줄 2494-2595)

MoE(Mixture of Experts) 모델 지원. `src2`가 전문가 ID 텐서:

1. 전문가별 행 카운트 및 매핑 테이블을 VTCM에 구성
2. `matmul_id()` 또는 `matvec_id()` 워커 함수로 실행
3. 각 전문가에 대해 해당 src0 슬라이스만 로드하여 곱셈

---

## 5. Flash Attention 커널 (`flash-attn-ops.c`, 667줄)

### 5.1 지원 타입

```c
if ((q->type != HTP_TYPE_F16 && q->type != HTP_TYPE_F32) ||
     k->type != HTP_TYPE_F16 || v->type != HTP_TYPE_F16) {
    return HTP_STATUS_NO_SUPPORT;
}
```

Q는 F16 또는 F32, K와 V는 반드시 F16이어야 한다.

### 5.2 블록 기반 처리 (`flash_attn_ext_f16_thread`, 줄 253-572)

**블록 크기**: `FLASH_ATTN_BLOCK_SIZE = 128` (줄 195)

블록별 처리 흐름:

```
for each query row (ir):
    1. Q 행 DMA 프리페치 → VTCM
    2. Q가 F32이면 F16으로 인플레이스 변환
    3. 처음 2개 블록 K/V/M DMA 프리페치

    for each block (ib):
        4. DMA 완료 대기 (K, V, Mask)
        5. 32개씩 배치로 스코어 계산:
           - Q·K 내적 (hvx_dot_f16_f16_aa_rx2로 2개씩)
           - Softcap 적용 (hvx_vec_tanh_f32)
           - Mask 적용 (F16→F32 변환 + slope)
        6. Online Softmax 업데이트:
           - M_new = max(M_old, block_max)
           - 이전 누적값 스케일링 (exp(M_old - M_new))
           - P = exp(scores - M_new)
           - V 가중 누적 (hvx_mad_f32_f16_aa_rx2로 2행씩)
        7. 다음+1 블록 DMA 시작 (더블 버퍼링)

    8. Attention Sinks 처리
    9. 최종 정규화: VKQ32 /= S
    10. 결과 저장 (F32 또는 F16)
```

### 5.3 핵심 최적화 기법

1. **더블 버퍼링 DMA**: K/V/M 블록을 2개씩 프리페치하여 DMA와 연산을 오버랩 (줄 357-379, 510-528)
2. **2행 배치 내적**: `hvx_dot_f16_f16_aa_rx2`로 Q×K 내적을 2개씩 동시 계산 (줄 409)
3. **2행 배치 MAD**: `hvx_mad_f32_f16_aa_rx2`로 V 누적을 2행씩 처리 (줄 459)
4. **Online Softmax**: 블록 단위로 max와 sum을 점진적으로 업데이트 (줄 436-465)
5. **ALiBi 지원**: `slope` = `pow(m0, h+1)` 또는 `pow(m1, 2*(h-n_head_log2)+1)` (줄 341)
6. **Logit Softcap**: `hvx_vec_tanh_f32()` 사용 (줄 416-419)

### 5.4 VTCM 레이아웃 (줄 637-659)

```
[Q spad] [K spad ×2] [V spad ×2] [Mask spad ×2] [VKQ32 acc]
  per-thread  per-thread  per-thread  per-thread    per-thread
```

각 스레드가 독립적인 VTCM 영역을 사용하여 동기화 없이 병렬 처리한다.

---

## 6. 워커 풀 (`worker-pool.c`/`worker-pool.h`)

### 6.1 구조

```c
typedef struct worker_pool_s {
    worker_pool_job_t job[MAX_NUM_WORKERS];      // 작업 기술자 (최대 10)
    qurt_thread_t     thread[MAX_NUM_WORKERS];   // QuRT 스레드 ID
    worker_context_t  context[MAX_NUM_WORKERS];   // 스레드별 컨텍스트
    void *            stack[MAX_NUM_WORKERS];     // 스택 포인터
    unsigned int      n_threads;

    atomic_uint seqn;         // 시퀀스 번호 (새 작업 감지)
    atomic_uint next_job;     // 다음 작업 인덱스
    atomic_uint n_pending;    // 대기 중 작업 수
    atomic_uint n_jobs;       // 현재 작업 수
    atomic_bool killed;       // 종료 플래그
} worker_pool_t;
```

### 6.2 작업 디스패치 패턴 (`worker_pool_run_jobs`, 줄 189-222)

```c
// 다른 워커들에게 작업 할당 (job[1]부터)
atomic_store(&me->next_job, 1);
atomic_store(&me->n_jobs, n);
atomic_store(&me->n_pending, n - 1);

// 워커 깨우기
atomic_fetch_add(&me->seqn, 1);
qurt_futex_wake(&me->seqn, n - 1);

// 메인 스레드가 job[0] 직접 실행
me->job[0].func(n, 0, me->job[0].data);

// 나머지 완료 대기 (스핀 루프)
while (atomic_load(&me->n_pending)) ;
```

**핵심 설계**:
- 메인 스레드가 `job[0]`을 직접 실행하여 스레드 생성 오버헤드 방지
- `qurt_futex_wait/wake`를 사용한 효율적 동기화
- 스택 크기: 32KB (`WORKER_THREAD_STACK_SZ = 2 * 16384`)
- 단일 메모리 블록에 스택과 컨트롤 구조체를 연속 할당

### 6.3 워커 메인 루프 (`worker_pool_main`, 줄 38-69)

```c
while (!atomic_load(&pool->killed)) {
    unsigned int seqn = atomic_load(&pool->seqn);
    if (seqn == prev_seqn) {
        qurt_futex_wait(&pool->seqn, prev_seqn);  // 대기
        continue;
    }
    prev_seqn = seqn;

    unsigned int i = atomic_fetch_add(&pool->next_job, 1);  // 작업 획득
    if (i >= n) continue;  // Spurious wakeup

    pool->job[i].func(n, i, pool->job[i].data);  // 실행
    atomic_fetch_sub(&pool->n_pending, 1);         // 완료 알림
}
```

---

## 7. VTCM 메모리 관리

### 7.1 VTCM 할당 (`vtcm_alloc`, `main.c`, 줄 202-236)

```c
unsigned int vtcm_size = 8 * 1024 * 1024;  // 8MB 기본값
HAP_compute_res_query_VTCM(0, &vtcm_size, NULL, NULL, NULL);  // 실제 크기 쿼리

compute_res_attr_t attr;
HAP_compute_res_attr_set_serialize(&attr, 0);     // 직렬화 비활성화
HAP_compute_res_attr_set_cache_mode(&attr, 1);    // 캐시 모드
HAP_compute_res_attr_set_vtcm_param_v2(&attr, vtcm_size, 0, vtcm_size);
HAP_compute_res_attr_set_release_callback(&attr, vtcm_release_callback, ctx);
HAP_compute_res_attr_set_hmx_param(&attr, 1);     // HMX 활성화

ctx->vtcm_base = (uint8_t *) vtcm_ptr;
ctx->vtcm_size = vtcm_size;  // 실제 할당 크기 (최대 8MB)
```

### 7.2 VTCM 획득/해제 프로토콜 (`vtcm_acquire/release`, 줄 142-200)

**우선순위 기반 VTCM 관리**:

```c
static int vtcm_acquire(struct htp_context * ctx) {
    if (!ctx->vtcm_valid) {
        // 1단계: 우선순위 상승하여 다른 세션에서 VTCM 회수
        qurt_thread_set_priority(qurt_thread_get_id(), ctx->thread_prio - 10);
        HAP_compute_res_acquire_cached(ctx->vtcm_rctx, 1000000);
        HAP_compute_res_release_cached(ctx->vtcm_rctx);

        // 2단계: 원래 우선순위로 재획득
        qurt_thread_set_priority(qurt_thread_get_id(), ctx->thread_prio);
        HAP_compute_res_acquire_cached(ctx->vtcm_rctx, 1000000);
        ctx->vtcm_valid = true;
    }
    ctx->vtcm_inuse = true;
    return 0;
}
```

**릴리스 콜백** (`vtcm_release_callback`, 줄 181-200):
```c
static int vtcm_release_callback(unsigned int rctx, void * state) {
    if (ctx->vtcm_inuse) {
        ctx->vtcm_needs_release = true;  // 연산 중이면 지연 해제
        return 0;
    }
    // 연산 중이 아니면 즉시 해제
    ctx->vtcm_valid = false;
    HAP_compute_res_release_cached(ctx->vtcm_rctx);
    return 0;
}
```

이 메커니즘은 다중 DSP 세션 간의 VTCM 공유를 지원한다.

### 7.3 각 커널의 VTCM 사용 패턴

**MatMul 스크래치패드 레이아웃**:
```
vtcm_base → [src0 spad: N행 × n_threads] → [src1 spad: 전체 행] → [dst spad: N행 × n_threads]
```

- `MM_SPAD_SRC0_NROWS = 16`: 스레드당 src0 프리페치 행 수
- `MM_SPAD_SRC1_NROWS = 16`: src1 블록 행 수 (4D 폴백)
- `MM_SPAD_DST_NROWS = 2`: 스레드당 dst 행 수

**Flash Attention 스크래치패드 레이아웃**:
```
vtcm_base → [Q spad] → [K spad ×2] → [V spad ×2] → [M spad ×2] → [VKQ32 acc]
```

K/V/M은 더블 버퍼링을 위해 2배 크기로 할당한다.

---

## 8. DMA 전송 (`hex-dma.c`/`hex-dma.h`)

### 8.1 DMA 큐 구조 (`hex-dma.h`, 줄 18-26)

```c
typedef struct {
    hexagon_udma_descriptor_type1_t * desc;  // 디스크립터 배열
    hexagon_udma_descriptor_type1_t * tail;  // 현재 체인의 마지막
    dma_ptr                         * dptr;  // dst/src 포인터 쌍
    uint32_t push_idx;
    uint32_t pop_idx;
    uint32_t capacity;
    uint32_t idx_mask;  // 순환 인덱스용 (capacity-1)
} dma_queue;
```

**순환 버퍼** 방식으로 구현되어 있으며, capacity는 2의 거듭제곱으로 강제된다.

### 8.2 DMA Push (`hex-dma.h`, 줄 62-108)

```c
static inline bool dma_queue_push(dma_queue * q, dma_ptr dptr,
                                  size_t dst_row_size, size_t src_row_size,
                                  size_t width, size_t nrows) {
    hexagon_udma_descriptor_type1_t * desc = &q->desc[q->push_idx];
    desc->desctype  = HEXAGON_UDMA_DESC_DESCTYPE_TYPE1;
    desc->dstbypass = 1;  // V73+: 캐시 바이패스
    desc->srcbypass = 1;
    desc->src       = (void *) dptr.src;
    desc->dst       = (void *) dptr.dst;
    desc->roiwidth  = width;     // 행당 전송 바이트
    desc->roiheight = nrows;     // 전송 행 수
    desc->srcstride = src_row_size;
    desc->dststride = dst_row_size;

    dmlink(q->tail, desc);  // 디스크립터 체이닝
    q->tail = desc;
}
```

**Type 1 디스크립터**: 2D ROI 전송 지원 (행 스트라이드가 다를 수 있음)

### 8.3 DMA Pop (`hex-dma.h`, 줄 127-150)

```c
static inline dma_ptr dma_queue_pop(dma_queue * q) {
    hexagon_udma_descriptor_type1_t * desc = &q->desc[q->pop_idx];
    // 완료 대기 (스핀 루프)
    while (1) {
        dmpoll();  // DMA 상태 폴링
        if (desc->dstate == HEXAGON_UDMA_DESC_DSTATE_COMPLETE) break;
    }
    return q->dptr[q->pop_idx++];
}
```

### 8.4 인라인 어셈블리 DMA 명령 (줄 34-48)

```c
static inline void dmstart(void * next) {
    asm volatile(" release(%0):at" : : "r"(next));  // 메모리 배리어
    asm volatile(" dmstart(%0)" : : "r"(next));      // DMA 시작
}

static inline void dmlink(void * cur, void * next) {
    asm volatile(" release(%0):at" : : "r"(next));
    asm volatile(" dmlink(%0, %1)" : : "r"(cur), "r"(next)); // 디스크립터 체이닝
}

static inline unsigned int dmpoll(void) {
    unsigned int ret = 0;
    asm volatile(" %0 = dmpoll" : "=r"(ret) : : "memory");  // DMA 상태 폴
    return ret;
}
```

### 8.5 DMA 편의 함수

```c
// DDR → VTCM (src_row_size를 width로 사용)
dma_queue_push_ddr_to_vtcm(q, dptr, dst_row_size, src_row_size, nrows);

// VTCM → DDR (dst_row_size를 width로 사용)
dma_queue_push_vtcm_to_ddr(q, dptr, dst_row_size, src_row_size, nrows);
```

---

## 9. 기타 커널

### 9.1 Softmax (`softmax-ops.c`)

**Online Softmax 구현**: `hvx_fast_softmax_f32()` (줄 142-189)

```
1. max 계산: Q6_Vsf_vmax_VsfVsf() + reduce
2. exp(x - max): hvx_vec_exp_f32()
3. sum 계산: hvx_vec_reduce_sum_f32()
4. 정규화: hvx_vec_inverse_f32() + Q6_Vqf32_vmpy_VsfVsf()
```

**ALiBi 지원**: slope 계산 (줄 279-288), mask 브로드캐스팅

### 9.2 RoPE (`rope-ops.c`)

두 가지 모드 지원:
- `HTP_ROPE_TYPE_NORMAL (0)`: 표준 rotary embedding
- `HTP_ROPE_TYPE_NEOX (2)`: NeoX 스타일 (반분할)

**HVX 최적화 (`hvx_rope_neox_f32_aa`, 줄 136-176)**:
```c
HVX_VectorPair vcos_sin = Q6_W_vdeal_VVR(v3, v2, -4);  // cos/sin 분리
HVX_Vector v4 = Q6_Vqf32_vsub_Vqf32Vqf32(vx0_c, vx1_s); // x0*cos - x1*sin
HVX_Vector v5 = Q6_Vqf32_vadd_Vqf32Vqf32(vx0_s, vx1_c); // x0*sin + x1*cos
```

**YaRN 스케일링**: `rope_cache_init()` (줄 85-120)에서 주파수 팩터와 보간/외삽 매개변수 처리

### 9.3 Binary Ops (`binary-ops.c`)

4가지 연산 (ADD/MUL/SUB/DIV) + 브로드캐스팅 지원. DMA 기반 블록 처리:
- 행 단위 DMA 프리페치
- HVX 벡터화된 원소별 연산
- 스칼라/벡터 혼합 경로

### 9.4 Unary Ops (`unary-ops.c`)

**RMS Norm** (`hvx_fast_rms_norm_f32`, 줄 63-80):
```c
// x² 합산
HVX_Vector v2 = Q6_Vqf32_vmpy_VsfVsf(v1, v1);
sum_v = Q6_Vqf32_vadd_Vqf32Vqf32(sum_v, v2);
// 리덕션 → 1/sqrt(mean + epsilon) → x * scale
```

**SCALE**: `op_params`에서 스케일 값 추출하여 원소별 곱셈

### 9.5 Activation Ops (`act-ops.c`)

- **SiLU**: `x * sigmoid(x)` (HVX sigmoid + 벡터 곱)
- **GELU**: 가우시안 에러 선형 유닛
- **SwiGLU**: `silu(x0) * x1` (게이트드 변형)
- **SwiGLU OAI**: OpenAI 변형
- **GeGLU**: `gelu(x0) * x1`

---

## 10. 빌드 설정

### 10.1 CMakeLists.txt

```cmake
project(ggml-htp C CXX ASM)
set(HTP_LIB ggml-htp-${DSP_VERSION})
add_library(${HTP_LIB} SHARED ...)  # 공유 라이브러리로 빌드
```

**컴파일 정의**:
- `NDEBUG` 또는 `HTP_DEBUG=1`
- `FP32_QUANTIZE_GROUP_SIZE=${GGML_HEXAGON_FP32_QUANTIZE_GROUP_SIZE}` (32/64/128)

`build_idl(htp_iface.idl ${HTP_LIB})`: IDL에서 `htp_iface_skel.c`를 자동 생성

### 10.2 cmake-toolchain.cmake

**컴파일러**: `hexagon-clang` / `hexagon-clang++`
**아키텍처 플래그**:
```
-mcpu=hexagon${V_ARCH} -m${V_ARCH} -mhvx=${V_ARCH} -fvectorize -Wall -Werror
-fno-zero-initialized-in-bss -G0 -fdata-sections -fpic
```

- `-G0`: 작은 데이터 섹션 비활성화 (모든 데이터를 일반 섹션에 배치)
- `-fpic`: 위치 독립 코드 (공유 라이브러리)
- `-mhvx=${V_ARCH}`: HVX 확장 활성화

**링커 플래그**: 공유 라이브러리용 PIC 빌드, `malloc/calloc/free/realloc/memalign` 래핑

**QURT RTOS 링크**:
- `libqurt.a` (QuRT 커널)
- `libc.a` (Hexagon C 라이브러리)
- `libposix.a` (POSIX 호환)

---

## 11. 유틸리티 및 보조 파일

### 11.1 `ops-utils.h` - Fast Division

`fastdiv` 구현 (줄 34-65): Granlund-Montgomery 알고리즘으로 나눗셈을 곱셈+시프트로 변환:

```c
// n/d = (mulhi(n, mp) + n) >> L
static inline uint32_t fastdiv(uint32_t n, const struct fastdiv_values * vals) {
    const uint32_t hi = (uint32_t)(((uint64_t)n * vals->mp) >> 32);
    return (hi + n) >> vals->l;
}
```

이것은 MatMul의 4D 인덱스 계산, Flash Attention의 행 분배 등에서 빈번히 사용된다.

### 11.2 `hex-utils.h` - 하드웨어 유틸리티

```c
static inline uint64_t hex_get_cycles() {
    asm volatile(" %0 = c15:14\n" : "=r"(cycles));  // 사이클 카운터
}
static inline uint64_t hex_get_pktcnt() {
    asm volatile(" %0 = c19:18\n" : "=r"(pktcnt));  // 패킷 카운터
}
```

---

## 12. 아키텍처 요약

```
호스트 (CPU/ARM)
    │
    │ FastRPC (htp_iface.idl)
    │
    ├─ htp_iface_open()   → DSP 컨텍스트 생성, 전원 설정
    ├─ htp_iface_start()  → dspqueue 임포트, VTCM 할당, 워커 풀 시작
    │
    │ dspqueue (비동기 패킷 큐)
    │   ├─ htp_general_req {op, tensors, params}
    │   └─ htp_general_rsp {status, profiling}
    │
    └─ htp_packet_callback()
        └─ switch(req.op)
            ├─ MatMul:     양자화(워커풀) → 연산(워커풀)
            ├─ Flash Attn: 블록별 DMA + Online Softmax
            ├─ Softmax:    HVX 벡터화 + ALiBi
            ├─ RoPE:       cos/sin 캐시 + HVX 회전
            ├─ Binary:     DMA 프리페치 + HVX 원소별
            ├─ Unary:      RMS Norm, Scale, SQR, SQRT
            ├─ Activations: SiLU, GELU, SwiGLU, GeGLU
            └─ 기타:       SET/GET_ROWS, CPY, ARGSORT

메모리 계층:
    DDR (수 GB) ←DMA→ VTCM (최대 8MB) ←HVX 로드/스토어→ HVX 레지스터 (128B×32)
```

---

## 13. 성능 최적화 핵심 전략

1. **VTCM 활용**: 전체 src1을 VTCM에 유지하여 DDR 접근 최소화
2. **DMA 파이프라이닝**: 더블 버퍼링으로 DMA 전송과 연산을 오버랩
3. **타일링**: 2×2 dot product로 데이터 재사용 극대화
4. **동적 양자화**: F32 활성화를 Q8로 변환하여 대역폭 50% 절감
5. **평탄화 포맷**: 양자값/스케일 분리로 HVX 벡터 로드 효율화
6. **Fast Division**: 나눗셈을 곱셈+시프트로 대체
7. **멀티스레드**: 최대 10개 HVX 워커로 행 단위 병렬화
8. **L2 프리페치**: `hex_l2fetch()`로 다음 행 미리 로드
9. **HVX QF32**: Qualcomm 독자 확장 부동소수점으로 중간 정밀도 유지
10. **MXFP4 LUT 디코딩**: 비선형 FP4 양자화를 벡터 LUT로 효율적 디코딩
