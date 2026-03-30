# Hexagon SDK 6.4.0.2 HTP Skel 빌드 설정 가이드

## SDK 설치
- GitHub 미러: `https://github.com/snapdragon-toolchain/hexagon-sdk/releases/download/v6.4.0.2/hexagon-sdk-v6.4.0.2-amd64-lnx.tar.xz`
- 기본 설치 경로: `$HOME/.hexagon-sdk/6.4.0.2/`
- Tools 경로: `$HOME/.hexagon-sdk/6.4.0.2/tools/HEXAGON_Tools/19.0.04`
- QPM3 불필요 (GitHub 미러 사용)
- `npm run bootstrap`이 자동 다운로드 수행

## Docker 빌드
- 이미지: `ghcr.io/snapdragon-toolchain/arm64-android:v0.3`
- SDK 내부 경로: `/opt/hexagon/6.4.0.2`
- `build-hexagon-htp.sh`가 자동으로 Docker 사용 감지
- macOS에서는 Docker 필수, Linux에서는 선택

## HTP Skel 빌드 산출물
- `bin/arm64-v8a/libggml-htp-v{69,73,75,79,81}.so`
- Galaxy S25 Ultra (SM8750) = v79
- IDL stub: `cpp/ggml-hexagon/htp/v73/htp_iface_stub.c` (빌드 시 생성)

## 빌드 명령어
```bash
# Docker 빌드 (권장)
./scripts/build-hexagon-htp.sh

# 네이티브 빌드
USE_DOCKER=no ./scripts/build-hexagon-htp.sh

# 전체 빌드
npm run build:android-libs
```

## Android 앱 통합
- Gradle `syncRNLlamaHtpAssets` 태스크가 bin/arm64-v8a/ → assets/ggml-hexagon/ 복사
- RNLlama.java가 런타임에 assets에서 추출 → ADSP_LIBRARY_PATH 설정
- Hexagon SDK가 없으면 CPU-only 빌드 (HTP 비활성화)

## 프리빌트 없음
- Git 리포에 프리빌트 미포함 (.gitignore에서 bin/ 제외)
- npm 패키지의 files에 bin 포함되어 있으나, publish 여부는 배포자 재량
- 다른 프로젝트(chraac/llama-cpp-qnn-builder 등)의 skel과 호환 불가 (다른 IDL)
