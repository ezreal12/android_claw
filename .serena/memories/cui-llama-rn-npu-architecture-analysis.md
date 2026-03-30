# cui-llama.rn NPU 아키텍처 분석 (2026-03-25)

## 핵심 사실
- cui-llama.rn (Vali-98/cui-llama.rn)은 mybigday/llama.rn의 포크, ChatterUI 전용
- **QNN SDK를 사용하지 않음** → FastRPC + dspqueue로 Hexagon DSP 직접 통신
- NPU 백엔드: cpp/ggml-hexagon/ (약 18,000줄 C/C++)
  - 호스트: ggml-hexagon.cpp (3,234줄) + htp-drv.cpp
  - DSP: htp/ 디렉토리 (matmul-ops, flash-attn-ops, softmax-ops 등)
- React Native 의존성 없이 NPU 백엔드 완전 독립 사용 가능
- 지원 양자화: Q4_0, Q8_0, MXFP4 (HVX x4x2 리패킹)
- 24+ GGML 연산 지원 (MUL_MAT, FLASH_ATTN_EXT, SOFTMAX, ROPE 등)
- 모든 심볼에 LM_/lm_ 접두사 적용 (llama.cpp 원본과 구분)

## 빌드 요구사항
- Hexagon SDK 6.4.0.2 (빌드 시)
- libcdsprpc.so (런타임, Android 시스템에 내장)
- SoC: SM8450+ (Snapdragon 8 Gen 1 이상)

## Galaxy S25 Ultra NPU
- Snapdragon 8 Elite (SM8750-AB), Hexagon NPU HTP Gen 4
- ~50 TOPS (INT8), VTCM ~15MB
- Hexagon V75/V79 아키텍처
- NNAPI deprecated (Android 15+)
- Samsung ONE/Neural SDK는 Exynos용이라 S25 Ultra에서 사용 불가

## 접근 경로 비교
1. QNN SDK (정적 그래프) - 안정적이나 LLM에 부적합
2. FastRPC/cDSP 직접 (cui-llama.rn 방식) - 동적 디스패치, GGUF 직접 사용
3. Qualcomm Genie - LLM 전용 최적화, 특정 모델만 지원

## 참조 프로젝트
- chraac/llama-cpp-qnn-builder: QNN+Hexagon 빌드 최고 완성도
- jeffzhou2000/ggml-hexagon: llama.cpp 공식 Hexagon 백엔드
- llm.npu 논문: CPU 대비 7.9~12.5x 프리필 속도, 35~59x 에너지 절감
