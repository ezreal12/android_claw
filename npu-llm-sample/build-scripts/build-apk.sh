#!/bin/bash
set -e

# =============================================================================
# build-apk.sh - Build the NPU LLM Sample APK
# =============================================================================
# Builds the Android APK, optionally building HTP skel libraries first.
#
# Usage:
#   ./build-scripts/build-apk.sh              # Build debug APK
#   ./build-scripts/build-apk.sh release      # Build release APK
#   ./build-scripts/build-apk.sh --skip-htp   # Skip HTP check, build APK only
#
# Prerequisites:
#   - Android SDK with NDK installed
#   - HTP skel libraries in app/src/main/assets/ggml-hexagon/ (optional)
#   - GGUF model file placed in appropriate location
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

# Parse arguments
BUILD_TYPE="debug"
SKIP_HTP=false

for arg in "$@"; do
    case $arg in
        release)
            BUILD_TYPE="release"
            ;;
        --skip-htp)
            SKIP_HTP=true
            ;;
        --help|-h)
            echo "Usage: $0 [debug|release] [--skip-htp]"
            echo ""
            echo "Options:"
            echo "  debug       Build debug APK (default)"
            echo "  release     Build release APK"
            echo "  --skip-htp  Skip HTP skel library check"
            exit 0
            ;;
    esac
done

# Colors
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

ASSETS_DIR="$PROJECT_ROOT/app/src/main/assets/ggml-hexagon"

echo "=========================================="
echo "NPU LLM Sample - APK Builder"
echo "=========================================="
echo ""
echo "Build type: $BUILD_TYPE"
echo ""

# -------------------------------------------------------------------------
# Step 1: Check HTP skel libraries
# -------------------------------------------------------------------------
if [ "$SKIP_HTP" = false ]; then
    echo "--- Step 1: HTP Skel Libraries ---"
    echo ""

    HTP_LIBS=$(find "$ASSETS_DIR" -name "libggml-htp-*.so" 2>/dev/null | wc -l)

    if [ "$HTP_LIBS" -gt 0 ]; then
        echo -e "${GREEN}Found $HTP_LIBS HTP skel libraries:${NC}"
        ls -lh "$ASSETS_DIR"/libggml-htp-*.so 2>/dev/null
        echo ""
    else
        echo -e "${YELLOW}Warning: No HTP skel libraries found in:${NC}"
        echo "  $ASSETS_DIR"
        echo ""
        echo "The app will build without HTP/NPU support (CPU-only mode)."
        echo ""
        echo "To build with HTP support:"
        echo "  1. Run: ./build-scripts/build-htp-skel.sh"
        echo "  2. Then re-run: ./build-scripts/build-apk.sh"
        echo ""
        echo "Continuing with CPU-only build..."
        echo ""
    fi
else
    echo "--- Skipping HTP skel check ---"
    echo ""
fi

# -------------------------------------------------------------------------
# Step 2: Check Android environment
# -------------------------------------------------------------------------
echo "--- Step 2: Android Environment ---"
echo ""

ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"

if [ ! -d "$ANDROID_HOME" ]; then
    echo -e "${RED}Error: Android SDK not found at $ANDROID_HOME${NC}"
    echo "Set ANDROID_HOME environment variable to your Android SDK directory."
    exit 1
fi

echo "ANDROID_HOME=$ANDROID_HOME"

# Check for local.properties
if [ ! -f "$PROJECT_ROOT/local.properties" ]; then
    echo "Creating local.properties..."
    echo "sdk.dir=$ANDROID_HOME" > "$PROJECT_ROOT/local.properties"
    echo -e "${GREEN}Created local.properties with sdk.dir=$ANDROID_HOME${NC}"
fi
echo ""

# -------------------------------------------------------------------------
# Step 3: Gradle build
# -------------------------------------------------------------------------
echo "--- Step 3: Gradle Build ---"
echo ""

cd "$PROJECT_ROOT"

# Make gradlew executable
chmod +x gradlew

if [ "$BUILD_TYPE" = "release" ]; then
    GRADLE_TASK="assembleRelease"
    APK_PATH="app/build/outputs/apk/release/app-release.apk"
else
    GRADLE_TASK="assembleDebug"
    APK_PATH="app/build/outputs/apk/debug/app-debug.apk"
fi

echo "Running: ./gradlew $GRADLE_TASK"
echo ""

./gradlew "$GRADLE_TASK" --no-daemon

BUILD_EXIT=$?

if [ $BUILD_EXIT -ne 0 ]; then
    echo ""
    echo -e "${RED}Gradle build failed with exit code $BUILD_EXIT${NC}"
    exit $BUILD_EXIT
fi

# -------------------------------------------------------------------------
# Step 4: Output
# -------------------------------------------------------------------------
echo ""
echo "=========================================="
echo -e "${GREEN}APK Build Complete!${NC}"
echo "=========================================="
echo ""

if [ -f "$PROJECT_ROOT/$APK_PATH" ]; then
    APK_SIZE=$(du -h "$PROJECT_ROOT/$APK_PATH" | cut -f1)
    echo "APK: $PROJECT_ROOT/$APK_PATH"
    echo "Size: $APK_SIZE"
    echo ""
    echo "Install on device:"
    echo "  adb install $PROJECT_ROOT/$APK_PATH"
else
    echo -e "${YELLOW}APK file not found at expected path:${NC}"
    echo "  $PROJECT_ROOT/$APK_PATH"
    echo ""
    echo "Search for APK files:"
    find "$PROJECT_ROOT/app/build/outputs" -name "*.apk" 2>/dev/null || echo "  (no APK files found)"
fi
echo ""
