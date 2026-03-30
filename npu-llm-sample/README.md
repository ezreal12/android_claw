# NPU LLM Sample

Galaxy S25 Ultra(Snapdragon 8 Elite, Hexagon V79)의 NPU에서 LLM 추론을 실행하는 Android 네이티브 샘플 앱입니다. [cui-llama.rn](https://github.com/Vali-98/cui-llama.rn)의 Hexagon HTP 백엔드를 활용합니다.

## 프로젝트 구조

```
npu-llm-sample/
├── app/                           # Android 앱 모듈
│   └── src/main/
│       ├── assets/ggml-hexagon/   # HTP skel 라이브러리 (.so)
│       ├── cpp/                   # C++ 네이티브 코드
│       └── java/                  # Java/Kotlin 코드
├── build-scripts/
│   ├── setup-env.sh               # 개발환경 설정 (Hexagon SDK 다운로드)
│   ├── build-htp-skel.sh          # HTP skel 라이브러리 빌드 (Docker)
│   ├── build-apk.sh               # APK 빌드 자동화
│   └── hexagon-sdk-setup-guide.md # SDK 설치 상세 가이드
├── llama-cpp-src/                 # llama.cpp 소스
└── gradle/                        # Gradle 설정
```

## 빌드 방법

### 1. 환경 설정

Hexagon SDK 다운로드 및 Docker 이미지 준비:

```bash
./build-scripts/setup-env.sh
```

### 2. HTP Skel 라이브러리 빌드

Hexagon DSP에서 실행되는 skel 라이브러리를 빌드합니다:

```bash
# Docker 빌드 (권장)
./build-scripts/build-htp-skel.sh

# 네이티브 Linux 빌드
USE_DOCKER=no ./build-scripts/build-htp-skel.sh
```

빌드 대상 DSP 버전:
- **v75** - Snapdragon 8 Gen 3 (Galaxy S24)
- **v79** - Snapdragon 8 Elite (Galaxy S25 Ultra)

### 3. APK 빌드

```bash
# Debug APK
./build-scripts/build-apk.sh

# Release APK
./build-scripts/build-apk.sh release

# HTP 없이 CPU-only 빌드
./build-scripts/build-apk.sh --skip-htp
```

### 4. 설치 및 실행

```bash
# APK 설치
adb install app/build/outputs/apk/debug/app-debug.apk

# GGUF 모델 파일을 디바이스에 복사
adb push your-model.gguf /sdcard/Download/
```

## 요구사항

- Android Studio (또는 Android SDK + NDK 27.2.12479018)
- Docker (HTP skel 빌드용)
- Galaxy S25 Ultra 또는 Snapdragon 8 Elite 탑재 기기 (NPU 실행)

## HTP 라이브러리 동작 방식

```
빌드 시: libggml-htp-v79.so → assets/ggml-hexagon/ → APK 패키징
런타임: APK assets → 앱 개인 디렉토리 추출 → FastRPC → Hexagon DSP 실행
```

HTP skel 라이브러리가 없으면 CPU-only 모드로 동작합니다.
