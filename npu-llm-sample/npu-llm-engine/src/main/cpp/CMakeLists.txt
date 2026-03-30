# ==============================================================================
# npullmengine - NPU LLM Engine Library 공유 라이브러리 빌드 설정
# ==============================================================================
# 추출된 llama.cpp 소스(llama-cpp-src/)를 Android .so로 빌드한다.
# Hexagon NPU 백엔드 필수. CPU-only 모드는 지원하지 않음.
# ==============================================================================

cmake_minimum_required(VERSION 3.22.1)
project("npullmengine" LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

# ==============================================================================
# 경로 설정
# ==============================================================================
# app/src/main/cpp/ -> 4단계 상위 -> llama-cpp-src/
set(LLAMA_SRC_DIR ${CMAKE_SOURCE_DIR}/../../../../llama-cpp-src)

# 소스 디렉토리 존재 확인
if(NOT EXISTS ${LLAMA_SRC_DIR}/ggml.c)
    message(FATAL_ERROR
        "llama-cpp-src 디렉토리를 찾을 수 없습니다: ${LLAMA_SRC_DIR}\n"
        "bootstrap 스크립트가 실행되었는지 확인하세요."
    )
endif()

# ==============================================================================
# 1. 소스 파일 수집
# ==============================================================================

# --- 모델 소스 ---
file(GLOB MODEL_FILES ${LLAMA_SRC_DIR}/models/*.cpp)

# --- GGML CPU 백엔드 ---
file(GLOB GGML_CPU_C_FILES ${LLAMA_SRC_DIR}/ggml-cpu/*.c)
file(GLOB GGML_CPU_CPP_FILES ${LLAMA_SRC_DIR}/ggml-cpu/*.cpp)
file(GLOB GGML_CPU_AMX_FILES ${LLAMA_SRC_DIR}/ggml-cpu/amx/*.cpp)

# --- llama 코어 ---
file(GLOB LLAMA_FILES ${LLAMA_SRC_DIR}/llama*.cpp)

# --- 멀티모달 도구 ---
file(GLOB MTMD_FILES ${LLAMA_SRC_DIR}/tools/mtmd/*.cpp)
file(GLOB MTMD_MODEL_FILES ${LLAMA_SRC_DIR}/tools/mtmd/models/*.cpp)

# --- common 유틸리티 ---
file(GLOB COMMON_FILES ${LLAMA_SRC_DIR}/common/*.cpp)
file(GLOB JINJA_FILES ${LLAMA_SRC_DIR}/common/jinja/*.cpp)

# --- 핵심 GGML 소스 ---
set(CORE_SOURCES
    # GGML 코어
    ${LLAMA_SRC_DIR}/ggml.c
    ${LLAMA_SRC_DIR}/ggml-alloc.c
    ${LLAMA_SRC_DIR}/ggml-backend.cpp
    ${LLAMA_SRC_DIR}/ggml-backend-dl.cpp
    ${LLAMA_SRC_DIR}/ggml-backend-reg.cpp
    ${LLAMA_SRC_DIR}/ggml-opt.cpp
    ${LLAMA_SRC_DIR}/ggml-threading.cpp
    ${LLAMA_SRC_DIR}/ggml-quants.c

    # GGUF 파서
    ${LLAMA_SRC_DIR}/gguf.cpp

    # CPU 백엔드
    ${GGML_CPU_C_FILES}
    ${GGML_CPU_CPP_FILES}
    ${GGML_CPU_AMX_FILES}

    # llama 코어
    ${LLAMA_FILES}

    # 유니코드
    ${LLAMA_SRC_DIR}/unicode-data.cpp
    ${LLAMA_SRC_DIR}/unicode.cpp

    # common 유틸리티
    ${COMMON_FILES}

    # anyascii
    ${LLAMA_SRC_DIR}/anyascii.c

    # Jinja 템플릿
    ${JINJA_FILES}

    # 멀티모달
    ${MTMD_MODEL_FILES}
    ${MTMD_FILES}

    # RN-llama 코어 API (React Native 독립)
    ${LLAMA_SRC_DIR}/rn-llama.cpp
    ${LLAMA_SRC_DIR}/rn-completion.cpp
    ${LLAMA_SRC_DIR}/rn-tts.cpp
    ${LLAMA_SRC_DIR}/rn-slot.cpp
    ${LLAMA_SRC_DIR}/rn-slot-manager.cpp

    # 모델
    ${MODEL_FILES}
)

# ==============================================================================
# 2. 공유 라이브러리 생성
# ==============================================================================
add_library(npullmengine SHARED
    ${CORE_SOURCES}
    ${CMAKE_CURRENT_SOURCE_DIR}/llm_engine.cpp
    ${CMAKE_CURRENT_SOURCE_DIR}/llm_jni.cpp
)

# ==============================================================================
# 3. 인클루드 디렉토리
# ==============================================================================
target_include_directories(npullmengine PRIVATE
    ${LLAMA_SRC_DIR}
    ${LLAMA_SRC_DIR}/common
    ${LLAMA_SRC_DIR}/common/jinja
    ${LLAMA_SRC_DIR}/ggml-cpu
    ${LLAMA_SRC_DIR}/tools/mtmd
)

# ==============================================================================
# 4. 컴파일 옵션 (CPU 백엔드 - 항상 활성)
# ==============================================================================
target_compile_options(npullmengine PRIVATE
    # CPU 백엔드 매크로
    -DLM_GGML_USE_CPU
    -DLM_GGML_USE_CPU_REPACK

    # ARM64 아키텍처 (dotprod + i8mm)
    -march=armv8.2-a+dotprod+i8mm

    # 최적화
    -O3
    -DNDEBUG
    -flto
    -fvectorize
    -ffp-model=fast
    -fno-finite-math-only

    # 기타
    -D_GNU_SOURCE
    -pthread
)

# ==============================================================================
# 5. ARM 아키텍처별 소스 (arm64-v8a)
# ==============================================================================
target_sources(npullmengine PRIVATE
    ${LLAMA_SRC_DIR}/ggml-cpu/arch/arm/quants.c
    ${LLAMA_SRC_DIR}/ggml-cpu/arch/arm/repack.cpp
    ${LLAMA_SRC_DIR}/ggml-cpu/arch/arm/cpu-feats.cpp
)

# ==============================================================================
# 6. Hexagon NPU 백엔드 (필수)
# ==============================================================================
# NPU 전용 앱 - HEXAGON_SDK_ROOT 필수
# 환경변수 또는 CMake 변수로 전달 가능

if(DEFINED ENV{HEXAGON_SDK_ROOT})
    set(HEXAGON_SDK_ROOT $ENV{HEXAGON_SDK_ROOT})
endif()

if(NOT DEFINED HEXAGON_SDK_ROOT OR NOT EXISTS "${HEXAGON_SDK_ROOT}")
    message(FATAL_ERROR
        "HEXAGON_SDK_ROOT가 설정되지 않았거나 경로가 존재하지 않습니다.\n"
        "이 앱은 NPU 전용이므로 Hexagon SDK가 반드시 필요합니다.\n"
        "설정 방법: export HEXAGON_SDK_ROOT=~/.hexagon-sdk/6.4.0.2\n"
        "또는: cmake -DHEXAGON_SDK_ROOT=/path/to/sdk ..."
    )
endif()

message(STATUS "Hexagon SDK 감지: ${HEXAGON_SDK_ROOT}")

# IDL stub 파일 경로 (build-hexagon-htp.sh에서 사전 생성 필요)
set(HTP_STUB_FILE ${LLAMA_SRC_DIR}/ggml-hexagon/htp/v73/htp_iface_stub.c)
set(HTP_IFACE_HEADER ${LLAMA_SRC_DIR}/ggml-hexagon/htp/v73/htp_iface.h)

if(NOT EXISTS ${HTP_STUB_FILE})
    message(FATAL_ERROR
        "htp_iface_stub.c가 존재하지 않습니다: ${HTP_STUB_FILE}\n"
        "build-scripts/build-htp-skel.sh를 먼저 실행하여 IDL stub을 생성하세요."
    )
endif()

# Hexagon 소스 추가
target_sources(npullmengine PRIVATE
    ${LLAMA_SRC_DIR}/ggml-hexagon/ggml-hexagon.cpp
    ${LLAMA_SRC_DIR}/ggml-hexagon/htp-drv.cpp
    ${HTP_STUB_FILE}
)

# Hexagon 인클루드 디렉토리
target_include_directories(npullmengine PRIVATE
    ${HEXAGON_SDK_ROOT}/incs
    ${HEXAGON_SDK_ROOT}/incs/stddef
    ${HEXAGON_SDK_ROOT}/ipc/fastrpc/rpcmem/inc
    ${HEXAGON_SDK_ROOT}/utils/examples
    ${LLAMA_SRC_DIR}/ggml-hexagon
    ${LLAMA_SRC_DIR}/ggml-hexagon/htp
    ${LLAMA_SRC_DIR}/ggml-hexagon/htp/v73
)

# libcdsprpc.so는 디바이스의 /vendor/lib64/에 존재하는 시스템 벤더 라이브러리.
# htp-drv.cpp가 dlopen()으로 런타임에 동적 로드함.
# NEEDED에 포함시키지 않음 (Android linker namespace 제약으로 크래시 발생).
# 대신 AndroidManifest.xml의 <uses-native-library>와 dlopen 조합으로 접근.
target_link_libraries(npullmengine PRIVATE dl)

# Hexagon 컴파일 매크로 (필수)
target_compile_options(npullmengine PRIVATE -DLM_GGML_USE_HEXAGON)

message(STATUS "Hexagon NPU 백엔드 활성화 완료 (NPU 전용 모드)")

# ==============================================================================
# 7. Android 링킹
# ==============================================================================
find_library(LOG_LIB log)
target_link_libraries(npullmengine PRIVATE
    ${LOG_LIB}
    android
)

# 링커 최적화 (LTO 연동)
target_link_options(npullmengine PRIVATE -flto)
