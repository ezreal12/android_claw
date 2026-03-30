# NPU 호환 중형 LLM 모델 조사 결과 (3B~4B, 2026-03-27)

## 대상: Galaxy S25 Ultra (Snapdragon 8 Elite, Hexagon V79 NPU)

## 모델별 Q4_0 GGUF 파일 크기
- Llama 3.2 3B Instruct: 1.92 GB (llama 아키텍처, Meta 승인 필요)
- Qwen2.5 3B Instruct: 1.82 GB (qwen2 아키텍처, 인증 불필요, Qwen Research License)
- Phi-4 Mini 3.8B Instruct: 2.33 GB (phi3 아키텍처, MIT 라이선스)
- Gemma 3 4B IT: 2.36 GB (gemma3 아키텍처, Gemma ToU)
- Ministral 3 3B Instruct: 2.05 GB (mistral3 아키텍처, Apache 2.0)
- StableLM Zephyr 3B: 1.61 GB (stablelm 아키텍처, Stability AI Community License)

## NPU 호환성 우선순위
1. Qwen2.5 3B Instruct - 인증 불필요, 한국어 지원, 작은 크기
2. Llama 3.2 3B Instruct - llama 아키텍처 = Hexagon 기본 타겟
3. Phi-4 Mini 3.8B - MIT 라이선스, 최강 벤치마크
4. Ministral 3 3B - Apache 2.0, 비전 지원, 최신

## 라이선스 (상업적 완전 자유)
- Apache 2.0: Ministral 3 3B
- MIT: Phi-4 Mini 3.8B

## 주요 GGUF 다운로드 URL
- bartowski/Llama-3.2-3B-Instruct-GGUF
- bartowski/Qwen2.5-3B-Instruct-GGUF
- bartowski/microsoft_Phi-4-mini-instruct-GGUF
- bartowski/google_gemma-3-4b-it-GGUF
- bartowski/mistralai_Ministral-3-3B-Instruct-2512-GGUF
- TheBloke/stablelm-zephyr-3b-GGUF

## Qwen2.5 3B 라이선스 주의
- 3B와 72B만 Qwen Research License (비상업 무료, 상업 별도)
- 나머지 크기(0.5B~32B)는 Apache 2.0

## RAM 사용량: 모든 모델 Q4_0 기준 12GB 이내 충분 (최대 ~3.5GB)
