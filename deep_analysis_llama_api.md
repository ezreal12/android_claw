# cui-llama.rn에 포함된 llama.cpp 공개 API 및 추론 파이프라인 심층 분석

## 1. llama.h 공개 API 개요

### 1.1 핵심 타입 정의

llama.h에 정의된 주요 불투명 타입은 다음과 같다:

```cpp
struct llama_vocab;
struct llama_model;
struct llama_context;
struct llama_sampler;

typedef int32_t llama_pos;
typedef int32_t llama_token;
typedef int32_t llama_seq_id;
```

### 1.2 파라미터 구조체

#### `llama_model_params` (모델 로딩 파라미터)

```cpp
struct llama_model_params {
    lm_ggml_backend_dev_t * devices;                                // 오프로드 대상 디바이스 목록 (NULL이면 전체 사용)
    const struct llama_model_tensor_buft_override * tensor_buft_overrides;
    int32_t n_gpu_layers;                                           // VRAM에 저장할 레이어 수 (음수 = 전체)
    enum llama_split_mode split_mode;                               // 멀티 GPU 분할 모드
    int32_t main_gpu;                                               // 메인 GPU 인덱스
    const float * tensor_split;                                     // GPU별 텐서 분할 비율
    llama_progress_callback progress_callback;                      // 로딩 진행률 콜백
    void * progress_callback_user_data;
    const struct llama_model_kv_override * kv_overrides;            // 메타데이터 오버라이드
    bool vocab_only;
    bool use_mmap;
    bool use_direct_io;
    bool use_mlock;
    bool check_tensors;
    bool use_extra_bufts;
    bool no_host;
    bool no_alloc;
};
```

**NPU/GPU 오프로드 핵심**: `n_gpu_layers` 파라미터가 레이어 오프로드의 핵심이다.
- `-1`: 자동 결정 (common_params 기본값)
- `<= -2`: 모든 레이어 오프로드
- `0`: CPU 전용 실행
- `양수 N`: N개 레이어를 가속기(GPU/NPU)에 오프로드

#### `llama_context_params` (컨텍스트 생성 파라미터)

```cpp
struct llama_context_params {
    uint32_t n_ctx;              // 텍스트 컨텍스트 크기 (0이면 모델 기본값)
    uint32_t n_batch;            // llama_decode에 제출 가능한 최대 논리 배치 크기
    uint32_t n_ubatch;           // 물리적 최대 배치 크기
    uint32_t n_seq_max;          // 최대 시퀀스 수 (병렬 디코딩용)
    int32_t  n_threads;          // 생성에 사용할 스레드 수
    int32_t  n_threads_batch;    // 배치 처리에 사용할 스레드 수
    enum llama_flash_attn_type flash_attn_type;  // Flash Attention 활성화 여부
    enum lm_ggml_type type_k;    // K 캐시 데이터 타입 [실험적]
    enum lm_ggml_type type_v;    // V 캐시 데이터 타입 [실험적]
    bool embeddings;             // 임베딩 추출 모드
    bool offload_kqv;            // KQV 연산을 GPU에 오프로드
    bool op_offload;             // 호스트 텐서 연산을 디바이스에 오프로드
    // ... 기타 RoPE, pooling 등 파라미터
};
```

### 1.3 배치(Batch) 구조체

```cpp
typedef struct llama_batch {
    int32_t n_tokens;
    llama_token  *  token;       // 입력 토큰 ID 배열
    float        *  embd;        // 토큰 임베딩 (token 대신 사용 시)
    llama_pos    *  pos;         // 각 토큰의 시퀀스 내 위치
    int32_t      *  n_seq_id;    // 시퀀스 ID 수
    llama_seq_id ** seq_id;      // 시퀀스 ID 배열
    int8_t       *  logits;      // 로짓 출력 여부 플래그
} llama_batch;
```

---

## 2. 핵심 API 함수 시그니처 (추론 파이프라인 순서)

### 2.1 백엔드 초기화

```cpp
// 프로그램 시작 시 1회 호출
LLAMA_API void llama_backend_init(void);

// 프로그램 종료 시 1회 호출
LLAMA_API void llama_backend_free(void);
```

### 2.2 기본 파라미터 생성

```cpp
LLAMA_API struct llama_model_params          llama_model_default_params(void);
LLAMA_API struct llama_context_params        llama_context_default_params(void);
LLAMA_API struct llama_sampler_chain_params  llama_sampler_chain_default_params(void);
```

### 2.3 모델 로딩

```cpp
// 권장 API (현재 버전)
LLAMA_API struct llama_model * llama_model_load_from_file(
    const char * path_model,
    struct llama_model_params params);

// 분할 모델 로딩
LLAMA_API struct llama_model * llama_model_load_from_splits(
    const char ** paths,
    size_t n_paths,
    struct llama_model_params params);

// DEPRECATED - 사용하지 말 것
DEPRECATED(LLAMA_API struct llama_model * llama_load_model_from_file(...),
    "use llama_model_load_from_file instead");
```

### 2.4 컨텍스트 생성

```cpp
// 권장 API (현재 버전)
LLAMA_API struct llama_context * llama_init_from_model(
    struct llama_model * model,
    struct llama_context_params params);

// DEPRECATED
DEPRECATED(LLAMA_API struct llama_context * llama_new_context_with_model(...),
    "use llama_init_from_model instead");
```

### 2.5 모델/컨텍스트 정보 조회

```cpp
LLAMA_API const struct llama_model * llama_get_model(const struct llama_context * ctx);
LLAMA_API const struct llama_vocab * llama_model_get_vocab(const struct llama_model * model);
LLAMA_API uint32_t llama_n_ctx(const struct llama_context * ctx);
LLAMA_API int32_t  llama_model_n_embd(const struct llama_model * model);
LLAMA_API int32_t  llama_vocab_n_tokens(const struct llama_vocab * vocab);
LLAMA_API const char * llama_model_chat_template(const struct llama_model * model, const char * name);
```

### 2.6 토큰화 (Tokenization)

```cpp
// 텍스트 -> 토큰 변환
LLAMA_API int32_t llama_tokenize(
    const struct llama_vocab * vocab,
    const char * text,
    int32_t text_len,
    llama_token * tokens,
    int32_t n_tokens_max,
    bool add_special,       // BOS/EOS 자동 추가 여부
    bool parse_special);    // 특수 토큰 파싱 여부

// 단일 토큰 -> 텍스트 변환
LLAMA_API int32_t llama_token_to_piece(
    const struct llama_vocab * vocab,
    llama_token token,
    char * buf,
    int32_t length,
    int32_t lstrip,
    bool special);

// 토큰 배열 -> 텍스트 변환 (역토큰화)
LLAMA_API int32_t llama_detokenize(
    const struct llama_vocab * vocab,
    const llama_token * tokens,
    int32_t n_tokens,
    char * text,
    int32_t text_len_max,
    bool remove_special,
    bool unparse_special);
```

### 2.7 배치 관리

```cpp
// 단일 시퀀스용 간편 배치 생성 (시퀀스 ID = 0 고정)
LLAMA_API struct llama_batch llama_batch_get_one(
    llama_token * tokens,
    int32_t n_tokens);

// 일반 배치 할당 (병렬 디코딩용)
LLAMA_API struct llama_batch llama_batch_init(
    int32_t n_tokens,
    int32_t embd,
    int32_t n_seq_max);

// 배치 해제
LLAMA_API void llama_batch_free(struct llama_batch batch);
```

### 2.8 추론 (Decode/Encode)

```cpp
// 디코더 실행 - 핵심 추론 함수
// 반환: 0 = 성공, 1 = KV 슬롯 부족, 2 = 중단, -1 = 잘못된 입력, < -1 = 치명적 오류
LLAMA_API int32_t llama_decode(
    struct llama_context * ctx,
    struct llama_batch batch);

// 인코더 실행 (인코더-디코더 모델용, T5 등)
LLAMA_API int32_t llama_encode(
    struct llama_context * ctx,
    struct llama_batch batch);
```

### 2.9 로짓/임베딩 추출

```cpp
// 마지막 llama_decode() 호출에서 생성된 로짓
LLAMA_API float * llama_get_logits(struct llama_context * ctx);
LLAMA_API float * llama_get_logits_ith(struct llama_context * ctx, int32_t i);

// 임베딩 추출
LLAMA_API float * llama_get_embeddings(struct llama_context * ctx);
LLAMA_API float * llama_get_embeddings_ith(struct llama_context * ctx, int32_t i);
LLAMA_API float * llama_get_embeddings_seq(struct llama_context * ctx, llama_seq_id seq_id);
```

### 2.10 샘플링 API

#### 샘플러 체인 구성

```cpp
// 샘플러 체인 생성
LLAMA_API struct llama_sampler * llama_sampler_chain_init(
    struct llama_sampler_chain_params params);

// 체인에 샘플러 추가
LLAMA_API void llama_sampler_chain_add(
    struct llama_sampler * chain,
    struct llama_sampler * smpl);

// 로짓에서 토큰 샘플링 (간편 함수)
// idx = -1이면 마지막 토큰의 로짓 사용
LLAMA_API llama_token llama_sampler_sample(
    struct llama_sampler * smpl,
    struct llama_context * ctx,
    int32_t idx);

// 샘플러 해제
LLAMA_API void llama_sampler_free(struct llama_sampler * smpl);
```

#### 내장 샘플러 초기화 함수

```cpp
LLAMA_API struct llama_sampler * llama_sampler_init_greedy(void);
LLAMA_API struct llama_sampler * llama_sampler_init_dist(uint32_t seed);
LLAMA_API struct llama_sampler * llama_sampler_init_top_k(int32_t k);
LLAMA_API struct llama_sampler * llama_sampler_init_top_p(float p, size_t min_keep);
LLAMA_API struct llama_sampler * llama_sampler_init_min_p(float p, size_t min_keep);
LLAMA_API struct llama_sampler * llama_sampler_init_temp(float t);
LLAMA_API struct llama_sampler * llama_sampler_init_penalties(
    int32_t penalty_last_n, float penalty_repeat, float penalty_freq, float penalty_present);
LLAMA_API struct llama_sampler * llama_sampler_init_mirostat_v2(
    uint32_t seed, float tau, float eta);
LLAMA_API struct llama_sampler * llama_sampler_init_grammar(
    const struct llama_vocab * vocab, const char * grammar_str, const char * grammar_root);
```

### 2.11 KV 캐시 / 메모리 관리

```cpp
LLAMA_API llama_memory_t llama_get_memory(const struct llama_context * ctx);
LLAMA_API void llama_memory_clear(llama_memory_t mem, bool data);
LLAMA_API bool llama_memory_seq_rm(llama_memory_t mem, llama_seq_id seq_id, llama_pos p0, llama_pos p1);
LLAMA_API void llama_memory_seq_cp(llama_memory_t mem, llama_seq_id src, llama_seq_id dst, llama_pos p0, llama_pos p1);
LLAMA_API void llama_memory_seq_add(llama_memory_t mem, llama_seq_id seq_id, llama_pos p0, llama_pos p1, llama_pos delta);
LLAMA_API void llama_memory_seq_keep(llama_memory_t mem, llama_seq_id seq_id);
```

### 2.12 특수 토큰 조회

```cpp
LLAMA_API llama_token llama_vocab_bos(const struct llama_vocab * vocab);
LLAMA_API llama_token llama_vocab_eos(const struct llama_vocab * vocab);
LLAMA_API llama_token llama_vocab_eot(const struct llama_vocab * vocab);
LLAMA_API bool llama_vocab_is_eog(const struct llama_vocab * vocab, llama_token token);
LLAMA_API bool llama_vocab_get_add_bos(const struct llama_vocab * vocab);
```

### 2.13 리소스 해제

```cpp
// 컨텍스트 해제
LLAMA_API void llama_free(struct llama_context * ctx);

// 모델 해제 (권장)
LLAMA_API void llama_model_free(struct llama_model * model);

// DEPRECATED
DEPRECATED(LLAMA_API void llama_free_model(struct llama_model * model),
    "use llama_model_free instead");
```

---

## 3. LM_ 접두사 영향 분석

### 3.1 접두사 적용 범위

`cui-llama.rn`은 충돌 방지를 위해 ggml 심볼에 `LM_`/`lm_` 접두사를 적용한다.

| 원본 심볼 | 변환된 심볼 | 적용 대상 |
|-----------|------------|----------|
| `ggml_*` | `lm_ggml_*` | ggml 함수/타입 전체 |
| `GGML_*` | `LM_GGML_*` | ggml 매크로/상수 전체 |
| `llama_*` | `llama_*` (변경 없음) | llama API 함수 |
| `LLAMA_*` | `LLAMA_*` (변경 없음) | llama 매크로/상수 |

**핵심**: `llama_*` 함수명과 `LLAMA_*` 상수는 접두사 변경 없이 원본 그대로 사용된다.

### 3.2 실제 코드에서의 증거

`llama.h`에서 ggml 관련 타입만 `lm_` 접두사가 붙어 있다:

```cpp
// ggml 타입 참조 시 lm_ 접두사 사용
lm_ggml_backend_dev_t * devices;                    // llama_model_params 내
enum lm_ggml_type type_k;                           // llama_context_params 내
lm_ggml_backend_sched_eval_callback cb_eval;        // llama_context_params 내
lm_ggml_abort_callback abort_callback;              // llama_context_params 내

// llama 함수 자체는 접두사 없음
LLAMA_API struct llama_model * llama_model_load_from_file(...);
LLAMA_API int32_t llama_decode(...);
LLAMA_API int32_t llama_tokenize(...);
```

### 3.3 샘플 앱 개발 시 주의사항

- `llama_*` API 함수: **그대로 호출** (접두사 불필요)
- `ggml_*` 관련 함수: **`lm_ggml_*`으로 호출** (예: `lm_ggml_backend_dev_by_type()`)
- `GGML_*` 매크로: **`LM_GGML_*`로 사용** (예: `LM_GGML_TYPE_F16`)
- `common_*` 헬퍼 함수: **그대로 호출** (접두사 불필요)

---

## 4. ggml 백엔드 등록 (Hexagon NPU)

### 4.1 Hexagon 백엔드 등록 코드

파일: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-backend-reg.cpp`

```cpp
// 헤더 인클루드 (라인 61-63)
#ifdef LM_GGML_USE_HEXAGON
#include "ggml-hexagon.h"
#endif

// 백엔드 레지스트리 생성자 내부 (라인 145-147)
#ifdef LM_GGML_USE_HEXAGON
        register_backend(lm_ggml_backend_hexagon_reg());
#endif

// 동적 로딩 경로 (라인 558)
lm_ggml_backend_load_best("hexagon", silent, dir_path);
```

### 4.2 백엔드 자동 감지 흐름

1. **컴파일 시간**: `LM_GGML_USE_HEXAGON` 매크로가 정의되면 `ggml-hexagon.h`가 포함되고, `lm_ggml_backend_hexagon_reg()` 함수가 레지스트리에 등록
2. **레지스트리 초기화**: `lm_ggml_backend_registry` 싱글톤이 생성될 때 모든 백엔드가 순서대로 등록됨
3. **등록 순서**: CUDA > Metal > SYCL > Vulkan > WebGPU > ZDNN > VirtGPU > **OpenCL** > ZenDNN > **Hexagon** > CANN > BLAS > RPC > CPU
4. **모델 로딩 시**: `n_gpu_layers > 0`이면 등록된 가속 백엔드(Hexagon 포함)에 레이어가 자동 오프로드됨
5. **동적 로딩**: 백엔드가 동적 라이브러리로 제공되는 경우 `lm_ggml_backend_load_best("hexagon", ...)` 호출로 최적 구현을 탐색

### 4.3 NPU 사용을 위한 설정

```cpp
// 방법 1: n_gpu_layers로 오프로드 (가장 간단)
llama_model_params mparams = llama_model_default_params();
mparams.n_gpu_layers = 99;  // 가능한 한 많은 레이어를 NPU에 오프로드

// 방법 2: common_params를 통한 간접 설정 (RN 래퍼 방식)
common_params params;
params.n_gpu_layers = 99;
// common_model_params_to_llama(params)에서 mparams.n_gpu_layers = params.n_gpu_layers; 로 매핑
```

---

## 5. RN 래퍼 구조 분석

### 5.1 핵심 아키텍처

```
llama_rn_context (rn-llama.h)
├── llama_model *model                    // llama.cpp 모델
├── llama_context *ctx                    // llama.cpp 컨텍스트
├── common_params params                  // 공통 파라미터
├── llama_rn_context_completion *completion   // 단일 완성 컨텍스트
├── llama_rn_slot_manager *slot_manager      // 병렬 디코딩 슬롯 관리
├── llama_rn_context_mtmd *mtmd_wrapper      // 멀티모달
└── llama_rn_context_tts *tts_wrapper        // TTS
```

### 5.2 모델 로딩 흐름 (rn-llama.cpp의 loadModel)

```cpp
bool llama_rn_context::loadModel(common_params &params_) {
    params = params_;

    // 1. common_init_from_params()를 통한 모델 + 컨텍스트 동시 생성
    //    내부적으로:
    //    - common_model_params_to_llama(params) → llama_model_params 생성
    //    - common_context_params_to_llama(params) → llama_context_params 생성
    //    - llama_model_load_from_file(path, mparams) → 모델 로드
    //    - llama_init_from_model(model, cparams) → 컨텍스트 생성
    llama_init = common_init_from_params(params);
    model = llama_init->model();
    ctx = llama_init->context();

    // 2. 채팅 템플릿 초기화
    templates = common_chat_templates_init(model, params.chat_template);

    // 3. 컨텍스트 크기 확인
    n_ctx = llama_n_ctx(ctx);

    // 4. 완성(Completion) 컨텍스트 초기화
    completion = new llama_rn_context_completion(this);

    return true;
}
```

### 5.3 `common_init_from_params()` 내부 흐름 (common.cpp)

```cpp
// common/common.cpp 내부 핵심 코드:
common_init_result::common_init_result(common_params & params) {
    auto mparams = common_model_params_to_llama(params);   // n_gpu_layers 등 매핑
    auto cparams = common_context_params_to_llama(params);  // n_ctx, n_batch 등 매핑

    // 메모리 맞춤 (선택적)
    if (params.fit_params) {
        llama_params_fit(params.model.path.c_str(), &mparams, &cparams, ...);
    }

    // 모델 로드
    llama_model * model = llama_model_load_from_file(params.model.path.c_str(), mparams);

    // LoRA 어댑터 로드 (있으면)
    // ...

    // 컨텍스트 생성
    llama_context * lctx = llama_init_from_model(model, cparams);
}
```

---

## 6. 완성(Completion) 파이프라인 분석

### 6.1 전체 완성 흐름

파일: `/home/siusiu/sandbox3/cui-llama.rn/cpp/rn-completion.cpp`

```
1. rewind()         → 상태 초기화
2. initSampling()   → 샘플러 생성 (common_sampler_init)
3. loadPrompt()     → 프롬프트 토큰화 + KV 캐시 관리
4. beginCompletion() → 예측 시작
5. doCompletion() 루프:
   ├── nextToken()  → llama_decode() + common_sampler_sample()
   ├── 생성된 텍스트 누적
   ├── 정지 조건 확인 (EOS, 정지 단어, 최대 토큰)
   └── 콜백 호출 (스트리밍)
6. endCompletion()  → 예측 종료
```

### 6.2 `nextToken()` 상세 분석

이것이 추론의 핵심 루프이다:

```cpp
completion_token_output llama_rn_context_completion::nextToken() {
    completion_token_output result;
    result.tok = -1;

    // 1. 컨텍스트 오버플로 시 시프트
    if (embd.size() >= parent_ctx->params.n_ctx) {
        // KV 캐시 일부를 제거하고 위치를 조정
        auto * kv = llama_get_memory(parent_ctx->ctx);
        llama_memory_seq_rm(kv, 0, n_keep + 1, n_keep + n_discard + 1);
        llama_memory_seq_add(kv, 0, n_keep + 1 + n_discard, n_past, -n_discard);
    }

    // 2. 미처리 토큰을 배치로 디코드
    while (n_past < embd.size()) {
        int n_eval = (int)embd.size() - n_past;
        if (n_eval > parent_ctx->params.n_batch) {
            n_eval = parent_ctx->params.n_batch;
        }
        // ★ 핵심: llama_decode() 호출 - NPU가 여기서 사용됨
        llama_decode(parent_ctx->ctx, llama_batch_get_one(&embd[n_past], n_eval));
        n_past += n_eval;
    }

    // 3. 샘플링 - 다음 토큰 선택
    llama_token new_token_id = common_sampler_sample(ctx_sampling, parent_ctx->ctx, -1);

    // 4. EOS 확인
    if (llama_vocab_is_eog(vocab, new_token_id)) {
        has_next_token = false;
        stopped_eos = true;
        return result;
    }

    // 5. 토큰을 결과에 저장 + 디토큰화
    result.tok = new_token_id;
    result.text = common_token_to_piece(parent_ctx->ctx, new_token_id);

    // 6. 샘플러에 토큰 수락
    common_sampler_accept(ctx_sampling, result.tok, true);

    // 7. 토큰을 컨텍스트에 추가 (다음 디코드에 사용)
    embd.push_back(result.tok);
    --n_remain;

    has_next_token = (params.n_predict == -1) || (n_remain != 0);
    return result;
}
```

### 6.3 `doCompletion()` - 상위 루프

```cpp
completion_token_output llama_rn_context_completion::doCompletion() {
    completion_token_output token_with_probs = nextToken();  // 실제 추론

    // 생성된 텍스트 누적
    const std::string token_text = common_token_to_piece(parent_ctx->ctx, token_with_probs.tok);
    generated_text += token_text;

    // 확률 정보 저장 (n_probs > 0 일 때)
    if (parent_ctx->params.sampling.n_probs > 0) {
        generated_token_probs.push_back(token_with_probs);
    }

    // 불완전 UTF-8 문자 처리
    // ...

    // 토큰 수 제한 도달 확인
    if (!has_next_token && n_remain == 0) {
        stopped_limit = true;
    }

    return token_with_probs;
}
```

### 6.4 종료 조건

| 조건 | 플래그 | 설명 |
|------|--------|------|
| EOS 토큰 | `stopped_eos` | `llama_vocab_is_eog()`가 true 반환 |
| 정지 단어 | `stopped_word` | `findStoppingStrings()`에서 antiprompt 발견 |
| 토큰 수 제한 | `stopped_limit` | `n_remain == 0` (n_predict에 도달) |
| 컨텍스트 풀 | `context_full` | ctx_shift 비활성 상태에서 컨텍스트 초과 |
| 사용자 중단 | `is_interrupted` | 외부에서 중단 플래그 설정 |

---

## 7. `common_sampler` 래퍼 (common/sampling.h)

RN 래퍼에서는 llama.h의 저수준 샘플링 API 대신 `common_sampler` 래퍼를 사용한다:

```cpp
// 샘플러 초기화 (common_params_sampling에 따라 체인 자동 구성)
struct common_sampler * common_sampler_init(
    const struct llama_model * model,
    struct common_params_sampling & params);

// 토큰 샘플링
llama_token common_sampler_sample(
    struct common_sampler * gsmpl,
    struct llama_context * ctx,
    int idx,                        // -1 = 마지막 토큰의 로짓
    bool grammar_first = false);

// 토큰 수락
void common_sampler_accept(
    struct common_sampler * gsmpl,
    llama_token token,
    bool accept_grammar);

// 샘플러 해제
void common_sampler_free(struct common_sampler * gsmpl);
```

`common_sampler_init()` 내부에서 `common_params_sampling`의 설정에 따라 다음과 같은 샘플러 체인이 자동 구성된다:
- temperature, top_k, top_p, min_p, typical 등의 필터 샘플러
- repetition penalty, frequency penalty 등
- grammar 샘플러 (설정 시)
- 최종 분포 샘플러 (dist/greedy/mirostat)

---

## 8. 최소 추론 코드 예시 (C++)

### 8.1 저수준 llama.h API 직접 사용

```cpp
#include "llama.h"
#include <vector>
#include <string>
#include <cstdio>

int main() {
    // ===== 1단계: 백엔드 초기화 =====
    llama_backend_init();

    // ===== 2단계: 모델 로딩 =====
    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 99;  // NPU/GPU에 가능한 한 많은 레이어 오프로드
    // Hexagon NPU가 빌드 시 LM_GGML_USE_HEXAGON으로 활성화되었으면
    // 자동으로 Hexagon 백엔드가 등록되어 레이어가 NPU에 오프로드됨

    llama_model * model = llama_model_load_from_file("model.gguf", mparams);
    if (!model) {
        fprintf(stderr, "모델 로딩 실패\n");
        return 1;
    }

    // ===== 3단계: 컨텍스트 생성 =====
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = 2048;       // 컨텍스트 크기
    cparams.n_batch = 512;      // 배치 크기
    cparams.n_threads = 4;      // CPU 스레드 수
    cparams.offload_kqv = true; // KQV를 가속기에 오프로드

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        fprintf(stderr, "컨텍스트 생성 실패\n");
        llama_model_free(model);
        return 1;
    }

    // ===== 4단계: 토큰화 =====
    const char * prompt = "Hello, world!";
    const llama_vocab * vocab = llama_model_get_vocab(model);

    // 토큰 수 먼저 계산 (음수 반환 = 필요한 토큰 수)
    int n_tokens = llama_tokenize(vocab, prompt, -1, nullptr, 0, true, true);
    n_tokens = -n_tokens; // 실제 필요한 크기

    std::vector<llama_token> tokens(n_tokens);
    llama_tokenize(vocab, prompt, -1, tokens.data(), tokens.size(), true, true);

    // ===== 5단계: 샘플러 체인 구성 =====
    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.8f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(42));  // seed = 42

    // ===== 6단계: 프롬프트 디코드 (프리필) =====
    // llama_batch_get_one: 단일 시퀀스 간편 배치 생성
    if (llama_decode(ctx, llama_batch_get_one(tokens.data(), tokens.size())) != 0) {
        fprintf(stderr, "프롬프트 디코드 실패\n");
        // 정리 후 종료
        llama_sampler_free(smpl);
        llama_free(ctx);
        llama_model_free(model);
        return 1;
    }

    // ===== 7단계: 토큰 생성 루프 =====
    const int n_predict = 128;

    for (int i = 0; i < n_predict; i++) {
        // 마지막 토큰의 로짓에서 샘플링 (idx = -1)
        llama_token new_token = llama_sampler_sample(smpl, ctx, -1);

        // EOS 확인
        if (llama_vocab_is_eog(vocab, new_token)) {
            printf("\n[EOS]\n");
            break;
        }

        // 디토큰화 (토큰 -> 텍스트)
        char buf[256];
        int n = llama_token_to_piece(vocab, new_token, buf, sizeof(buf), 0, false);
        if (n > 0) {
            printf("%.*s", n, buf);
            fflush(stdout);
        }

        // 새 토큰을 디코드 (다음 반복을 위한 로짓 생성)
        if (llama_decode(ctx, llama_batch_get_one(&new_token, 1)) != 0) {
            fprintf(stderr, "\n디코드 실패\n");
            break;
        }
    }
    printf("\n");

    // ===== 8단계: 리소스 해제 =====
    llama_sampler_free(smpl);
    llama_free(ctx);
    llama_model_free(model);
    llama_backend_free();

    return 0;
}
```

### 8.2 `common_*` 헬퍼를 활용한 간소화 버전 (RN 래퍼 패턴)

```cpp
#include "common.h"
#include "llama.h"
#include "sampling.h"
#include <string>
#include <vector>

int main() {
    llama_backend_init();

    // ===== common_params로 설정 일괄 관리 =====
    common_params params;
    params.model.path = "model.gguf";
    params.n_gpu_layers = 99;     // NPU/GPU 오프로드
    params.n_ctx = 2048;
    params.n_batch = 512;
    params.cpuparams.n_threads = 4;
    params.n_predict = 128;
    params.prompt = "Hello, world!";

    // ===== 모델 + 컨텍스트 일괄 생성 =====
    auto init_result = common_init_from_params(params);
    llama_model * model = init_result->model();
    llama_context * ctx = init_result->context();
    if (!model || !ctx) return 1;

    const llama_vocab * vocab = llama_model_get_vocab(model);

    // ===== 토큰화 (common 헬퍼) =====
    bool add_bos = llama_vocab_get_add_bos(vocab);
    std::vector<llama_token> tokens = common_tokenize(ctx, params.prompt, add_bos, true);

    // ===== 샘플러 생성 (common 래퍼) =====
    common_sampler * smpl = common_sampler_init(model, params.sampling);

    // ===== 프롬프트 디코드 =====
    llama_decode(ctx, llama_batch_get_one(tokens.data(), tokens.size()));

    // ===== 토큰 생성 루프 =====
    for (int i = 0; i < params.n_predict; i++) {
        llama_token new_token = common_sampler_sample(smpl, ctx, -1);

        if (llama_vocab_is_eog(vocab, new_token)) break;

        // 디토큰화 + 출력
        std::string piece = common_token_to_piece(ctx, new_token);
        printf("%s", piece.c_str());
        fflush(stdout);

        common_sampler_accept(smpl, new_token, true);
        llama_decode(ctx, llama_batch_get_one(&new_token, 1));
    }
    printf("\n");

    // ===== 정리 =====
    common_sampler_free(smpl);
    // init_result 소멸자가 ctx와 model을 자동 해제
    llama_backend_free();

    return 0;
}
```

---

## 9. 병렬 디코딩 아키텍처

### 9.1 슬롯 기반 병렬 처리

`llama_rn_slot_manager`와 `llama_rn_slot`은 다중 요청의 동시 처리를 지원한다:

```
llama_rn_slot_manager
├── slot[0] (seq_id=0) → 요청 A 처리 중
├── slot[1] (seq_id=1) → 요청 B 처리 중
├── slot[2] (seq_id=2) → 대기 (IDLE)
└── slot[3] (seq_id=3) → 대기 (IDLE)
```

- 각 슬롯은 독립된 `llama_seq_id`를 가짐
- KV 캐시 내에서 시퀀스별 독립 관리 (`llama_memory_seq_rm` 등)
- `llama_batch_init()`으로 멀티 시퀀스 배치 생성
- `n_seq_max`는 컨텍스트 생성 시 결정 (나중에 변경 불가)

### 9.2 병렬 모드 활성화

```cpp
// 컨텍스트 생성 시 n_parallel 설정
params.n_parallel = 8;  // 최대 8개 병렬 슬롯
// → 내부적으로 cparams.n_seq_max = 8로 설정됨

// 모델 로드 후 병렬 모드 활성화
ctx->enableParallelMode(4, 512);  // 4개 슬롯, 배치 크기 512
```

---

## 10. 파일 참조 맵

| 파일 | 역할 |
|------|------|
| `/home/siusiu/sandbox3/cui-llama.rn/cpp/llama.h` | llama.cpp 공개 C API (1561줄) |
| `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-backend-reg.cpp` | 백엔드 레지스트리 (Hexagon 등록 포함) |
| `/home/siusiu/sandbox3/cui-llama.rn/cpp/rn-llama.h` | RN 래퍼 메인 컨텍스트 구조체 |
| `/home/siusiu/sandbox3/cui-llama.rn/cpp/rn-llama.cpp` | 모델 로딩, 캐시 관리, 병렬 모드 |
| `/home/siusiu/sandbox3/cui-llama.rn/cpp/rn-completion.h` | 완성 컨텍스트 인터페이스 |
| `/home/siusiu/sandbox3/cui-llama.rn/cpp/rn-completion.cpp` | 추론 루프, 샘플링, 정지 조건 처리 |
| `/home/siusiu/sandbox3/cui-llama.rn/cpp/rn-slot.h` | 병렬 디코딩 슬롯 구조체 |
| `/home/siusiu/sandbox3/cui-llama.rn/cpp/rn-slot-manager.h` | 슬롯 매니저 (병렬 배치 스케줄링) |
| `/home/siusiu/sandbox3/cui-llama.rn/cpp/common/common.h` | common_params, common_init_from_params 등 |
| `/home/siusiu/sandbox3/cui-llama.rn/cpp/common/sampling.h` | common_sampler 래퍼 API |

---

## 11. 요약: 최소 추론에 필요한 API 호출 시퀀스

```
llama_backend_init()
  ↓
llama_model_default_params()  →  mparams.n_gpu_layers = 99
  ↓
llama_model_load_from_file(path, mparams)  →  model
  ↓
llama_context_default_params()  →  cparams 설정
  ↓
llama_init_from_model(model, cparams)  →  ctx
  ↓
llama_model_get_vocab(model)  →  vocab
  ↓
llama_tokenize(vocab, text, ...)  →  tokens[]
  ↓
llama_sampler_chain_init() + llama_sampler_chain_add(...)  →  smpl
  ↓
llama_decode(ctx, llama_batch_get_one(tokens, n))  ← 프롬프트 프리필 (NPU 가속)
  ↓
[루프]
  llama_sampler_sample(smpl, ctx, -1)  →  new_token
  llama_vocab_is_eog(vocab, new_token)  →  종료 확인
  llama_token_to_piece(vocab, new_token, buf, ...)  →  텍스트 출력
  llama_decode(ctx, llama_batch_get_one(&new_token, 1))  ← 단일 토큰 디코드 (NPU 가속)
[/루프]
  ↓
llama_sampler_free(smpl)
llama_free(ctx)
llama_model_free(model)
llama_backend_free()
```

**NPU 가속 포인트**: `llama_decode()` 호출 시 내부적으로 Hexagon 백엔드가 자동 사용됨.
설정은 `mparams.n_gpu_layers`만으로 충분하며, 별도의 NPU 초기화 코드는 필요 없음.
