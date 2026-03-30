# NPU LLM 샘플 앱 구축을 위한 통합 분석 보고서

> 분석일: 2026-03-25
> 목표: cui-llama.rn의 NPU 엔진을 이식하여 Galaxy S25 Ultra에서 NPU로 LLM을 구동하는 샘플 앱 개발

---

## 1. 핵심 발견 요약

### 1.1 cui-llama.rn의 NPU 엔진 핵심 특성

| 항목 | 내용 |
|------|------|
| **NPU 접근 방식** | **QNN SDK 미사용** → FastRPC + dspqueue로 Hexagon cDSP 직접 통신 |
| **NPU 백엔드 위치** | `cpp/ggml-hexagon/` (~18,000줄 C/C++) |
| **RN 의존성** | **없음** - NPU 백엔드는 완전 독립적 |
| **모델 포맷** | GGUF 직접 사용 (변환 불필요) |
| **양자화** | Q4_0, Q8_0, MXFP4 (HVX x4x2 리패킹) |
| **지원 연산** | 24+ GGML 연산 (MUL_MAT, FLASH_ATTN, SOFTMAX, ROPE 등) |

### 1.2 Galaxy S25 Ultra 하드웨어

| 항목 | 스펙 |
|------|------|
| **SoC** | Snapdragon 8 Elite (SM8750-AB, TSMC 3nm) |
| **NPU** | Hexagon NPU HTP Gen 4, ~50 TOPS (INT8) |
| **NPU 구성** | Scalar + Vector(HVX) + Tensor(HTA) Accelerator |
| **VTCM** | ~15MB 고속 공유 메모리 |
| **RAM** | 12GB LPDDR5X |
| **Hexagon 버전** | V75 (V79 가능) |

### 1.3 NPU 접근 경로 최종 결론

```
✅ 권장 경로: FastRPC/cDSP 직접 접근 (cui-llama.rn 방식)
   → 동적 연산 디스패치, GGUF 직접 사용, 모델 변환 불필요
   → llm.npu 논문 결과: CPU 대비 7.9~12.5x 프리필 속도 향상

❌ QNN SDK 방식: LLM에 부적합 (정적 그래프 제약)
❌ NNAPI: Android 15에서 deprecated
❌ Samsung ONE/Neural SDK: Exynos 전용, S25 Ultra(Snapdragon)에서 사용 불가
```

---

## 2. 아키텍처 설계

### 2.1 전체 시스템 아키텍처

```
┌─────────────────────────────────────────────────────┐
│                  샘플 앱 (Android)                    │
│                                                     │
│  ┌──────────────────────────────────────────────┐   │
│  │  Phase 1: C++ CLI (adb shell)                │   │
│  │  Phase 2: Kotlin UI + JNI (APK)              │   │
│  └──────────────────────────────────────────────┘   │
│                       │                              │
│  ┌──────────────────────────────────────────────┐   │
│  │  llama.cpp Core                               │   │
│  │  (llama-context, llama-model, llama-sampler)  │   │
│  └──────────────────────────────────────────────┘   │
│                       │                              │
│  ┌──────────────────────────────────────────────┐   │
│  │  GGML Backend System                          │   │
│  │  (ggml-backend-reg → 백엔드 자동 감지)         │   │
│  └──────────────────────────────────────────────┘   │
│            │                        │                │
│  ┌─────────────────┐    ┌──────────────────────┐    │
│  │   ggml-cpu      │    │   ggml-hexagon       │    │
│  │  (ARM NEON)     │    │  (NPU 백엔드)        │    │
│  │  [폴백 용]       │    │                      │    │
│  └─────────────────┘    │  Host: ggml-hexagon  │    │
│                          │  .cpp + htp-drv.cpp  │    │
│                          │       │ FastRPC      │    │
│                          │  DSP: matmul, attn,  │    │
│                          │  softmax, rope 커널  │    │
│                          └──────────────────────┘    │
└─────────────────────────────────────────────────────┘
```

### 2.2 NPU 추론 파이프라인

```
모델 로딩 (GGUF)
  │
  ├── 가중치 → rpcmem_alloc2() → CPU-DSP 공유 메모리 할당
  ├── Q4_0/Q8_0 → repack_q4_0_q4x4x2() → HVX 최적화 리패킹
  └── fastrpc_mmap() → DSP 도메인에 메모리 매핑

추론 실행
  │
  ├── ggml 연산 그래프 생성
  ├── supports_op() → NPU 지원 여부 판단
  │   ├── [지원] → dspqueue_write(req) → DSP에서 HVX 커널 실행
  │   └── [미지원] → CPU 폴백 (ARM NEON)
  └── dspqueue_read(rsp) → 결과 수신
```

---

## 3. 핵심 의존성 및 요구사항

### 3.1 빌드 시 필요

| 도구 | 버전 | 용도 |
|------|------|------|
| **Android NDK** | r27+ (r28 권장) | ARM64 크로스 컴파일 |
| **CMake** | 3.22+ | 빌드 시스템 |
| **Hexagon SDK** | 6.4.0.2 | DSP 코드 빌드 (Hexagon LLVM) |
| **Hexagon Tools** | LLVM 8.7+ | DSP 크로스 컴파일러 |

### 3.2 런타임 필요 (디바이스)

| 라이브러리 | 위치 | 비고 |
|-----------|------|------|
| **libcdsprpc.so** | 시스템 내장 | FastRPC 통신 (별도 배포 불필요) |
| **libggml-htp-v75.so** | 앱과 함께 배포 | DSP skel 라이브러리 (빌드 산출물) |
| **unsigned PD 설정** | `setprop vendor.fastrpc.process.unsigned 1` | 개발 시 필수 |

### 3.3 모델

| 모델 | 양자화 | 크기 | RAM | 권장도 |
|------|--------|------|-----|--------|
| Llama 3.2 1B | Q4_0 | ~700MB | 4GB | 테스트용 |
| Llama 3.2 3B | Q4_0 | ~2GB | 6GB | **권장** |
| Qwen2.5 3B | Q4_0 | ~2GB | 6GB | 권장 |
| Phi-4 Mini 3.8B | Q4_0 | ~2.5GB | 6GB | 권장 |

---

## 4. 이식 전략

### 4.1 두 가지 접근 방식 비교

#### 방식 A: cui-llama.rn에서 직접 추출 (권장)

```
장점:
  ✅ NPU 백엔드 (ggml-hexagon)가 가장 완성도 높음
  ✅ 24+ 연산 지원, Flash Attention 포함
  ✅ HVX 최적화된 커널 (matmul, softmax, rope 등)
  ✅ Q4_0, Q8_0, MXFP4 양자화 지원
  ✅ RN 의존성 없이 독립 추출 가능

단점:
  ⚠️ LM_ 접두사 적용되어 있음 (원본 llama.cpp와 심볼 충돌 방지)
  ⚠️ Hexagon SDK 6.4.0.2 필요 (빌드 시)
  ⚠️ HTP skel 라이브러리 빌드 필요
```

#### 방식 B: llama.cpp 공식 + ggml-hexagon 참조

```
장점:
  ✅ 최신 llama.cpp 코드 사용 가능
  ✅ 공식 Hexagon 백엔드 (In Progress)

단점:
  ⚠️ 공식 백엔드 아직 미완성
  ⚠️ cui-llama.rn보다 연산 지원 범위 적음
```

### 4.2 권장 전략: 하이브리드 접근

```
1단계: cui-llama.rn의 빌드 시스템 활용 → C++ CLI 바이너리 생성
2단계: 디바이스에서 NPU 추론 검증
3단계: Android APK 앱으로 확장
```

---

## 5. 구현 로드맵

### Phase 1: 환경 구축 + CPU 기준 성능 (1~2일)

```bash
# 1. 개발 환경 확인
adb devices                        # Galaxy S25 Ultra 연결 확인
adb shell getprop ro.board.platform # SM8750 확인

# 2. llama.cpp CPU 빌드 (기준 성능 측정용)
cmake -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
      -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 \
      -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF ..
cmake --build . -j$(nproc)

# 3. 디바이스 배포 + 벤치마크
adb push llama-bench /data/local/tmp/
adb push model-Q4_0.gguf /data/local/tmp/
adb shell "/data/local/tmp/llama-bench -m /data/local/tmp/model-Q4_0.gguf -p 512 -n 128 -t 4"
```

### Phase 2: NPU 백엔드 빌드 + 검증 (3~5일)

```bash
# 1. cui-llama.rn 클론 및 NPU 백엔드 추출
git clone https://github.com/Vali-98/cui-llama.rn.git
# cpp/ggml-hexagon/ 디렉토리가 핵심

# 2. Hexagon SDK 설정
export HEXAGON_SDK_ROOT=~/Qualcomm/Hexagon_SDK/6.4.0.2

# 3. HTP skel 라이브러리 빌드 (DSP 측 코드)
# scripts/build-hexagon-htp.sh 참조

# 4. 호스트 + NPU 백엔드 통합 빌드
cmake -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
      -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 \
      -DCMAKE_BUILD_TYPE=Release \
      -DLM_GGML_USE_HEXAGON=ON \
      -DHEXAGON_SDK_ROOT=$HEXAGON_SDK_ROOT ..

# 5. 디바이스 배포
adb shell setprop vendor.fastrpc.process.unsigned 1
adb push llama-cli /data/local/tmp/
adb push libggml-htp-v75.so /data/local/tmp/
adb shell "export ADSP_LIBRARY_PATH=/data/local/tmp && \
           /data/local/tmp/llama-cli -m /data/local/tmp/model.gguf -ngl 99"
```

### Phase 3: Android APK 앱 (3~5일)

```
- Kotlin + Jetpack Compose UI
- JNI 바인딩으로 llama.cpp + ggml-hexagon 호출
- 채팅 인터페이스
- NPU/CPU 백엔드 전환 기능
- 성능 모니터링 (tok/s 표시)
```

---

## 6. 기술적 리스크 및 대응

| 리스크 | 심각도 | 대응 방안 |
|--------|--------|----------|
| Hexagon SDK 획득 어려움 | 🔴 높음 | Qualcomm Developer 등록, QPM3 사용 |
| unsigned PD 미지원 | 🟡 중간 | `setprop` 설정, 또는 Qualcomm DSP 서명 |
| HTP skel 빌드 실패 | 🟡 중간 | cui-llama.rn 프리빌트 skel 활용 |
| 모델 크기 > RAM | 🟢 낮음 | 3B 이하 모델 사용 (12GB RAM) |
| NPU 연산 미지원으로 CPU 폴백 | 🟡 중간 | supports_op 로그로 확인, 지원 연산 모델 선택 |

---

## 7. 예상 성능

| 시나리오 | 프리필 (tok/s) | 생성 (tok/s) | 출처 |
|---------|---------------|-------------|------|
| CPU (ARM NEON, 4T) | 40~60 | 10~15 | llama-bench 추정 |
| NPU (Hexagon, FastRPC) | 300~750 | 15~30 | llm.npu 논문 기반 (7.9~12.5x) |
| NPU (Genie 런타임) | ~90 | 15~20 | Nexa AI 벤치마크 |

> llm.npu 논문 결과: Snapdragon 8 Gen 3에서 Llama 2 7B Q4_0 기준
> - 프리필: CPU 45.9 → NPU 575 tok/s (12.5x)
> - 에너지: CPU 대비 59.5x 절감

---

## 8. 참조 프로젝트 우선순위

| 순위 | 프로젝트 | 용도 |
|------|---------|------|
| 1 | **cui-llama.rn** (Vali-98) | NPU 백엔드 코드 직접 이식 |
| 2 | **llama-cpp-qnn-builder** (chraac) | 빌드 시스템 참조 |
| 3 | **ggml-hexagon** (jeffzhou2000) | 공식 Hexagon 백엔드 참조 |
| 4 | **llama.cpp** (ggml-org) | llama.android 예제 앱 참조 |
| 5 | **kantv** (kantv-ai) | 완전한 Android 앱 구조 참조 |

---

## 9. 상세 분석 보고서 목록

| 보고서 | 파일 | 분량 |
|--------|------|------|
| cui-llama.rn NPU 모듈 분석 | `analysis_cui_llama_rn_npu_module.md` | ~600줄 |
| Galaxy S25 Ultra NPU SDK 조사 | `analysis_galaxy_s25_npu_sdk.md` | ~568줄 |
| llama.cpp QNN 백엔드 분석 | `analysis_llama_cpp_qnn_backend.md` | ~600줄 |
| Android NDK 빌드 전략 | `analysis_android_ndk_build_strategy.md` | ~600줄 |
