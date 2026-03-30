# llama.cpp QNN/Hexagon NPU 백엔드 분석 요약 (2026-03)

## 핵심 정보

### Qualcomm NPU 지원 경로 (3가지)
1. **Hexagon 백엔드 (공식)**: `ggml/src/ggml-hexagon/`, `GGML_HEXAGON=ON`, 공식 리포에 병합됨
2. **QNN 백엔드 PR #12063** (chraac): Draft PR, 3계층 아키텍처, WoA 지원
3. **QNN 백엔드 PR #12326** (jeffzhou2000): Open PR, 단일파일 기반, HWACCEL_QNN + HWACCEL_CDSP

### 공식 백엔드 목록
- `Hexagon [In Progress]` - Snapdragon 타겟
- QNN이라는 별도 백엔드는 공식 미병합

### 지원 연산
- ADD, MUL, SUB, DIV, LOG, SQRT (FP32)
- MUL_MAT (FP32) - 부분 지원
- 양자화 MUL_MAT (Q4_0 등) - 미완성 (가장 큰 병목)

### 빌드
- Hexagon SDK 6.x + Android NDK r28b
- `cmake --preset arm64-android-snapdragon-release`
- `GGML_HEXAGON=ON`, `HEXAGON_SDK_ROOT` 설정

### 제한사항
- 32비트 주소 공간 (cDSP) -> 4B 이하 모델 권장
- 양자화 MUL_MAT NPU 오프로드 미완성
- NNAPI 백엔드 없음 (Android 15에서 NNAPI 폐기)

### 관련 프로젝트
- chraac/llama-cpp-qnn-builder
- jeffzhou2000/ggml-hexagon (PR #12326)
- haozixu/llama.cpp-npu (논문: arXiv 2509.23324)

### QNN SDK
- Qualcomm AI Engine Direct
- 핵심 API: QnnBackend, QnnContext, QnnGraph, QnnTensor
- HTP 백엔드: libQnnHtp.so + libQnnHtpV##Skel.so
