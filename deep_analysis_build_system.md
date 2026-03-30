# cui-llama.rn 빌드 시스템 및 스크립트 심층 분석 보고서

## 목차
1. [프로젝트 개요](#1-프로젝트-개요)
2. [빌드 파이프라인 전체 흐름](#2-빌드-파이프라인-전체-흐름)
3. [bootstrap.sh - 초기 설정 스크립트 분석](#3-bootstrapsh---초기-설정-스크립트-분석)
4. [build-hexagon-htp.sh - HTP Skel 빌드 분석](#4-build-hexagon-htpsh---htp-skel-빌드-분석)
5. [build-android.sh - Android 네이티브 라이브러리 빌드 분석](#5-build-androidsh---android-네이티브-라이브러리-빌드-분석)
6. [CMake 빌드 체계 분석](#6-cmake-빌드-체계-분석)
7. [Gradle 빌드 설정 분석](#7-gradle-빌드-설정-분석)
8. [Hexagon SDK 의존성 상세 분석](#8-hexagon-sdk-의존성-상세-분석)
9. [Android 런타임 통합 - HTP 라이브러리 로딩](#9-android-런타임-통합---htp-라이브러리-로딩)
10. [환경변수 및 설정값 전체 목록](#10-환경변수-및-설정값-전체-목록)
11. [라이브러리 변형(Variant) 체계](#11-라이브러리-변형variant-체계)
12. [샘플 앱 빌드를 위한 최소 빌드 설정 도출](#12-샘플-앱-빌드를-위한-최소-빌드-설정-도출)

---

## 1. 프로젝트 개요

**cui-llama.rn**은 llama.cpp의 React Native 바인딩으로, iOS 및 Android에서 온-디바이스 LLM 추론을 지원한다. Qualcomm Hexagon NPU 백엔드를 포함하여 다양한 하드웨어 가속을 지원한다.

**소스 위치**: `/home/siusiu/sandbox3/cui-llama.rn/`

**package.json (줄 2-4)**:
```json
"name": "cui-llama.rn",
"version": "1.11.7",
"description": "React Native binding of llama.cpp",
```

**핵심 빌드 명령어 (package.json 줄 45)**:
```json
"build:android-libs": "./scripts/build-hexagon-htp.sh && ./scripts/build-opencl.sh && ./scripts/build-android.sh",
```

이 한 줄이 Android 전체 빌드의 실행 순서를 정의한다:
1. Hexagon HTP skel 라이브러리 빌드 (DSP용)
2. OpenCL ICD 로더 빌드
3. Android 네이티브 라이브러리 빌드 (ARM/x86)

---

## 2. 빌드 파이프라인 전체 흐름

```
npm run bootstrap
    |
    v
bootstrap.sh
    |-- git submodule init/update (llama.cpp)
    |-- Hexagon SDK 다운로드/설치
    |-- cpp/ 디렉토리로 소스 복사
    |-- LM_ 접두사 적용 (심볼 충돌 방지)
    |-- 패치 적용
    v
npm run build:android-libs
    |
    +-- [1단계] build-hexagon-htp.sh
    |       |-- Docker 환경 감지/사용
    |       |-- Hexagon 크로스컴파일러로 DSP 라이브러리 빌드
    |       |-- 출력: bin/arm64-v8a/libggml-htp-v{69,73,75,79,81}.so
    |       |-- IDL 생성물 복사: cpp/ggml-hexagon/htp/v73/htp_iface_stub.c, htp_iface.h
    |       v
    +-- [2단계] build-opencl.sh
    |       |-- OpenCL ICD 로더 빌드
    |       |-- 출력: bin/arm64-v8a/libOpenCL.so
    |       v
    +-- [3단계] build-android.sh
            |-- NDK 크로스컴파일러로 Android 라이브러리 빌드
            |-- arm64-v8a: rnllama 변형 7개 + x86_64: 변형 2개
            |-- 출력: android/src/main/jniLibs/{arm64-v8a,x86_64}/*.so
            v
Gradle 빌드 (앱 빌드 시)
    |-- CMake로 JNI 래퍼 빌드 (src/main/CMakeLists.txt)
    |-- prebuilt .so 링킹 또는 소스 빌드 선택
    |-- HTP 에셋 동기화 (bin/arm64-v8a/ -> app/assets/ggml-hexagon/)
    v
최종 APK
```

---

## 3. bootstrap.sh - 초기 설정 스크립트 분석

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/scripts/bootstrap.sh`

### 3.1 서브모듈 초기화 (줄 6-11)

```bash
LLAMA_DIR=third_party/llama.cpp
CPP_DIR="$ROOT_DIR/cpp"
SRC_DIR="$ROOT_DIR/src"

git submodule init "$LLAMA_DIR"
git submodule update --recursive "$LLAMA_DIR"
```

llama.cpp를 `third_party/llama.cpp`에서 서브모듈로 관리한다.

### 3.2 Hexagon SDK 다운로드 (줄 54-96)

```bash
HEXAGON_SDK_VERSION="6.4.0.2"
HEXAGON_TOOLS_VERSION="19.0.04"
HEXAGON_INSTALL_DIR="${HEXAGON_INSTALL_DIR:-$HOME/.hexagon-sdk}"
```

SDK가 없으면 자동 다운로드한다:
```bash
curl -L -o hex-sdk.tar.gz \
  "https://github.com/snapdragon-toolchain/hexagon-sdk/releases/download/v${HEXAGON_SDK_VERSION}/hexagon-sdk-v${HEXAGON_SDK_VERSION}-amd64-lnx.tar.xz"
```

**설치 경로**: `$HOME/.hexagon-sdk/6.4.0.2/`

### 3.3 소스 파일 복사 (줄 101-322)

llama.cpp 서브모듈에서 `cpp/` 디렉토리로 필요한 소스를 복사한다. 주요 복사 대상:

- **ggml API 헤더/소스**: `ggml.h`, `ggml-alloc.h`, `ggml-backend.h`, `ggml-cpu.h` 등
- **백엔드 소스**: `ggml-metal/`, `ggml-blas/`, `ggml-opencl/`, `ggml-hexagon/`
- **llama API**: `llama.h`, `llama.cpp` 및 관련 소스 전체
- **common 유틸리티**: `common/`, `common/jinja/`
- **멀티모달**: `tools/mtmd/`
- **벤더**: `nlohmann/`, `miniaudio/`, `stb/`

**핵심**: Hexagon 소스의 CMakeLists.txt는 보존된다 (줄 154):
```bash
cp -r ./$LLAMA_DIR/ggml/src/ggml-hexagon ./cpp/
# Keep CMakeLists.txt for hexagon as it's needed for building HTP components
```

### 3.4 LM_ 접두사 적용 (줄 324-403)

심볼 충돌 방지를 위해 모든 ggml/gguf 심볼에 `LM_`/`lm_` 접두사를 적용한다:

```bash
sed -i 's/GGML_/LM_GGML_/g' $file
sed -i 's/ggml_/lm_ggml_/g' $file
sed -i 's/GGUF_/LM_GGUF_/g' $file
sed -i 's/gguf_/lm_gguf_/g' $file
sed -i 's/GGMLMetalClass/LMGGMLMetalClass/g' $file
```

**적용 대상 파일 (줄 325-368)**:
- `cpp/ggml-metal/*.cpp`, `*.h`, `*.m`, `*.metal`
- `cpp/ggml-blas/*.cpp`
- `cpp/ggml-opencl/*.cpp`
- `cpp/ggml-hexagon/*.cpp`, `*.h`
- `cpp/ggml-hexagon/htp/*.c`, `*.h`
- `cpp/ggml-cpu/` 전체 (arch 포함)
- `cpp/models/`, `cpp/tools/mtmd/`
- `cpp/*.h`, `*.cpp`, `*.c`, `cpp/common/`

**결과**: 빌드 시 모든 심볼이 `LM_GGML_`, `lm_ggml_`, `LM_GGUF_`, `lm_gguf_` 형태가 된다. 이는 whisper.rn 등 다른 ggml 기반 라이브러리와의 충돌을 방지한다.

### 3.5 추가 IQ 접두사 (줄 405-424)

특정 파일의 `iq2xs_*`, `iq3xs_*` 심볼에도 `lm_` 접두사를 적용한다.

### 3.6 패치 적용 (줄 432-434)

```bash
for patch_file in ./scripts/patches/*.patch; do
  patch -p0 -d ./cpp < "$patch_file"
done
```

### 3.7 버전 정보 생성 (줄 447-457)

llama.cpp의 git 커밋 정보를 `src/version.ts`에 기록한다.

---

## 4. build-hexagon-htp.sh - HTP Skel 빌드 분석

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/scripts/build-hexagon-htp.sh`

이 스크립트는 Qualcomm Hexagon DSP 프로세서에서 실행되는 skel 라이브러리를 빌드한다.

### 4.1 Docker 환경 감지 (줄 8-36)

```bash
if [ -f "/.dockerenv" ] || grep -q docker /proc/1/cgroup 2>/dev/null; then
    IN_DOCKER=true
else
    IN_DOCKER=false
fi
```

macOS에서는 Docker가 **필수**이다 (줄 21-23):
```bash
if [[ "$OSTYPE" == "darwin"* ]]; then
    echo "macOS detected - Docker is required for Hexagon builds"
    SHOULD_USE_DOCKER=true
fi
```

Docker 실행 시 `docker-build-wrapper.sh`로 위임한다 (줄 34):
```bash
exec "$SCRIPT_DIR/docker-build-wrapper.sh" "./scripts/build-hexagon-htp.sh"
```

### 4.2 Docker 래퍼 상세 (docker-build-wrapper.sh)

**Docker 이미지**: `ghcr.io/snapdragon-toolchain/arm64-android:v0.3`

```bash
docker run --rm \
    -u "$(id -u):$(id -g)" \
    --volume "$PROJECT_ROOT:/workspace" \
    --workdir /workspace \
    --platform "linux/amd64" \
    "$DOCKER_IMAGE" \
    bash -c "$COMMAND"
```

### 4.3 SDK 환경 설정 (줄 42-81)

**Docker 환경 (줄 48-53)**:
```bash
export HEXAGON_SDK_ROOT="${HEXAGON_SDK_ROOT:-/opt/hexagon/6.4.0.2}"
export HEXAGON_TOOLS_ROOT="${HEXAGON_TOOLS_ROOT:-$HEXAGON_SDK_ROOT/tools}"
export DEFAULT_HLOS_ARCH="${DEFAULT_HLOS_ARCH:-64}"
export DEFAULT_TOOLS_VARIANT="${DEFAULT_TOOLS_VARIANT:-toolv19}"
export DEFAULT_NO_QURT_INC="${DEFAULT_NO_QURT_INC:-0}"
```

**네이티브 Linux 환경 (줄 56-75)**: 자동 감지 또는 `HEXAGON_SDK_ROOT` 환경변수 사용.

### 4.4 빌드 대상 DSP 버전 (줄 111-112)

```bash
DSP_VERSIONS=("v69" "v73" "v75" "v79" "v81")
PREBUILT_DIRS=("toolv19_v69" "toolv19_v73" "toolv19_v75" "toolv19_v79" "toolv19_v81")
```

각 버전은 특정 Hexagon DSP 아키텍처에 대응한다:
| DSP 버전 | Hexagon 아키텍처 | 대응 SoC 예시 |
|---------|----------------|-------------|
| v69 | Hexagon v69 | Snapdragon 8 Gen 1 (SM8450) |
| v73 | Hexagon v73 | Snapdragon 8 Gen 2 (SM8550) |
| v75 | Hexagon v75 | Snapdragon 8s Gen 3 (SM8635) |
| v79 | Hexagon v79 | Snapdragon 8 Gen 3 (SM8650) |
| v81 | Hexagon v81 | Snapdragon 8 Elite (SM8750) |

### 4.5 빌드 함수 (줄 115-165)

```bash
build_htp_version() {
    local dsp_version=$1
    local prebuilt_dir=$2
    ...
    cmake "${HTP_SOURCE_DIR}" \
        $CMAKE_GENERATOR \
        -DCMAKE_TOOLCHAIN_FILE="${HTP_SOURCE_DIR}/cmake-toolchain.cmake" \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_INSTALL_LIBDIR="${HTP_OUTPUT_DIR}" \
        -DHEXAGON_SDK_ROOT="${HEXAGON_SDK_ROOT}" \
        -DHEXAGON_TOOLS_ROOT="${HEXAGON_TOOLS_ROOT}" \
        -DDSP_VERSION="${dsp_version}" \
        -DPREBUILT_LIB_DIR="${prebuilt_dir}" \
        -DHEXAGON_HTP_DEBUG=OFF \
        -DGGML_HEXAGON_FP32_QUANTIZE_GROUP_SIZE=128
    ...
}
```

**핵심 CMake 플래그**:
- `CMAKE_TOOLCHAIN_FILE`: Hexagon 크로스 컴파일 툴체인 (`htp/cmake-toolchain.cmake`)
- `DSP_VERSION`: 타겟 DSP 버전 (v69, v73, v75, v79, v81)
- `PREBUILT_LIB_DIR`: SDK 내 사전 빌드 라이브러리 디렉토리 (예: `toolv19_v73`)
- `GGML_HEXAGON_FP32_QUANTIZE_GROUP_SIZE`: 양자화 그룹 크기 (기본 128)

### 4.6 IDL 생성물 복사 (줄 182-186)

빌드 완료 후 IDL 컴파일 산출물을 소스 트리에 복사한다:
```bash
mkdir -p cpp/ggml-hexagon/htp/v73/
cp build-hexagon-htp/v73/htp_iface_stub.c cpp/ggml-hexagon/htp/v73/htp_iface_stub.c
cp build-hexagon-htp/v73/htp_iface.h cpp/ggml-hexagon/htp/v73/htp_iface.h
```

이 파일들은 Android 호스트 측 빌드에서 사용된다 (rnllama CMakeLists.txt 줄 157-158 참조).

### 4.7 출력물

- `bin/arm64-v8a/libggml-htp-v69.so`
- `bin/arm64-v8a/libggml-htp-v73.so`
- `bin/arm64-v8a/libggml-htp-v75.so`
- `bin/arm64-v8a/libggml-htp-v79.so`
- `bin/arm64-v8a/libggml-htp-v81.so`
- `cpp/ggml-hexagon/htp/v73/htp_iface_stub.c` (IDL stub)
- `cpp/ggml-hexagon/htp/v73/htp_iface.h` (IDL 헤더)

---

## 5. build-android.sh - Android 네이티브 라이브러리 빌드 분석

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/scripts/build-android.sh`

### 5.1 빌드 설정 (줄 3-11)

```bash
NDK_VERSION=27.3.13750724
ANDROID_PLATFORM=android-21
CMAKE_BUILD_TYPE=Release

HEXAGON_SDK_VERSION="6.4.0.2"
HEXAGON_TOOLS_VERSION="19.0.04"
HEXAGON_INSTALL_DIR="${HEXAGON_INSTALL_DIR:-$HOME/.hexagon-sdk}"
```

### 5.2 NDK 검색 로직 (줄 14-62)

세 가지 NDK 검색 경로를 순서대로 시도한다:

1. **독립형 NDK** (줄 31-33): `$ANDROID_HOME/build/cmake/android.toolchain.cmake` 존재 확인
2. **SDK 내 NDK** (줄 35-37): `$ANDROID_HOME/ndk/$NDK_VERSION/`
3. **자동 감지** (줄 40-55): `$ANDROID_HOME/ndk/` 내 최신 버전

`ANDROID_HOME` 자동 감지 경로 (줄 16):
```bash
for location in "/opt/android-sdk" "/opt/android" "/android-sdk" "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do
```

### 5.3 arm64-v8a 빌드 (줄 140-164)

```bash
cd android/src/main/rnllama

$CMAKE_PATH -DCMAKE_TOOLCHAIN_FILE=$CMAKE_TOOLCHAIN_FILE \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=$ANDROID_PLATFORM \
  -DCMAKE_BUILD_TYPE=$CMAKE_BUILD_TYPE \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
  -DHEXAGON_SDK_ROOT=$HEXAGON_SDK_ROOT \
  -DHEXAGON_TOOLS_ROOT=$HEXAGON_TOOLS_ROOT \
  -B build-arm64
```

**작업 디렉토리**: `android/src/main/rnllama/` (rnllama CMakeLists.txt가 있는 곳)

**핵심 CMake 플래그**:
- `ANDROID_ABI=arm64-v8a`: ARM64 아키텍처
- `ANDROID_PLATFORM=android-21`: 최소 API 레벨 21
- `ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`: 유연한 페이지 크기 지원
- `HEXAGON_SDK_ROOT` / `HEXAGON_TOOLS_ROOT`: Hexagon SDK 경로 (있는 경우)

빌드 후 strip → `jniLibs/arm64-v8a/`로 복사 → 빌드 디렉토리 삭제.

### 5.4 x86_64 빌드 (줄 167-196)

arm64와 동일하되 `ANDROID_ABI=x86_64`이고 **Hexagon SDK 플래그가 없다** (x86_64에서는 Hexagon 불필요).

### 5.5 출력물

`android/src/main/jniLibs/arm64-v8a/` 및 `android/src/main/jniLibs/x86_64/`에 모든 .so 파일이 생성된다.

---

## 6. CMake 빌드 체계 분석

### 6.1 rnllama/CMakeLists.txt - 핵심 라이브러리 빌드

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/android/src/main/rnllama/CMakeLists.txt`

#### 6.1.1 소스 파일 구성 (줄 21-77)

```cmake
file(GLOB MODEL_FILES ${RNLLAMA_LIB_DIR}/models/*.cpp)
file(GLOB GGML_CPU_C_FILES ${RNLLAMA_LIB_DIR}/ggml-cpu/*.c)
file(GLOB GGML_CPU_CPP_FILES ${RNLLAMA_LIB_DIR}/ggml-cpu/*.cpp)
file(GLOB GGML_CPU_AMX_FILES ${RNLLAMA_LIB_DIR}/ggml-cpu/amx/*.cpp)
file(GLOB LLAMA_FILES ${RNLLAMA_LIB_DIR}/llama*.cpp)
file(GLOB MTMD_FILES ${RNLLAMA_LIB_DIR}/tools/mtmd/*.cpp)
file(GLOB MTMD_MODEL_FILES ${RNLLAMA_LIB_DIR}/tools/mtmd/models/*.cpp)
file(GLOB COMMON_FILES ${RNLLAMA_LIB_DIR}/common/*.cpp)
file(GLOB JINJA_FILES ${RNLLAMA_LIB_DIR}/common/jinja/*.cpp)
```

소스 파일 목록 (줄 33-77):
- Core GGML: `ggml.c`, `ggml-alloc.c`, `ggml-backend.cpp`, `ggml-backend-dl.cpp`, `ggml-backend-reg.cpp`, `ggml-opt.cpp`, `ggml-threading.cpp`, `ggml-quants.c`, `gguf.cpp`
- CPU 백엔드: glob으로 수집
- Llama 코어: glob으로 수집 + `unicode-data.cpp`, `unicode.cpp`
- Common 유틸: glob으로 수집
- Jinja 템플릿: glob으로 수집
- 멀티모달: glob으로 수집
- **RN 래퍼**: `rn-llama.cpp`, `rn-completion.cpp`, `rn-tts.cpp`, `rn-slot.cpp`, `rn-slot-manager.cpp`

#### 6.1.2 독립/하위 빌드 감지 (줄 82-88)

```cmake
if(CMAKE_SOURCE_DIR STREQUAL CMAKE_CURRENT_SOURCE_DIR)
    set(RNLLAMA_STANDALONE_BUILD ON)    # 프리빌트 배포용
else()
    set(RNLLAMA_STANDALONE_BUILD OFF)   # JNI 래퍼와 링킹
endif()
```

`build-android.sh`에서 직접 호출하면 **STANDALONE**, Gradle에서 `add_subdirectory`로 호출하면 **SUBDIRECTORY**.

#### 6.1.3 build_rnllama_library 함수 (줄 90-345)

```cmake
function(build_rnllama_library target_name arch cpu_flags)
```

**Hexagon 백엔드 활성화 조건 (줄 96-99)**:
```cmake
set(ENABLE_HEXAGON OFF)
if (${target_name} MATCHES ".*_hexagon.*")
    set(ENABLE_HEXAGON ON)
endif ()
```

타겟 이름에 `_hexagon`이 포함되어야 활성화된다.

**아키텍처별 소스 (줄 101-106)**:
```cmake
if (NOT ${arch} STREQUAL "generic")
    set(SOURCE_FILES_ARCH
        ${RNLLAMA_LIB_DIR}/ggml-cpu/arch/${arch}/quants.c
        ${RNLLAMA_LIB_DIR}/ggml-cpu/arch/${arch}/repack.cpp
    )
endif ()
```

**공통 컴파일 플래그 (줄 122)**:
```cmake
target_compile_options(${target_name} PRIVATE
    -DLM_GGML_USE_CPU -DLM_GGML_USE_CPU_REPACK -pthread ${cpu_flags}
    -fvectorize -ffp-model=fast -fno-finite-math-only -flto -D_GNU_SOURCE)
```

#### 6.1.4 Hexagon 호스트 측 빌드 (줄 131-198)

SDK 존재 여부 검증 (줄 134-147):
```cmake
if (HEXAGON_SDK_ROOT AND HEXAGON_TOOLS_ROOT)
    set(CDSPRPC_LIB "${HEXAGON_SDK_ROOT}/ipc/fastrpc/remote/ship/android_aarch64/libcdsprpc.so")
    if (EXISTS ${CDSPRPC_LIB})
        set(HEXAGON_SDK_AVAILABLE ON)
    endif()
endif()
```

**Hexagon 소스 추가 (줄 151-159)**:
```cmake
target_sources(${target_name} PRIVATE
    ${RNLLAMA_LIB_DIR}/ggml-hexagon/ggml-hexagon.cpp
    ${RNLLAMA_LIB_DIR}/ggml-hexagon/htp-drv.cpp
)
# 사전 빌드된 IDL stub 사용
target_sources(${target_name} PRIVATE
    ${RNLLAMA_LIB_DIR}/ggml-hexagon/htp/v73/htp_iface_stub.c
)
```

**인클루드 디렉토리 (줄 164-173)**:
```cmake
target_include_directories(${target_name} PRIVATE
    ${HEXAGON_SDK_ROOT}/incs
    ${HEXAGON_SDK_ROOT}/incs/stddef
    ${HEXAGON_SDK_ROOT}/ipc/fastrpc/rpcmem/inc
    ${HEXAGON_SDK_ROOT}/utils/examples
    ${RNLLAMA_LIB_DIR}/ggml-hexagon
    ${RNLLAMA_LIB_DIR}/ggml-hexagon/htp
    ${HEXAGON_PREBUILT_HTP_DIR}    # cpp/ggml-hexagon/htp/v73/
    ${CMAKE_CURRENT_BINARY_DIR}
)
```

**libcdsprpc.so 링킹 (줄 179)**:
```cmake
target_link_libraries(${target_name} PRIVATE ${CDSPRPC_LIB})
```

`libcdsprpc.so`는 Android 호스트에서 DSP와 통신하기 위한 Qualcomm FastRPC 라이브러리이다. 위치: `${HEXAGON_SDK_ROOT}/ipc/fastrpc/remote/ship/android_aarch64/libcdsprpc.so`

**Hexagon 컴파일 정의 (줄 182-184)**:
```cmake
target_compile_options(${target_name} PRIVATE -DLM_GGML_USE_HEXAGON)
```

#### 6.1.5 OpenCL 백엔드 설정 (줄 200-337)

타겟 이름에 `_opencl`이 포함되면 활성화. OpenCL 커널을 Python 스크립트로 임베딩:
```cmake
${Python3_EXECUTABLE} ${RNLLAMA_LIB_DIR}/ggml-opencl/kernels/embed_kernel.py
    ${input_file} ${output_file}
```

#### 6.1.6 빌드 타겟 정의 (줄 347-363)

```cmake
# 기본 타겟 (generic)
build_rnllama_library("rnllama" "generic" "")

# ARM64 타겟들
build_rnllama_library("rnllama_v8" "arm" "-march=armv8-a")
build_rnllama_library("rnllama_v8_2" "arm" "-march=armv8.2-a")
build_rnllama_library("rnllama_v8_2_dotprod" "arm" "-march=armv8.2-a+dotprod")
build_rnllama_library("rnllama_v8_2_i8mm" "arm" "-march=armv8.2-a+i8mm")
build_rnllama_library("rnllama_v8_2_dotprod_i8mm" "arm" "-march=armv8.2-a+dotprod+i8mm")
build_rnllama_library("rnllama_v8_2_dotprod_i8mm_hexagon_opencl" "arm" "-march=armv8.2-a+dotprod+i8mm")

# x86_64 타겟
build_rnllama_library("rnllama_x86_64" "x86" "-march=x86-64;-mtune=generic;-msse4.2;-mpopcnt")
```

### 6.2 src/main/CMakeLists.txt - JNI 래퍼 빌드

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/android/src/main/CMakeLists.txt`

#### 6.2.1 React Native 의존성 (줄 7-9)

```cmake
find_package(ReactAndroid CONFIG REQUIRED)
find_package(fbjni CONFIG REQUIRED)
```

#### 6.2.2 빌드 모드 선택 (줄 25-30)

```cmake
option(RNLLAMA_BUILD_FROM_SOURCE "Build rnllama libraries from source" OFF)

if (RNLLAMA_BUILD_FROM_SOURCE)
    add_subdirectory(rnllama)
endif()
```

`RNLLAMA_BUILD_FROM_SOURCE=ON`이면 rnllama를 하위 디렉토리로 포함, `OFF`이면 prebuilt .so를 링킹.

#### 6.2.3 JNI 소스 파일 (줄 33-41)

```cmake
set(JNI_SOURCE_FILES
    ${CMAKE_SOURCE_DIR}/RNLlamaJSI.cpp
    ${CMAKE_SOURCE_DIR}/../../../cpp/jsi/RNLlamaJSI.cpp
    ${CMAKE_SOURCE_DIR}/../../../cpp/jsi/JSIContext.cpp
    ${CMAKE_SOURCE_DIR}/../../../cpp/jsi/JSIUtils.cpp
    ${CMAKE_SOURCE_DIR}/../../../cpp/jsi/JSIParams.cpp
    ${CMAKE_SOURCE_DIR}/../../../cpp/jsi/JSITaskManager.cpp
    ${CMAKE_SOURCE_DIR}/../../../cpp/jsi/ThreadPool.cpp
)
```

#### 6.2.4 build_rnllama_jni 함수 (줄 43-142)

```cmake
function(build_rnllama_jni jni_name rnllama_name arch cpu_flags)
```

prebuilt 확인 (줄 44-50):
```cmake
if (NOT RNLLAMA_BUILD_FROM_SOURCE)
    set(PREBUILT_CHECK_PATH ${CMAKE_SOURCE_DIR}/jniLibs/${ANDROID_ABI}/lib${rnllama_name}.so)
    if (NOT EXISTS ${PREBUILT_CHECK_PATH})
        message(STATUS "Skipping ${jni_name} - no prebuilt for ${ANDROID_ABI}")
        return()
    endif()
endif()
```

React Native 버전별 링킹 (줄 70-87):
```cmake
if(${REACT_NATIVE_MINOR_VERSION} GREATER_EQUAL 76)
    target_link_libraries(${jni_name} PRIVATE
        ${LOG_LIB} android fbjni::fbjni
        ReactAndroid::jsi ReactAndroid::reactnative
    )
else ()
    target_link_libraries(${jni_name} PRIVATE
        ${LOG_LIB} android fbjni::fbjni
        ReactAndroid::jsi ReactAndroid::turbomodulejsijni
        ReactAndroid::react_nativemodule_core
    )
endif ()
```

#### 6.2.5 JNI 빌드 타겟 정의 (줄 145-168)

```cmake
build_rnllama_jni("rnllama_jni" "rnllama" "generic" "")

# ARM64
build_rnllama_jni("rnllama_jni_v8" "rnllama_v8" "arm" "-march=armv8-a")
build_rnllama_jni("rnllama_jni_v8_2" "rnllama_v8_2" "arm" "-march=armv8.2-a")
build_rnllama_jni("rnllama_jni_v8_2_dotprod" "rnllama_v8_2_dotprod" "arm" "-march=armv8.2-a+dotprod")
build_rnllama_jni("rnllama_jni_v8_2_i8mm" "rnllama_v8_2_i8mm" "arm" "-march=armv8.2-a+i8mm")
build_rnllama_jni("rnllama_jni_v8_2_dotprod_i8mm" "rnllama_v8_2_dotprod_i8mm" "arm" "-march=armv8.2-a+dotprod+i8mm")
build_rnllama_jni("rnllama_jni_v8_2_dotprod_i8mm_hexagon_opencl" "rnllama_v8_2_dotprod_i8mm_hexagon_opencl" "arm" "-march=armv8.2-a+dotprod+i8mm")

# x86_64
build_rnllama_jni("rnllama_jni_x86_64" "rnllama_x86_64" "x86" "-march=x86-64;-mtune=generic;-msse4.2;-mpopcnt")
```

### 6.3 ggml-hexagon/CMakeLists.txt - 호스트 측 Hexagon 빌드 (llama.cpp 원본)

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/CMakeLists.txt`

이 파일은 llama.cpp 원본의 CMakeLists.txt로, 독립 빌드 시 사용된다. cui-llama.rn의 Android 빌드에서는 **직접 사용되지 않는다** (rnllama/CMakeLists.txt가 Hexagon 소스를 수동으로 추가).

#### 6.3.1 IDL 빌드 (줄 29-40)

```cmake
add_library(htp_iface OBJECT
    ${CMAKE_CURRENT_BINARY_DIR}/htp_iface_stub.c)

target_include_directories(htp_iface PUBLIC
    ${HEXAGON_SDK_ROOT}/incs
    ${HEXAGON_SDK_ROOT}/incs/stddef
    ${HEXAGON_SDK_ROOT}/utils/examples
    ${CMAKE_CURRENT_SOURCE_DIR}/htp
    ${CMAKE_CURRENT_BINARY_DIR})

build_idl(htp/htp_iface.idl htp_iface)
```

`build_idl`은 Hexagon SDK의 `hexagon_fun.cmake`에서 제공하는 매크로로, `.idl` 파일에서 stub/skel 코드를 생성한다.

#### 6.3.2 ExternalProject로 HTP Skel 빌드 (줄 62-86)

```cmake
function(build_htp_skel V)
    ExternalProject_Add(htp-${V}
        SOURCE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/htp BUILD_ALWAYS ON
        BUILD_BYPRODUCTS ${CMAKE_CURRENT_BINARY_DIR}/libggml-htp-${V}.so
        CMAKE_ARGS
            -DCMAKE_BUILD_TYPE=Release
            -DCMAKE_TOOLCHAIN_FILE=${CMAKE_CURRENT_SOURCE_DIR}/htp/cmake-toolchain.cmake
            -DCMAKE_INSTALL_LIBDIR=${CMAKE_CURRENT_BINARY_DIR}
            -DHEXAGON_SDK_ROOT=${HEXAGON_SDK_ROOT}
            -DHEXAGON_TOOLS_ROOT=${HEXAGON_TOOLS_ROOT}
            -DHEXAGON_HTP_DEBUG=${GGML_HEXAGON_HTP_DEBUG}
            -DGGML_HEXAGON_FP32_QUANTIZE_GROUP_SIZE=${GGML_HEXAGON_FP32_QUANTIZE_GROUP_SIZE}
            -DDSP_VERSION=${V}
            -DPREBUILT_LIB_DIR="toolv19_${V}")
endfunction()

build_htp_skel(v68)
build_htp_skel(v69)
build_htp_skel(v73)
build_htp_skel(v75)
build_htp_skel(v79)
build_htp_skel(v81)
```

**참고**: 원본 CMakeLists.txt는 v68도 빌드하지만, build-hexagon-htp.sh는 v68을 빌드하지 않는다.

### 6.4 htp/CMakeLists.txt - DSP Skel 빌드

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/htp/CMakeLists.txt`

이 파일은 Hexagon DSP에서 실행되는 skel 라이브러리를 빌드한다.

```cmake
cmake_minimum_required(VERSION 3.22.2)
project(ggml-htp C CXX ASM)

include(${HEXAGON_SDK_ROOT}/build/cmake/hexagon_fun.cmake)

set(HTP_LIB ggml-htp-${DSP_VERSION})

add_library(${HTP_LIB} SHARED
    main.c
    htp_iface_skel.c
    worker-pool.c
    hex-dma.c
    matmul-ops.c
    binary-ops.c
    unary-ops.c
    sum-rows-ops.c
    softmax-ops.c
    act-ops.c
    rope-ops.c
    flash-attn-ops.c
    set-rows-ops.c
    get-rows-ops.c
    cpy-ops.c
    argsort-ops.c
)
```

**컴파일 정의 (줄 36-39)**:
```cmake
target_compile_definitions(${HTP_LIB} PRIVATE
    $<IF:$<BOOL:${HEXAGON_HTP_DEBUG}>,HTP_DEBUG=1,NDEBUG=1>
    $<IF:$<BOOL:${HEXAGON_HTP_DEBUG}>,FARF_HIGH=1,>
    FP32_QUANTIZE_GROUP_SIZE=${GGML_HEXAGON_FP32_QUANTIZE_GROUP_SIZE})
```

**IDL 빌드 (줄 41)**:
```cmake
build_idl(htp_iface.idl ${HTP_LIB})
```

### 6.5 Hexagon 크로스 컴파일 툴체인 (cmake-toolchain.cmake)

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/htp/cmake-toolchain.cmake`

```cmake
set(HEXAGON TRUE)
set(CMAKE_SYSTEM_NAME QURT)
set(CMAKE_SYSTEM_PROCESSOR Hexagon)
```

**컴파일러 설정 (줄 130-133)**:
```cmake
set(CMAKE_C_COMPILER ${HEXAGON_TOOLCHAIN}/Tools/bin/hexagon-clang${HEXAGON_TOOLCHAIN_SUFFIX})
set(CMAKE_CXX_COMPILER ${HEXAGON_TOOLCHAIN}/Tools/bin/hexagon-clang++${HEXAGON_TOOLCHAIN_SUFFIX})
set(CMAKE_AR ${HEXAGON_TOOLCHAIN}/Tools/bin/hexagon-ar${HEXAGON_TOOLCHAIN_SUFFIX})
```

**아키텍처별 컴파일 옵션 (줄 141)**:
```cmake
set(COMMON_FLAGS "-mcpu=hexagon${V_ARCH} -m${V_ARCH} -mhvx=${V_ARCH} -fvectorize -Wall -Werror ...")
```

HVX (Hexagon Vector eXtensions) 활성화가 핵심이다.

**공유 라이브러리 링커 플래그 (줄 102-118)**:
```cmake
set(PIC_SHARED_LD_FLAGS
    -mcpu=${V_ARCH} -m${V_ARCH} -mhvx=${V_ARCH}
    -G0
    -fpic
    -Wl,-Bsymbolic
    ...
    -shared
    ...
)
```

---

## 7. Gradle 빌드 설정 분석

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/android/build.gradle`

### 7.1 HTP 에셋 동기화 (줄 19-75)

```groovy
def htpLibSourceDir = new File(repoRootDir, "bin/arm64-v8a")

def syncTask = applicationProject.tasks.register("syncRNLlamaHtpAssets", Copy) {
    group = "llama.rn"
    description = "Copies llama.rn Hexagon HTP libraries into the host application's assets directory."

    onlyIf {
        htpLibSourceDir.exists()
    }

    into(assetsRootDir)
    from(htpLibSourceDir) {
        include "libggml-htp-*.so"
        into "ggml-hexagon"
    }
}

applicationProject.tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(syncTask)
}
```

이 태스크는 앱의 `preBuild` 전에 실행되어 `bin/arm64-v8a/libggml-htp-*.so` 파일들을 앱의 `assets/ggml-hexagon/` 디렉토리에 복사한다.

### 7.2 빌드 모드 선택 (줄 20)

```groovy
def isRNLlamaBuildFromSource = (project.findProperty("rnllamaBuildFromSource") ?: "false").toString() == "true"
```

`gradle.properties`의 `rnllamaBuildFromSource=true`로 소스 빌드를 활성화할 수 있다.

### 7.3 Hexagon SDK 감지 (줄 135-154)

```groovy
def homeDir = System.getProperty("user.home")
def hexagonSdkRoot = System.getenv('HEXAGON_SDK_ROOT') ?: "${homeDir}/.hexagon-sdk/6.4.0.2"
def hexagonToolsRoot = System.getenv('HEXAGON_TOOLS_ROOT') ?: "${homeDir}/.hexagon-sdk/6.4.0.2/tools/HEXAGON_Tools/19.0.04"
def hexagonPresent = file(hexagonSdkRoot).exists() && file(hexagonToolsRoot).exists()

if (hexagonPresent) {
    cmakeArgs += [
        "-DHEXAGON_SDK_ROOT=${hexagonSdkRoot}",
        "-DHEXAGON_TOOLS_ROOT=${hexagonToolsRoot}"
    ]
}
```

### 7.4 CMake 인수 (줄 139-161)

```groovy
def cmakeArgs = [
    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
    "-DRNLLAMA_BUILD_FROM_SOURCE=${rnllamaBuildFromSourceFlag}",
    "-DANDROID_STL=c++_shared",
    "-DREACT_NATIVE_MINOR_VERSION=${REACT_NATIVE_MINOR_VERSION}"
]
```

### 7.5 libcdsprpc.so 제외 (줄 197-199)

```groovy
packagingOptions {
    jniLibs {
        excludes += ["**/libcdsprpc.so"]
    }
}
```

`libcdsprpc.so`는 링킹에만 사용되고 APK에는 포함되지 않는다 (디바이스 시스템에 이미 존재).

### 7.6 Gradle Properties

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/android/gradle.properties`

```properties
RNLlama_kotlinVersion=1.7.0
RNLlama_minSdkVersion=23
RNLlama_targetSdkVersion=31
RNLlama_compileSdkVersion=31
RNLlama_ndkversion=27.3.13750724
```

---

## 8. Hexagon SDK 의존성 상세 분석

### 8.1 필요한 SDK 경로

| 경로 | 용도 |
|-----|------|
| `$HEXAGON_SDK_ROOT/` | SDK 루트 |
| `$HEXAGON_SDK_ROOT/build/cmake/hexagon_fun.cmake` | IDL 빌드 매크로 (`build_idl`) |
| `$HEXAGON_SDK_ROOT/build/cmake/hexagon_arch.cmake` | 아키텍처 변수 설정 |
| `$HEXAGON_SDK_ROOT/incs/` | 기본 헤더 |
| `$HEXAGON_SDK_ROOT/incs/stddef/` | 표준 정의 헤더 |
| `$HEXAGON_SDK_ROOT/ipc/fastrpc/remote/ship/android_aarch64/libcdsprpc.so` | FastRPC 통신 라이브러리 (링킹용) |
| `$HEXAGON_SDK_ROOT/ipc/fastrpc/rpcmem/inc/` | RPC 메모리 헤더 |
| `$HEXAGON_SDK_ROOT/ipc/fastrpc/incs/` | FastRPC 헤더 |
| `$HEXAGON_SDK_ROOT/utils/examples/` | 유틸리티 예제 헤더 |
| `$HEXAGON_SDK_ROOT/rtos/qurt/` | QuRT RTOS 라이브러리/헤더 |
| `$HEXAGON_TOOLS_ROOT/Tools/bin/hexagon-clang` | Hexagon 크로스 컴파일러 |
| `$HEXAGON_TOOLS_ROOT/Tools/bin/hexagon-clang++` | Hexagon C++ 크로스 컴파일러 |
| `$HEXAGON_TOOLS_ROOT/Tools/bin/hexagon-ar` | Hexagon 아카이버 |
| `$HEXAGON_TOOLS_ROOT/Tools/target/hexagon/lib/` | 타겟 라이브러리 |

### 8.2 IDL 빌드 프로세스

**IDL 정의 파일**: `/home/siusiu/sandbox3/cui-llama.rn/cpp/ggml-hexagon/htp/htp_iface.idl`

```c
interface htp_iface : remote_handle64 {
    AEEResult start(in uint32 sess_id, in uint64 dsp_queue_id, in uint32 n_hvx);
    AEEResult stop();
    AEEResult enable_etm();
    AEEResult disable_etm();
};
```

`build_idl` 매크로 (`hexagon_fun.cmake`에서 제공)가 이 IDL 파일을 처리하여:
- **호스트 측**: `htp_iface_stub.c` (ARM에서 실행, FastRPC 호출 발생)
- **DSP 측**: `htp_iface_skel.c` (Hexagon DSP에서 실행, 실제 작업 수행)
- **공통**: `htp_iface.h` (인터페이스 헤더)

### 8.3 Skel 라이브러리 구조

DSP에서 실행되는 각 skel 라이브러리 (`libggml-htp-v{XX}.so`)는 다음 소스로 구성된다:

| 파일 | 역할 |
|-----|------|
| `main.c` | DSP 진입점 |
| `htp_iface_skel.c` | IDL 생성 skel 코드 |
| `worker-pool.c` | HVX 워커 스레드 풀 |
| `hex-dma.c` | Hexagon DMA 관리 |
| `matmul-ops.c` | 행렬 곱셈 연산 |
| `binary-ops.c` | 이항 연산 |
| `unary-ops.c` | 단항 연산 |
| `sum-rows-ops.c` | 행 합산 연산 |
| `softmax-ops.c` | Softmax 연산 |
| `act-ops.c` | 활성화 함수 연산 |
| `rope-ops.c` | RoPE 위치 임베딩 연산 |
| `flash-attn-ops.c` | Flash Attention 연산 |
| `set-rows-ops.c` | 행 설정 연산 |
| `get-rows-ops.c` | 행 추출 연산 |
| `cpy-ops.c` | 복사 연산 |
| `argsort-ops.c` | Argsort 연산 |

---

## 9. Android 런타임 통합 - HTP 라이브러리 로딩

**파일**: `/home/siusiu/sandbox3/cui-llama.rn/android/src/main/java/com/rnllama/RNLlama.java`

### 9.1 HTP 라이브러리 추출 (줄 125-172)

앱 시작 시 `assets/ggml-hexagon/` 에서 DSP 라이브러리를 추출한다:

```java
private static final String[] HTP_LIBS = {
    "libggml-htp-v69.so",
    "libggml-htp-v73.so",
    "libggml-htp-v75.so",
    "libggml-htp-v79.so",
    "libggml-htp-v81.so"
};
```

추출 후 `ADSP_LIBRARY_PATH` 환경변수를 설정 (줄 164-168):
```java
String htpLibPath = htpDir.getAbsolutePath();
android.system.Os.setenv("ADSP_LIBRARY_PATH", htpLibPath, true);
android.system.Os.setenv("LM_GGML_HEXAGON_NDEV", "16", true);
```

### 9.2 디바이스 감지 (줄 321-381)

Hexagon 지원 여부를 SoC 모델, 하드웨어 이름, 코드네임으로 판단:

```java
private static final Pattern KNOWN_HEXAGON_SOC_PATTERN =
    Pattern.compile("\\b(SM8450|SM8550|SM8635|SM8650|SM8750|SM8845|SM8850)\\b");
```

```java
private static final Pattern HEXAGON_CODENAME_PATTERN =
    Pattern.compile("(taro|kalama|pineapple|sun|lanai)");
```

| 코드네임 | SoC | 세대 |
|---------|-----|------|
| taro | SM8450 | Snapdragon 8 Gen 1 |
| kalama | SM8550 | Snapdragon 8 Gen 2 |
| pineapple | SM8650 | Snapdragon 8 Gen 3 |
| sun | SM8750 | Snapdragon 8 Elite |
| lanai | SM8850 | Snapdragon 8 Elite 2 |

### 9.3 네이티브 라이브러리 선택 (줄 174-268)

CPU 기능과 하드웨어에 따른 폴백 체인:

```
dotprod + i8mm + hexagon + adreno -> rnllama_jni_v8_2_dotprod_i8mm_hexagon_opencl
dotprod + i8mm                    -> rnllama_jni_v8_2_dotprod_i8mm
dotprod                           -> rnllama_jni_v8_2_dotprod
i8mm                              -> rnllama_jni_v8_2_i8mm
fp16                              -> rnllama_jni_v8_2
(기본)                             -> rnllama_jni_v8
(최종 폴백)                        -> rnllama_jni
```

---

## 10. 환경변수 및 설정값 전체 목록

### 10.1 빌드 시 환경변수

| 환경변수 | 기본값 | 용도 | 사용 위치 |
|---------|-------|------|---------|
| `ANDROID_HOME` | 자동 감지 | Android SDK 경로 | build-android.sh |
| `HEXAGON_SDK_ROOT` | `$HOME/.hexagon-sdk/6.4.0.2` | Hexagon SDK 루트 | build-android.sh, build-hexagon-htp.sh, build.gradle |
| `HEXAGON_TOOLS_ROOT` | `$HEXAGON_SDK_ROOT/tools/HEXAGON_Tools/19.0.04` | Hexagon 툴체인 경로 | build-android.sh, build-hexagon-htp.sh |
| `HEXAGON_INSTALL_DIR` | `$HOME/.hexagon-sdk` | SDK 설치 기본 디렉토리 | bootstrap.sh, build-android.sh |
| `DEFAULT_HLOS_ARCH` | `64` | HLOS 아키텍처 | build-android.sh, build-hexagon-htp.sh |
| `DEFAULT_TOOLS_VARIANT` | `toolv19` | 툴 변형 | build-android.sh, build-hexagon-htp.sh |
| `DEFAULT_NO_QURT_INC` | `0` | QuRT 인클루드 비활성화 여부 | build-android.sh, build-hexagon-htp.sh |
| `USE_DOCKER` | `auto` | Docker 사용 여부 (`yes`/`no`/`auto`) | build-hexagon-htp.sh |
| `HEXAGON_HTP_CERT` | (없음) | HTP 라이브러리 서명 인증서 | CMakeLists.txt (Windows) |

### 10.2 빌드 시 CMake 변수

| CMake 변수 | 기본값 | 용도 |
|-----------|-------|------|
| `RNLLAMA_BUILD_FROM_SOURCE` | `OFF` | 소스 빌드 여부 |
| `HEXAGON_SDK_ROOT` | (환경변수) | SDK 경로 |
| `HEXAGON_TOOLS_ROOT` | (환경변수) | 툴체인 경로 |
| `GGML_HEXAGON_HTP_DEBUG` | `OFF` | HTP 디버그 출력 |
| `GGML_HEXAGON_FP32_QUANTIZE_GROUP_SIZE` | `128` | FP32 양자화 그룹 크기 |
| `DSP_VERSION` | (빌드 시 지정) | DSP 타겟 버전 |
| `PREBUILT_LIB_DIR` | (빌드 시 지정) | SDK 프리빌트 디렉토리 |
| `REACT_NATIVE_MINOR_VERSION` | (Gradle에서 감지) | RN 마이너 버전 |
| `ANDROID_ABI` | (빌드 시 지정) | 타겟 ABI |
| `ANDROID_PLATFORM` | `android-21` | 최소 API 레벨 |
| `ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES` | `ON` | 유연한 페이지 크기 |

### 10.3 런타임 환경변수

| 환경변수 | 값 | 용도 |
|---------|---|------|
| `ADSP_LIBRARY_PATH` | (앱 내부 경로) | DSP 라이브러리 검색 경로 |
| `LM_GGML_HEXAGON_NDEV` | `16` | Hexagon 디바이스 수 |

### 10.4 Gradle 프로퍼티

| 프로퍼티 | 기본값 | 용도 |
|---------|-------|------|
| `rnllamaBuildFromSource` | `false` | 소스 빌드 활성화 |
| `RNLlama_ndkversion` | `27.3.13750724` | NDK 버전 |
| `RNLlama_minSdkVersion` | `23` | 최소 SDK 버전 |
| `RNLlama_targetSdkVersion` | `31` | 타겟 SDK 버전 |
| `RNLlama_compileSdkVersion` | `31` | 컴파일 SDK 버전 |

---

## 11. 라이브러리 변형(Variant) 체계

### 11.1 rnllama 라이브러리 변형 (arm64-v8a)

| 라이브러리 | CPU 플래그 | Hexagon | OpenCL |
|-----------|----------|---------|--------|
| `librnllama.so` | generic (없음) | X | X |
| `librnllama_v8.so` | `-march=armv8-a` | X | X |
| `librnllama_v8_2.so` | `-march=armv8.2-a` | X | X |
| `librnllama_v8_2_dotprod.so` | `-march=armv8.2-a+dotprod` | X | X |
| `librnllama_v8_2_i8mm.so` | `-march=armv8.2-a+i8mm` | X | X |
| `librnllama_v8_2_dotprod_i8mm.so` | `-march=armv8.2-a+dotprod+i8mm` | X | X |
| `librnllama_v8_2_dotprod_i8mm_hexagon_opencl.so` | `-march=armv8.2-a+dotprod+i8mm` | O | O |

### 11.2 JNI 래퍼 변형 (arm64-v8a)

각 rnllama 변형에 대응하는 JNI 래퍼가 1:1로 존재한다:
- `librnllama_jni.so` -> `librnllama.so`
- `librnllama_jni_v8.so` -> `librnllama_v8.so`
- ...
- `librnllama_jni_v8_2_dotprod_i8mm_hexagon_opencl.so` -> `librnllama_v8_2_dotprod_i8mm_hexagon_opencl.so`

### 11.3 x86_64 변형

| 라이브러리 | CPU 플래그 |
|-----------|----------|
| `librnllama.so` | generic |
| `librnllama_x86_64.so` | `-march=x86-64 -mtune=generic -msse4.2 -mpopcnt` |

### 11.4 Hexagon + OpenCL 조합 규칙

**Hexagon과 OpenCL은 단 하나의 변형에서만 함께 활성화된다**: `rnllama_v8_2_dotprod_i8mm_hexagon_opencl`

이 변형의 활성화 조건:
1. 타겟 이름에 `_hexagon` 포함 -> Hexagon 활성화
2. 타겟 이름이 `_opencl`로 끝남 -> OpenCL 활성화
3. `HEXAGON_SDK_ROOT`가 존재하고 `libcdsprpc.so`가 있어야 Hexagon 실제 동작

---

## 12. 샘플 앱 빌드를 위한 최소 빌드 설정 도출

### 12.1 React Native 의존성 제거 시 핵심 변경점

RN 의존성 제거 시 `src/main/CMakeLists.txt`의 JNI 래퍼 빌드가 불필요해진다. 핵심 라이브러리는 `rnllama/CMakeLists.txt`에 정의되어 있다.

### 12.2 최소 CMake 설정

독립 빌드에 필요한 최소 CMake 설정:

```cmake
cmake_minimum_required(VERSION 3.10)
project(rnllama_standalone)

set(CMAKE_CXX_STANDARD 17)
set(RNLLAMA_LIB_DIR /path/to/cui-llama.rn/cpp)

# 소스 파일 수집 (rnllama/CMakeLists.txt 줄 22-77과 동일)
file(GLOB MODEL_FILES ${RNLLAMA_LIB_DIR}/models/*.cpp)
file(GLOB GGML_CPU_C_FILES ${RNLLAMA_LIB_DIR}/ggml-cpu/*.c)
file(GLOB GGML_CPU_CPP_FILES ${RNLLAMA_LIB_DIR}/ggml-cpu/*.cpp)
file(GLOB GGML_CPU_AMX_FILES ${RNLLAMA_LIB_DIR}/ggml-cpu/amx/*.cpp)
file(GLOB LLAMA_FILES ${RNLLAMA_LIB_DIR}/llama*.cpp)
file(GLOB MTMD_FILES ${RNLLAMA_LIB_DIR}/tools/mtmd/*.cpp)
file(GLOB MTMD_MODEL_FILES ${RNLLAMA_LIB_DIR}/tools/mtmd/models/*.cpp)
file(GLOB COMMON_FILES ${RNLLAMA_LIB_DIR}/common/*.cpp)
file(GLOB JINJA_FILES ${RNLLAMA_LIB_DIR}/common/jinja/*.cpp)

# 핵심 소스 목록 (JNI/JSI 제외)
set(CORE_SOURCES
    ${RNLLAMA_LIB_DIR}/ggml.c
    ${RNLLAMA_LIB_DIR}/ggml-alloc.c
    ${RNLLAMA_LIB_DIR}/ggml-backend.cpp
    ${RNLLAMA_LIB_DIR}/ggml-backend-dl.cpp
    ${RNLLAMA_LIB_DIR}/ggml-backend-reg.cpp
    ${RNLLAMA_LIB_DIR}/ggml-opt.cpp
    ${RNLLAMA_LIB_DIR}/ggml-threading.cpp
    ${RNLLAMA_LIB_DIR}/ggml-quants.c
    ${RNLLAMA_LIB_DIR}/gguf.cpp
    ${GGML_CPU_C_FILES}
    ${GGML_CPU_CPP_FILES}
    ${GGML_CPU_AMX_FILES}
    ${LLAMA_FILES}
    ${RNLLAMA_LIB_DIR}/unicode-data.cpp
    ${RNLLAMA_LIB_DIR}/unicode.cpp
    ${COMMON_FILES}
    ${RNLLAMA_LIB_DIR}/anyascii.c
    ${JINJA_FILES}
    ${MTMD_MODEL_FILES}
    ${MTMD_FILES}
    ${RNLLAMA_LIB_DIR}/rn-llama.cpp
    ${RNLLAMA_LIB_DIR}/rn-completion.cpp
    ${RNLLAMA_LIB_DIR}/rn-tts.cpp
    ${RNLLAMA_LIB_DIR}/rn-slot.cpp
    ${RNLLAMA_LIB_DIR}/rn-slot-manager.cpp
    ${MODEL_FILES}
)

# 인클루드 디렉토리
include_directories(
    ${RNLLAMA_LIB_DIR}
    ${RNLLAMA_LIB_DIR}/common
    ${RNLLAMA_LIB_DIR}/common/jinja
    ${RNLLAMA_LIB_DIR}/ggml-cpu
    ${RNLLAMA_LIB_DIR}/tools/mtmd
)

# 공유 라이브러리 생성
add_library(rnllama SHARED ${CORE_SOURCES})

# 아키텍처별 소스 (arm64 예시)
target_sources(rnllama PRIVATE
    ${RNLLAMA_LIB_DIR}/ggml-cpu/arch/arm/quants.c
    ${RNLLAMA_LIB_DIR}/ggml-cpu/arch/arm/repack.cpp
)

# 컴파일 옵션
target_compile_options(rnllama PRIVATE
    -DLM_GGML_USE_CPU
    -DLM_GGML_USE_CPU_REPACK
    -pthread
    -march=armv8.2-a+dotprod+i8mm
    -fvectorize
    -ffp-model=fast
    -fno-finite-math-only
    -flto
    -D_GNU_SOURCE
    -O3 -DNDEBUG
)

# Android 링킹
find_library(LOG_LIB log)
target_link_libraries(rnllama PRIVATE ${LOG_LIB} android)
```

### 12.3 Hexagon 추가 시 최소 설정

위 설정에 추가:
```cmake
# Hexagon 소스 추가
target_sources(rnllama PRIVATE
    ${RNLLAMA_LIB_DIR}/ggml-hexagon/ggml-hexagon.cpp
    ${RNLLAMA_LIB_DIR}/ggml-hexagon/htp-drv.cpp
    ${RNLLAMA_LIB_DIR}/ggml-hexagon/htp/v73/htp_iface_stub.c
)

# Hexagon 인클루드
target_include_directories(rnllama PRIVATE
    ${HEXAGON_SDK_ROOT}/incs
    ${HEXAGON_SDK_ROOT}/incs/stddef
    ${HEXAGON_SDK_ROOT}/ipc/fastrpc/rpcmem/inc
    ${HEXAGON_SDK_ROOT}/utils/examples
    ${RNLLAMA_LIB_DIR}/ggml-hexagon
    ${RNLLAMA_LIB_DIR}/ggml-hexagon/htp
    ${RNLLAMA_LIB_DIR}/ggml-hexagon/htp/v73
)

# libcdsprpc 링킹
target_link_libraries(rnllama PRIVATE
    ${HEXAGON_SDK_ROOT}/ipc/fastrpc/remote/ship/android_aarch64/libcdsprpc.so
)

target_compile_options(rnllama PRIVATE -DLM_GGML_USE_HEXAGON)
```

### 12.4 독립 빌드에 필요한 최소 파일 목록

#### 핵심 C/C++ 소스 (bootstrap.sh 실행 후)
```
cpp/                          # 전체 디렉토리 (bootstrap으로 생성)
```

#### 빌드 시스템 파일
```
android/src/main/rnllama/CMakeLists.txt    # 핵심 라이브러리 빌드
```

#### Hexagon 지원 추가 시
```
cpp/ggml-hexagon/ggml-hexagon.cpp          # 호스트 측 Hexagon 백엔드
cpp/ggml-hexagon/htp-drv.cpp               # HTP 드라이버
cpp/ggml-hexagon/htp/v73/htp_iface_stub.c  # IDL stub (사전 생성 필요)
cpp/ggml-hexagon/htp/v73/htp_iface.h       # IDL 헤더 (사전 생성 필요)
bin/arm64-v8a/libggml-htp-v*.so            # DSP skel 라이브러리 (사전 빌드 필요)
```

#### OpenCL 지원 추가 시
```
cpp/ggml-opencl/                           # OpenCL 백엔드 소스
third_party/OpenCL-Headers/                # OpenCL 헤더
bin/arm64-v8a/libOpenCL.so                 # OpenCL ICD 로더 (사전 빌드 필요)
```

### 12.5 사전 필수 작업 순서

1. `npm run bootstrap` 실행 -> `cpp/` 디렉토리 생성, LM_ 접두사 적용
2. (Hexagon 사용 시) `scripts/build-hexagon-htp.sh` -> DSP skel 라이브러리 빌드
3. (OpenCL 사용 시) `scripts/build-opencl.sh` -> OpenCL ICD 로더 빌드
4. CMake 구성 및 빌드 (위 최소 설정 사용)

### 12.6 JNI/JSI 없이 C++ API 직접 사용

React Native JNI/JSI 레이어를 완전히 제거하고 C++ API를 직접 사용하려면:

**제외 가능한 파일**:
- `android/src/main/CMakeLists.txt` 전체 (JNI 래퍼)
- `cpp/jsi/` 전체 (JSI 바인딩)
- `android/src/main/java/` 전체 (Java 네이티브 로더)

**핵심 C++ API 진입점**:
- `cpp/rn-llama.cpp` / `cpp/rn-llama.h` - 메인 추론 API
- `cpp/rn-completion.cpp` - 텍스트 완성
- `cpp/rn-slot.cpp` / `cpp/rn-slot-manager.cpp` - 슬롯 관리
- `cpp/llama.h` - llama.cpp 원본 API (LM_ 접두사 적용됨)

이들은 React Native에 직접 의존하지 않으며, 순수 C++ 라이브러리로 빌드 가능하다.

---

## 부록: 전체 빌드 아키텍처 다이어그램

```
[bootstrap.sh]
    |
    |-- llama.cpp submodule --> cpp/ (LM_ prefix applied)
    |-- Hexagon SDK download --> $HOME/.hexagon-sdk/6.4.0.2/
    |
    v
[build-hexagon-htp.sh]  (Docker 또는 Native Linux)
    |
    |-- cmake-toolchain.cmake (Hexagon cross-compiler)
    |-- htp/CMakeLists.txt
    |       |-- hexagon-clang/clang++ (DSP용 크로스 컴파일)
    |       |-- build_idl(htp_iface.idl) -> skel/stub 생성
    |       |-- v69,v73,v75,v79,v81 빌드
    |       v
    |-- 출력: bin/arm64-v8a/libggml-htp-v{XX}.so
    |-- 출력: cpp/ggml-hexagon/htp/v73/htp_iface_stub.c
    |-- 출력: cpp/ggml-hexagon/htp/v73/htp_iface.h
    v
[build-opencl.sh]
    |
    |-- OpenCL-ICD-Loader 빌드
    |-- 출력: bin/arm64-v8a/libOpenCL.so
    v
[build-android.sh]
    |
    |-- NDK toolchain (android.toolchain.cmake)
    |-- rnllama/CMakeLists.txt
    |       |-- arm64-v8a: 7개 변형 빌드
    |       |       |-- generic, v8, v8.2, dotprod, i8mm, dotprod+i8mm
    |       |       |-- dotprod+i8mm+hexagon+opencl (모든 백엔드)
    |       |-- x86_64: 2개 변형 빌드
    |       v
    |-- 출력: android/src/main/jniLibs/{abi}/*.so
    v
[Gradle 빌드] (앱 빌드 시)
    |
    |-- build.gradle
    |       |-- syncRNLlamaHtpAssets (bin/ -> assets/ggml-hexagon/)
    |       |-- Hexagon SDK 감지 -> CMake args 전달
    |       v
    |-- src/main/CMakeLists.txt
    |       |-- JNI 래퍼 빌드 (ReactAndroid, fbjni 링킹)
    |       |-- prebuilt .so 또는 소스 빌드 선택
    |       v
    |-- 최종 APK
            |-- jniLibs/ (rnllama + JNI .so 파일들)
            |-- assets/ggml-hexagon/ (HTP skel .so 파일들)
```

---

**분석 완료일**: 2026-03-25
**분석 대상 버전**: cui-llama.rn v1.11.7
