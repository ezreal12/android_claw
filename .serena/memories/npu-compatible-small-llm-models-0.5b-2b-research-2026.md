# NPU 호환 소형 LLM 모델 조사 결과 (0.5B~2B, 2026-03-27)

## 타겟: Galaxy S25 Ultra (Snapdragon 8 Elite, Hexagon V79 NPU, ggml-hexagon)

## 핵심 추천 모델 (Q4_0 GGUF)

### 1순위
- **Qwen2.5-1.5B-Instruct**: Q4_0 ~1.0GB, Apache 2.0, 다국어(한국어O), 인증 불필요
- **Llama 3.2 1B Instruct**: Q4_0 ~0.77GB, Llama Community, Meta 모바일 최적화, HF 인증 필요
- **Gemma 3 1B IT QAT**: Q4_0 ~0.6GB, Gemma License, Google QAT 최적화, HF 인증 필요

### 2순위
- **Qwen2.5-0.5B-Instruct**: Q4_0 ~0.35GB, Apache 2.0 - NPU 테스트 최적
- **SmolLM2 1.7B**: Q4_0 ~0.99GB, Apache 2.0 - 효율적 영어
- **SmolLM2 135M/360M**: 초소형 데모용
- **StableLM 2 1.6B Chat**: Q4_0 ~0.92GB, 7개 언어 - 등록 필요
- **TinyLlama 1.1B**: Q4_0 ~0.64GB, Apache 2.0 - 다소 구형

### 범위 초과 (참고)
- Phi-3.5 Mini / Phi-4 Mini: 3.8B, Q4_0 ~2.2GB, MIT - 파라미터 범위 초과
- Gemma 2 2B: 2.61B, Q4_0 ~1.6GB - 범위 경계

## NPU 제약 사항
- cDSP: 32비트 주소 공간 -> 4GB 이하 모델 권장
- Galaxy S25 Ultra RAM: 12GB
- Hexagon 백엔드: 양자화 MUL_MAT NPU 오프로드 진행 중

## llama.cpp 지원 아키텍처
- llama: Llama 3.2, TinyLlama, SmolLM2
- qwen2: Qwen2.5 시리즈
- phi3/phi4: Phi-3.5/4 Mini
- gemma2/gemma3: Gemma 2/3
- stablelm: StableLM 2

## 라이선스
- 상업적 무제한: Apache 2.0 (Qwen, SmolLM2, TinyLlama), MIT (Phi)
- 조건부: Llama Community (7억MAU 이하), Gemma (약관동의), StabilityAI (등록)
