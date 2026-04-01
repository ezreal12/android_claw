# NPU LLM 벤치마크 결과 - Galaxy S25 Ultra (2026-03-30)

## 디바이스
- Galaxy S25 Ultra (SM-S938N), Snapdragon 8 Elite, Hexagon V79 NPU, 12GB RAM
- NPU 전용 모드 (n_gpu_layers=99)

## 성능 결과 (P1 영어 기준, 생성 속도 tok/s)

| 모델 | 프리필 | 생성 | 로딩 | 한국어 | 비고 |
|------|--------|------|------|--------|------|
| Qwen2.5 0.5B (350MB) | 108.4 | 29.0 | 542ms | O | 최고 속도 |
| Qwen2.5 1.5B (1000MB) | 65.2 | 15.5 | 988ms | O | |
| Qwen2.5 3B (1820MB) | 37.9 | 9.3 | 1757ms | O | **권장 (속도/품질 최적)** |
| Llama 3.2 1B (770MB) | 106.3 | 19.6 | 873ms | X | 영어 전용 |
| Llama 3.2 3B (1920MB) | 44.6 | 8.6 | 2727ms | X | 영어 전용 |
| Phi-4 Mini 3.8B (2330MB) | 41.3 | 8.5 | 2921ms | X | 추론/수학 강점 |
| Gemma 3 1B (600MB) | 113.4 | 20.6 | 977ms | X | 최고 프리필 속도 |
| SmolLM2 1.7B (1000MB) | ❌ | ❌ | 464ms | - | NPU 비호환 (즉시 EOS) |
| Yi-1.5 6B (3480MB) | 28.8 | 6.9 | 4882ms | O | 최고 품질, 최적화 필수 |

## 핵심 패턴
- 프리필 속도: 모델 크기에 반비례 (0.5B: 108 → 6B: 29 tok/s)
- 생성 속도: 3B 이상에서 ~9 tok/s로 수렴
- 한국어 지원: Qwen 시리즈가 압도적 (3B 최우수), Yi-1.5도 양호, Llama/Phi/Gemma 불가

## Yi-1.5 6B 메모리 최적화 (크래시 해결)
기본 설정에서 OOM 크래시 → 다음 적용 후 안정화:
- n_ctx: 2048 → 512 (KV 캐시 75% 감소)
- flash_attn: on (compute buffer 절감)
- KV cache type: FP16 → Q8_0 (KV 메모리 50% 감소)
- use_mlock: false (물리 메모리 압박 완화)
- n_ctx 자동 조정: 모델 파일 크기 기반 (≥3GB→512, ≥1.5GB→1024, 기타→2048)

## SmolLM2 NPU 비호환 원인
프리필은 성공(54.6 tok/s)하나 첫 토큰에서 즉시 EOS 출력. 아키텍처와 Hexagon V79 백엔드 간 호환성 문제 추정.

## 추천
- 한국어 챗봇: Qwen2.5 3B
- 빠른 응답: Qwen2.5 0.5B  
- 최고 품질: Yi-1.5 6B (최적화 필수)
- 경량/효율: Gemma 3 1B

## 보고서 파일
- 상세 보고서: `npu-llm-sample/benchmarks/BENCHMARK_RESULTS.md`
- 스크린샷: `npu-llm-sample/benchmarks/screenshots/` (35개 PNG)