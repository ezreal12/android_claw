# Hexagon SDK 설치 상태 및 HTP Skel 빌드 가이드

## 1. 현재 환경 SDK 설치 상태

### 1.1 시스템 정보
| 항목 | 값 |
|------|-----|
| OS | Ubuntu 24.04.4 LTS (Noble Numbat) |
| 커널 | Linux 6.14.0-37-generic x86_64 |
| Docker | v28.2.2 (사용 가능) |
| QPM3 | **미설치** |
| Hexagon SDK | **미설치** |

### 1.2 SDK 검색 결과
- `$HOME/.hexagon-sdk/` : 존재하지 않음
- `/opt/hexagon-sdk/` : 존재하지 않음
- `/usr/local/hexagon-sdk/` : 존재하지 않음
- `/opt/qcom/` : 존재하지 않음
- `$HOME/Qualcomm/` : 존재하지 않음
- `$HEXAGON_SDK_ROOT` 환경변수 : 설정되어 있지 않음

### 1.3 Docker 이미지 상태
- `ghcr.io/snapdragon-toolchain/arm64-android:v0.3` : **로컬에 없음** (pull 필요)

---

## 2. 필요한 SDK 버전 및 컴포넌트

cui-llama.rn의 빌드 스크립트 분석 결과:

| 컴포넌트 | 필요 버전 |
|---------|----------|
| Hexagon SDK | **6.4.0.2** |
| Hexagon Tools | **19.0.04** (toolv19) |
| HLOS 아키텍처 | 64비트 (arm64) |
| QuRT RTOS | SDK에 포함 |

### 빌드 대상 DSP 버전
| DSP 버전 | 대상 SoC | 디바이스 예시 |
|----------|----------|-------------|
| v69 | SM8450 (Snapdragon 8 Gen 1) | Galaxy S22 시리즈 |
| v73 | SM8550 (Snapdragon 8 Gen 2) | Galaxy S23 시리즈 |
| v75 | SM8650 (Snapdragon 8 Gen 3) | Galaxy S24 시리즈 |
| v79 | SM8750 (Snapdragon 8 Elite) | **Galaxy S25 Ultra** |
| v81 | SM8850 (차세대) | 미출시 |

**Galaxy S25 Ultra에 필요한 skel 버전: `libggml-htp-v79.so`** (Hexagon V79 아키텍처)

---

## 3. Hexagon SDK 설치 방법

### 방법 A: bootstrap.sh 자동 설치 (권장)

cui-llama.rn의 `bootstrap.sh`가 Hexagon SDK를 GitHub 미러에서 자동으로 다운로드합니다.

```bash
cd /home/siusiu/sandbox3/cui-llama.rn
npm run bootstrap
```

이 스크립트는 다음을 수행합니다:
1. GitHub에서 SDK tarball 다운로드:
   `https://github.com/snapdragon-toolchain/hexagon-sdk/releases/download/v6.4.0.2/hexagon-sdk-v6.4.0.2-amd64-lnx.tar.xz`
2. `$HOME/.hexagon-sdk/6.4.0.2/` 경로에 설치
3. Hexagon Tools 포함 (19.0.04)

### 방법 B: 수동 다운로드 및 설치

```bash
# 1. SDK 다운로드
HEXAGON_SDK_VERSION="6.4.0.2"
HEXAGON_INSTALL_DIR="$HOME/.hexagon-sdk"

mkdir -p "$HEXAGON_INSTALL_DIR"
cd /tmp

curl -L -o hex-sdk.tar.gz \
  "https://github.com/snapdragon-toolchain/hexagon-sdk/releases/download/v${HEXAGON_SDK_VERSION}/hexagon-sdk-v${HEXAGON_SDK_VERSION}-amd64-lnx.tar.xz"

# 2. 압축 해제
tar -xaf hex-sdk.tar.gz -C "$HEXAGON_INSTALL_DIR"

# 3. 환경변수 설정 (선택사항 - 빌드 스크립트가 자동 감지함)
export HEXAGON_SDK_ROOT="$HOME/.hexagon-sdk/6.4.0.2"
export HEXAGON_TOOLS_ROOT="$HOME/.hexagon-sdk/6.4.0.2/tools/HEXAGON_Tools/19.0.04"
```

### 방법 C: Qualcomm 공식 QPM3 (참고용)

Qualcomm Package Manager 3 (QPM3)를 통한 공식 설치 경로입니다.
현재 시스템에 QPM3가 설치되어 있지 않으며, Qualcomm 개발자 계정이 필요합니다.
**cui-llama.rn은 GitHub 미러를 사용하므로 QPM3가 불필요합니다.**

---

## 4. HTP Skel 빌드 방법

### 4.1 빌드 프로세스 개요

HTP skel 라이브러리는 Hexagon DSP에서 실행되는 공유 라이브러리(.so)입니다.
Hexagon SDK의 `hexagon-clang` 크로스 컴파일러로 빌드됩니다.

**빌드 입력:**
- 소스: `cpp/ggml-hexagon/htp/` (main.c, matmul-ops.c, softmax-ops.c 등 14개 소스 파일)
- IDL: `cpp/ggml-hexagon/htp/htp_iface.idl` (FastRPC 인터페이스 정의)
- 툴체인: `cpp/ggml-hexagon/htp/cmake-toolchain.cmake`
- CMake: `cpp/ggml-hexagon/htp/CMakeLists.txt`

**빌드 산출물:**
- `bin/arm64-v8a/libggml-htp-v69.so`
- `bin/arm64-v8a/libggml-htp-v73.so`
- `bin/arm64-v8a/libggml-htp-v75.so`
- `bin/arm64-v8a/libggml-htp-v79.so`
- `bin/arm64-v8a/libggml-htp-v81.so`
- `cpp/ggml-hexagon/htp/v73/htp_iface_stub.c` (IDL에서 생성된 stub)
- `cpp/ggml-hexagon/htp/v73/htp_iface.h` (IDL에서 생성된 헤더)

### 4.2 방법 1: Docker 빌드 (권장)

Docker를 사용하면 Hexagon SDK가 사전 설치된 컨테이너에서 빌드합니다.

```bash
cd /home/siusiu/sandbox3/cui-llama.rn

# Docker 이미지 pull (최초 1회, ~2-3GB)
docker pull --platform linux/amd64 ghcr.io/snapdragon-toolchain/arm64-android:v0.3

# HTP 라이브러리 빌드
./scripts/build-hexagon-htp.sh
```

Docker 빌드 시 `build-hexagon-htp.sh`는 자동으로 `docker-build-wrapper.sh`를 호출하여:
1. Docker 이미지 `ghcr.io/snapdragon-toolchain/arm64-android:v0.3` 사용
2. 프로젝트를 `/workspace`로 마운트
3. 컨테이너 내부의 SDK 경로: `/opt/hexagon/6.4.0.2`
4. 5개 DSP 버전(v69, v73, v75, v79, v81)에 대해 순차 빌드

### 4.3 방법 2: 네이티브 Linux 빌드

SDK가 로컬에 설치된 경우 Docker 없이 직접 빌드할 수 있습니다.

```bash
cd /home/siusiu/sandbox3/cui-llama.rn

# SDK 설치 확인
ls $HOME/.hexagon-sdk/6.4.0.2/

# Docker 사용하지 않고 네이티브 빌드
USE_DOCKER=no ./scripts/build-hexagon-htp.sh
```

### 4.4 방법 3: 전체 Android 라이브러리 빌드 (HTP + OpenCL + ARM)

```bash
cd /home/siusiu/sandbox3/cui-llama.rn

# 1단계: HTP skel 빌드
./scripts/build-hexagon-htp.sh

# 2단계: OpenCL 라이브러리 빌드
./scripts/build-opencl.sh

# 3단계: Android JNI 라이브러리 빌드
./scripts/build-android.sh

# 또는 한 번에:
npm run build:android-libs
```

### 4.5 IDL Stub 파일 상태

현재 상태:
- IDL 파일 존재: `cpp/ggml-hexagon/htp/htp_iface.idl`
- **사전 생성된 stub 파일 없음** (`.gitignore`에서 `cpp/ggml-hexagon/htp/v73/` 제외)
- stub 파일은 HTP 빌드 과정에서 `build_idl()` CMake 함수에 의해 자동 생성됨
- 빌드 후 `build-hexagon-htp/v73/htp_iface_stub.c`와 `htp_iface.h`가 `cpp/ggml-hexagon/htp/v73/`로 복사됨

---

## 5. 빌드 산출물의 배포 경로

### Android 앱에서의 HTP 라이브러리 배포 흐름:

```
빌드 시:
bin/arm64-v8a/libggml-htp-*.so
    ↓ (Gradle syncRNLlamaHtpAssets 태스크)
app/src/main/assets/ggml-hexagon/libggml-htp-*.so
    ↓ (APK 패키징)
APK 내부 assets/ggml-hexagon/

런타임:
assets/ggml-hexagon/libggml-htp-*.so
    ↓ (RNLlama.java extractHtpLibrariesFromAssets())
{앱 개인 디렉토리}/rnllama-htp/libggml-htp-*.so
    ↓ (환경변수 설정)
ADSP_LIBRARY_PATH={앱 개인 디렉토리}/rnllama-htp/
    ↓ (FastRPC 로딩)
Hexagon DSP에서 skel 라이브러리 실행
```

Gradle 빌드 시 `bin/arm64-v8a/` 디렉토리에 HTP 라이브러리가 있으면 자동으로 앱의 assets에 복사됩니다.
없으면 HTP 관련 기능이 비활성화되고 CPU-only 모드로 빌드됩니다.

---

## 6. 대안 경로: 프리빌트 사용

### 6.1 cui-llama.rn npm 패키지

- `package.json`의 `files` 배열에 `bin` 디렉토리가 포함되어 있음
- **npm 패키지에 프리빌트 HTP skel이 포함될 수 있음**
- 그러나 `bin/`은 `.gitignore`에 있어 Git 리포지토리에는 포함되지 않음
- npm publish 시 `bin/arm64-v8a/libggml-htp-*.so` 파일이 포함되는지는 패키지 배포자에 따라 다름

```bash
# npm 패키지에서 프리빌트 확인
npm pack cui-llama.rn --dry-run 2>/dev/null | grep "libggml-htp"
```

### 6.2 GitHub Releases

- cui-llama.rn GitHub Releases에서 프리빌트 바이너리를 직접 제공하는지는 확인되지 않음
- 프로젝트 특성상 (React Native 라이브러리) npm 패키지를 통한 배포가 주요 경로

### 6.3 chraac/llama-cpp-qnn-builder

- Docker Hub에 빌드 이미지 제공: `chraac/llama-cpp-qnn-builder`
- 이 프로젝트는 별도의 QNN+Hexagon 빌드 시스템을 가지고 있음
- cui-llama.rn과는 다른 IDL/인터페이스를 사용하므로 skel 라이브러리 호환 불가

### 6.4 결론: 직접 빌드 필요

**cui-llama.rn의 HTP skel은 직접 빌드해야 합니다.** 이유:
1. 프로젝트 고유의 FastRPC IDL 인터페이스 (`htp_iface.idl`)를 사용
2. Git 리포지토리에 프리빌트 바이너리 미포함
3. 다른 프로젝트의 skel과 호환 불가
4. Docker 빌드가 가장 간편한 방법

---

## 7. 권장 설치/빌드 순서

### Galaxy S25 Ultra (Hexagon V79) 타겟 빌드를 위한 단계별 가이드:

```bash
# ============================================
# Step 1: Hexagon SDK 설치
# ============================================
cd /home/siusiu/sandbox3/cui-llama.rn

# bootstrap.sh가 SDK를 자동 다운로드함
# (SDK 다운로드 + llama.cpp 소스 복사 + LM_ 접두사 적용)
npm run bootstrap

# ============================================
# Step 2: HTP Skel 라이브러리 빌드 (Docker 사용)
# ============================================
# Docker 이미지 pull (최초 1회)
docker pull --platform linux/amd64 ghcr.io/snapdragon-toolchain/arm64-android:v0.3

# HTP 빌드
./scripts/build-hexagon-htp.sh

# 빌드 결과 확인
ls -lh bin/arm64-v8a/libggml-htp-*.so

# ============================================
# Step 3: IDL Stub 확인
# ============================================
ls -l cpp/ggml-hexagon/htp/v73/htp_iface_stub.c
ls -l cpp/ggml-hexagon/htp/v73/htp_iface.h

# ============================================
# Step 4: 전체 Android 라이브러리 빌드
# ============================================
npm run build:android-libs

# ============================================
# Step 5: 빌드 결과 검증
# ============================================
# HTP skel 라이브러리 (Hexagon DSP용)
ls -lh bin/arm64-v8a/libggml-htp-v79.so  # Galaxy S25 Ultra용

# Android JNI 라이브러리 확인
find android -name "*.so" -path "*/jniLibs/*" | head -10
```

---

## 8. 주의사항

1. **x86_64 호스트 필수**: Hexagon SDK의 크로스 컴파일러(hexagon-clang)는 x86_64 Linux에서만 실행됩니다. 현재 시스템이 x86_64이므로 문제없습니다.

2. **Docker 권장**: macOS에서는 Docker가 필수이며, Linux에서도 Docker 빌드가 일관된 환경을 제공합니다.

3. **IDL Stub 생성**: `build_idl()` CMake 함수가 `htp_iface.idl`에서 stub 코드를 생성합니다. 이 과정에는 Hexagon SDK의 `qaic` IDL 컴파일러가 필요합니다.

4. **Android 앱 통합**: HTP skel 라이브러리는 APK의 assets 디렉토리에 포함되어야 합니다. Gradle의 `syncRNLlamaHtpAssets` 태스크가 `bin/arm64-v8a/`에서 자동으로 복사합니다.

5. **런타임 요구사항**: Galaxy S25 Ultra에서 HTP를 사용하려면:
   - `libcdsprpc.so` (Android 시스템에 기본 내장)
   - Qualcomm SoC 감지 (RNLlama.java의 `isHexagonSupported()`)
   - SELinux 정책이 cDSP 접근을 허용해야 함

6. **빌드 시간**: Docker 이미지 pull ~5분, HTP 빌드 ~10-15분 (5개 DSP 버전)

---

*작성일: 2026-03-25*
*대상 프로젝트: cui-llama.rn v1.11.7 (Vali-98/cui-llama.rn)*
*대상 디바이스: Galaxy S25 Ultra (Snapdragon 8 Elite, SM8750-AB, Hexagon V79)*
