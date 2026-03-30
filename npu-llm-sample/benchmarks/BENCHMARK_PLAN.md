# NPU LLM 벤치마킹 플랜

## 목표
Galaxy S25 Ultra (Snapdragon 8 Elite, Hexagon V79 NPU)에서 9개 LLM 모델의 NPU 성능 및 응답 품질 벤치마킹

## 테스트 환경
- **디바이스**: Galaxy S25 Ultra (SM-S938N)
- **SoC**: Snapdragon 8 Elite (SM8750)
- **NPU**: Hexagon V79 (cDSP)
- **RAM**: 12GB
- **모드**: NPU 전용 (GPU layers = 99)
- **양자화**: Q4_0 / Q4_K_M

## 테스트 대상 모델 (9개)

| # | 모델 | 파라미터 | 양자화 | 크기 |
|---|------|---------|--------|------|
| 1 | Qwen2.5 0.5B | 0.5B | Q4_0 | 350MB |
| 2 | Qwen2.5 1.5B | 1.5B | Q4_0 | 1000MB |
| 3 | Qwen2.5 3B (권장) | 3B | Q4_0 | 1820MB |
| 4 | Llama 3.2 1B | 1B | Q4_0 | 770MB |
| 5 | Llama 3.2 3B | 3B | Q4_0 | 1920MB |
| 6 | Phi-4 Mini 3.8B | 3.8B | Q4_K_M | 2330MB |
| 7 | Gemma 3 1B | 1B | Q4_0 | 600MB |
| 8 | SmolLM2 1.7B | 1.7B | Q4_0 | 1000MB |
| 9 | Yi-1.5 6B (최대) | 6B | Q4_K_M | 3480MB |

## 테스트 프롬프트 (2개, 모든 모델 동일)

### Prompt 1: 영어 지식 + 사실 확인
```
What are the three largest countries in the world by area? List them with approximate sizes.
```
- **정답 기준**: 러시아(17.1M km²), 캐나다(10.0M km²), 미국/중국(9.8M/9.6M km²)
- **평가**: 정확한 순서, 크기 수치, 명확한 설명

### Prompt 2: 한국어 이해 + 논리적 설명
```
인공지능이 인류에게 미치는 긍정적 영향 3가지를 설명해주세요.
```
- **평가**: 한국어 유창성, 논리적 구조, 3가지 구분 명확성

### 공통 설정
- **최대 토큰**: 256
- **각 프롬프트 1회 실행** (NPU 결정론적 특성)

## 성능 측정 지표 (앱 UI에서 수집)

| 지표 | 설명 |
|------|------|
| 프리필 (tok/s) | 프롬프트 처리 속도 |
| 생성 (tok/s) | 토큰 생성 속도 |
| 프롬프트 토큰 수 | 입력 프롬프트 토큰 |
| 생성 토큰 수 | 출력 생성 토큰 |
| 로딩 시간 (ms) | 모델 로딩 소요 시간 |

## 응답 품질 평가 기준

| 등급 | 기준 |
|------|------|
| ★★★★★ | 완벽히 정확하고 유창한 응답 |
| ★★★★☆ | 대체로 정확, 사소한 오류 |
| ★★★☆☆ | 핵심 내용 포함, 일부 부정확 |
| ★★☆☆☆ | 관련 내용이나 상당한 오류 |
| ★☆☆☆☆ | 거의 무의미한 응답 |

## 증거 스크린샷 저장
- 경로: `benchmarks/screenshots/`
- 파일명 규칙: `{model_id}_{prompt_number}_{type}.png`
  - 예: `qwen2.5-0.5b_p1_result.png`

## 결과물
- `benchmarks/BENCHMARK_RESULTS.md` - 종합 벤치마크 결과 보고서
