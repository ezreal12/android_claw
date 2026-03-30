# NPU 호환 대형 LLM 모델 조사 (7B~8B) - 2026-03-27

## 대상 환경
- Galaxy S25 Ultra (12GB RAM, Snapdragon 8 Elite, Hexagon V79 NPU)
- ggml-hexagon 백엔드, GGUF Q4_0 양자화
- cDSP 32비트 주소 공간 → 4GB 이하 모델 권장

## 모델별 Q4_0 파일 크기 (GGUF)
| 모델 | Q4_0 크기 | 파라미터 |
|------|----------|---------|
| Llama 3.1 8B | ~4.68GB | 8B |
| Llama 3.1 8B Instruct | ~4.68GB | 8B |
| Qwen2.5 7B | ~4.44GB | 7.6B |
| Qwen2.5 7B Instruct | ~4.44GB | 7.6B |
| Mistral 7B v0.3 | ~4.11GB | 7.2B |
| Mistral 7B Instruct v0.3 | ~4.11GB | 7.2B |
| Gemma 2 9B IT | ~5.44GB | 9.2B |
| Yi 1.5 6B Chat | ~3.48GB | 6B |
| DeepSeek-R1-Distill-Qwen-7B | ~4.44GB | 7.6B |
| DeepSeek-R1-Distill-Llama-8B | ~4.68GB | 8B |
| Phi-3 Medium (14B) | ~8GB+ | 14B (범위 초과) |

## 라이선스
- Llama 3.1: Llama 3.1 Community License (상업적 사용 가능, 7억 MAU 제한)
- Qwen2.5 7B: Apache 2.0
- Mistral 7B v0.3: Apache 2.0
- Gemma 2 9B: Gemma Terms of Use (상업적 사용 가능)
- Yi 1.5 6B: Apache 2.0
- DeepSeek-R1: MIT License

## GGUF 다운로드 소스
- bartowski: 가장 인기 있는 GGUF 양자화 제공자
- QuantFactory: 대안 GGUF 제공자
- mradermacher: 대안 GGUF 제공자
- 공식 모델 제공자별 GGUF-my-repo 변환본

## 핵심 제약
1. cDSP 32비트 주소 → 4GB 이하 모델만 NPU 오프로드 가능
2. Q4_0 MUL_MAT NPU 오프로드 아직 미완성 (ggml-hexagon 진행 중)
3. 12GB RAM에서 모델 + 컨텍스트 + OS 고려 시 ~4.5GB 이하 모델 안전
4. Gemma 2 9B (5.44GB)는 NPU 제약 초과, RAM은 여유 있으나 주의 필요
