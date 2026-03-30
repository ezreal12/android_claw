# NPU LLM Sample App - Hexagon NPU 동작 해결책 (2026-03-27)

## 핵심 문제 및 해결

### 문제 1: libcdsprpc.so 스텁 번들
- Hexagon SDK의 libcdsprpc.so를 CMake에서 직접 링크하면 APK에 10KB 스텁이 번들됨
- 스텁이 시스템 벤더 라이브러리(/vendor/lib64/libcdsprpc.so)를 가림
- 증상: `adsprpc: remote.c:32: Control stubbed routine - Return failure`

### 문제 2: dlopen namespace 제약
- 앱의 classloader namespace (clns-N)에서 /vendor/lib64/ 직접 접근 불가
- dlopen("libcdsprpc.so") 이름만으로는 벤더 라이브러리를 찾지 못함
- 절대 경로로도 namespace 제약으로 접근 불가

### 문제 3: NEEDED 링크 시 크래시
- libnpullm.so에 NEEDED libcdsprpc.so를 넣으면 System.loadLibrary 시 크래시
- `UnsatisfiedLinkError: dlopen failed: library "libcdsprpc.so" not found`

### 최종 해결책
1. CMake에서 libcdsprpc.so를 NEEDED에서 **완전 제거** (dl만 링크)
2. AndroidManifest.xml에 `<uses-native-library android:name="libcdsprpc.so" android:required="false" />` 추가
3. 이렇게 하면 Android가 앱의 linker namespace에 libcdsprpc.so를 추가해줌
4. htp-drv.cpp의 `dlopen("libcdsprpc.so")`이 시스템 벤더 라이브러리를 찾을 수 있게 됨

### Galaxy S25 Ultra 테스트 결과
- SoC: SM8750 (Snapdragon 8 Elite)
- Hexagon: V79
- Skel: libggml-htp-v79.so
- Domain: 3 (cDSP)
- Unsigned PD: Y (root 불필요)
- FastRPC 정상 연결
