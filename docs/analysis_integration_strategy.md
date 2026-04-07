# watch_aibo x NPU Agent 블루투스 연동 통합 전략 분석 보고서

> 작성일: 2026-04-06
> 목표: 스마트워치 로봇눈(watch_aibo)과 스마트폰 NPU LLM 에이전트(NPU Agent)의 블루투스 연동 전략 수립
> 대상 디바이스: Galaxy S25 Ultra (스마트폰) + TicWatch Pro 5 Enduro (Wear OS 4)

---

## 목차

1. [기존 분석 종합 요약](#1-기존-분석-종합-요약)
2. [watch_aibo와 NPU Agent 통합 아키텍처 분석](#2-watch_aibo와-npu-agent-통합-아키텍처-분석)
3. [연동 시나리오 분석](#3-연동-시나리오-분석)
4. [기술적 과제 분석](#4-기술적-과제-분석)
5. [제품 아이디어 방향 제안](#5-제품-아이디어-방향-제안)
6. [통합 개발 로드맵 제안](#6-통합-개발-로드맵-제안)

---

## 1. 기존 분석 종합 요약

### 1.1 NPU/Hexagon 기술 스택 현황

14건의 기존 분석 보고서와 2건의 심층 연구 노트를 종합한 결과, NPU LLM 플랫폼의 기술 스택은 다음과 같이 정리된다.

#### 핵심 하드웨어 (Galaxy S25 Ultra)

| 항목 | 스펙 |
|------|------|
| SoC | Snapdragon 8 Elite (SM8750-AB, TSMC 3nm) |
| NPU | Hexagon NPU HTP Gen 4, ~50 TOPS (INT8), ~100 TOPS (INT4) |
| NPU 구성 | Scalar(VLIW) + Vector(HVX 128B) + Tensor(HTA) Accelerator |
| VTCM | ~15MB 고속 공유 메모리 |
| RAM | 12GB LPDDR5X |
| GPU | Adreno 830 |
| cDSP 주소 공간 | 32비트 (최대 4GB) -- NPU 오프로드 모델 크기 제한 |

#### NPU 접근 경로 최종 결론

```
권장 경로: FastRPC/cDSP 직접 접근 (cui-llama.rn 방식)
  - 동적 연산 디스패치, GGUF 직접 사용, 모델 변환 불필요
  - llm.npu 논문 결과: CPU 대비 7.9~12.5x 프리필 속도 향상

비권장:
  - QNN SDK: 정적 그래프 제약, LLM 동적 추론에 부적합
  - NNAPI: Android 15에서 deprecated
  - Samsung ONE/Neural SDK: Exynos 전용, S25 Ultra에서 사용 불가
```

#### NPU 백엔드 구현 현황 (ggml-hexagon)

- **출처**: cui-llama.rn의 `cpp/ggml-hexagon/` (~18,000줄 C/C++)
- **통신 방식**: dspqueue 기반 비동기 메시지 패싱 (호스트-DSP 간 공유 메모리 큐)
- **지원 연산**: 24+ GGML 연산 (MUL_MAT, FLASH_ATTN, SOFTMAX, ROPE 등)
- **지원 양자화**: Q4_0, Q8_0, MXFP4 (HVX x4x2 리패킹)
- **런타임 의존성**: libcdsprpc.so (시스템 내장) + libggml-htp-v{XX}.so (앱 동봉)

### 1.2 모델 연구 결과 요약

3건의 모델 조사 보고서(소형/중형/대형)와 실제 벤치마크 결과를 종합한다.

#### 실측 벤치마크 결과 (Galaxy S25 Ultra, NPU 모드, 2026-03-30)

| 모델 | 크기 | 프리필 (tok/s) | 생성 (tok/s) | 로딩 | 한국어 |
|------|------|---------------|-------------|------|--------|
| Qwen2.5 0.5B | 350MB | 108.4 | 29.0 | 542ms | O |
| Qwen2.5 1.5B | 1000MB | 65.2 | 15.5 | 988ms | O |
| **Qwen2.5 3B** | **1820MB** | **37.9** | **9.3** | **1757ms** | **O** |
| Llama 3.2 1B | 770MB | 106.3 | 19.6 | 873ms | X |
| Llama 3.2 3B | 1920MB | 44.6 | 8.6 | 2727ms | X |
| Phi-4 Mini 3.8B | 2330MB | 41.3 | 8.5 | 2921ms | X |
| Gemma 3 1B | 600MB | 113.4 | 20.6 | 977ms | X |
| Yi-1.5 6B | 3480MB | 28.8 | 6.9 | 4882ms | O |

**핵심 패턴**:
- 프리필 속도: 모델 크기에 반비례 (0.5B: 108 -> 6B: 29 tok/s)
- 생성 속도: 3B 이상에서 ~9 tok/s로 수렴
- 한국어 지원: Qwen 시리즈가 압도적 (3B 최우수)
- **워치 연동 권장 모델: Qwen2.5 3B** (속도/품질/한국어 최적 균형)

#### 모델 크기별 추천 (NPU 연동 기준)

| 용도 | 모델 | 크기 | 생성 속도 | 근거 |
|------|------|------|----------|------|
| 실시간 감정 분석 (워치 연동) | Qwen2.5 0.5B | 350MB | 29 tok/s | 가장 빠른 응답, 간단한 감정 분류에 충분 |
| 대화 + 감정 (권장) | Qwen2.5 3B | 1.8GB | 9.3 tok/s | 품질/속도 최적 균형, 한국어 우수 |
| 최고 품질 대화 | Yi-1.5 6B | 3.5GB | 6.9 tok/s | 최고 품질, 메모리 최적화 필수 |

### 1.3 NPU Agent 앱 현황 (app-agent)

현재 구현 완료된 에이전트 앱의 주요 구성 요소:

| 모듈 | 설명 |
|------|------|
| **LlmEngine** | llama.cpp + ggml-hexagon NPU 백엔드 통한 LLM 추론 |
| **AgentController / AgenticLoop** | 에이전틱 루프: 사용자 입력 -> LLM 추론 -> 도구 호출 -> 결과 반영 반복 |
| **ToolRouter / Tool 인터페이스** | 도구 라우팅 시스템 (`name`, `description`, `parametersSchema`, `execute()`) |
| **기존 도구들** | ShellTool, ShellBgTool, ShellCheckTool, ShellKillTool, FileTools, TaskTools, NotifyTool, MemoryTools |
| **SandboxManager / PtySession** | proot 기반 Linux 샌드박스 (셸 명령 실행) |
| **MemoryManager** | CoreMemory + EpisodicMemory + ProceduralMemory (3계층 메모리 시스템) |
| **ToolCallParser** | Hermes 스타일 `<tool_call>` 파싱 |

### 1.4 watch_aibo 앱 현황

Wear OS 스마트워치 앱으로, Cozmo/Vector 스타일의 로봇 눈 워치페이스를 구현한다.

#### 핵심 아키텍처

| 모듈 | 설명 |
|------|------|
| **Emotion (12종)** | NEUTRAL, HAPPY, ANGRY, SAD, SURPRISED, SLEEPY, CURIOUS, LOVE, DIZZY, DEAD, STAR, GROOVE |
| **EyeExpression** | 눈 형태 파라미터 (width, height, openness, cornerRadius, scale, spacing, offset) |
| **EyeState** | 표정 + 감정 + 시선 + 깜빡임 + 글로우 + 특수효과 통합 상태 |
| **EmotionEngine** | 감정 전환 보간, 자동 복귀, 우선순위 관리 (BASE < BEHAVIOR < INTERACTION) |
| **ExpressionCompositor** | 표정 레이어 합성 (REPLACE -> ADDITIVE -> MULTIPLY -> CLAMP) |
| **BehaviorController** | 센서 기반 행동 (걷기, 손목올림, 심박수, 유휴, 성격 모드) |
| **GazeController / BlinkController** | 시선 추적 및 깜빡임 애니메이션 |
| **MusicModeController** | 음악 재생 감지 -> 그루브 모드 전환 |
| **SensorHandler / MotionProcessor** | 가속도계/자이로/심박 센서 데이터 처리 |

#### 감정 데이터 구조

```kotlin
// 각 감정은 고유한 글로우 색상, 전환 속도, 자동 복귀 시간을 가짐
enum class Emotion(glowColor, displayName, autoRevertMs, transitionInMs, transitionOutMs)

// 감정 -> 눈 형태 매핑
EyeExpression.fromEmotion(emotion: Emotion): EyeExpression

// 우선순위 기반 감정 설정
EmotionEngine.setEmotion(emotion, trigger, priority)
  // priority: BASE(기본) < BEHAVIOR(센서) < INTERACTION(인터랙션)
```

### 1.5 현재까지의 개발 진행 상황

- **NPU LLM 엔진**: 완성. Galaxy S25 Ultra에서 Hexagon V79 NPU로 9개 모델 벤치마크 완료
- **에이전트 프레임워크**: 완성. 도구 호출, 메모리, 샌드박스 기능 동작
- **watch_aibo 워치페이스**: 완성. 12개 감정, 센서 기반 행동, 음악 모드 동작
- **블루투스 연동**: 미구현 (본 보고서의 분석 대상)
- **알려진 이슈**: Qwen2.5 3B의 도구 호출 결과 환각 (stderr 노이즈 원인), Yi-1.5 6B NPU 프리필 타임아웃

---

## 2. watch_aibo와 NPU Agent 통합 아키텍처 분석

### 2.1 통신 경로 옵션 비교

Wear OS 4 스마트워치와 Android 스마트폰 간 통신에는 3가지 주요 경로가 있다.

#### 옵션 A: Bluetooth Low Energy (BLE) GATT

```
Phone (NPU Agent)                     Watch (watch_aibo)
┌──────────────┐                      ┌──────────────┐
│ BLE Central  │ ◄──── GATT ────►     │ BLE Peripheral│
│ (GATT Client)│    Notify/Write      │ (GATT Server) │
└──────────────┘                      └──────────────┘
```

| 항목 | 상세 |
|------|------|
| MTU | 기본 23바이트, 협상 시 최대 512바이트 |
| 지연시간 | 7.5ms ~ 4s (Connection Interval에 의존) |
| 실질 대역폭 | ~1KB/s (기본) ~ ~100KB/s (최적화) |
| 전력 소모 | 매우 낮음 |
| 구현 복잡도 | 높음 (GATT 서비스/특성 정의, 연결 관리) |
| 장점 | 최저 전력, 표준화, 독립적 통신 |
| 단점 | 낮은 대역폭, MTU 제한, 구현 복잡 |

#### 옵션 B: Wearable Data Layer API (Google)

```
Phone (NPU Agent)                     Watch (watch_aibo)
┌──────────────┐                      ┌──────────────┐
│ DataClient   │ ◄── Google Play ──►  │ DataClient   │
│ MessageClient│    Services WDL      │ MessageClient│
│ ChannelClient│   (BT/Wi-Fi/Cloud)   │ ChannelClient│
└──────────────┘                      └──────────────┘
```

| 항목 | 상세 |
|------|------|
| 전송 단위 | MessageClient: 최대 100KB / DataItem: 최대 100KB |
| 지연시간 | 50ms ~ 500ms (BT Proxy 경유, 네트워크 상태에 따라 변동) |
| 대역폭 | ChannelClient로 스트리밍 시 ~수백 KB/s |
| 전력 소모 | 보통 (Google Play Services가 전원 관리) |
| 구현 복잡도 | 낮음 (고수준 API, 자동 재연결, 배포 동기화) |
| 장점 | 간편한 API, 자동 연결 관리, 데이터 동기화, 대용량 전송 가능 |
| 단점 | Google Play Services 의존, 약간의 추가 지연, BT+Wi-Fi 프록시 간접 경유 |

#### 옵션 C: Bluetooth Classic (RFCOMM/SPP)

| 항목 | 상세 |
|------|------|
| MTU | ~1000 바이트 (실질적 제한 없음) |
| 지연시간 | 10ms ~ 100ms |
| 대역폭 | ~2 Mbps |
| 전력 소모 | BLE보다 높음 |
| 구현 복잡도 | 중간 |
| 장점 | 높은 대역폭, 낮은 지연 |
| 단점 | Wear OS에서 공식 지원 제한, 높은 전력 소모 |

#### 통신 경로 선택 결론

```
1차 권장: Wearable Data Layer API (MessageClient)
  이유:
  - 감정 명령은 작은 JSON (<1KB) → MessageClient 100KB 한도 내 충분
  - 자동 연결 관리 (BT 끊김/재연결 자동 처리)
  - Wear OS 공식 API → 호환성 보장
  - 구현 복잡도 최저
  - 50~200ms 지연은 감정 전환 (150~800ms)보다 짧아 체감 없음

2차 대안: BLE GATT (Wearable Data Layer 불가 시)
  이유:
  - Google Play Services 미탑재 워치를 위한 대안
  - 더 낮은 전력, 직접 제어 가능
  - 단, 구현 복잡도 높고 재연결 로직 직접 구현 필요

비권장: Bluetooth Classic
  이유:
  - Wear OS에서 공식 지원 제한
  - 감정 명령 전달에 높은 대역폭 불필요
  - 워치 배터리 소모 과다
```

### 2.2 메시지 프로토콜 설계

#### 2.2.1 메시지 포맷 (JSON)

스마트폰에서 워치로 전송하는 감정 명령 메시지:

```json
{
  "type": "emotion_command",
  "version": 1,
  "timestamp": 1712345678000,
  "payload": {
    "emotion": "HAPPY",
    "priority": "INTERACTION",
    "trigger": "사용자가 좋은 소식을 전함",
    "duration_ms": 4000,
    "gaze": {
      "x": 0.0,
      "y": 0.0
    }
  }
}
```

워치에서 스마트폰으로 전송하는 센서 데이터:

```json
{
  "type": "sensor_data",
  "version": 1,
  "timestamp": 1712345678000,
  "payload": {
    "heart_rate": 85,
    "is_walking": true,
    "wrist_raised": false,
    "accelerometer": {
      "x": 0.1,
      "y": 9.8,
      "z": 0.3
    },
    "current_emotion": "NEUTRAL",
    "battery_level": 72,
    "is_charging": false
  }
}
```

#### 2.2.2 메시지 타입 정의

| 메시지 타입 | 방향 | 설명 | 빈도 |
|-----------|------|------|------|
| `emotion_command` | Phone -> Watch | 감정 표현 명령 | 이벤트 기반 (~1/s) |
| `gaze_command` | Phone -> Watch | 시선 방향 명령 | 이벤트 기반 |
| `special_effect` | Phone -> Watch | 특수 이펙트 (HEART_EYES, STAR_EYES 등) | 이벤트 기반 |
| `sensor_data` | Watch -> Phone | 센서 데이터 벌크 전송 | 주기적 (1~5초) |
| `interaction_event` | Watch -> Phone | 터치/제스처 이벤트 | 이벤트 기반 |
| `status_sync` | 양방향 | 연결 상태, 배터리, 모드 동기화 | 30초 주기 |
| `config_update` | Phone -> Watch | 설정 변경 (성격 모드, 민감도 등) | 드물게 |

#### 2.2.3 메시지 크기 추정

| 메시지 | 크기 (예상) | MessageClient 한도 대비 |
|--------|-----------|----------------------|
| emotion_command | ~150 바이트 | 0.15% |
| sensor_data | ~250 바이트 | 0.25% |
| interaction_event | ~100 바이트 | 0.1% |
| status_sync | ~200 바이트 | 0.2% |

모든 메시지가 100KB 한도의 1% 미만이므로 MessageClient로 충분하다.

### 2.3 전체 시스템 아키텍처

```
┌─────────────────────────────────────────────────────────────┐
│                Galaxy S25 Ultra (스마트폰)                    │
│                                                             │
│  ┌───────────────────────────────────────────────────────┐  │
│  │                  NPU Agent App                        │  │
│  │                                                       │  │
│  │  ┌─────────────┐  ┌──────────────┐  ┌────────────┐  │  │
│  │  │ AgenticLoop │  │ ToolRouter   │  │MemoryMgr   │  │  │
│  │  │ (LLM 추론  │  │              │  │(Core/Epi/  │  │  │
│  │  │  + 도구 호출)│  │  ShellTool   │  │ Procedural)│  │  │
│  │  └──────┬──────┘  │  FileTool    │  └────────────┘  │  │
│  │         │         │  MemoryTool  │                   │  │
│  │         │         │  NotifyTool  │                   │  │
│  │         │         │  ★WatchTool  │  ← 새로 추가     │  │
│  │         │         └──────┬───────┘                   │  │
│  │         │                │                           │  │
│  │  ┌──────▼────────────────▼──────────────────────┐    │  │
│  │  │           WatchConnectionManager             │    │  │
│  │  │  (Wearable Data Layer MessageClient)         │    │  │
│  │  │  - 감정 명령 전송                              │    │  │
│  │  │  - 센서 데이터 수신                            │    │  │
│  │  │  - 연결 상태 관리                              │    │  │
│  │  └──────────────────┬───────────────────────────┘    │  │
│  └─────────────────────┼───────────────────────────────┘  │
│                        │                                   │
│  ┌─────────────────────┼───────────────────────────────┐  │
│  │  LlmEngine (llama.cpp + ggml-hexagon NPU)          │  │
│  │  Qwen2.5 3B Q4_0 (1.8GB) → 9.3 tok/s 생성         │  │
│  └─────────────────────────────────────────────────────┘  │
└────────────────────────┬────────────────────────────────────┘
                         │ Wearable Data Layer
                         │ (Bluetooth / Wi-Fi Proxy)
┌────────────────────────▼────────────────────────────────────┐
│            TicWatch Pro 5 Enduro (스마트워치)                 │
│                                                             │
│  ┌───────────────────────────────────────────────────────┐  │
│  │               watch_aibo App                          │  │
│  │                                                       │  │
│  │  ┌──────────────┐  ┌──────────────┐                  │  │
│  │  │PhoneMessage  │  │EmotionEngine │                  │  │
│  │  │Listener      │──▶ setEmotion() │                  │  │
│  │  │(WDL 수신)    │  │ (우선순위:   │                  │  │
│  │  └──────────────┘  │  INTERACTION)│                  │  │
│  │                     └──────┬───────┘                  │  │
│  │                            │                          │  │
│  │  ┌──────────────┐  ┌──────▼───────┐  ┌───────────┐  │  │
│  │  │Behavior      │  │Expression    │  │EyeRenderer│  │  │
│  │  │Controller    │  │Compositor    │──▶(Canvas)   │  │  │
│  │  │(센서→행동)   │  │(레이어 합성) │  └───────────┘  │  │
│  │  └──────────────┘  └──────────────┘                  │  │
│  │                                                       │  │
│  │  ┌──────────────┐  ┌──────────────┐                  │  │
│  │  │SensorHandler │  │PhoneData     │                  │  │
│  │  │(가속도/심박  │  │Sender        │                  │  │
│  │  │ /자이로)     │  │(WDL 전송)    │                  │  │
│  │  └──────────────┘  └──────────────┘                  │  │
│  └───────────────────────────────────────────────────────┘  │
└─────────────────────────────────────────────────────────────┘
```

### 2.4 실시간 감정 전달을 위한 데이터 흐름

```
사용자 입력 "오늘 승진했어!"
        │
        ▼
[AgenticLoop] LLM 추론 (Qwen2.5 3B, NPU)
        │  ~1초 (프리필 37.9 tok/s + 생성 9.3 tok/s)
        │
        ▼
[ToolCallParser] <tool_call>{"name":"watch_emotion","arguments":{"emotion":"HAPPY"}}</tool_call>
        │
        ▼
[WatchTool] execute → WatchConnectionManager.sendEmotionCommand("HAPPY", "승진 축하")
        │  ~50-200ms (Wearable Data Layer)
        │
        ▼
[PhoneMessageListener] onMessageReceived → EmotionEngine.setEmotion(HAPPY, "LLM", INTERACTION)
        │  ~300ms (전환 보간)
        │
        ▼
[ExpressionCompositor] → [EyeRenderer] → 워치 화면에 행복한 로봇 눈 표시!

총 지연: ~1.5초 (LLM 추론 ~1초 + BT 전송 ~200ms + 전환 ~300ms)
```

---

## 3. 연동 시나리오 분석

### 3.1 시나리오 1: LLM 대화 중 감정 분석 -> 워치 표정 명령

#### 시나리오 설명

사용자가 스마트폰 에이전트와 대화할 때, LLM이 대화 내용의 감정을 분석하여 자동으로 워치의 로봇 눈 표정을 변경한다.

#### 구현 방법

**방법 A: 도구 호출 기반 (명시적)**

LLM이 대화 중 감정을 판단하여 `watch_emotion` 도구를 직접 호출한다.

```
시스템 프롬프트 (발췌):
"대화 중 사용자의 감정이나 상황에 맞는 로봇 눈 표정을 설정하세요.
사용 가능한 감정: HAPPY, SAD, ANGRY, SURPRISED, CURIOUS, LOVE, SLEEPY, NEUTRAL
감정이 바뀔 때마다 watch_emotion 도구를 호출하세요."

사용자: "시험에 떨어졌어..."
LLM 응답: "많이 속상하시겠네요. 열심히 준비했을 텐데..."
LLM 도구 호출: <tool_call>{"name":"watch_emotion","arguments":{"emotion":"SAD","trigger":"시험 실패 위로"}}</tool_call>
```

- 장점: LLM의 맥락 이해 능력 활용, 정확한 감정 매핑 가능
- 단점: 도구 호출 1회 = 추가 LLM 생성 토큰 소모, 응답 지연 증가

**방법 B: 키워드/규칙 기반 (자동)**

LLM 응답 텍스트에서 감정 키워드를 추출하여 자동으로 감정 명령을 생성한다.

```kotlin
object EmotionClassifier {
    private val emotionKeywords = mapOf(
        Emotion.HAPPY to listOf("축하", "좋겠", "기쁘", "잘했", "멋지"),
        Emotion.SAD to listOf("속상", "안타", "슬프", "힘들", "위로"),
        Emotion.ANGRY to listOf("화나", "짜증", "분노", "억울"),
        Emotion.SURPRISED to listOf("놀라", "대박", "어머", "헐", "진짜?"),
        Emotion.CURIOUS to listOf("궁금", "어떻게", "왜", "알고 싶"),
        Emotion.LOVE to listOf("사랑", "좋아", "고마워", "감사")
    )

    fun classify(text: String): Emotion? {
        val lower = text.lowercase()
        return emotionKeywords.maxByOrNull { (_, keywords) ->
            keywords.count { lower.contains(it) }
        }?.takeIf { (_, keywords) ->
            keywords.any { lower.contains(it) }
        }?.key
    }
}
```

- 장점: 지연 없음, LLM 토큰 소모 없음, 간단한 구현
- 단점: 맥락 무시, 한국어 형태소 처리 필요, 오분류 가능

**권장: 하이브리드 방식**

1. LLM 응답 생성 완료 후, 키워드 분석으로 1차 감정 추출 (즉시)
2. LLM에게 감정 도구 호출 기회 제공 (LLM이 더 적절한 감정 판단 시 오버라이드)
3. LLM 도구 호출이 없으면 키워드 분석 결과 사용

#### 감정 매핑 테이블

| watch_aibo 감정 | LLM 도구 파라미터 | 트리거 예시 |
|----------------|-----------------|-----------|
| HAPPY | "HAPPY" | 좋은 소식, 칭찬, 성공 |
| SAD | "SAD" | 나쁜 소식, 위로, 공감 |
| ANGRY | "ANGRY" | 불만 토로, 부정적 상황 |
| SURPRISED | "SURPRISED" | 놀라운 정보, 예상치 못한 결과 |
| CURIOUS | "CURIOUS" | 질문, 탐구, 새로운 주제 |
| LOVE | "LOVE" | 감사, 애정 표현 |
| SLEEPY | "SLEEPY" | 늦은 시간, 피곤함 언급 |
| NEUTRAL | "NEUTRAL" | 일반 대화, 정보 전달 |
| GROOVE | "GROOVE" | 음악 관련 대화 |
| STAR | "STAR" | 특별한 순간, 축제 |

### 3.2 시나리오 2: 워치 센서 데이터 -> LLM 컨텍스트 인식

#### 시나리오 설명

워치의 센서 데이터(가속도, 심박수, 걸음, 손목 올림)를 스마트폰 LLM에 전달하여, 에이전트가 사용자의 신체 상태를 인식하고 대화에 반영한다.

#### 센서 데이터 활용 방안

| 센서 | 데이터 | LLM 컨텍스트 활용 |
|------|--------|-----------------|
| 가속도계 | 걷기/뛰기 감지 | "사용자가 현재 운동 중" → 짧고 간결한 응답 |
| 심박 센서 | BPM | "심박수 높음(110+)" → 흥분/운동 상태 인식, 진정 조언 가능 |
| 자이로스코프 | 손목 회전 | "손목 올림" → 사용자가 워치를 봄 → 인사 또는 알림 |
| 걸음 카운터 | 걸음 수 | 하루 활동량 추적 → "오늘 많이 걸으셨네요!" |
| 배터리 | 워치 잔량 | 배터리 부족 시 에이전트가 경고 |

#### 구현: 센서 컨텍스트 주입

```kotlin
class SensorContextProvider(private val watchConnectionManager: WatchConnectionManager) {

    fun getSensorContext(): String {
        val data = watchConnectionManager.latestSensorData ?: return ""

        val parts = mutableListOf<String>()

        // 활동 상태
        if (data.isWalking) parts.add("사용자가 현재 걷고 있음")

        // 심박수
        when {
            data.heartRate > 110 -> parts.add("심박수 높음(${data.heartRate}bpm) - 운동 또는 흥분 상태")
            data.heartRate > 80 -> parts.add("심박수 보통(${data.heartRate}bpm)")
            data.heartRate > 0 -> parts.add("심박수 안정(${data.heartRate}bpm)")
        }

        // 워치 배터리
        if (data.batteryLevel < 20) parts.add("워치 배터리 부족(${data.batteryLevel}%)")

        return if (parts.isNotEmpty()) {
            "[워치 센서] ${parts.joinToString(", ")}"
        } else ""
    }
}
```

시스템 프롬프트에 삽입:
```
[현재 상태]
시각: 2026-04-06 15:30
워치 센서: 사용자가 현재 걷고 있음, 심박수 보통(78bpm)
```

#### 데이터 전송 전략

| 데이터 | 전송 빈도 | 이유 |
|--------|----------|------|
| 심박수 | 10초 | 급격한 변화만 의미, 잦은 업데이트 불필요 |
| 걷기 상태 | 상태 변경 시 | boolean 변경만 전송 (이벤트 기반) |
| 가속도 원시 데이터 | 전송 안 함 | 워치에서 전처리 후 요약만 전송 |
| 손목 올림 | 이벤트 시 | 즉시 전달 (인터랙션 트리거) |
| 배터리 | 60초 | 천천히 변하므로 |

### 3.3 시나리오 3: 음성 입력 -> LLM 처리 -> 감정 표현 + 텍스트 응답

#### 시나리오 설명

사용자가 스마트폰에 음성으로 말하면, 음성을 텍스트로 변환(STT) -> LLM이 처리 -> 텍스트 응답 + 워치 감정 표현이 동시에 나온다.

#### 구현 흐름

```
[사용자 음성] "내일 비 온대? 우산 챙겨야겠다"
        │
        ▼
[Android STT] SpeechRecognizer → 텍스트 변환
        │
        ▼
[AgenticLoop] LLM 추론 시작
        │
        ├──► [TextResponse] "네, 내일 오후부터 비 소식이 있어요. 우산 꼭 챙기세요!"
        │
        └──► [WatchTool] emotion=CURIOUS → "날씨 질문에 대한 호기심 반응"
             │
             ▼
        [워치] 로봇 눈이 호기심(CURIOUS) 표정으로 변환
             → 한쪽 눈이 약간 커지는 비대칭 표현
```

#### TTS 연동 (확장)

LLM 텍스트 응답을 TTS로 출력하면서 워치 표정이 동기화되면 더 자연스러운 경험을 제공한다.

```
TTS 시작: "네, 내일 오후부터..." → 워치: CURIOUS (말하는 동안 유지)
TTS 중간: "비 소식이 있어요." → 워치: 시선 이동 (말하는 리듬에 맞춰)
TTS 종료: "우산 꼭 챙기세요!" → 워치: HAPPY (친절한 조언 완료)
```

### 3.4 시나리오 4: 에이전트 도구로서의 워치 제어 (WatchTool)

#### 시나리오 설명

워치 제어를 에이전트의 공식 도구(Tool)로 등록하여, LLM이 자율적으로 워치 표정을 제어한다.

#### WatchTool 구현 설계

```kotlin
// 새로운 도구: WatchEmotionTool
class WatchEmotionTool(
    private val connectionManager: WatchConnectionManager
) : Tool {
    override val name = "watch_emotion"
    override val description = """
        스마트워치의 로봇 눈 표정을 변경합니다.
        대화 맥락에 맞는 감정을 선택하여 호출하세요.
        사용 가능한 감정: HAPPY, SAD, ANGRY, SURPRISED, CURIOUS,
                         LOVE, SLEEPY, NEUTRAL, GROOVE, STAR
    """.trimIndent()
    override val parametersSchema = """
        {
          "type": "object",
          "properties": {
            "emotion": {
              "type": "string",
              "enum": ["HAPPY","SAD","ANGRY","SURPRISED","CURIOUS",
                       "LOVE","SLEEPY","NEUTRAL","GROOVE","STAR"],
              "description": "설정할 감정"
            },
            "trigger": {
              "type": "string",
              "description": "감정 변경 이유 (로깅용)"
            }
          },
          "required": ["emotion"]
        }
    """.trimIndent()

    override suspend fun execute(args: JSONObject): ToolResult {
        val emotionStr = args.getString("emotion")
        val trigger = args.optString("trigger", "LLM 도구 호출")

        return try {
            val emotion = Emotion.valueOf(emotionStr)
            connectionManager.sendEmotionCommand(emotion, trigger)
            ToolResult(
                success = true,
                output = "워치 표정을 ${emotion.displayName}(으)로 변경했습니다."
            )
        } catch (e: Exception) {
            ToolResult(success = false, output = "워치 표정 변경 실패: ${e.message}")
        }
    }
}
```

```kotlin
// 새로운 도구: WatchGazeTool
class WatchGazeTool(
    private val connectionManager: WatchConnectionManager
) : Tool {
    override val name = "watch_gaze"
    override val description = "로봇 눈의 시선 방향을 변경합니다."
    override val parametersSchema = """
        {
          "type": "object",
          "properties": {
            "x": {"type": "number", "description": "시선 X (-1.0=왼쪽, 0=중앙, 1.0=오른쪽)"},
            "y": {"type": "number", "description": "시선 Y (-1.0=위, 0=중앙, 1.0=아래)"}
          },
          "required": ["x", "y"]
        }
    """.trimIndent()

    override suspend fun execute(args: JSONObject): ToolResult {
        val x = args.getDouble("x").toFloat()
        val y = args.getDouble("y").toFloat()
        connectionManager.sendGazeCommand(x, y)
        return ToolResult(success = true, output = "시선 방향을 ($x, $y)로 변경했습니다.")
    }
}
```

#### ToolRouter 등록

```kotlin
// ToolRouter에 워치 도구 추가
val watchTools = listOf(
    WatchEmotionTool(watchConnectionManager),
    WatchGazeTool(watchConnectionManager),
    WatchSpecialEffectTool(watchConnectionManager)  // HEART_EYES, STAR_EYES 등
)
toolRouter.registerTools(watchTools)
```

#### 도구 호출 파서 호환성

현재 ToolCallParser는 Hermes 스타일 `<tool_call>` 태그를 파싱한다. 새로운 워치 도구도 동일한 형식으로 호출되므로 파서 수정 불필요:

```
<tool_call>
{"name": "watch_emotion", "arguments": {"emotion": "HAPPY", "trigger": "승진 축하"}}
</tool_call>
```

#### Qwen2.5 3B 도구 호출 정확도 고려사항

기존 연구(qwen25-3b-tool-result-hallucination-deep-research)에서 Qwen2.5 3B의 도구 호출 환각 문제가 보고되었다. 워치 감정 도구의 경우:

- **감정 도구는 셸 도구보다 단순**: enum 값 1개만 선택하면 되므로 환각 위험 낮음
- **실패 시 영향 적음**: 잘못된 감정이 표시되어도 UX 치명적이지 않음 (자동 복귀됨)
- **GBNF 문법 제약 가능**: emotion 파라미터를 enum으로 강제하면 유효하지 않은 값 방지 가능

---

## 4. 기술적 과제 분석

### 4.1 블루투스 지연시간과 실시간 표현 동기화

#### 지연 분석

| 구간 | 지연 | 비고 |
|------|------|------|
| LLM 추론 (프리필+생성) | 800ms ~ 3s | 모델/프롬프트 크기에 따라 변동 |
| 도구 호출 파싱 | <10ms | 문자열 파싱, 무시 가능 |
| Wearable Data Layer 전송 | 50~200ms | BT 상태에 따라 변동 |
| 워치 메시지 처리 | <10ms | JSON 파싱 |
| 감정 전환 보간 | 150~800ms | 감정별 전환 속도 (watch_aibo 설정값) |
| **총 지연** | **~1.5~4초** | 사용자 입력에서 워치 표정 변화까지 |

#### 동기화 전략

**전략 1: 즉시 전환 (Eager)**
- LLM이 도구 호출을 생성하는 즉시 감정 명령 전송
- 텍스트 응답 완료를 기다리지 않음
- 장점: 가장 빠른 반응 (~1초)
- 단점: 텍스트와 표정이 약간 어긋날 수 있음

**전략 2: 응답 완료 후 전환 (Lazy)**
- LLM 텍스트 응답이 완전히 생성된 후 감정 명령 전송
- 장점: 텍스트와 표정의 의미 일치 보장
- 단점: 추가 지연 (~2-3초)

**전략 3: 스트리밍 동기화 (Streaming) -- 권장**
- LLM 토큰 생성과 동시에 감정 키워드 분석
- 도구 호출이 파싱되면 즉시 전송하되, 텍스트 스트리밍도 계속
- 장점: 실시간 느낌, 자연스러운 반응
- 단점: 구현 복잡도 증가

**권장: 전략 1 (Eager)로 시작, Phase 3에서 전략 3 (Streaming)으로 발전**

### 4.2 워치 배터리 소모 vs 인터랙션 빈도 트레이드오프

#### 배터리 소모 요인

| 요인 | 영향도 | 최적화 방안 |
|------|--------|-----------|
| BLE 연결 유지 | 중간 | Connection Interval 조절 (15ms -> 500ms idle) |
| 센서 데이터 수집 | 높음 | 배치 전송 (5초 주기), 변경 시만 전송 |
| 화면 갱신 (30fps) | 매우 높음 | 연동 시에도 기존 프레임레이트 유지 (watch_aibo 자체 전원 관리) |
| 메시지 수신/처리 | 낮음 | 이벤트 기반, 대기 시 거의 0 |

#### 전원 프로파일 제안

| 모드 | 센서 전송 주기 | BLE 갱신 | 예상 배터리 영향 |
|------|-------------|---------|----------------|
| 활성 (대화 중) | 5초 | 즉시 | +15% 소모/시간 |
| 유휴 (대화 없음) | 30초 | 배치 | +3% 소모/시간 |
| 절전 (배터리 <20%) | 전송 중단 | 중단 | +0% (연동 비활성) |
| 앰비언트 (화면 꺼짐) | 전송 중단 | 중단 | +0% |

#### BehaviorController 연동

watch_aibo에는 이미 `PowerProfile`과 `FrameRateController`가 구현되어 있으므로, 블루투스 연동도 이 전원 관리 체계에 통합한다:

```kotlin
// 기존 PowerProfile에 연동 상태 추가
data class ConnectionPowerState(
    val isPhoneConnected: Boolean,
    val isActiveConversation: Boolean,
    val watchBatteryLevel: Int
) {
    val shouldSendSensorData: Boolean get() = isPhoneConnected &&
        watchBatteryLevel > 20 &&
        isActiveConversation

    val sensorIntervalMs: Long get() = when {
        isActiveConversation -> 5_000L
        isPhoneConnected -> 30_000L
        else -> Long.MAX_VALUE  // 전송 안 함
    }
}
```

### 4.3 LLM 추론 속도와 UX 반응성

#### 모델별 감정 응답 시간 추정

| 모델 | 프리필 (tok/s) | 생성 (tok/s) | 감정 도구 호출 토큰 (~30) | 총 응답 시간 |
|------|--------------|-------------|------------------------|------------|
| Qwen2.5 0.5B | 108 | 29.0 | ~1초 | **~1.2초** |
| Qwen2.5 1.5B | 65 | 15.5 | ~2초 | **~2.3초** |
| Qwen2.5 3B | 38 | 9.3 | ~3초 | **~3.5초** |
| Yi-1.5 6B | 29 | 6.9 | ~4.3초 | **~5초** |

> 감정 도구 호출은 약 30토큰 (`<tool_call>{"name":"watch_emotion",...}</tool_call>`)

#### 실시간성 확보를 위한 이중 모델 전략

```
전략: 감정 분류에는 경량 모델, 대화에는 중형 모델

[사용자 입력]
    │
    ├──► [Qwen2.5 0.5B] 감정 분류 전용 (350MB, ~1초)
    │         → 즉시 워치에 감정 명령
    │
    └──► [Qwen2.5 3B] 대화 응답 생성 (1.8GB, ~3-5초)
              → 텍스트 응답 표시
```

- 장점: 감정 반응이 ~1초로 매우 빠름
- 단점: 두 모델 동시 로딩 시 RAM ~2.2GB (12GB에서 충분), NPU 시간 분할 필요
- **MVP에서는 단일 모델(3B)만 사용하고, 최적화 Phase에서 이중 모델 도입 권장**

### 4.4 모델 크기 선택 (실시간성 vs 품질)

| 기준 | Qwen2.5 0.5B | Qwen2.5 1.5B | Qwen2.5 3B | Yi-1.5 6B |
|------|-------------|-------------|-----------|---------|
| 감정 분류 정확도 | 낮음 | 보통 | 높음 | 매우 높음 |
| 도구 호출 신뢰성 | 낮음 | 보통 | 보통 | 높음 |
| 대화 품질 | 낮음 | 보통 | 높음 | 매우 높음 |
| 한국어 능력 | 기본 | 양호 | 우수 | 우수 |
| 감정 응답 시간 | ~1.2초 | ~2.3초 | ~3.5초 | ~5초 |
| RAM 사용 | ~1.0GB | ~2.0GB | ~3.5GB | ~5.5GB |
| **워치 연동 적합도** | 전용 분류기 | 경량 챗봇 | **최적 균형** | 고품질 전용 |

**결론: Qwen2.5 3B를 기본 모델로 선택**
- 한국어 품질과 도구 호출 능력의 균형
- ~3.5초 응답 시간은 대화 맥락에서 수용 가능
- 향후 Qwen3-4B 또는 Qwen3.5-4B로 업그레이드 시 도구 호출 정확도 대폭 향상 기대

---

## 5. 제품 아이디어 방향 제안

### 5.1 제품 컨셉 정리

#### 컨셉 A: "AI 반려 로봇 눈" (감성 컴패니언)

```
핵심 가치: 손목 위의 AI 친구

사용자 시나리오:
  - 출근길에 "좋은 아침"이라고 말하면 워치가 반짝이는 눈으로 인사
  - 우울한 이야기를 하면 슬픈 표정으로 공감
  - 운동 중 심박수가 오르면 신나는 표정으로 응원
  - 밤에 "잘 자"라고 하면 졸린 표정으로 반응

차별점:
  - 스마트폰 LLM이 대화 맥락을 이해하여 워치 표정 자동 제어
  - 센서 데이터로 사용자 상태 인식 → 상황 인식 대화
  - 완전 오프라인 동작 (NPU 온디바이스 LLM)
  - 12가지 풍부한 감정 표현 + 매끄러운 전환 보간
```

#### 컨셉 B: "스마트 표정 인터페이스" (헬스 + 라이프 어시스턴트)

```
핵심 가치: 눈에 보이는 AI 상태 표시기

사용자 시나리오:
  - 건강 지표 이상 시 워치가 걱정스러운 표정
  - 목표 달성 시 축하하는 표정
  - 일정 알림을 감정적으로 전달 (중요: 놀란 눈, 루틴: 차분한 눈)
  - 스마트홈 상태를 표정으로 표시 (문 열림: 놀람, 모두 안전: 평화)

차별점:
  - AI가 정보를 "감정"으로 번역하여 직관적 전달
  - 글을 읽지 않아도 워치 표정만 보고 상황 파악
  - 시각 장애인을 위한 촉각 피드백 확장 가능
```

#### 컨셉 C: "소셜 로봇 워치" (소셜 + 엔터테인먼트)

```
핵심 가치: 살아있는 워치페이스

사용자 시나리오:
  - 친구에게 워치를 보여주면 호기심 어린 표정
  - 음악을 들으면 리듬에 맞춰 그루브
  - 사진 찍을 때 별 눈(STAR) 이펙트
  - 장시간 안 보면 삐진 표정, 다시 보면 반가워하는 시퀀스

차별점:
  - 성격 모드 (호기심 강아지, 장난꾸러기, 차분한 고양이, 졸림)
  - 시간대별 행동 변화
  - 걸음/운동에 반응하는 눈 바운스
  - SNS 공유 가능한 귀여운 워치 표정
```

### 5.2 기술적 실현 가능성 평가

| 기능 | 기술적 난이도 | 실현 가능성 | 필요 기간 | 핵심 기술 |
|------|------------|-----------|----------|----------|
| BT 기본 연결 | 낮음 | 매우 높음 | 1주 | Wearable Data Layer API |
| 감정 명령 전송 | 낮음 | 매우 높음 | 3일 | MessageClient + JSON |
| LLM 감정 분석 | 중간 | 높음 | 1주 | WatchTool 구현 + 프롬프트 설계 |
| 센서 데이터 수집 | 낮음 | 매우 높음 | 3일 | 기존 SensorHandler 활용 |
| 센서 -> LLM 컨텍스트 | 중간 | 높음 | 1주 | 시스템 프롬프트 동적 주입 |
| 음성 입력 통합 | 중간 | 높음 | 2주 | Android SpeechRecognizer |
| 이중 모델 전략 | 높음 | 중간 | 3주 | NPU 시간 분할, 모델 핫스왑 |
| TTS + 표정 동기화 | 높음 | 중간 | 2주 | TTS 콜백 + 타임라인 동기화 |

### 5.3 MVP 범위 제안

**MVP (Minimum Viable Product) -- 4주 이내 목표**

```
포함:
  1. Wearable Data Layer 기반 BT 연결 (자동 연결/재연결)
  2. watch_emotion 도구를 통한 감정 명령 전송
  3. 워치에서 감정 명령 수신 -> EmotionEngine 연동
  4. 기본 키워드 기반 자동 감정 분류 (LLM 도구 호출 보조)
  5. 연결 상태 표시 (워치/폰 양쪽)

미포함 (Phase 2 이후):
  - 센서 데이터 역방향 전송
  - 음성 입력 통합
  - TTS 동기화
  - 이중 모델 전략
  - 시선 제어 (watch_gaze)
  - 특수 이펙트 제어
```

---

## 6. 통합 개발 로드맵 제안

### Phase 1: 블루투스 연결 + 기본 명령 전달 (2주)

#### 목표
스마트폰과 워치 간 안정적인 블루투스 연결을 확립하고, 감정 명령을 전달하여 워치 표정이 변하는 것을 확인한다.

#### 작업 목록

| 작업 | 담당 | 파일 | 설명 |
|------|------|------|------|
| **P1-1** | Phone | `WatchConnectionManager.kt` | Wearable Data Layer MessageClient 초기화, 메시지 전송 API |
| **P1-2** | Watch | `PhoneMessageListener.kt` | WearableListenerService 구현, 메시지 수신 및 파싱 |
| **P1-3** | 공통 | `WatchProtocol.kt` | 메시지 타입, 버전, JSON 스키마 정의 (공유 모듈) |
| **P1-4** | Watch | `PhoneCommandHandler.kt` | 수신된 감정 명령을 EmotionEngine.setEmotion()에 연결 |
| **P1-5** | Phone | `WatchEmotionTool.kt` | Tool 인터페이스 구현, ToolRouter 등록 |
| **P1-6** | Phone | `AgentController.kt` 수정 | WatchTool을 ToolRouter에 등록 |
| **P1-7** | 양쪽 | 연결 상태 UI | 연결/비연결 상태 표시 (아이콘 또는 글로우 색상 변화) |
| **P1-8** | Phone | 시스템 프롬프트 수정 | 워치 감정 도구 사용 지시 추가 |

#### 검증 기준
- 스마트폰에서 "축하해"라고 입력 -> LLM이 도구 호출 -> 워치가 HAPPY 표정으로 변화
- 연결 끊김 후 자동 재연결
- 워치 앱 재시작 후에도 연결 복구

#### 기술 상세

**WatchConnectionManager.kt (Phone 측)**:
```kotlin
class WatchConnectionManager(private val context: Context) {
    private val messageClient: MessageClient by lazy {
        Wearable.getMessageClient(context)
    }

    suspend fun sendEmotionCommand(emotion: Emotion, trigger: String) {
        val payload = JSONObject().apply {
            put("type", "emotion_command")
            put("version", 1)
            put("timestamp", System.currentTimeMillis())
            put("payload", JSONObject().apply {
                put("emotion", emotion.name)
                put("trigger", trigger)
                put("priority", "INTERACTION")
            })
        }

        val nodes = Wearable.getNodeClient(context).connectedNodes.await()
        nodes.forEach { node ->
            messageClient.sendMessage(
                node.id,
                "/watch_aibo/command",
                payload.toString().toByteArray()
            ).await()
        }
    }
}
```

**PhoneMessageListener.kt (Watch 측)**:
```kotlin
class PhoneMessageListener : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == "/watch_aibo/command") {
            val json = JSONObject(String(event.data))
            when (json.getString("type")) {
                "emotion_command" -> handleEmotionCommand(json.getJSONObject("payload"))
            }
        }
    }

    private fun handleEmotionCommand(payload: JSONObject) {
        val emotionName = payload.getString("emotion")
        val trigger = payload.optString("trigger", "Phone LLM")
        val emotion = Emotion.valueOf(emotionName)

        // EmotionEngine에 전달 (INTERACTION 우선순위 = 가장 높음)
        EmotionEngineHolder.engine.setEmotion(
            emotion = emotion,
            trigger = trigger,
            priority = EmotionEngine.EmotionPriority.INTERACTION
        )
    }
}
```

### Phase 2: LLM 감정 분석 -> 워치 표정 제어 (3주)

#### 목표
LLM이 대화 맥락을 이해하여 정확한 감정을 선택하고, 보조적인 키워드 분석으로 빈 틈을 메운다.

#### 작업 목록

| 작업 | 담당 | 파일 | 설명 |
|------|------|------|------|
| **P2-1** | Phone | `EmotionClassifier.kt` | 키워드 기반 감정 분류기 (하이브리드 방식의 폴백) |
| **P2-2** | Phone | `AgenticLoop.kt` 수정 | LLM 응답 후 감정 분류기 실행, 도구 호출 없으면 자동 감정 전달 |
| **P2-3** | Phone | 시스템 프롬프트 고도화 | 감정 선택 가이드라인, few-shot 예시 추가 |
| **P2-4** | Watch | `SensorDataSender.kt` | 심박, 걸음, 배터리 등 센서 데이터 주기적 전송 |
| **P2-5** | Phone | `SensorContextProvider.kt` | 센서 데이터를 LLM 컨텍스트에 주입 |
| **P2-6** | Phone | `WatchGazeTool.kt` | 시선 제어 도구 추가 |
| **P2-7** | Phone | `WatchSpecialEffectTool.kt` | 특수 이펙트 도구 추가 (HEART_EYES 등) |
| **P2-8** | Watch | 연결 상태 글로우 표시 | 연결 시 글로우 색상 미세 변화 (연결됨 = 약간 밝게) |
| **P2-9** | 공통 | 에러 처리 고도화 | 메시지 전송 실패 시 큐잉, 재전송 |
| **P2-10** | Phone | 배터리 최적화 | 대화 중/유휴 모드에 따른 센서 전송 빈도 조절 |

#### 검증 기준
- 다양한 대화 시나리오에서 적절한 감정 표현 (10가지 시나리오 테스트)
- 센서 데이터가 LLM 응답에 반영 ("운동 중이시네요" 등)
- 배터리 소모가 정상 사용 대비 15% 이내 증가

### Phase 3: 양방향 센서 + 음성 통합 (4주)

#### 목표
음성 입력 통합, TTS 표정 동기화, 고급 센서 연동으로 완전한 AI 반려 로봇 눈 경험을 완성한다.

#### 작업 목록

| 작업 | 담당 | 파일 | 설명 |
|------|------|------|------|
| **P3-1** | Phone | `VoiceInputManager.kt` | Android SpeechRecognizer STT 통합 |
| **P3-2** | Phone | `TtsManager.kt` | TextToSpeech 엔진 + 감정 동기화 콜백 |
| **P3-3** | Phone | `EmotionTimeline.kt` | TTS 발화 구간별 감정 스케줄링 |
| **P3-4** | Watch | `InteractionEventSender.kt` | 터치/제스처 이벤트를 Phone에 전달 |
| **P3-5** | Phone | `WatchInteractionHandler.kt` | 워치 인터랙션 이벤트를 LLM 컨텍스트에 반영 |
| **P3-6** | Phone | 이중 모델 전략 (선택) | 경량 모델(0.5B) 감정 분류 + 중형 모델(3B) 대화 |
| **P3-7** | Watch | 음악 모드 연동 | 폰 음악 재생 -> 워치 GROOVE 자동 전환 (Companion 연동) |
| **P3-8** | 공통 | ChannelClient 스트리밍 | 실시간 센서 스트림 (선택적, 고급) |
| **P3-9** | Phone | 알림 연동 | 폰 알림 수신 시 워치 감정 반응 (중요: 놀람, 일반: 호기심) |
| **P3-10** | 공통 | 성능 최적화 | 지연시간 측정 및 최적화, 배터리 프로파일링 |

#### 검증 기준
- 음성 -> LLM -> TTS + 워치 표정 전체 파이프라인 동작
- 워치 터치 시 LLM이 인식하고 반응
- TTS 발화와 워치 표정이 자연스럽게 동기화
- 1시간 연속 사용 시 워치 배터리 소모 20% 이내

### 전체 타임라인 요약

```
Week 1-2:  Phase 1 - BT 연결 + 기본 감정 명령
           ├── WDL MessageClient 기반 통신 확립
           ├── WatchEmotionTool 구현 및 ToolRouter 등록
           └── 기본 시나리오 검증 (HAPPY/SAD/ANGRY)

Week 3-5:  Phase 2 - 감정 분석 + 센서 연동
           ├── 키워드 감정 분류기 + LLM 도구 호출 하이브리드
           ├── 센서 데이터 역방향 전송 (Watch -> Phone)
           ├── LLM 컨텍스트 센서 주입
           └── 10가지 시나리오 검증

Week 6-9:  Phase 3 - 음성 + TTS + 고급 기능
           ├── STT/TTS 통합
           ├── 표정-발화 동기화
           ├── 워치 인터랙션 -> LLM 피드백
           └── 성능/배터리 최적화

Week 10+:  출시 준비
           ├── 베타 테스트
           ├── 배터리/성능 프로파일링
           └── Play Store 배포 준비
```

---

## 부록 A: 참조 보고서 목록

| 파일 | 내용 | 핵심 발견 |
|------|------|----------|
| `INTEGRATED_ANALYSIS_REPORT.md` | NPU LLM 통합 분석 | FastRPC 직접 접근 권장, 하이브리드 이식 전략 |
| `analysis_android_ndk_build_strategy.md` | NDK 빌드 전략 | 콘솔(1단계) -> JNI APK(2단계) 권장 |
| `analysis_cui_llama_rn_npu_module.md` | NPU 모듈 구조 | ggml-hexagon 24+ 연산, RN 의존성 없음 |
| `analysis_galaxy_s25_npu_sdk.md` | S25 NPU 하드웨어 | HTP Gen4 50 TOPS, VTCM 15MB |
| `analysis_llama_cpp_qnn_backend.md` | QNN 백엔드 분석 | 3가지 접근 방식, Hexagon 직접 접근 권장 |
| `deep_analysis_android_integration.md` | Android 통합 코드 | HTP skel 추출, SoC 감지, JNI 로딩 |
| `deep_analysis_build_system.md` | 빌드 시스템 분석 | bootstrap -> HTP skel -> Android libs |
| `deep_analysis_hexagon_dsp.md` | DSP 커널 분석 | 24개 Op코드, HVX 인트린식, dspqueue 패킷 |
| `deep_analysis_hexagon_host.md` | 호스트 측 분석 | FastRPC 드라이버, 양자화 리패킹, 그래프 실행 |
| `deep_analysis_llama_api.md` | llama.cpp API | 추론 파이프라인, 배치/토큰/샘플링 API |
| `model_research_large_7b_8b.md` | 대형 모델 조사 | Qwen2.5 7B 추천, cDSP 4GB 제한 |
| `model_research_medium_3b_4b.md` | 중형 모델 조사 | Qwen2.5 3B / Llama 3.2 3B 추천 |
| `model_research_small_0.5b_2b.md` | 소형 모델 조사 | Qwen2.5 1.5B / 0.5B 추천 |
| `model_research_qualcomm_download.md` | 모델 다운로드 | GGUF 다운로드, Genie 런타임 비교 |
| `.serena/memories/npu-llm/galaxy-s25-ultra-hexagon-v79-benchmark-results-9-models.md` | 실측 벤치마크 | 9개 모델 NPU 성능, Qwen2.5 3B 권장 |
| `.serena/memories/npu-llm/qwen25-3b-tool-result-hallucination-deep-research-2026-04.md` | 도구 호출 환각 연구 | stderr 필터링, Q4_K_M 전환, Qwen3 대안 |
| `.serena/memories/npu-llm/yi-6b-npu-prefill-timeout-optimization-research-2026-04.md` | 6B 타임아웃 연구 | 배치 크기 영향, KV 캐시 양자화, 프롬프트 캐싱 |

## 부록 B: watch_aibo 감정 매핑 상세

| 감정 | 글로우 색상 | 전환In (ms) | 전환Out (ms) | 자동복귀 (ms) | 눈 형태 특징 |
|------|-----------|-----------|------------|-------------|-----------|
| NEUTRAL | 소프트 스카이블루 | 400 | 400 | - | 기본 형태 |
| HAPPY | 파스텔 그린 | 300 | 600 | 4000 | 낮은 높이, 높은 둥글기, 65% 열림 |
| ANGRY | 소프트 코랄 레드 | 200 | 500 | 5000 | 낮은 둥글기, 넓은 폭, 약간 아래 |
| SAD | 파스텔 블루 | 500 | 700 | 6000 | 좁은 폭, 55% 열림, 아래 처짐 |
| SURPRISED | 소프트 레몬 옐로우 | 150 | 250 | 2000 | 큰 크기, 높은 둥글기 |
| SLEEPY | 피치 오렌지 | 600 | 800 | - | 매우 납작, 25% 열림 |
| CURIOUS | 민트 | 300 | 400 | 3000 | 비대칭 (좌 1.1x, 우 0.9x) |
| LOVE | 베이비 핑크 | 350 | 500 | 3500 | 크고 둥근 형태 |
| DIZZY | 라벤더 | 200 | 400 | 4000 | 둥근 형태 + 회전 |
| DEAD | 어두운 레드 | 800 | 1000 | - | 완전 닫힘 (0% 열림) |
| STAR | 소프트 골드 | 250 | 350 | 3000 | 크고 둥근 형태 |
| GROOVE | 시안 | 800 | 600 | - | 85% 열림, 높은 형태 |
