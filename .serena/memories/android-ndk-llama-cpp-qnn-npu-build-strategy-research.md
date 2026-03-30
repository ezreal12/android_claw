# Android NDK + llama.cpp + QNN NPU 빌드 전략 조사 결과

## 핵심 프로젝트들
1. **llama.cpp 공식**: `examples/llama.android` - Kotlin/JNI 기반 Android 앱
2. **chraac/llama-cpp-qnn-builder**: QNN SDK + Hexagon NPU FastRPC 백엔드, Docker 기반 빌드
3. **jeffzhou2000/ggml-hexagon**: ggml-hexagon 백엔드, QNN-NPU와 cDSP 모두 지원
4. **kantv-ai/kantv**: ggml-hexagon 기반 Android 앱 (llama.cpp + whisper.cpp)
5. **cui-llama.rn (Vali-98)**: React Native llama.cpp 바인딩, Hexagon NPU 실험적 지원

## 빌드 명령어 (NDK + CMake)
```bash
cmake -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DBUILD_SHARED_LIBS=OFF \
  ..
```

## QNN/NPU 접근 방식
- **QNN SDK 방식**: libQnnHtp.so 등 공유 라이브러리 사용, 정적 그래프 기반
- **FastRPC/cDSP 방식**: Hexagon SDK LLVM 툴체인으로 직접 NPU 코드 생성, QNN 의존성 없음
- **libcdsprpc.so**: Android 시스템 vendor 라이브러리, CPU-NPU 공유 메모리 제공

## 지원 SoC
- SM8450 (Snapdragon 8 Gen 1+), SM8550 (8 Gen 2), SM8650 (8 Gen 3), SM8750-AB (8 Elite/Gen4)
- Galaxy S25 Ultra = Snapdragon 8 Elite (SM8750)

## 모델 배포
- `adb push model.gguf /data/local/tmp/` 또는 `/storage/emulated/0/Android/data/<pkg>/files`
- GGUF 포맷 네이티브 지원, mmap으로 메모리 효율적 로딩

## 성능 참고
- Qualcomm Genie: 3B 모델 ~10 tok/s, 8B 모델 ~5 tok/s (NPU 전용)
- llm.npu 논문: llama.cpp-CPU 대비 7.9-12.5x 빠른 프리필 속도
