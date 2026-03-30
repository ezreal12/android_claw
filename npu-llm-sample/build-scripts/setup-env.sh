#!/bin/bash
set -e

# =============================================================================
# setup-env.sh - Development Environment Setup
# =============================================================================
# Downloads and installs Hexagon SDK, sets up environment variables.
# Run this once before building HTP skel libraries.
#
# Usage:
#   ./build-scripts/setup-env.sh
#
# Environment variables (optional):
#   HEXAGON_INSTALL_DIR  - SDK installation directory (default: $HOME/.hexagon-sdk)
#   ANDROID_HOME         - Android SDK root (default: $HOME/Android/Sdk)
# =============================================================================

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

# SDK version configuration (from cui-llama.rn)
HEXAGON_SDK_VERSION="6.4.0.2"
HEXAGON_TOOLS_VERSION="19.0.04"
HEXAGON_INSTALL_DIR="${HEXAGON_INSTALL_DIR:-$HOME/.hexagon-sdk}"

# Android NDK configuration
ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
ANDROID_NDK_VERSION="27.2.12479018"

# Colors
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

echo "=========================================="
echo "NPU LLM Sample - Environment Setup"
echo "=========================================="
echo ""

# -------------------------------------------------------------------------
# Step 1: Hexagon SDK Installation
# -------------------------------------------------------------------------
echo "--- Step 1: Hexagon SDK ---"
echo ""

if [ -d "$HEXAGON_INSTALL_DIR/$HEXAGON_SDK_VERSION" ]; then
    echo -e "${GREEN}Hexagon SDK already installed at:${NC}"
    echo "  $HEXAGON_INSTALL_DIR/$HEXAGON_SDK_VERSION"
    echo ""
else
    echo "Hexagon SDK not found. Downloading v${HEXAGON_SDK_VERSION}..."
    echo ""
    echo "Download URL:"
    echo "  https://github.com/snapdragon-toolchain/hexagon-sdk/releases/download/v${HEXAGON_SDK_VERSION}/hexagon-sdk-v${HEXAGON_SDK_VERSION}-amd64-lnx.tar.xz"
    echo ""

    TEMP_DIR=$(mktemp -d)
    cd "$TEMP_DIR"

    curl -L -o hex-sdk.tar.xz \
        "https://github.com/snapdragon-toolchain/hexagon-sdk/releases/download/v${HEXAGON_SDK_VERSION}/hexagon-sdk-v${HEXAGON_SDK_VERSION}-amd64-lnx.tar.xz"

    echo "Extracting Hexagon SDK..."
    mkdir -p "$HEXAGON_INSTALL_DIR"
    tar -xaf hex-sdk.tar.xz -C "$HEXAGON_INSTALL_DIR"

    cd "$PROJECT_ROOT"
    rm -rf "$TEMP_DIR"

    if [ -d "$HEXAGON_INSTALL_DIR/$HEXAGON_SDK_VERSION" ]; then
        echo -e "${GREEN}Hexagon SDK installed successfully at:${NC}"
        echo "  $HEXAGON_INSTALL_DIR/$HEXAGON_SDK_VERSION"
    else
        echo -e "${RED}Error: SDK extraction failed. Expected directory not found:${NC}"
        echo "  $HEXAGON_INSTALL_DIR/$HEXAGON_SDK_VERSION"
        echo ""
        echo "Check the archive contents and adjust HEXAGON_INSTALL_DIR if needed."
        exit 1
    fi
    echo ""
fi

# -------------------------------------------------------------------------
# Step 2: Docker image check
# -------------------------------------------------------------------------
echo "--- Step 2: Docker ---"
echo ""

DOCKER_IMAGE="ghcr.io/snapdragon-toolchain/arm64-android:v0.3"

if command -v docker &> /dev/null && docker info &> /dev/null 2>&1; then
    echo -e "${GREEN}Docker is available.${NC}"

    if docker image inspect "$DOCKER_IMAGE" &> /dev/null; then
        echo -e "${GREEN}Docker image already present: $DOCKER_IMAGE${NC}"
    else
        echo -e "${YELLOW}Docker image not found locally. Pulling...${NC}"
        echo "  Image: $DOCKER_IMAGE"
        docker pull --platform linux/amd64 "$DOCKER_IMAGE"
        echo -e "${GREEN}Docker image pulled successfully.${NC}"
    fi
else
    echo -e "${YELLOW}Warning: Docker is not available.${NC}"
    echo "Docker is required for HTP skel builds."
    echo "Install Docker: https://docs.docker.com/engine/install/"
fi
echo ""

# -------------------------------------------------------------------------
# Step 3: Android SDK / NDK check
# -------------------------------------------------------------------------
echo "--- Step 3: Android SDK / NDK ---"
echo ""

ANDROID_NDK="$ANDROID_HOME/ndk/$ANDROID_NDK_VERSION"

if [ -d "$ANDROID_HOME" ]; then
    echo -e "${GREEN}Android SDK found: $ANDROID_HOME${NC}"
else
    echo -e "${YELLOW}Warning: Android SDK not found at $ANDROID_HOME${NC}"
    echo "Set ANDROID_HOME to your Android SDK directory."
fi

if [ -d "$ANDROID_NDK" ]; then
    echo -e "${GREEN}Android NDK found: $ANDROID_NDK${NC}"
else
    echo -e "${YELLOW}Warning: Android NDK $ANDROID_NDK_VERSION not found.${NC}"
    echo "Install via: sdkmanager \"ndk;$ANDROID_NDK_VERSION\""
fi
echo ""

# -------------------------------------------------------------------------
# Step 4: Export environment variables
# -------------------------------------------------------------------------
echo "--- Step 4: Environment Variables ---"
echo ""

export HEXAGON_SDK_ROOT="$HEXAGON_INSTALL_DIR/$HEXAGON_SDK_VERSION"
export HEXAGON_TOOLS_ROOT="$HEXAGON_INSTALL_DIR/$HEXAGON_SDK_VERSION/tools/HEXAGON_Tools/$HEXAGON_TOOLS_VERSION"
export ANDROID_NDK="$ANDROID_NDK"

echo "HEXAGON_SDK_ROOT=$HEXAGON_SDK_ROOT"
echo "HEXAGON_TOOLS_ROOT=$HEXAGON_TOOLS_ROOT"
echo "ANDROID_HOME=$ANDROID_HOME"
echo "ANDROID_NDK=$ANDROID_NDK"
echo ""

# -------------------------------------------------------------------------
# Summary
# -------------------------------------------------------------------------
echo "=========================================="
echo -e "${GREEN}Environment setup complete!${NC}"
echo "=========================================="
echo ""
echo "Next steps:"
echo "  1. Build HTP skel:  ./build-scripts/build-htp-skel.sh"
echo "  2. Build APK:       ./build-scripts/build-apk.sh"
echo ""
echo "To use these variables in your current shell, run:"
echo "  source ./build-scripts/setup-env.sh"
echo ""
