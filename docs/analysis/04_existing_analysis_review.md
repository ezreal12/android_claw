# 기존 분석 문서 통합 리뷰 및 핵심 이슈 도출

> 작성일: 2026-04-07  
> 분석 대상: 프로젝트 내 26개 분석/설계 문서  
> 목적: 개발 과정에서 겪은 제약과 어려움을 체계적으로 정리하고, 리눅스 환경 전환 시 해소되는 제약을 식별

---

## 1. 개발 히스토리 재구성

### 1.1 프로젝트 진화 단계

문서들의 작성 시점과 내용을 종합하면, 프로젝트는 다음 단계를 거쳐 진화했다:

| 단계 | 시기 | 핵심 활동 | 주요 문서 |
|------|------|----------|----------|
| **1단계: 기술 탐색** | 2026-03-25 | NPU SDK 조사, 접근 경로 비교, llama.cpp 백엔드 분석 | `analysis_galaxy_s25_npu_sdk.md`, `analysis_llama_cpp_qnn_backend.md` |
| **2단계: 코드 분석** | 2026-03-25 | cui-llama.rn NPU 모듈 심층 분석, Hexagon DSP/Host 코드 리버스 엔지니어링 | `analysis_cui_llama_rn_npu_module.md`, `deep_analysis_hexagon_dsp.md`, `deep_analysis_hexagon_host.md` |
| **3단계: 빌드 전략** | 2026-03-25 | Android NDK 빌드, 빌드 시스템 분석, llama API 분석 | `analysis_android_ndk_build_strategy.md`, `deep_analysis_build_system.md`, `deep_analysis_llama_api.md` |
| **4단계: 모델 조사** | 2026-03-27 | 0.5B~8B 모델 전수 조사, Qualcomm 최적화 모델, 다운로드 전략 | `model_research_small_0.5b_2b.md`, `model_research_medium_3b_4b.md`, `model_research_large_7b_8b.md`, `model_research_qualcomm_download.md` |
| **5단계: 통합 및 구현** | 2026-03-25~30 | 통합 분석 보고서, 구현 계획, 실제 앱 빌드 및 벤치마크 | `INTEGRATED_ANALYSIS_REPORT.md`, `2026-03-25-npu-llm-sample-app.md` |
| **6단계: 에이전트 진화** | 2026-04-06 | NPU Agent 앱 심층 분석, watch_aibo 통합, LLM 인프라 분석 | `analysis_npu_agent_deep.md`, `analysis_llm_infra_deep.md`, `analysis_watch_aibo_deep.md` |
| **7단계: 대규모 리팩토링** | 2026-04-07 | Context 라우팅, 듀얼 모델 분기, 채팅/도구 파이프라인 분리, 워치 UI 리팩토링 | `2026-04-07-*.md` 6개 문서 |

### 1.2 핵심 의사결정 흐름

```
NPU 접근 경로 결정
  QNN SDK (정적 그래프) ─── 부적합 → 탈락
  NNAPI ──────────────── deprecated → 탈락
  Samsung ONE/Neural SDK ─ Exynos 전용 → 탈락
  FastRPC/cDSP 직접 접근 ─ 동적 연산 → 채택 ✅

모델 포맷 결정
  QNN 바이너리 ────── Genie 전용, 변환 필요 → 탈락
  GGUF ──────────── llama.cpp 네이티브, 변환 불필요 → 채택 ✅

NPU 백엔드 출처 결정
  llama.cpp 공식 ggml-hexagon ─── 미완성 → 보조 참조
  cui-llama.rn ggml-hexagon ──── 24+ 연산 지원, HVX 최적화 → 채택 ✅

모델 선택 결정
  Llama 3.2 3B ──── 한국어 미지원 → 차선
  Qwen2.5 3B ───── 한국어 우수 + Apache 2.0 + 최적 균형 → 채택 ✅
  Yi-1.5 6B ────── 최고 품질이나 느림 → 도구 전용 후보
```

---

## 2. 제약/어려움 카테고리별 정리

### 2.1 하드웨어 제약: NPU, Hexagon DSP, QNN

| 제약 사항 | 심각도 | 상세 | 출처 문서 |
|-----------|--------|------|----------|
| **cDSP 32비트 주소 공간 (4GB 제한)** | 높음 | NPU에 오프로드할 수 있는 모델 크기가 4GB 이하로 제한. 7B~8B 모델의 Q4_0 양자화(4.1~5.4GB)는 NPU 전체 오프로드 불가 | `model_research_large_7b_8b.md` |
| **VTCM 크기 제한 (~15MB)** | 중간 | 고속 공유 메모리가 15MB로 제한되어, 큰 텐서를 VTCM에 올릴 수 없으면 DDR 폴백 | `deep_analysis_hexagon_dsp.md` |
| **HTA 명령어 비공개** | 높음 | Tensor Accelerator(HTA)의 명령어가 비공개되어 리버스 엔지니어링 필요. HVX만 사용 가능하여 이론적 최대 성능 미달 | `analysis_llama_cpp_qnn_backend.md` |
| **양자화 MUL_MAT 미완성** | 높음 | ggml-hexagon 공식 백엔드에서 Q4_0 텐서의 MUL_MAT NPU 오프로드가 아직 미완성. 실질적으로 CPU 추론 위주 | `model_research_large_7b_8b.md` |
| **unsigned PD 설정 필요** | 낮음 | 개발 시 `setprop vendor.fastrpc.process.unsigned 1` 설정 필수. 프로덕션에서는 Qualcomm DSP 서명 필요 | `INTEGRATED_ANALYSIS_REPORT.md` |
| **열 관리 (Thermal Throttling)** | 중간 | 지속적 NPU 부하 시 열 관리로 인한 성능 저하. burst vs sustained_high_performance 프로필 선택 필요 | `model_research_qualcomm_download.md` |

### 2.2 모델 제약: 크기, 양자화, Tool Calling 능력

| 제약 사항 | 심각도 | 상세 | 출처 문서 |
|-----------|--------|------|----------|
| **3B 모델의 tool calling 정확도 한계** | 높음 | Qwen2.5 3B는 JSON 도구 호출 포맷 생성 시 실패율이 존재. GBNF 문법 강제 적용으로 완화하나 근본적 한계 | `2026-04-07-chat-pipeline-analysis.md` |
| **Qwen2.5 3B 도구 호출 결과 환각** | 높음 | stderr 노이즈가 컨텍스트에 포함되면 도구 실행 결과를 환각(hallucinate)하는 현상 발견 | `docs/analysis_integration_strategy.md` |
| **Q4_0 양자화 품질 저하** | 중간 | NPU 호환성을 위해 Q4_0 필수이나, Q4_K_M 대비 perplexity 9.6 vs 8.9로 품질 하락 | `model_research_qualcomm_download.md` |
| **한국어 지원 모델 제한** | 중간 | 한국어 지원 모델은 Qwen 시리즈와 Yi 정도로 제한적. Llama, Mistral, Gemma 등은 한국어 미지원 또는 제한적 | `model_research_medium_3b_4b.md` |
| **NPU 완전 오프로드 가능 모델 제한** | 높음 | cDSP 4GB 제한으로 NPU 완전 오프로드 가능한 모델은 6B 이하(Q4_0 기준 3.48GB 이하)로 제한. 7B~8B는 부분 오프로드만 가능 | `model_research_large_7b_8b.md` |
| **컨텍스트 크기-메모리 트레이드오프** | 중간 | 3B 이상 모델에서 컨텍스트 크기를 키우면 KV 캐시 메모리 증가(2K ctx 기준 ~0.5GB). 12GB RAM에서 실질 여유 제한 | `model_research_large_7b_8b.md` |
| **다단계 도구 체이닝 불가 (기존 구조)** | 높음 | 기존 AgenticLoop에서 도구 1회 호출 후 즉시 REPORT 전환. 복잡한 작업에서 연쇄적 도구 호출 불가 | `2026-04-07-tool-pipeline-analysis.md` |

### 2.3 플랫폼 제약: Android, NDK, 보안 정책

| 제약 사항 | 심각도 | 상세 | 출처 문서 |
|-----------|--------|------|----------|
| **Hexagon SDK 획득 어려움** | 높음 | Qualcomm Developer 등록 + QPM3 설치 필요. SDK 바이너리는 공개적으로 배포되지 않음 | `INTEGRATED_ANALYSIS_REPORT.md` |
| **DSP skel 라이브러리 서명** | 중간 | 프로덕션 배포 시 DSP skel 라이브러리에 Qualcomm 서명 필요. 개발 시에는 unsigned PD로 우회 | `analysis_android_ndk_build_strategy.md` |
| **Android 앱 보안 정책** | 중간 | 앱 데이터 디렉토리 접근 제한, SELinux 정책, 파일 권한 문제. HTP 라이브러리 추출 시 chmod 0755 필요 | `deep_analysis_android_integration.md` |
| **NDK 크로스 컴파일 복잡성** | 중간 | ARM64 + Hexagon 이중 크로스 컴파일 필요. Docker 환경(macOS) 또는 Linux amd64 호스트 필수 | `deep_analysis_build_system.md` |
| **LM_ 접두사 심볼 충돌 방지** | 낮음 | cui-llama.rn에서 whisper.rn 등과의 심볼 충돌 방지를 위해 모든 ggml/gguf 심볼에 LM_ 접두사 적용. 이식 시 추가 작업 필요 | `deep_analysis_build_system.md` |
| **NNAPI Deprecated** | 중간 | Android 15에서 NNAPI deprecated. 향후 디바이스에서 CPU 백엔드만 사용될 전망. QNN SDK 직접 사용 필수화 | `analysis_galaxy_s25_npu_sdk.md` |

### 2.4 소프트웨어 제약: llama.cpp, proot, PTY

| 제약 사항 | 심각도 | 상세 | 출처 문서 |
|-----------|--------|------|----------|
| **proot 기반 샌드박스 성능** | 중간 | Android에서 proot를 통한 Ubuntu 샌드박스 사용. syscall 번역 오버헤드로 네이티브 Linux 대비 느림 | `analysis_npu_agent_deep.md` |
| **PTY 세션 관리 복잡성** | 중간 | JNI를 통한 PTY 세션 관리(forkpty, read, write). 타임아웃 관리, 출력 버퍼링, 프로세스 생명주기 처리 필요 | `analysis_npu_agent_deep.md` |
| **JNI 토큰 스트리밍 미노출** | 높음 | 현재 매 턴 전체 생성 완료 후 반환. 토큰별 스트리밍이 없어 사용자 체감 지연 증가 | `docs/COMPREHENSIVE_ANALYSIS_REPORT.md` |
| **KV 캐시 매 추론마다 클리어** | 높음 | 매 추론마다 KV 캐시를 클리어하고 Prefill을 반복. 연속 대화에서 지연 누적 | `docs/COMPREHENSIVE_ANALYSIS_REPORT.md` |
| **단일 추론 제약** | 높음 | 동시 요청 불가. 하나의 추론이 완료되어야 다음 추론 가능 | `docs/COMPREHENSIVE_ANALYSIS_REPORT.md` |
| **libcdsprpc.so 런타임 의존** | 낮음 | FastRPC 통신을 위한 시스템 라이브러리. Android 시스템에 내장되어 있으나, 비-Qualcomm 기기에서는 사용 불가 | `deep_analysis_hexagon_host.md` |

### 2.5 UX 제약: 추론 속도, 반응성, 안정성

| 제약 사항 | 심각도 | 상세 | 출처 문서 |
|-----------|--------|------|----------|
| **간단한 인사에 5~15초 지연** | 높음 | "안녕하세요"에도 ACTION(도구 호출 판단) + REPORT(결과 보고) 2턴 추론 필요. 최소 2회 LLM 추론 | `2026-04-07-chat-pipeline-analysis.md` |
| **생성 속도 3B 이상에서 ~9 tok/s** | 중간 | 실시간 대화 체감에는 부족. 100토큰 응답 생성에 약 11초 소요 | `docs/analysis_integration_strategy.md` |
| **모델 로딩 시간** | 중간 | 3B 모델: ~1.7초, 6B 모델: ~4.9초. 앱 시작 시 또는 모델 전환 시 대기 시간 발생 | `docs/analysis_integration_strategy.md` |
| **듀얼 모델 동시 로딩 불가** | 높음 | NPU 메모리 제약으로 Qwen(채팅) + Yi(도구) 동시 로딩 위험. "Qwen 상주 + Yi 지연 로딩" 전략 필요 | `2026-04-07-context-routing-analysis.md` |
| **Yi-1.5 6B NPU 프리필 타임아웃** | 높음 | Yi-1.5 6B 모델에서 NPU 프리필 단계에서 타임아웃 발생하는 알려진 이슈 | `docs/analysis_integration_strategy.md` |

---

## 3. 핵심 실패 패턴

### 3.1 경로 선택 실패

| 시도 | 결과 | 실패 원인 |
|------|------|----------|
| **QNN SDK로 LLM 추론** | 부적합 | QNN은 정적 고정 크기 연산 그래프 기반. LLM의 동적 시퀀스 길이, 자기회귀 생성 패턴과 근본적으로 불일치 |
| **NNAPI 활용** | 탈락 | Android 15에서 deprecated. 트랜스포머 등 최신 아키텍처의 연산자 지원 부족. LLM/GenAI 워크로드 최적화 부재 |
| **Samsung ONE/Neural SDK** | 사용 불가 | Galaxy S25 Ultra는 Snapdragon 8 Elite 탑재. Exynos 전용 SDK는 물리적으로 사용 불가 |
| **Qualcomm Genie 런타임** | 참고만 | QNN 바이너리 포맷 사용으로 GGUF 직접 지원 불가. 특정 모델만 지원하여 유연성 부족. llama.cpp와 직접 통합 불가 |

### 3.2 모델 관련 실패

| 시도 | 결과 | 실패 원인 |
|------|------|----------|
| **7B~8B 모델 NPU 전체 오프로드** | 불가 | Q4_0 크기가 4GB 초과하여 cDSP 32비트 주소 공간 제한에 걸림. 부분 오프로드만 가능 |
| **Qwen2.5 3B 단독 도구 호출** | 불안정 | 3B 모델의 추론 능력 한계로 복잡한 JSON 도구 호출 포맷 생성 시 실패율 존재. GBNF 문법 강제 적용으로 완화 |
| **단일 모델로 채팅+도구 모두 처리** | 비효율적 | 간단한 채팅에도 도구 호출 판단이 필요한 2단계 추론 구조로 불필요한 지연 발생 |

### 3.3 아키텍처 관련 실패

| 시도 | 결과 | 실패 원인 |
|------|------|----------|
| **단일 모델 + 단일 루프** | 비효율 | 모든 입력을 동일한 에이전틱 루프(ACTION/REPORT)로 처리. 간단한 인사에도 최소 2회 LLM 추론 필요 |
| **도구 1회 호출 후 즉시 REPORT** | 기능 제한 | 다단계 도구 체이닝 불가. "파일 생성 → 실행 → 결과 확인" 같은 복잡한 작업 처리 불가 |
| **공식 ggml-hexagon 백엔드 사용** | 성능 부족 | Q8_0 MUL_MAT 기준 ~0.5 TOPS로 목표 45 TOPS 대비 매우 낮음. 최적화 미완성 |

---

## 4. 성공적이었던 접근법

### 4.1 NPU 접근: FastRPC/cDSP 직접 접근

**cui-llama.rn의 ggml-hexagon 백엔드**를 통한 Hexagon NPU 직접 접근이 가장 성공적이었다:
- QNN SDK를 우회하고 FastRPC + dspqueue로 cDSP에 직접 통신
- 24+ GGML 연산 지원 (MUL_MAT, FLASH_ATTN, SOFTMAX, ROPE 등)
- HVX 벡터 인트린식을 사용한 고성능 커널 (Q4_0, Q8_0, MXFP4)
- GGUF 모델 직접 사용으로 모델 변환 불필요

**실측 결과** (Galaxy S25 Ultra):
- Qwen2.5 3B Q4_0: Prefill 37.9 tok/s, Decode 9.3 tok/s
- Qwen2.5 0.5B Q4_0: Prefill 108.4 tok/s, Decode 29.0 tok/s

### 4.2 GBNF 문법 강제 적용

소형 LLM(3B)의 출력을 GBNF 문법으로 강제하여 도구 호출 포맷을 보장:
- ACTION_GRAMMAR: 13개 도구 중 택1 또는 NO_ACTION
- REPORT_GRAMMAR: notify_user만 허용
- 모델이 문법에 맞지 않는 토큰을 생성할 수 없도록 제약

### 4.3 다계층 메모리 시스템

CoreMemory(정체성/사용자 프로필) + EpisodicMemory(SQLite) + ProceduralMemory(학습된 절차)의 3층 구조가 에이전트 일관성 유지에 효과적.

### 4.4 proot 기반 Ubuntu 샌드박스

Android 위에서 proot 기반 Ubuntu 환경을 구축하여 셸 명령 실행, 파일 조작, 패키지 설치 등을 가능하게 한 접근이 작동함. root 권한 없이도 리눅스 유틸리티 활용 가능.

### 4.5 cui-llama.rn에서 NPU 백엔드 독립 추출

React Native 의존성 없이 NPU 백엔드(ggml-hexagon)만 독립 추출하여 네이티브 Android 앱으로 이식하는 전략이 성공적. RN 바인딩(JSI/JNI)과 NPU 백엔드가 완전 분리된 아키텍처 덕분.

---

## 5. 리눅스 환경으로의 전환 시 해소되는 제약들

### 5.1 Android 환경 특유의 제약 (리눅스에서 해소됨)

| 제약 | Android에서의 문제 | 리눅스에서의 상황 |
|------|-------------------|-----------------|
| **proot 오버헤드** | syscall 번역으로 네이티브 대비 성능 저하 | 네이티브 Linux 환경이므로 proot 불필요. 모든 시스템 호출 직접 실행 |
| **PTY/JNI 복잡성** | JNI를 통한 C++ PTY 세션 관리, 크로스 언어 오버헤드 | 네이티브 PTY 직접 사용. subprocess/pexpect 등 표준 라이브러리 활용 |
| **앱 보안 정책** | SELinux, 파일 권한 제한, 앱 데이터 디렉토리 격리 | root 또는 사용자 권한으로 자유로운 파일시스템 접근 |
| **NDK 크로스 컴파일** | ARM64 + Hexagon 이중 크로스 컴파일, Docker 필요 | 네이티브 컴파일. x86_64 서버에서 직접 빌드 |
| **DSP skel 라이브러리 서명** | 프로덕션 배포 시 Qualcomm 서명 필요 | 해당 없음 (Hexagon NPU가 없는 환경) |
| **HTP 라이브러리 추출** | APK assets에서 런타임 추출 + ADSP_LIBRARY_PATH 설정 | 해당 없음 |
| **모바일 열 관리** | 지속 부하 시 thermal throttling으로 성능 저하 | 서버/데스크톱은 열 관리 여유가 훨씬 큼 |
| **12GB RAM 제한** | 모델 + KV 캐시 + 앱 + OS 공유. 실질 모델 가용 ~7-8GB | 서버 환경에서 수십~수백 GB RAM 사용 가능 |
| **cDSP 32비트 주소 공간** | NPU 오프로드 모델 크기 4GB 이하 제한 | GPU (CUDA/ROCm) 사용 시 VRAM 크기만큼 제약 없음 |
| **배터리 제약** | WakeLock, 포그라운드 서비스, 배터리 최적화 예외 필요 | 상시 전원 공급 |

### 5.2 모델 자체의 한계 (리눅스에서도 유지됨)

| 제약 | 설명 | 리눅스에서의 상황 |
|------|------|-----------------|
| **소형 모델 추론 능력 한계** | 3B 모델의 복잡한 추론, 도구 호출 정확도 한계 | 동일하게 유지. 다만 더 큰 모델(70B+) 사용 가능 |
| **Q4_0 양자화 품질 저하** | INT4 양자화로 인한 perplexity 증가 | 충분한 VRAM이 있으면 FP16/BF16 사용 가능으로 해소 |
| **한국어 모델 생태계 제한** | 한국어 지원 모델이 Qwen/Yi 중심으로 제한적 | 동일. 다만 더 큰 한국어 모델(Qwen2.5 72B 등) 사용 가능 |
| **환각(Hallucination)** | LLM 고유의 환각 문제 | 동일. 더 큰 모델로 완화 가능하나 근본적 해결 불가 |
| **컨텍스트 길이 제한** | 모델별 최대 컨텍스트 길이 존재 | 동일. 다만 충분한 메모리로 더 긴 컨텍스트 사용 가능 |

### 5.3 리눅스 환경에서 새롭게 가능해지는 것

| 항목 | 설명 |
|------|------|
| **대형 모델 사용** | 70B, 405B 등 대형 모델을 GPU에서 구동 가능. 도구 호출 정확도 및 추론 능력 획기적 향상 |
| **GPU 가속** | CUDA/ROCm을 통한 GPU 가속. 수십~수백 tok/s 생성 속도 달성 |
| **동시 추론** | vLLM, TGI 등 서빙 프레임워크로 다수 동시 요청 처리 |
| **토큰 스트리밍** | SSE/WebSocket을 통한 실시간 토큰 스트리밍 |
| **네이티브 도구 실행** | Docker, systemd, cron 등 풀 리눅스 인프라 직접 활용 |
| **다양한 양자화** | GPTQ, AWQ, GGUF, EXL2 등 다양한 양자화 포맷 선택 가능 |
| **MCP/API 통합** | 외부 MCP 서버, API 서비스와의 네이티브 통합 |

---

## 6. Qwen3 Tool Calling 관련 이슈

### 6.1 문서에서 확인된 Qwen 관련 이슈

분석 문서들에서 **Qwen3** 자체에 대한 직접적 언급은 제한적이나, Qwen2.5 시리즈의 tool calling 관련 문제와 Qualcomm AI Hub의 Qwen3-4B 지원 현황이 확인된다:

#### Qwen2.5 3B의 도구 호출 문제 (실측)
- **환각 문제**: stderr 노이즈가 컨텍스트에 포함되면 도구 실행 결과를 환각(hallucinate)
- **JSON 포맷 생성 실패**: 복잡한 JSON 구조체 생성 시 3B 모델의 한계로 실패율 존재
- **GBNF 문법 강제로 완화**: 모델의 출력을 문법 규칙으로 강제하여 포맷 오류 방지

#### Qualcomm AI Hub에서의 Qwen3 지원
- `model_research_qualcomm_download.md`에서 Qualcomm AI Hub 모델 목록에 **Qwen3-4B** (`qwen3_4b`)가 포함됨을 확인
- 그러나 이는 Genie 런타임(QNN 바이너리) 형식이므로 GGUF/llama.cpp 기반 프로젝트와는 직접 호환되지 않음

#### 소형 모델(3B)의 근본적 tool calling 제약
- 3B 규모 모델은 복잡한 도구 호출 시나리오에서 다음 한계를 보임:
  - 다단계 추론 불안정
  - 인자 타입/값 오류
  - 불필요한 도구 호출 (도구가 필요 없는 상황에서도 호출)
  - 도구 결과 해석 시 환각
- 이 문제는 Qwen3에서도 모델 크기가 비슷하다면(4B) 유사하게 발생할 가능성이 높음

### 6.2 도구 호출 문제 대응 전략 (문서 기반)

프로젝트에서 채택한/설계한 대응 전략:

1. **GBNF 문법 강제**: LLM 출력을 정형화된 JSON 포맷으로 제한
2. **2단계 추론 분리**: ACTION(도구 선택) → REPORT(결과 보고) 단계 분리로 역할 명확화
3. **Context Router 도입**: 규칙 기반으로 80%의 입력을 즉시 분류하고, 모호한 20%만 LLM 판별
4. **듀얼 모델 전략**: 채팅용 소형 모델(Qwen 3B) + 도구용 대형 모델(Yi 6B) 분기
5. **도구 출력 길이 제한**: MAX_TOOL_OUTPUT_CHARS = 2000으로 컨텍스트 오염 방지
6. **stderr 필터링**: 도구 실행 결과에서 stderr 노이즈 제거

---

## 7. 문서별 핵심 내용 요약

### 7.1 루트 분석 문서 (14개)

| # | 문서 | 핵심 내용 |
|---|------|----------|
| 1 | `INTEGRATED_ANALYSIS_REPORT.md` | 프로젝트 전체 통합 보고서. NPU 접근 경로(FastRPC/cDSP) 확정, 아키텍처 설계, 구현 로드맵, 기술적 리스크 정리 |
| 2 | `analysis_android_ndk_build_strategy.md` | 앱 아키텍처 3옵션(콘솔/JNI APK/NativeActivity) 비교. NDK+CMake 빌드 설정, QNN 라이브러리 배포 전략, 모델 배포 방법 |
| 3 | `analysis_cui_llama_rn_npu_module.md` | cui-llama.rn의 전체 구조(디렉토리, 계층, 데이터 흐름). NPU 백엔드 초기화 흐름, 모델 로딩 경로, 추론 파이프라인. 지원 연산 24+개 목록 |
| 4 | `analysis_galaxy_s25_npu_sdk.md` | Galaxy S25 Ultra 하드웨어 스펙(Hexagon NPU HTP Gen 4, ~50 TOPS). QNN SDK/Samsung ONE/NNAPI 비교. NPU 접근 경로 5가지 비교표 |
| 5 | `analysis_llama_cpp_qnn_backend.md` | llama.cpp 백엔드 아키텍처. QNN/Hexagon 3가지 접근 방식(QNN SDK/cDSP 직접/전체 cgraph). 공식 Hexagon 백엔드 상태, 지원 칩셋 |
| 6 | `deep_analysis_android_integration.md` | Android 플랫폼 통합. 네이티브 라이브러리 로딩 흐름, SoC 감지 패턴, HTP skel 라이브러리 추출, JNI/JSI 구분, RN 의존성 식별 |
| 7 | `deep_analysis_build_system.md` | 빌드 파이프라인 전체 흐름(bootstrap→build-hexagon-htp→build-android). Hexagon SDK 의존성, Docker 빌드, CMake 체계, 라이브러리 변형 7종 |
| 8 | `deep_analysis_hexagon_dsp.md` | DSP 측 코드 심층 분석. FastRPC IDL, DSP 초기화(전원/HVX/HMX), 메시지 프로토콜(24개 op코드), MatMul 커널(HVX 인트린식), Q4_0/Q8_0/MXFP4 디코딩 |
| 9 | `deep_analysis_hexagon_host.md` | 호스트 측 코드 심층 분석. 드라이버 계층(17개 함수 포인터), 세션 구조체, 버퍼 관리(rpcmem), 양자화 리패킹, supports_op 판단 로직 |
| 10 | `deep_analysis_llama_api.md` | llama.cpp 공개 API(llama.h) 분석. 핵심 타입, 파라미터 구조체, 배치 시스템, 토큰화, 디코딩, 샘플링 API |
| 11 | `model_research_large_7b_8b.md` | 7B~8B 모델 8종 비교. cDSP 4GB 제한으로 NPU 완전 오프로드 가능 모델은 Yi-1.5-6B(3.48GB) 유일. Qwen2.5-7B 최추천 |
| 12 | `model_research_medium_3b_4b.md` | 3B~4B 모델 8종 비교. NPU 호환성 등급(A~C). Qwen2.5-3B 1순위, Llama 3.2-3B 2순위, Phi-4 Mini 3순위 |
| 13 | `model_research_qualcomm_download.md` | Qualcomm AI Hub 17개 모델 목록, HuggingFace GGUF 다운로드 방법, 모바일 양자화별 성능 비교, Genie/ggml-hexagon 벤치마크 |
| 14 | `model_research_small_0.5b_2b.md` | 0.5B~2B 모델 12종 비교. Qwen2.5-0.5B/1.5B 최추천, Llama 3.2-1B 2순위 |

### 7.2 docs 디렉토리 문서 (5개)

| # | 문서 | 핵심 내용 |
|---|------|----------|
| 15 | `analysis_npu_agent_deep.md` | NPU Agent 앱 전체 구조(38 Kotlin 파일). 에이전트 시스템, 11종 도구, LLM 엔진, 3층 메모리, proot 샌드박스, GBNF 문법 제약 |
| 16 | `analysis_llm_infra_deep.md` | LLM 인프라 4계층 스택. npu-llm-engine 모듈 구조, NpuLlmEngine API, NpuInitializer SoC 감지, 컨텍스트 크기 자동 결정 로직 |
| 17 | `analysis_watch_aibo_deep.md` | Watch Aibo 전체 구조(31 Kotlin 파일). 12종 감정, 5레이어 시선, 깜빡임 상태 머신, 센서/터치 입력, 음악 모드, 전원 관리 |
| 18 | `COMPREHENSIVE_ANALYSIS_REPORT.md` | 4개 심층 분석 종합. 시스템 전체 아키텍처도, 실측 벤치마크(9개 모델), 통합 연동 전략(MessageClient 권장), 워치 도구 설계 |
| 19 | `analysis_integration_strategy.md` | 블루투스 연동 전략. BLE GATT vs Wearable Data Layer vs BT Classic 비교. 워치 EmotionTool/GazeTool 설계, 26개 시나리오 |

### 7.3 Plans 문서 (7개)

| # | 문서 | 핵심 내용 |
|---|------|----------|
| 20 | `watch-ui-refactor-analysis.md` | 워치 UI 리팩토링. RobotEyeScreen 664줄 분해, SwipeDismissableNavHost 도입, 알림 배지 설계, 3화면 네비게이션 |
| 21 | `context-routing-analysis.md` | Context Router 설계. 하이브리드 판별(규칙 80% + Qwen 20%), 듀얼 모델 분기(Qwen 채팅 + Yi 도구), CHAT_GRAMMAR 설계 |
| 22 | `tool-pipeline-analysis.md` | 2-B 도구 파이프라인. 다단계 도구 체이닝 지원, 26개 시나리오(사용자 12 + 센서 7 + 하트비트 7), 에러 핸들링 전략 |
| 23 | `chat-pipeline-analysis.md` | 2-A 채팅 파이프라인. ChatLoop 단일 추론(2~5초), 노티피케이션 채널 설계, 워치 메시지 전달, 프롬프트 700 토큰으로 축소 |
| 24 | `sandbox-scenarios-brainstorm.md` | 샌드박스 활용 시나리오 브레인스토밍. 샌드박스 = AIBO의 "손", 센서 = 자율 행동 트리거, 행동 범위 = 완전 자유 |
| 25 | `npu-llm-sample-app.md` | NPU LLM 샘플 앱 구현 계획. Android 프로젝트 스캐폴딩, llama.cpp 소스 복사, CMake 빌드 설정, JNI 바인딩 |
| 26 | `refactoring-overview.md` | 리팩토링 종합 요약. 4개 분석 보고서 핵심 결정 정리, 전체 구현 규모(새 파일 ~25개, 수정 ~28개) |

---

## 8. 종합 결론

### 8.1 프로젝트의 핵심 성과

1. **Android에서 Hexagon NPU를 통한 온디바이스 LLM 추론 구현 성공**: cui-llama.rn의 ggml-hexagon 백엔드를 추출하여 네이티브 Android 앱에서 NPU 가속 LLM 추론을 달성
2. **에이전트 프레임워크 완성**: 도구 호출, 메모리 시스템, 샌드박스 실행이 포함된 자율 AI 에이전트 구동
3. **다양한 모델 벤치마크**: 0.5B~6B 범위의 9개 모델에 대한 NPU 환경 실측 데이터 확보

### 8.2 가장 중요한 교훈

1. **NPU 접근 경로 선택이 프로젝트 성패를 좌우**: QNN SDK(정적 그래프)와 cDSP 직접 접근(동적 연산)의 차이가 근본적. LLM의 자기회귀 특성에는 동적 접근만 가능
2. **소형 모델의 도구 호출은 문법 강제가 필수**: 3B 모델에서 자유 형식 도구 호출은 불안정. GBNF 같은 문법 제약으로 출력 포맷을 강제해야 신뢰성 확보
3. **아키텍처 분리가 곧 성능**: 채팅/도구 분리, 규칙/LLM 판별 분리 등 역할 분리가 소형 모델 환경에서의 성능과 안정성을 동시에 개선
4. **하드웨어 제약 이해가 소프트웨어 설계를 결정**: cDSP 4GB 제한, VTCM 15MB, 12GB RAM 등의 하드웨어 제약이 모델 선택, 양자화 전략, 메모리 관리 전략을 직접적으로 결정

### 8.3 리눅스 전환 시 최대 효과를 볼 수 있는 영역

1. **모델 크기 제한 해소**: 70B+ 모델 사용으로 도구 호출 정확도와 추론 능력 대폭 향상
2. **proot 오버헤드 제거**: 네이티브 Linux 환경에서 직접 셸 명령 실행
3. **GPU 가속 활용**: CUDA/ROCm으로 수십~수백 tok/s 생성 속도 달성
4. **동시 요청 처리**: vLLM 등 서빙 프레임워크로 다수 동시 요청 처리
5. **토큰 스트리밍**: SSE/WebSocket을 통한 실시간 토큰 스트리밍으로 UX 개선
