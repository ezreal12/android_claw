# NPU LLM 벤치마크 결과 보고서

**테스트 일자**: 2026-03-30
**디바이스**: Galaxy S25 Ultra (SM-S938N)
**SoC**: Snapdragon 8 Elite (SM8750)
**NPU**: Hexagon V79 (cDSP)
**RAM**: 12GB
**모드**: NPU 전용 (GPU layers = 99)
**앱 버전**: NPU LLM Sample 1.0

---

## 1. 테스트 설정

### 프롬프트
| ID | 언어 | 프롬프트 |
|----|------|---------|
| P1 | 영어 | "What are the three largest countries in the world by area? List them with approximate sizes." |
| P2 | 한국어 | "인공지능이 인류에게 미치는 긍정적 영향 3가지를 설명해주세요." |

### 공통 파라미터
- **최대 토큰**: 256
- **Context size**: 2048 (기본) / 512 (6B 모델 최적화)
- **Batch size**: 512 (기본) / 256 (6B 모델 최적화)
- **Sampler**: top_k=40, top_p=0.9, temp=0.8

---

## 2. 종합 성능 결과

### 생성 속도 (tok/s) - 핵심 지표

| # | 모델 | 파라미터 | 양자화 | 크기 | P1 프리필 | P1 생성 | P2 프리필 | P2 생성 | 로딩 시간 |
|---|------|---------|--------|------|----------|--------|----------|--------|---------|
| 1 | **Qwen2.5 0.5B** | 0.5B | Q4_0 | 350MB | 108.4 | **29.0** | 168.4 | **28.2** | 541.7ms |
| 2 | Qwen2.5 1.5B | 1.5B | Q4_0 | 1000MB | 65.2 | 15.5 | 82.9 | 16.4 | 988.4ms |
| 3 | Qwen2.5 3B (권장) | 3B | Q4_0 | 1820MB | 37.9 | 9.3 | 50.9 | 9.3 | 1756.7ms |
| 4 | Llama 3.2 1B | 1B | Q4_0 | 770MB | 106.3 | 19.6 | 114.8 | 22.8 | 872.9ms |
| 5 | Llama 3.2 3B | 3B | Q4_0 | 1920MB | 44.6 | 8.6 | 45.4 | 9.0 | 2727.0ms |
| 6 | Phi-4 Mini 3.8B | 3.8B | Q4_K_M | 2330MB | 41.3 | 8.5 | 41.8 | 8.7 | 2921.0ms |
| 7 | **Gemma 3 1B** | 1B | Q4_0 | 600MB | 113.4 | **20.6** | 121.0 | **21.1** | 976.6ms |
| 8 | SmolLM2 1.7B | 1.7B | Q4_0 | 1000MB | ❌ | ❌ | ❌ | ❌ | 463.5ms |
| 9 | Yi-1.5 6B (최대) | 6B | Q4_K_M | 3480MB | 28.8 | 6.9 | 43.2* | 8.7* | 4713.1ms |

> \* Yi-1.5 6B P2는 메모리 최적화 적용 후 측정 (n_ctx=512, flash_attn=on, KV cache Q8_0)

### 생성 속도 순위 (P1 기준)

| 순위 | 모델 | 생성 속도 | 비고 |
|------|------|----------|------|
| 1 | Qwen2.5 0.5B | 29.0 tok/s | 최고 속도 |
| 2 | Llama 3.2 1B | 19.6 tok/s | |
| 3 | Gemma 3 1B | 20.6 tok/s | |
| 4 | Qwen2.5 1.5B | 15.5 tok/s | |
| 5 | Qwen2.5 3B | 9.3 tok/s | 속도/품질 최적 |
| 6 | Llama 3.2 3B | 8.6 tok/s | |
| 7 | Phi-4 Mini 3.8B | 8.5 tok/s | |
| 8 | Yi-1.5 6B | 6.9 tok/s | 최고 품질 |
| 9 | SmolLM2 1.7B | ❌ 0 tok/s | NPU 비호환 |

---

## 3. 응답 품질 평가

### P1: 영어 (세계에서 가장 큰 3개국)

| 모델 | 정확도 | 품질 | 평가 |
|------|--------|------|------|
| Qwen2.5 0.5B | 정확 | ★★★★☆ | 러시아, 캐나다, 미국/중국 순서 정확, 수치 제시 |
| Qwen2.5 1.5B | 정확 | ★★★★☆ | 올바른 순위와 상세한 수치 |
| Qwen2.5 3B | 정확 | ★★★★★ | 완벽한 답변, 유창하고 상세 |
| Llama 3.2 1B | 정확 | ★★★★☆ | 올바른 답변, 간결한 형식 |
| Llama 3.2 3B | 정확 | ★★★★★ | 상세하고 정확한 답변 |
| Phi-4 Mini 3.8B | 정확 | ★★★★★ | 추론 능력 우수, 상세한 설명 |
| Gemma 3 1B | 정확 | ★★★★☆ | 올바른 답변, 약간 간결 |
| SmolLM2 1.7B | ❌ | ☆☆☆☆☆ | 생성 실패 (즉시 EOS) |
| Yi-1.5 6B | 정확 | ★★★★★ | 매우 상세 (17.1M, 9.98M, 9.6M km²), 미국까지 추가 설명 |

### P2: 한국어 (AI의 긍정적 영향 3가지)

| 모델 | 한국어 | 품질 | 평가 |
|------|--------|------|------|
| Qwen2.5 0.5B | 유창 | ★★★☆☆ | 한국어 가능하나 논리 약함 |
| Qwen2.5 1.5B | 유창 | ★★★★☆ | 한국어 유창, 3가지 구분 명확 |
| Qwen2.5 3B | 유창 | ★★★★★ | 한국어 최우수, 논리적 구조 완벽 |
| Llama 3.2 1B | 혼합 | ★★☆☆☆ | 영어 혼재, 한국어 불완전 |
| Llama 3.2 3B | 혼합 | ★★★☆☆ | 한국어 시도하나 영어 혼재 |
| Phi-4 Mini 3.8B | 혼합 | ★★★☆☆ | 영어 위주, 한국어 부분적 |
| Gemma 3 1B | 혼합 | ★★☆☆☆ | 영어 주도, 한국어 약함 |
| SmolLM2 1.7B | ❌ | ☆☆☆☆☆ | 생성 실패 (즉시 EOS) |
| Yi-1.5 6B | 유창 | ★★★★☆ | 한국어 응답, 논리적이나 다소 일반적 |

---

## 4. 모델별 특성 분석

### Qwen2.5 시리즈 (Alibaba)
- **한국어 최강**: 0.5B부터 한국어 지원, 3B는 한국어 품질 최고
- **속도/품질 밸런스**: 3B 모델이 NPU에서 가장 좋은 균형
- **안정성**: 모든 크기에서 크래시 없이 안정 동작

### Llama 3.2 시리즈 (Meta)
- **영어 우수**: 영어 답변 품질은 Qwen과 대등
- **한국어 약점**: 1B/3B 모두 한국어 응답에 영어 혼재
- **1B 속도**: 프리필 106.3 tok/s로 높은 응답성

### Phi-4 Mini 3.8B (Microsoft)
- **추론 능력 우수**: 수학/논리 추론에 강점
- **안정성 주의**: 3.8B 크기로 메모리 압력 발생 가능
- **한국어 제한**: 영어 중심 모델, 한국어 지원 부족

### Gemma 3 1B (Google)
- **최고 프리필 속도**: 113.4 tok/s (P1), 121.0 tok/s (P2)
- **효율성**: 600MB로 1B급 최고 성능
- **한국어 약점**: 영어 위주 응답

### SmolLM2 1.7B (HuggingFace)
- **NPU 비호환**: 프리필은 성공하나 즉시 EOS 출력 (0 tokens 생성)
- **원인 추정**: 모델 아키텍처와 Hexagon V79 NPU 백엔드 간 호환성 문제
- **결론**: Galaxy S25 Ultra NPU에서 사용 불가

### Yi-1.5 6B (01.AI)
- **최대 모델**: NPU 완전 오프로드 가능한 최대 크기
- **최고 품질**: 영어/한국어 모두 가장 상세한 응답
- **메모리 문제**: 기본 설정(n_ctx=2048)에서 P2 실행 시 OOM 크래시
- **최적화 필수**: n_ctx=512, flash_attn, KV Q8_0 적용 시 안정 동작

---

## 5. 메모리 최적화 (Yi-1.5 6B)

Yi-1.5 6B는 기본 설정에서 P2 한국어 테스트 시 크래시가 발생했습니다.
다음 최적화를 적용하여 안정화에 성공했습니다:

### 적용된 최적화

| 항목 | 변경 전 | 변경 후 | 효과 |
|------|--------|--------|------|
| n_ctx (컨텍스트) | 2048 | 512 | KV 캐시 75% 감소 |
| n_batch | 512 | 256 | compute buffer 절감 |
| flash_attn | off | **on** | 중간 계산 버퍼 절감 |
| KV cache type | FP16 | **Q8_0** | KV 메모리 50% 감소 |
| use_mlock | 기본 | **false** | 물리 메모리 압박 완화 |
| n_ctx 자동 조정 | 고정 | **모델 크기 기반** | 대형 모델 자동 대응 |

### 자동 n_ctx 결정 로직
```
모델 파일 크기 ≥ 3000MB → n_ctx = 512  (6B 모델)
모델 파일 크기 ≥ 1500MB → n_ctx = 1024 (3B 모델)
그 외                    → n_ctx = 2048 (소형 모델)
```

### 최적화 결과
- **변경 전**: P1 성공 (불안정), P2 OOM 크래시
- **변경 후**: P1/P2 모두 안정 완료, 성능도 향상 (flash_attn 효과)

---

## 6. 권장 사항

### 용도별 추천 모델

| 용도 | 추천 모델 | 이유 |
|------|----------|------|
| **한국어 챗봇** | Qwen2.5 3B | 한국어 최우수, 안정적 속도 |
| **영어 챗봇** | Llama 3.2 3B | 영어 품질 우수, 128K 문맥 |
| **빠른 응답** | Qwen2.5 0.5B | 29 tok/s 최고 속도 |
| **최고 품질** | Yi-1.5 6B | 영어/한국어 모두 최상 (최적화 필수) |
| **경량/효율** | Gemma 3 1B | 600MB로 높은 효율 |
| **추론/수학** | Phi-4 Mini 3.8B | 추론 능력 우수 |

### NPU 성능 패턴
- **프리필 속도**: 모델 크기에 반비례 (0.5B: 108 tok/s → 6B: 29 tok/s)
- **생성 속도**: 모델 크기에 반비례 (0.5B: 29 tok/s → 6B: 7 tok/s)
- **3B 경계선**: 3B 이상 모델에서 생성 속도 ~9 tok/s로 수렴
- **안정성**: 3B 이하는 안정, 6B는 메모리 최적화 필수

---

## 7. 증거 스크린샷

모든 벤치마크 스크린샷은 `benchmarks/screenshots/` 디렉토리에 저장되어 있습니다.

| 모델 | P1 성능 | P1 응답 | P2 성능 | P2 응답 |
|------|--------|--------|--------|--------|
| Qwen2.5 0.5B | [perf](screenshots/qwen2.5-0.5b_p1_perf.png) | [resp](screenshots/qwen2.5-0.5b_p1_response.png) | [perf](screenshots/qwen2.5-0.5b_p2_perf.png) | [resp](screenshots/qwen2.5-0.5b_p2_response.png) |
| Qwen2.5 1.5B | [perf](screenshots/qwen2.5-1.5b_p1_perf.png) | [resp](screenshots/qwen2.5-1.5b_p1_response.png) | [perf](screenshots/qwen2.5-1.5b_p2_perf.png) | [resp](screenshots/qwen2.5-1.5b_p2_response.png) |
| Qwen2.5 3B | [perf](screenshots/qwen2.5-3b_p1_perf.png) | [resp](screenshots/qwen2.5-3b_p1_response.png) | [perf](screenshots/qwen2.5-3b_p2_perf.png) | [resp](screenshots/qwen2.5-3b_p2_response.png) |
| Llama 3.2 1B | [perf](screenshots/llama-3.2-1b_p1_perf.png) | [resp](screenshots/llama-3.2-1b_p1_response.png) | [perf](screenshots/llama-3.2-1b_p2_perf.png) | [resp](screenshots/llama-3.2-1b_p2_response.png) |
| Llama 3.2 3B | [perf](screenshots/llama-3.2-3b_p1_perf.png) | [resp](screenshots/llama-3.2-3b_p1_response.png) | [perf](screenshots/llama-3.2-3b_p2_perf.png) | [resp](screenshots/llama-3.2-3b_p2_response.png) |
| Phi-4 Mini 3.8B | [perf](screenshots/phi-4-mini_p1_perf.png) | [resp](screenshots/phi-4-mini_p1_response.png) | [perf](screenshots/phi-4-mini_p2_perf.png) | [resp](screenshots/phi-4-mini_p2_response.png) |
| Gemma 3 1B | [perf](screenshots/gemma-3-1b_p1_perf.png) | [resp](screenshots/gemma-3-1b_p1_response.png) | [perf](screenshots/gemma-3-1b_p2_perf.png) | [resp](screenshots/gemma-3-1b_p2_response.png) |
| SmolLM2 1.7B | [result](screenshots/smollm2-1.7b_p1_result.png) | - | [result](screenshots/smollm2-1.7b_p2_result.png) | - |
| Yi-1.5 6B | [perf](screenshots/yi-1.5-6b_p1_perf.png) | [resp](screenshots/yi-1.5-6b_p1_result.png) | [perf](screenshots/yi-1.5-6b_p2_perf.png) | [resp](screenshots/yi-1.5-6b_p2_result.png) |

---

## 8. 기술적 이슈 및 해결

### JNI UTF-8 크래시 (해결 완료)
- **문제**: LLM이 잘못된 UTF-8 바이트를 생성하면 JNI `NewStringUTF()`에서 FATAL abort
- **해결**: `safeNewStringUTF()` 함수로 Modified UTF-8 호환 변환 구현
- **파일**: `app/src/main/cpp/llm_jni.cpp`

### SmolLM2 NPU 비호환 (미해결)
- **증상**: 프리필 성공 후 즉시 EOS 토큰 출력 (0 tokens 생성)
- **로그**: `generate: EOS at token 0` / `nativeGenerate: result_len=0 bytes`
- **원인**: SmolLM2 아키텍처와 Hexagon V79 NPU 백엔드 간 호환성 문제 추정
- **상태**: 미해결 - CPU 모드에서는 동작할 수 있으나 NPU 전용 모드에서 사용 불가

### Yi-1.5 6B 메모리 크래시 (해결 완료)
- **문제**: 기본 설정(n_ctx=2048)에서 P2 한국어 테스트 시 OOM 크래시
- **해결**: 모델 크기 기반 n_ctx 자동 조정 + flash attention + KV 캐시 양자화
- **파일**: `llm_jni.cpp`, `llm_engine.cpp`
