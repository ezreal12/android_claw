# ggml-hexagon 백엔드 올바른 사용법 및 라이프사이클

## 핵심 설계 원칙

### 1. 싱글톤 패턴 (프로세스당 1회 초기화)
- `lm_ggml_backend_hexagon_reg()` 는 `static bool initialized` 플래그로 보호됨
- 첫 호출 시 `htpdrv_init()` → `lm_ggml_hexagon_init()` 실행, 이후 캐시된 포인터 반환
- **리셋/재초기화 메커니즘은 upstream에 존재하지 않음** — 추가하면 안됨
- 세션은 프로세스 종료까지 유지됨

### 2. NDEV 기본값 = 1
- `static size_t opt_ndev = 1` (ggml-hexagon.cpp line 40)
- `LM_GGML_HEXAGON_NDEV` 환경변수로 override 가능
- 세션 생성 실패 시 `opt_ndev = i; break;` 로 graceful degradation
- **16으로 설정하면 5번째 세션에서 실패 → 크래시 원인이었음**

### 3. 자동 CPU 폴백 (llama-model.cpp:2747-2772)
- `n_gpu_layers=99` 설정해도 NPU 메모리 부족 시 자동으로 CPU로 폴백
- 레이어별로 NPU/CPU 자동 분배 (메모리 기반 split)
- 입력/출력 레이어는 항상 CPU에 배치

### 4. 세션 재사용 가능
- 세션은 모델보다 오래 살아남음 (static registry에 보관)
- `llama_model_free()` + `llama_free()` 는 모델/컨텍스트만 해제
- **동일 세션으로 다른 모델 로드 가능** — 재초기화 불필요

## 올바른 모델 로드/전환 흐름

```
1. 앱 시작 → NDEV 설정 (환경변수, 1회만)
2. nativeInit() → llama_backend_init() + llama_model_load_from_file()
   → 첫 호출 시 자동으로 hexagon 백엔드 등록 + 세션 생성
3. 모델 전환 시:
   - llama_free(ctx) + llama_model_free(model) → 모델만 해제
   - nativeInit() 다시 호출 → 기존 세션 재사용하여 새 모델 로드
4. 앱 종료 시 세션 자동 해제 (static destructor)
```

## 우리 코드의 버그 2가지

### 버그 1: NDEV=16 설정 (NpuInitializer.kt)
- S25 Ultra Hexagon V79는 최대 4세션
- 5번째 세션 실패 → 백엔드 상태 손상 → 모델 로딩 실패
- **수정**: NDEV=1 (기본값) 또는 모델별 적절한 값 1회 설정

### 버그 2: JSON 경로 이스케이프 미처리 (llm_jni.cpp)
- Android JSONObject.toString()이 `/` → `\/` 로 이스케이프
- C++ jsonStr() 함수가 `\/`를 언이스케이프하지 않음
- 결과: `\/data\/user\/0\/...` 잘못된 경로 → "No such file or directory"
- **수정**: jsonStr()에 jsonUnescape() 추가

## 절대 하면 안되는 것
- ggml-hexagon.cpp 수정 (reset 함수 추가 등) — upstream 설계 위반
- 런타임에 세션 수 변경 시도 — 프로세스 재시작 필요
- NDEV를 하드웨어 한도(4) 이상으로 설정

## 참고 자료
- GitHub issue #16911: 세션 실패 시 동일한 크래시 패턴
- GitHub issue #18179: hexagon backend에 ggml_backend_hexagon_init() 미구현 (설계상 의도)
- arxiv 2509.23324: "Scaling LLM Test-Time Compute with Mobile NPU" - FastRPC 세션 관리 설명
