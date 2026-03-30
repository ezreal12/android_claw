# cui-llama.rn NPU/Hexagon 아키텍처 분석 요약

## 프로젝트 개요
- GitHub: Vali-98/cui-llama.rn (ChatterUI용 llama.rn 포크)
- 원본: mybigday/llama.rn (React Native llama.cpp 바인딩)
- 버전: 1.11.7
- llama.cpp 소스를 third_party에서 cpp/로 복사, LM_ 접두사 적용

## NPU 백엔드: ggml-hexagon
- 위치: cpp/ggml-hexagon/ (약 18,000줄)
- Qualcomm Hexagon DSP/HTP (Tensor Processor) 직접 접근
- QNN SDK 미사용 - FastRPC + dspqueue 기반 커스텀 구현
- 지원 SoC: SM8450+ (Snapdragon 8 Gen 1 이상)
- 지원 HTP 버전: v68, v69, v73, v75, v79, v81

## 핵심 아키텍처
1. 호스트 측 (ARM CPU): ggml-hexagon.cpp, htp-drv.cpp
   - rpcmem 공유 메모리 버퍼 할당
   - dspqueue를 통한 비동기 요청/응답
   - Q4_0, Q8_0, MXFP4 양자화 데이터 리패킹 (x4x2 포맷)
2. 디바이스 측 (Hexagon DSP): htp/ 디렉토리
   - HVX 인트린식 기반 연산 커널
   - worker-pool 멀티스레드 실행
   - DMA 전송 최적화

## 지원 연산
MUL_MAT, MUL_MAT_ID, ADD, MUL, SUB, DIV, RMS_NORM, SOFTMAX,
ROPE, FLASH_ATTN_EXT(실험적), SET_ROWS, GET_ROWS, CPY, ARGSORT,
SILU, GELU, SWIGLU, SQR, SQRT, SUM_ROWS, SCALE

## 빌드 시스템
- Hexagon SDK 6.4.0.2 필요
- HTP skel 라이브러리는 별도 빌드 (build-hexagon-htp.sh)
- Android assets에 libggml-htp-v*.so 배포
- RN 앱에서 ADSP_LIBRARY_PATH 설정 후 런타임 로드
