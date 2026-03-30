# Qualcomm NPU 최적화 모델 및 GGUF 다운로드 방법 조사

> 작성일: 2026-03-27
> 대상 디바이스: Galaxy S25 Ultra (Snapdragon 8 Elite, Hexagon V79 NPU)
> 백엔드: ggml-hexagon

---

## 목차
1. [조사 영역 1: Qualcomm AI Hub 최적화 모델](#1-qualcomm-ai-hub-최적화-모델)
2. [조사 영역 2: HuggingFace GGUF 다운로드 방법](#2-huggingface-gguf-다운로드-방법)
3. [조사 영역 3: 모델 다운로드 자동화](#3-모델-다운로드-자동화)
4. [조사 영역 4: NPU에서의 모델 성능 참고 자료](#4-npu에서의-모델-성능-참고-자료)
5. [종합 권장사항](#5-종합-권장사항)

---

## 1. Qualcomm AI Hub 최적화 모델

### 1.1 AI Hub에서 제공하는 LLM 모델 목록

Qualcomm AI Hub (aihub.qualcomm.com)에서 공식 지원하는 LLM 모델 목록은 다음과 같다:

| 모델 | AI Hub 패키지명 | 파라미터 |
|------|----------------|---------|
| Llama-v2-7B-Chat | `llama_v2_7b_chat` | 7B |
| Llama-v3-8B-Instruct | `llama_v3_8b_instruct` | 8B |
| Llama-v3.1-8B-Instruct | `llama_v3_1_8b_instruct` | 8B |
| Llama-v3.2-1B-Instruct | `llama_v3_2_1b_instruct` | 1B |
| Llama-v3.2-3B-Instruct | `llama_v3_2_3b_instruct` | 3B |
| Llama-v3.2-3B-Instruct-SSD | `llama_v3_2_3b_instruct_ssd` | 3B |
| Qwen2-7B-Instruct | `qwen2_7b_instruct` | 7B |
| Qwen2.5-7B-Instruct | `qwen2_5_7b_instruct` | 7B |
| Qwen3-4B | `qwen3_4b` | 4B |
| Phi-3.5-Mini-Instruct | `phi_3_5_mini_instruct` | 3.8B |
| Mistral-7B-Instruct-v0.3 | `mistral_7b_instruct_v0_3` | 7B |
| Baichuan2-7B | `baichuan2_7b` | 7B |
| PLaMo-1B | `plamo_1b` | 1B |
| IBM-Granite-v3.1-8B-Instruct | `ibm_granite_v3_1_8b_instruct` | 8B |
| JAIS-6p7b-Chat | `jais_6p7b_chat` | 6.7B |
| Llama3-TAIDE-LX-8B-Chat-Alpha1 | `llama_v3_taide_8b_chat` | 8B |
| Falcon-v3-7B-Instruct | `falcon_v3_7b_instruct` | 7B |

총 357개 모델 변형(166개 모델) 중 LLM 카테고리 약 17개 이상 제공.

### 1.2 Genie 런타임 지원 모델

Qualcomm Genie는 NPU 전용 경량 추론 엔진으로, 자동 회귀 LLM 추론에 최적화되어 있다.

**Genie 워크플로우:**
1. HuggingFace에서 원본 모델 다운로드
2. `qai_hub_models` 패키지로 모델 export
3. AI Hub에서 QNN 바이너리로 컴파일 (4-bit 양자화)
4. `genie_bundle` 폴더 생성 (context binaries + configs + tokenizer)
5. 디바이스에 배포 후 `genie-t2t-run`으로 실행

**Genie 구성 파일:**
- `genie_config.json`: 컨텍스트 길이, CPU 스레드 수, 코어 친화성, 메모리 매핑
- `htp_backend_ext_config.json`: NPU 코어 선택(8 Elite는 듀얼 NPU 코어), 성능 프로파일 (burst/sustained_high_performance)

**중요 사항:**
- Genie는 QNN 바이너리(.bin) 포맷을 사용하며, **GGUF 포맷을 직접 지원하지 않는다**
- 우리 프로젝트(ggml-hexagon)와 Genie는 호환되지 않으며, 참고용으로만 활용
- AI Hub는 GGUF 포맷을 제공하지 않는다

### 1.3 Qualcomm 공식 벤치마크 성능 수치

| 모델 | 디바이스 | 런타임 | 성능 |
|------|---------|--------|------|
| Llama 3.2 3B Instruct | Snapdragon 8 Elite | Genie (NPU) | ~10 tok/s |
| Llama 3.1 8B Instruct | Snapdragon 8 Elite | Genie (NPU) | ~5 tok/s |
| Llama 2-7B | Snapdragon 8 Gen 3 | Genie (NPU) | ~20 tok/s |

출처: grapeup.com, Qualcomm 공식 자료

---

## 2. HuggingFace GGUF 다운로드 방법

### 2.1 huggingface-cli 사용법

**설치:**
```bash
pip install -U "huggingface_hub[cli]"
```

**단일 파일 다운로드:**
```bash
huggingface-cli download bartowski/Meta-Llama-3.1-8B-Instruct-GGUF \
  --include "Meta-Llama-3.1-8B-Instruct-Q4_0.gguf" \
  --local-dir ./models/
```

**패턴 매칭 다운로드 (여러 양자화 버전):**
```bash
huggingface-cli download bartowski/Meta-Llama-3.1-8B-Instruct-GGUF \
  --include "*.Q4_K_M.gguf" \
  --local-dir ./models/
```

**고속 다운로드 (1Gbps 이상 연결):**
```bash
pip install hf_transfer
HF_HUB_ENABLE_HF_TRANSFER=1 huggingface-cli download \
  bartowski/Meta-Llama-3.1-8B-Instruct-GGUF \
  --include "Meta-Llama-3.1-8B-Instruct-Q4_0.gguf" \
  --local-dir ./models/
```

### 2.2 인증이 필요한 모델 (Gated Models) 접근 방법

일부 모델(Meta Llama, Google Gemma 등)은 접근 제한(gated)이 걸려 있다.

**접근 절차:**
1. HuggingFace 계정 생성 (huggingface.co)
2. 해당 모델 페이지에서 라이선스 동의 및 접근 요청
3. 승인 후 Access Token 발급
4. CLI 로그인:
```bash
huggingface-cli login
# 프롬프트에서 토큰 입력
```

**환경변수 방식:**
```bash
export HF_TOKEN="hf_xxxxxxxxxxxxx"
huggingface-cli download meta-llama/Llama-3.2-3B-Instruct-GGUF \
  --token $HF_TOKEN --local-dir ./models/
```

**주의사항:**
- Access Token에 해당 레포지토리 권한이 있어야 한다
- `huggingface-cli whoami`로 로그인 상태 확인 가능
- 토큰 권한 설정: Settings > Access Tokens > Edit permissions > Repositories permissions

### 2.3 Q4_0 양자화 GGUF를 제공하는 주요 계정

| 계정 | 특징 | 예시 |
|------|------|------|
| **bartowski** | 가장 활발한 GGUF 양자화 제공자. 다양한 양자화 레벨(Q2_K~Q8_0, IQ 포함). Q4_0_4_4/Q4_0_4_8 ARM 최적화 버전 제공 | `bartowski/Meta-Llama-3.1-8B-Instruct-GGUF` |
| **TheBloke** | 초기 GGUF 선구자 (현재 비활성). 여전히 많은 모델 보유 | `TheBloke/Mistral-7B-Instruct-v0.2-GGUF` |
| **unsloth** | Dynamic Quantization 방식. 일부 모델에서 다국어 성능 차이 보고됨 | `unsloth/Qwen3-Coder-Next-GGUF` |
| **lmstudio-community** | LM Studio 최적화. 안정적 양자화 | `lmstudio-community/gemma-3-4b-it-GGUF` |
| **MaziyarPanahi** | 다양한 최신 모델 GGUF 제공 | `MaziyarPanahi/Qwen3-14B-GGUF` |
| **hugging-quants** | HuggingFace 공식 양자화 | `hugging-quants/Llama-3.2-1B-Instruct-Q8_0-GGUF` |
| **ggml-org** | llama.cpp 공식 테스트 모델 | `ggml-org/gemma-3-12b-it-GGUF` |

**권장:** bartowski 계정의 GGUF를 우선 사용. llama.cpp 표준 양자화 방식을 사용하여 호환성이 가장 높다.

### 2.4 직접 다운로드 URL 패턴

HuggingFace의 GGUF 파일 직접 다운로드 URL 패턴:

```
https://huggingface.co/{owner}/{repo}/resolve/main/{filename}
```

**예시:**
```
https://huggingface.co/bartowski/Meta-Llama-3.1-8B-Instruct-GGUF/resolve/main/Meta-Llama-3.1-8B-Instruct-Q4_0.gguf
```

**curl로 다운로드:**
```bash
curl -L -O "https://huggingface.co/bartowski/Meta-Llama-3.1-8B-Instruct-GGUF/resolve/main/Meta-Llama-3.1-8B-Instruct-Q4_0.gguf"
```

**인증이 필요한 경우:**
```bash
curl -L -H "Authorization: Bearer hf_xxxxx" \
  "https://huggingface.co/meta-llama/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_0.gguf" \
  -o Llama-3.2-3B-Instruct-Q4_0.gguf
```

**HuggingFace API로 파일 목록 조회:**
```bash
# 특정 레포의 GGUF 파일 목록
curl -s "https://huggingface.co/api/models/bartowski/Meta-Llama-3.1-8B-Instruct-GGUF" | jq '.siblings[] | select(.rfilename | endswith(".gguf")) | .rfilename'
```

### 2.5 양자화 포맷 비교 (모바일 관점)

| 포맷 | 비트 | 3B 모델 크기 | 8B 모델 크기 | 특성 |
|------|------|-------------|-------------|------|
| Q4_0 | 4 | ~1.5 GB | ~4.3 GB | 기본 4비트. ggml-hexagon에서 주로 지원 |
| Q4_0_4_4 | 4 | ~1.5 GB | ~4.3 GB | ARM NEON 최적화 (CPU용, NPU 아님) |
| Q4_0_4_8 | 4 | ~1.5 GB | ~4.3 GB | ARM i8mm 최적화 (CPU용, NPU 아님) |
| Q4_K_M | 4.5 | ~1.7 GB | ~4.6 GB | 품질-크기 균형. 모바일 권장 |
| Q8_0 | 8 | ~3.2 GB | ~7.2 GB | 고품질, 메모리 많이 필요 |
| IQ4_XS | ~4 | ~1.4 GB | ~4.0 GB | 작은 크기, 일부 하드웨어에서 느림 |

**ggml-hexagon 백엔드의 경우 Q4_0이 가장 적합하다.** 이는 Hexagon NPU의 INT4 하드웨어 가속과 직접적으로 매핑되기 때문이다.

---

## 3. 모델 다운로드 자동화

### 3.1 adb push로 모델을 디바이스에 배포하는 방법

**기본 절차:**
```bash
# 1. 디바이스 연결 확인
adb devices

# 2. 디바이스에 모델 디렉토리 생성
adb shell mkdir -p /data/local/tmp/llama
adb shell chmod 777 /data/local/tmp/llama

# 3. 모델 파일 push
adb push ./models/model-Q4_0.gguf /data/local/tmp/llama/

# 4. push 완료 확인
adb shell ls -lh /data/local/tmp/llama/
```

**앱 전용 디렉토리로 push (앱 내부 저장소):**
```bash
# 앱의 외부 저장소 경로 (앱 패키지명에 따라 변경)
adb push ./models/model-Q4_0.gguf /sdcard/Android/data/com.example.app/files/models/
```

**여러 모델 한번에 push:**
```bash
# 디렉토리 통째로 push
adb push ./models/ /data/local/tmp/llama/
```

**전송 속도 참고:**
- USB 3.0: ~100-400 MB/s (4GB 모델 약 10-40초)
- USB 2.0: ~30-40 MB/s (4GB 모델 약 100-130초)

### 3.2 앱 내에서 HuggingFace에서 직접 다운로드하는 방법

**React Native / JavaScript (앱 내 다운로드):**
```javascript
const downloadModel = async (repoId, filename) => {
  const downloadUrl = `https://huggingface.co/${repoId}/resolve/main/${filename}`;

  // 진행률 표시와 함께 다운로드
  const response = await fetch(downloadUrl);
  const reader = response.body.getReader();
  const contentLength = +response.headers.get('Content-Length');

  let receivedLength = 0;
  const chunks = [];

  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    chunks.push(value);
    receivedLength += value.length;
    const progress = (receivedLength / contentLength) * 100;
    console.log(`다운로드 진행: ${progress.toFixed(1)}%`);
  }

  // 파일 저장
  // ...
};
```

**Android Kotlin (OkHttp):**
```kotlin
val url = "https://huggingface.co/$repoId/resolve/main/$filename"
val request = Request.Builder().url(url).build()

// 인증이 필요한 경우
val authenticatedRequest = request.newBuilder()
    .addHeader("Authorization", "Bearer $hfToken")
    .build()
```

**HuggingFace Hub API 활용:**
```
# 모델 정보 조회
GET https://huggingface.co/api/models/{repo_id}

# 파일 목록에서 GGUF 필터링
GET https://huggingface.co/api/models/{repo_id}?blobs=true

# 파일 직접 다운로드
GET https://huggingface.co/{repo_id}/resolve/main/{filename}
```

### 3.3 모델 파일 크기와 다운로드 시간 예상

| 모델 | Q4_0 크기 | Q4_K_M 크기 | Wi-Fi (50Mbps) | LTE (20Mbps) | 5G (200Mbps) |
|------|----------|------------|----------------|--------------|--------------|
| Llama 3.2 1B | ~0.6 GB | ~0.8 GB | 1.5분 | 4분 | 25초 |
| Qwen3-4B | ~2.3 GB | ~2.6 GB | 6분 | 15분 | 1.5분 |
| Llama 3.2 3B | ~1.5 GB | ~1.7 GB | 4분 | 10분 | 1분 |
| Llama 3.1 8B | ~4.3 GB | ~4.6 GB | 11분 | 28분 | 3분 |
| Qwen2.5 7B | ~4.0 GB | ~4.5 GB | 10분 | 26분 | 2.5분 |
| Mistral 7B | ~4.1 GB | ~4.5 GB | 10분 | 27분 | 2.5분 |

**Galaxy S25 Ultra 저장소 참고:** 256GB/512GB/1TB 옵션. 12GB RAM.
- 3B 모델: RAM에 여유 있음
- 8B 모델: RAM 한계에 근접 (Q4_0 기준 ~4GB + KV 캐시 + 앱 메모리)

---

## 4. NPU에서의 모델 성능 참고 자료

### 4.1 HeteroInfer 논문 벤치마크 (arxiv 2501.14794)

**"Characterizing Mobile SoC for Accelerating Heterogeneous LLM Inference"**

Snapdragon 8 Elite에서 GPU+NPU 이종 컴퓨팅(HeteroInfer) 결과:

| 모델 | 실행 방식 | Prefill (tok/s) | Decode (tok/s) | 비고 |
|------|----------|----------------|----------------|------|
| InternLM-1.8B | Hetero-tensor (GPU+NPU) | ~1092 | - | 최고 prefill 성능 |
| Llama-8B | Hetero-tensor (GPU+NPU) | ~247.9 | ~12.4 | GPU+NPU 병렬 |
| Llama-8B | GPU only | - | ~9.7 | Adreno 830 GPU |
| Llama-8B | Hetero-layer | - | ~10.2 | 레이어별 분배 |

**핵심 발견:**
- GPU+NPU 동시 사용 시 메모리 대역폭 59.5 GB/s 달성 (최대 대역폭의 96%)
- GPU only 43.3 GB/s 대비 37% 향상
- 디코딩 단계의 주요 병목은 메모리 대역폭
- W4A16 양자화 사용 (4비트 가중치, 16비트 활성화)

### 4.2 NPU 스케일링 논문 벤치마크 (arxiv 2509.23324)

**"Scaling LLM Test-Time Compute with Mobile NPU on Smartphones"**

llama.cpp 기반으로 Hexagon NPU 백엔드를 직접 구현한 연구:

| 디바이스 | SoC | NPU 아키텍처 |
|---------|-----|-------------|
| OnePlus Ace3 | Snapdragon 8 Gen 2 | V73 |
| OnePlus 12 | Snapdragon 8 Gen 3 | V75 |
| OnePlus Ace5 Pro | Snapdragon 8 Elite | V79 |

**구현 특징:**
- llama.cpp 위에 ~7000줄 C/C++ + 인라인 어셈블리
- Hexagon SDK 6.0.0.2의 LLVM 툴체인 사용
- QNN에 의존하지 않음 (직접 Hexagon cDSP 접근)
- Q4_0 양자화 스킴용 vlut16 명령어 기반 INT4->FP16 변환
- rpcmem 공유 메모리 사용으로 CPU-NPU 간 데이터 복사 제거

**성능 특성:**
- NPU는 배치 사이즈 1에서는 GPU보다 느리지만, 배치 사이즈 증가 시 더 높은 처리량
- prefill에서는 GPU 기반 시스템을 일관되게 상회
- 일부 워크로드에서 QNN과 비슷한 성능 달성

### 4.3 Genie 런타임 실용 벤치마크

GrapeUp 블로그 실측 결과 (Snapdragon 8 Elite, Genie 런타임):

| 모델 | NPU 성능 | 응답 체감 |
|------|---------|----------|
| Llama 3.2 3B Instruct | ~10 tok/s | 유창하고 대화형. 50-80 토큰 응답 8초 이내 |
| Llama 3.1 8B Instruct | ~5 tok/s | 높은 응답 품질. 실용적 대화 가능 |

**설정 영향 요소:**
- CPU 코어 친화성, 스레드 수
- NPU 코어 할당 (듀얼 NPU 코어)
- 메모리 매핑 설정
- 성능 프로파일 (burst vs sustained_high_performance)
- 열 관리

### 4.4 커뮤니티 벤치마크 및 참고 자료

**Beebom (Snapdragon 8 Elite 리뷰):**
- CPU 기반 LLM 추론: ~20 tok/s (Oryon 2세대 코어)
- NPU Geekbench AI 점수가 낮은 것은 QNN 드라이버 미준비 때문 (NNAPI로 테스트됨)

**Reddit (Termux에서 Llama 3.2 3B):**
- Snapdragon 8 Elite CPU에서 인상적인 성능
- OpenCL (Adreno 830 GPU) 백엔드: ICD 로더 호환성 문제
- ggml-hexagon (GGML_HTP): 실험 단계, 크로스 컴파일 필요

**ggml-hexagon 프로젝트 현황 (GitHub jeffzhou2000/ggml-hexagon):**
- 검증된 디바이스: Snapdragon 8 Gen3 (V75), Snapdragon 8 Elite (V79)
- 지원 범위: V68 (888) ~ V79 (8 Elite)
- 3가지 구현 접근법:
  1. QNN SDK를 통한 일반적 접근 (ggml op -> QNN -> Hexagon cDSP)
  2. Hexagon SDK를 통한 직접 접근 (ggml op -> Hexagon cDSP)
  3. QNN SDK를 통한 특수 접근 (전체 ggml cgraph -> 단일 QNN graph)
- 현재 성능 이슈: QNN SDK 대비 낮은 성능 (이슈 #18139)
  - Q8_0 [4096,4096] 매트릭스 곱: ~5ms, ~0.5 TOPS (목표 45 TOPS 대비 매우 낮음)
  - 최적화 진행 중

### 4.5 모바일 GGUF 양자화별 성능 비교 (일반 참고)

Pixel 8 Pro (Tensor G3) 기준, 3B 파라미터 모델 (Android):

| 포맷 | 모델 크기 | RAM 사용 | tok/s | Perplexity | 콜드 스타트 |
|------|----------|---------|-------|-----------|-----------|
| FP16 | 6.0 GB | 7.2 GB | 2.1 | 8.2 | 14.3초 |
| Q8_0 | 3.2 GB | 4.1 GB | 5.4 | 8.4 | 8.1초 |
| Q4_K_M | 1.7 GB | 2.1 GB | 11.2 | 8.9 | 4.2초 |
| Q4_0 | 1.5 GB | 1.9 GB | 12.8 | 9.6 | 3.8초 |

**참고:** 위 수치는 Tensor G3 CPU 기반이며, Snapdragon 8 Elite의 Oryon 코어가 더 빠르고, NPU 활용 시 추가 성능 향상이 가능하다.

---

## 5. 종합 권장사항

### 5.1 ggml-hexagon 프로젝트에 적합한 모델

| 우선순위 | 모델 | 양자화 | 크기 | 이유 |
|---------|------|--------|------|------|
| 1 (최우선) | Llama 3.2 3B Instruct | Q4_0 | ~1.5 GB | Qualcomm 공식 최적화, 메모리 여유, ~10 tok/s 목표 |
| 2 | Qwen3-4B | Q4_0 | ~2.3 GB | 최신 모델, 다국어 우수, 메모리 적합 |
| 3 | Llama 3.2 1B Instruct | Q4_0 | ~0.6 GB | 초경량, 빠른 응답, 제한된 성능 |
| 4 | Phi-3.5-Mini-Instruct | Q4_0 | ~2.0 GB | Microsoft 모델, 추론 능력 우수 |
| 5 (참고) | Llama 3.1 8B Instruct | Q4_0 | ~4.3 GB | 고품질, RAM 한계 주의 |

### 5.2 GGUF 다운로드 권장 워크플로우

```bash
# 1. huggingface-cli 설치
pip install -U "huggingface_hub[cli]"

# 2. (필요시) 로그인
huggingface-cli login

# 3. 모델 다운로드 (bartowski 권장)
huggingface-cli download bartowski/Llama-3.2-3B-Instruct-GGUF \
  --include "Llama-3.2-3B-Instruct-Q4_0.gguf" \
  --local-dir ./models/

# 4. 디바이스에 배포
adb push ./models/Llama-3.2-3B-Instruct-Q4_0.gguf /data/local/tmp/llama/
```

### 5.3 핵심 참고문헌

| 자료 | URL | 주요 내용 |
|------|-----|----------|
| Qualcomm AI Hub 모델 | https://aihub.qualcomm.com/models | 공식 모델 목록 |
| ggml-hexagon | https://github.com/jeffzhou2000/ggml-hexagon | Hexagon NPU 백엔드 |
| HeteroInfer 논문 | https://arxiv.org/abs/2501.14794 | GPU+NPU 이종 추론 벤치마크 |
| NPU 스케일링 논문 | https://arxiv.org/abs/2509.23324 | llama.cpp NPU 백엔드 구현 |
| Genie 실측 블로그 | https://grapeup.com/blog/running-llms-on-device-with-qualcomm-snapdragon-8-elite | 실측 10/5 tok/s |
| HuggingFace GGUF 문서 | https://huggingface.co/docs/hub/gguf | GGUF 포맷 사양 |
| HuggingFace 모델 다운로드 | https://huggingface.co/docs/hub/models-downloading | 다운로드 방법 |
| Gated 모델 접근 | https://huggingface.co/docs/hub/models-gated | 인증 절차 |
| llama.cpp Hexagon 이슈 | https://github.com/ggml-org/llama.cpp/discussions/8273 | 커뮤니티 논의 |

### 5.4 주의사항

1. **ggml-hexagon은 아직 초기 단계이다.** QNN SDK 대비 성능이 크게 낮으며(~0.5 TOPS vs 목표 45 TOPS), 최적화가 진행 중이다.
2. **Q4_0이 NPU 호환성에 가장 적합하다.** Hexagon NPU의 INT4 하드웨어 가속에 직접 매핑되며, vlut16 명령어를 통한 고속 dequantization이 가능하다.
3. **8B 모델은 Galaxy S25 Ultra의 12GB RAM에서 실행 가능하지만 여유가 적다.** 3B-4B 모델을 우선 타겟으로 삼는 것이 안전하다.
4. **Qualcomm Genie와 ggml-hexagon은 완전히 다른 접근이다.** Genie는 QNN 바이너리를 사용하고, ggml-hexagon은 GGUF + 직접 Hexagon 접근을 사용한다.
5. **앱 내 모델 다운로드 시 Wi-Fi 연결을 권장한다.** 3B Q4_0 모델도 1.5GB이므로 모바일 데이터 사용량에 주의해야 한다.
