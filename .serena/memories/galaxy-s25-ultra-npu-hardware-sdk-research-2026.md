# Galaxy S25 Ultra NPU 하드웨어 및 SDK 조사 결과

## 하드웨어
- SoC: Snapdragon 8 Elite (SM8750-AB), 3nm TSMC
- NPU: Hexagon NPU (HTP Gen 4)
- TOPS: 50 TOPS (INT8 기준), 이전 세대 대비 45% 향상
- 아키텍처: Fused AI accelerator (scalar + vector + tensor)
- 지원 데이터 타입: INT4, INT8, INT16, FP16, 혼합 정밀도 (INT8+INT16)
- 특징: Micro Tile Inferencing, Hexagon Direct Link, 대용량 공유 메모리
- Sensing Hub: 듀얼 Micro NPU (오디오/센서)
- Galaxy S25 Ultra용 특별 커스텀 버전 (SM8750-AB)

## 후속 세대 (8 Elite Gen 5, SM8850)
- 12 scalar + 8 vector + 1 accelerator 구성
- INT2, INT4, INT8, INT16, FP8, FP16 지원
- 64비트 메모리 가상화
- Gen AI 모델 암호화 지원

## SDK 경로
1. **QNN SDK (Qualcomm AI Engine Direct)**: 최신 QAIRT 2.34.0, HTP 백엔드로 NPU 직접 접근
2. **Qualcomm Genie**: LLM 전용 경량 추론 런타임
3. **Samsung ONE**: 오픈소스 프레임워크 (github.com/samsung/one), Exynos NPU 타깃
4. **Samsung Neural SDK 3.0**: 2021년 마지막 업데이트, Caffe/TF/ONNX 지원
5. **Android NNAPI**: Android 15에서 deprecated
6. **LiteRT (TFLite) + QNN Accelerator**: Google 권장 경로

## LLM 성능 사례
- Nexa AI: Galaxy S25 Ultra에서 NPU 90 tok/s (CPU 37 tok/s)
- Genie Runtime: Llama 3B → 10 tok/s, Llama 8B → 5 tok/s (NPU)
- Liquid AI LFM2-24B-A2B: 35.4 tok/s (NPU)
- llama.cpp hexagon-npu backend: PR #12326, #16547 (merged Oct 2025)

## cui-llama.rn
- llama.rn 포크, React Native 바인딩
- Hexagon NPU 실험적 지원: devices: ['HTP0'] 파라미터
- OpenCL 백엔드 (Adreno GPU) 지원
