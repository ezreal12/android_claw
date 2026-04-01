# 소형 LLM 코딩 벤치마크 비교 (2025)

## HumanEval (Pass@1) - Instruct 모델 기준

| 모델 | 크기 | HumanEval | MBPP | IFEval | 비고 |
|------|------|-----------|------|--------|------|
| Qwen2.5-Coder-0.5B-Instruct | 0.5B | 61.6 | 52.4 | - | 코딩 특화 |
| Qwen2.5-Coder-1.5B-Instruct | 1.5B | 70.7 | 69.2 | - | 코딩 특화 |
| Qwen2.5-Coder-3B-Instruct | 3B | 84.1 | 73.6 | - | 코딩 특화, 7B급 성능 |
| Qwen2.5-3B-Instruct | 3B | 72.0 | 65.3 | 59.0 | 범용 |
| Phi-4-Mini-Instruct | 3.8B | 74.4 | 65.3 | 70.1 | 추론/수학 강점 |
| Llama-3.2-3B-Instruct | 3B | 62.8 | 67.2 | 68.0 | 영어 전용 |
| Llama-3.2-1B-Instruct | 1B | ~45 (추정) | - | 59.5 | 영어 전용 |
| DeepSeek-Coder-1.3B-Instruct | 1.3B | 65.9 | 65.3 | - | 코딩 특화 |
| Yi-Coder-1.5B-Chat | 1.5B | 69.5 | 65.9 | - | 코딩 특화 |
| CodeLlama-7B-Instruct | 7B | 40.9 | 54.0 | - | 구형 |
| Qwen2.5-7B-Instruct | 7B | 84.8 (75) | 76.3 | 69.5 | 범용 |
| Qwen2.5-Coder-7B-Instruct | 7B | 88.4 | 83.5 | - | 코딩 최강 |

## 주요 발견
1. Qwen2.5-Coder-3B-Instruct (HE 84.1)은 CodeLlama-7B (HE 40.9)의 2배 이상 성능
2. Phi-4-Mini (HE 74.4)는 3B급 최강 추론/수학, IFEval 70.1로 지시 따르기 우수
3. Llama 3.2 3B (HE 62.8)는 코딩 능력이 Qwen/Phi 대비 낮음
4. 코딩 특화 모델(Coder)이 범용 모델 대비 HumanEval에서 10-15% 높은 점수
5. Qwen2.5-Coder-7B-Instruct (HE 88.4)는 소형 모델 중 최강

## 라이선스
- Qwen2.5-Coder: 0.5B/1.5B/7B = Apache 2.0, 3B = Qwen Research License
- Phi-4-Mini: MIT
- Llama 3.2: Llama Community License (7억 MAU 제한)
- DeepSeek-Coder: MIT 또는 DeepSeek License
- Yi-Coder: Apache 2.0

## GGUF/llama.cpp 지원
- 모든 모델 GGUF 변환 가능 (bartowski, QuantFactory 등)
- Q4_K_M 양자화 시 크기: 0.5B~350MB, 1.5B~1GB, 3B~1.8-2GB, 7B~4.4GB
