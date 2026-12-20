# android_claw

Galaxy S25 Ultra(Snapdragon 8 Elite, Hexagon V79 NPU)에서 LLM을 실행하기 위한 Android 샘플 앱, NPU 에이전트 앱, 관련 분석 문서를 모은 저장소입니다.

Last updated: 2026-12-20

## 주요 구성

- **`npu-llm-sample/`** — GGUF 모델을 Hexagon V79 NPU에서 추론하는 Android 네이티브 샘플 앱입니다. [cui-llama.rn](https://github.com/Vali-98/cui-llama.rn)의 Hexagon HTP 백엔드를 활용하며, `app`, `app-agent`, `npu-llm-engine` 모듈과 HTP skel/APK 빌드 스크립트, 벤치마크 결과를 포함합니다.
- **`qwen-sandbox-agent/`** — Qwen3-4B를 NPU에서 구동하는 Linux 샌드박스 에이전트 앱입니다. `Plan-then-Execute` 루프, proot 기반 샌드박스, Jetpack Compose UI와 Kotlin + C++(JNI)로 구성됩니다.
- **`docs/`** — `watch_aibo`, NPU Agent, LLM 인프라, 통합 전략 분석 보고서와 `analysis/`, `plans/` 문서가 있습니다.
- **루트 분석 문서** — `analysis_*.md`, `deep_analysis_*.md`, `model_research_*.md`, `INTEGRATED_ANALYSIS_REPORT.md` 등 NPU 빌드/백엔드/모델 조사 기록입니다.
- **`cui-llama.rn/`, `watch_aibo/`** — gitlink로 참조되는 디렉터리입니다(`.gitmodules` 없음).

## 사용법

### npu-llm-sample

```bash
# 1. 환경 설정 (Hexagon SDK 다운로드 등)
cd npu-llm-sample
./build-scripts/setup-env.sh

# 2. HTP skel 라이브러리 빌드
./build-scripts/build-htp-skel.sh                 # Docker 빌드
USE_DOCKER=no ./build-scripts/build-htp-skel.sh   # 네이티브 Linux 빌드

# 3. APK 빌드
./build-scripts/build-apk.sh              # Debug APK
./build-scripts/build-apk.sh release      # Release APK
./build-scripts/build-apk.sh --skip-htp   # HTP 없이 CPU-only 빌드

# 4. 설치 및 모델 복사
adb install app/build/outputs/apk/debug/app-debug.apk
adb push your-model.gguf /sdcard/Download/
```

HTP skel 라이브러리는 빌드 시 `assets/ggml-hexagon/`에 패키징되고, 런타임에 앱 개인 디렉터리로 추출되어 FastRPC를 통해 Hexagon DSP에서 실행됩니다. HTP skel이 없으면 CPU-only 모드로 동작합니다.

### qwen-sandbox-agent

```bash
cd qwen-sandbox-agent
./gradlew assembleDebug

adb push qwen3-4b-q4_0.gguf /data/local/tmp/models/
```

`scripts/deploy-device.ps1`는 연결된 기기에 디버그 APK와 GGUF 모델을 배포하는 PowerShell 스크립트입니다.

## 저장소 구조

```
android_claw/
├── npu-llm-sample/         # NPU LLM 샘플 앱 (app, app-agent, npu-llm-engine)
│   ├── build-scripts/      # 환경 설정, HTP skel/APK 빌드 스크립트
│   ├── benchmarks/         # 벤치마크 계획/결과
│   ├── docs/               # 분석 및 계획 문서
│   └── llama-cpp-src/      # llama.cpp 소스
├── qwen-sandbox-agent/     # Qwen3-4B 기반 샌드박스 에이전트 앱
│   ├── app/                # Android 앱 모듈
│   ├── npu-engine/         # NPU 엔진 모듈
│   ├── docs/               # 설계/연구 문서
│   └── scripts/            # 기기 배포 스크립트
├── docs/                   # 종합 분석 보고서, analysis/, plans/
├── cui-llama.rn/           # gitlink 참조
├── watch_aibo/             # gitlink 참조
├── analysis_*.md           # 루트 분석 문서
├── deep_analysis_*.md
└── model_research_*.md
```

## 요구사항 및 주의사항

- NPU 실행 대상은 Galaxy S25 Ultra(Snapdragon 8 Elite, Hexagon V79)입니다. `npu-llm-sample`은 Android Studio 또는 Android SDK + NDK `27.2.12479018`, HTP skel 빌드를 위한 Docker가 필요하며, HTP 라이브러리 빌드 시 DSP 버전 `v75`(Snapdragon 8 Gen 3 / Galaxy S24)와 `v79`를 대상으로 합니다.
- 두 프로젝트 모두 Gradle Wrapper(`gradlew`)를 포함하며, 루트 `build.gradle.kts` 기준 Android Gradle Plugin `8.7.0`, Kotlin `2.0.21`을 사용합니다.
- `qwen-sandbox-agent`는 Qwen3-4B Q4_0 모델과 proot 기반 샌드박스를 사용하며, 컨텍스트는 8192 토큰입니다.
- `npu-llm-sample`의 모델 호환성 및 벤치마크 수치는 `npu-llm-sample/COMPATIBLE_MODELS.md`, `npu-llm-sample/benchmarks/BENCHMARK_RESULTS.md`를 참고하세요.
- 루트와 `docs/`의 마크다운 문서는 분석/설계 기록이며, 실행 코드는 각 하위 프로젝트 디렉터리에 있습니다.
