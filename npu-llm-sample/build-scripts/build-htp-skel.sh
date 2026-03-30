#!/bin/bash
set -e

# =============================================================================
# build-htp-skel.sh - Build HTP Skel Libraries for Hexagon DSP
# =============================================================================
# Builds libggml-htp-v*.so using Docker (recommended) or native Linux.
# The built libraries are copied to app/src/main/assets/ggml-hexagon/.
#
# Usage:
#   ./build-scripts/build-htp-skel.sh              # Docker build (default)
#   USE_DOCKER=no ./build-scripts/build-htp-skel.sh  # Native Linux build
#
# Prerequisites:
#   - Docker installed and running (for Docker build)
#   - OR Hexagon SDK installed (for native build, run setup-env.sh first)
#   - cui-llama.rn source at ../cui-llama.rn (sibling directory)
#
# Environment variables (optional):
#   USE_DOCKER           - "yes" (default) / "no" for native build
#   CUI_LLAMA_DIR        - Path to cui-llama.rn (default: ../cui-llama.rn)
#   DSP_VERSIONS         - Space-separated DSP versions (default: "v75 v79")
#   HEXAGON_INSTALL_DIR  - SDK location (default: $HOME/.hexagon-sdk)
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

# cui-llama.rn source directory (the upstream project with HTP source code)
CUI_LLAMA_DIR="${CUI_LLAMA_DIR:-$(cd "$PROJECT_ROOT/../cui-llama.rn" 2>/dev/null && pwd)}"

# Output directory for HTP skel libraries
ASSETS_DIR="$PROJECT_ROOT/app/src/main/assets/ggml-hexagon"

# Docker configuration
DOCKER_IMAGE="ghcr.io/snapdragon-toolchain/arm64-android:v0.3"
PLATFORM="linux/amd64"

# SDK configuration
HEXAGON_SDK_VERSION="6.4.0.2"
HEXAGON_TOOLS_VERSION="19.0.04"
HEXAGON_INSTALL_DIR="${HEXAGON_INSTALL_DIR:-$HOME/.hexagon-sdk}"

# DSP versions to build (v75 = Snapdragon 8 Gen 3, v79 = Snapdragon 8 Elite)
DSP_VERSIONS_STR="${DSP_VERSIONS:-v75 v79}"
read -ra DSP_VERSIONS_ARR <<< "$DSP_VERSIONS_STR"

# Colors
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

echo "=========================================="
echo "HTP Skel Library Builder"
echo "=========================================="
echo ""

# -------------------------------------------------------------------------
# Validate cui-llama.rn directory
# -------------------------------------------------------------------------
if [ ! -d "$CUI_LLAMA_DIR" ]; then
    echo -e "${RED}Error: cui-llama.rn directory not found.${NC}"
    echo ""
    echo "Expected at: $CUI_LLAMA_DIR"
    echo ""
    echo "Solutions:"
    echo "  1. Clone cui-llama.rn next to this project:"
    echo "     git clone https://github.com/Vali-98/cui-llama.rn.git ../cui-llama.rn"
    echo "  2. Or set CUI_LLAMA_DIR to the correct path:"
    echo "     CUI_LLAMA_DIR=/path/to/cui-llama.rn ./build-scripts/build-htp-skel.sh"
    exit 1
fi

HTP_SOURCE_DIR="$CUI_LLAMA_DIR/cpp/ggml-hexagon/htp"

if [ ! -d "$HTP_SOURCE_DIR" ]; then
    echo -e "${RED}Error: HTP source directory not found at:${NC}"
    echo "  $HTP_SOURCE_DIR"
    echo ""
    echo "Make sure cui-llama.rn has been bootstrapped:"
    echo "  cd $CUI_LLAMA_DIR && npm run bootstrap"
    exit 1
fi

echo "Source project: $CUI_LLAMA_DIR"
echo "HTP source:    $HTP_SOURCE_DIR"
echo "Output:        $ASSETS_DIR"
echo "DSP versions:  ${DSP_VERSIONS_ARR[*]}"
echo ""

# Create output directory
mkdir -p "$ASSETS_DIR"

# -------------------------------------------------------------------------
# Determine build method: Docker or native
# -------------------------------------------------------------------------

# Check if already inside Docker
IN_DOCKER=false
if [ -f "/.dockerenv" ] || grep -q docker /proc/1/cgroup 2>/dev/null; then
    IN_DOCKER=true
fi

USE_DOCKER="${USE_DOCKER:-yes}"

if [ "$IN_DOCKER" = true ]; then
    echo "Running inside Docker container."
    USE_DOCKER="no"
fi

# -------------------------------------------------------------------------
# Docker Build
# -------------------------------------------------------------------------
if [ "$USE_DOCKER" != "no" ]; then
    echo "Build method: Docker"
    echo ""

    # Check Docker availability
    if ! command -v docker &> /dev/null; then
        echo -e "${RED}Error: Docker is not installed.${NC}"
        echo "Install Docker or use native build: USE_DOCKER=no $0"
        exit 1
    fi

    if ! docker info &> /dev/null; then
        echo -e "${RED}Error: Docker daemon is not running.${NC}"
        exit 1
    fi

    # Pull image if needed
    if ! docker image inspect "$DOCKER_IMAGE" &> /dev/null; then
        echo -e "${YELLOW}Pulling Docker image: $DOCKER_IMAGE${NC}"
        docker pull --platform "$PLATFORM" "$DOCKER_IMAGE"
    fi
    echo -e "${GREEN}Docker image ready.${NC}"
    echo ""

    # Build DSP versions string for passing to container
    DSP_LIST="${DSP_VERSIONS_ARR[*]}"

    # Run the build inside Docker
    echo "Starting Docker build..."
    echo ""

    docker run --rm \
        --platform "$PLATFORM" \
        -v "$CUI_LLAMA_DIR:/workspace" \
        -w /workspace \
        "$DOCKER_IMAGE" \
        bash -c "
            set -e
            export HEXAGON_SDK_ROOT=\"\${HEXAGON_SDK_ROOT:-/opt/hexagon/6.4.0.2}\"
            export HEXAGON_TOOLS_ROOT=\"\${HEXAGON_TOOLS_ROOT:-\$HEXAGON_SDK_ROOT/tools}\"
            export DEFAULT_HLOS_ARCH=64
            export DEFAULT_TOOLS_VARIANT=toolv19
            export DEFAULT_NO_QURT_INC=0

            HTP_SOURCE_DIR=/workspace/cpp/ggml-hexagon/htp
            HTP_BUILD_DIR=/workspace/build-hexagon-htp
            HTP_OUTPUT_DIR=/workspace/bin/arm64-v8a

            mkdir -p \"\$HTP_OUTPUT_DIR\"

            DSP_VERSIONS=($DSP_LIST)
            PREBUILT_MAP_v69=toolv19_v69
            PREBUILT_MAP_v73=toolv19_v73
            PREBUILT_MAP_v75=toolv19_v75
            PREBUILT_MAP_v79=toolv19_v79
            PREBUILT_MAP_v81=toolv19_v81

            for dsp_version in \"\${DSP_VERSIONS[@]}\"; do
                echo \"\"
                echo \"========================================\"
                echo \"Building HTP library for DSP \${dsp_version}...\"
                echo \"========================================\"

                prebuilt_var=\"PREBUILT_MAP_\${dsp_version}\"
                prebuilt_dir=\"\${!prebuilt_var}\"

                build_dir=\"\${HTP_BUILD_DIR}/\${dsp_version}\"
                rm -rf \"\$build_dir\"
                mkdir -p \"\$build_dir\"
                cd \"\$build_dir\"

                CMAKE_GENERATOR=\"\"
                if command -v ninja &> /dev/null; then
                    CMAKE_GENERATOR=\"-GNinja\"
                elif command -v make &> /dev/null; then
                    CMAKE_GENERATOR=\"-G Unix Makefiles\"
                fi

                cmake \"\$HTP_SOURCE_DIR\" \\
                    \$CMAKE_GENERATOR \\
                    -DCMAKE_TOOLCHAIN_FILE=\"\$HTP_SOURCE_DIR/cmake-toolchain.cmake\" \\
                    -DCMAKE_BUILD_TYPE=Release \\
                    -DCMAKE_INSTALL_LIBDIR=\"\$HTP_OUTPUT_DIR\" \\
                    -DHEXAGON_SDK_ROOT=\"\$HEXAGON_SDK_ROOT\" \\
                    -DHEXAGON_TOOLS_ROOT=\"\$HEXAGON_TOOLS_ROOT\" \\
                    -DDSP_VERSION=\"\$dsp_version\" \\
                    -DPREBUILT_LIB_DIR=\"\$prebuilt_dir\" \\
                    -DHEXAGON_HTP_DEBUG=OFF \\
                    -DGGML_HEXAGON_FP32_QUANTIZE_GROUP_SIZE=128

                cmake --build . --config Release
                cmake --install .

                echo \"Built libggml-htp-\${dsp_version}.so\"
                cd /workspace
            done

            # Copy IDL stub files (generated from v73 build, shared across versions)
            if [ -d \"\$HTP_BUILD_DIR/v73\" ]; then
                mkdir -p /workspace/cpp/ggml-hexagon/htp/v73/
                cp \"\$HTP_BUILD_DIR/v73/htp_iface_stub.c\" /workspace/cpp/ggml-hexagon/htp/v73/ 2>/dev/null || true
                cp \"\$HTP_BUILD_DIR/v73/htp_iface.h\" /workspace/cpp/ggml-hexagon/htp/v73/ 2>/dev/null || true
            fi

            # Cleanup build directory
            rm -rf \"\$HTP_BUILD_DIR\"

            echo \"\"
            echo \"Build complete. Libraries:\"
            ls -lh \"\$HTP_OUTPUT_DIR\"/libggml-htp-*.so 2>/dev/null || echo \"(no libraries found)\"
        "

    BUILD_EXIT=$?

    if [ $BUILD_EXIT -ne 0 ]; then
        echo -e "${RED}Docker build failed with exit code $BUILD_EXIT${NC}"
        exit $BUILD_EXIT
    fi

    # Copy built libraries from cui-llama.rn/bin to our assets directory
    echo ""
    echo "Copying libraries to assets..."

    COPIED=0
    for dsp_version in "${DSP_VERSIONS_ARR[@]}"; do
        SRC="$CUI_LLAMA_DIR/bin/arm64-v8a/libggml-htp-${dsp_version}.so"
        if [ -f "$SRC" ]; then
            cp "$SRC" "$ASSETS_DIR/"
            echo -e "${GREEN}  Copied libggml-htp-${dsp_version}.so${NC}"
            COPIED=$((COPIED + 1))
        else
            echo -e "${YELLOW}  Warning: libggml-htp-${dsp_version}.so not found at $SRC${NC}"
        fi
    done

    if [ $COPIED -eq 0 ]; then
        echo -e "${RED}Error: No libraries were copied.${NC}"
        exit 1
    fi

# -------------------------------------------------------------------------
# Native Linux Build (no Docker)
# -------------------------------------------------------------------------
else
    echo "Build method: Native Linux"
    echo ""

    # Detect SDK
    if [ -z "$HEXAGON_SDK_ROOT" ]; then
        if [ -d "$HEXAGON_INSTALL_DIR/$HEXAGON_SDK_VERSION" ]; then
            export HEXAGON_SDK_ROOT="$HEXAGON_INSTALL_DIR/$HEXAGON_SDK_VERSION"
            export HEXAGON_TOOLS_ROOT="$HEXAGON_INSTALL_DIR/$HEXAGON_SDK_VERSION/tools/HEXAGON_Tools/$HEXAGON_TOOLS_VERSION"
        else
            echo -e "${RED}Error: Hexagon SDK not found.${NC}"
            echo ""
            echo "Run setup-env.sh first: ./build-scripts/setup-env.sh"
            echo "Or set HEXAGON_SDK_ROOT environment variable."
            exit 1
        fi
    fi

    if [ ! -d "$HEXAGON_SDK_ROOT" ]; then
        echo -e "${RED}Error: HEXAGON_SDK_ROOT directory not found: $HEXAGON_SDK_ROOT${NC}"
        exit 1
    fi

    echo "SDK Root:   $HEXAGON_SDK_ROOT"
    echo "Tools Root: $HEXAGON_TOOLS_ROOT"
    echo ""

    export DEFAULT_HLOS_ARCH="${DEFAULT_HLOS_ARCH:-64}"
    export DEFAULT_TOOLS_VARIANT="${DEFAULT_TOOLS_VARIANT:-toolv19}"
    export DEFAULT_NO_QURT_INC="${DEFAULT_NO_QURT_INC:-0}"

    HTP_BUILD_DIR="$CUI_LLAMA_DIR/build-hexagon-htp"
    HTP_OUTPUT_DIR="$CUI_LLAMA_DIR/bin/arm64-v8a"
    mkdir -p "$HTP_OUTPUT_DIR"

    # Prebuilt directory mapping
    declare -A PREBUILT_MAP=(
        [v69]=toolv19_v69
        [v73]=toolv19_v73
        [v75]=toolv19_v75
        [v79]=toolv19_v79
        [v81]=toolv19_v81
    )

    for dsp_version in "${DSP_VERSIONS_ARR[@]}"; do
        echo ""
        echo "========================================"
        echo "Building HTP library for DSP ${dsp_version}..."
        echo "========================================"

        prebuilt_dir="${PREBUILT_MAP[$dsp_version]}"
        build_dir="${HTP_BUILD_DIR}/${dsp_version}"

        rm -rf "$build_dir"
        mkdir -p "$build_dir"
        cd "$build_dir"

        CMAKE_GENERATOR=""
        if command -v ninja &> /dev/null; then
            CMAKE_GENERATOR="-GNinja"
        elif command -v make &> /dev/null; then
            CMAKE_GENERATOR="-G Unix Makefiles"
        fi

        cmake "$HTP_SOURCE_DIR" \
            $CMAKE_GENERATOR \
            -DCMAKE_TOOLCHAIN_FILE="$HTP_SOURCE_DIR/cmake-toolchain.cmake" \
            -DCMAKE_BUILD_TYPE=Release \
            -DCMAKE_INSTALL_LIBDIR="$HTP_OUTPUT_DIR" \
            -DHEXAGON_SDK_ROOT="$HEXAGON_SDK_ROOT" \
            -DHEXAGON_TOOLS_ROOT="$HEXAGON_TOOLS_ROOT" \
            -DDSP_VERSION="$dsp_version" \
            -DPREBUILT_LIB_DIR="$prebuilt_dir" \
            -DHEXAGON_HTP_DEBUG=OFF \
            -DGGML_HEXAGON_FP32_QUANTIZE_GROUP_SIZE=128

        cmake --build . --config Release
        cmake --install .

        echo -e "${GREEN}Built libggml-htp-${dsp_version}.so${NC}"
        cd "$PROJECT_ROOT"
    done

    # Copy IDL stub files
    if [ -d "$HTP_BUILD_DIR/v73" ]; then
        mkdir -p "$CUI_LLAMA_DIR/cpp/ggml-hexagon/htp/v73/"
        cp "$HTP_BUILD_DIR/v73/htp_iface_stub.c" "$CUI_LLAMA_DIR/cpp/ggml-hexagon/htp/v73/" 2>/dev/null || true
        cp "$HTP_BUILD_DIR/v73/htp_iface.h" "$CUI_LLAMA_DIR/cpp/ggml-hexagon/htp/v73/" 2>/dev/null || true
    fi

    # Cleanup
    rm -rf "$HTP_BUILD_DIR"

    # Copy to assets
    echo ""
    echo "Copying libraries to assets..."
    COPIED=0
    for dsp_version in "${DSP_VERSIONS_ARR[@]}"; do
        SRC="$HTP_OUTPUT_DIR/libggml-htp-${dsp_version}.so"
        if [ -f "$SRC" ]; then
            cp "$SRC" "$ASSETS_DIR/"
            echo -e "${GREEN}  Copied libggml-htp-${dsp_version}.so${NC}"
            COPIED=$((COPIED + 1))
        else
            echo -e "${YELLOW}  Warning: libggml-htp-${dsp_version}.so not found${NC}"
        fi
    done

    if [ $COPIED -eq 0 ]; then
        echo -e "${RED}Error: No libraries were copied.${NC}"
        exit 1
    fi
fi

# -------------------------------------------------------------------------
# Summary
# -------------------------------------------------------------------------
echo ""
echo "=========================================="
echo -e "${GREEN}HTP Skel Build Complete!${NC}"
echo "=========================================="
echo ""
echo "Libraries in $ASSETS_DIR:"
ls -lh "$ASSETS_DIR"/libggml-htp-*.so 2>/dev/null || echo "  (none)"
echo ""
echo "Next step: ./build-scripts/build-apk.sh"
echo ""
